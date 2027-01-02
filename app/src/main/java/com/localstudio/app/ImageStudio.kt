package com.localstudio.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.random.Random

private val hordeRequestMutex = Mutex()
private const val HORDE_API_BASE = "https://aihorde.net/api"
private const val HORDE_ANONYMOUS_KEY = "0000000000"
private const val HORDE_CLIENT_AGENT = "LocalStudioAndroid:0.8:https://github.com/alexvasuu/LocalStudioAndroid"
private const val HORDE_MAX_WAIT_MS = 20 * 60 * 1000L

private fun hordeError(connection: HttpURLConnection, status: Int): String {
    val body = try {
        (if (status >= 400) connection.errorStream else connection.inputStream)
            ?.bufferedReader()?.use { it.readText().take(500) }.orEmpty()
    } catch (_: Exception) { "" }
    val detail = try {
        val json = org.json.JSONObject(body)
        json.optString("message").ifBlank { json.optString("error").ifBlank { body } }
    } catch (_: Exception) { body }
    return when (status) {
        401, 403 -> "AI Horde отклонил анонимный доступ (HTTP $status). $detail"
        429 -> "В общей анонимной очереди AI Horde сейчас слишком много запросов. Подожди и попробуй снова. $detail"
        in 500..599 -> "AI Horde временно недоступен (HTTP $status). $detail"
        else -> "AI Horde вернул HTTP $status. $detail"
    }
}

private fun hordeConnection(url: String, method: String = "GET"): HttpURLConnection =
    (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 30000
        readTimeout = 45000
        requestMethod = method
        setRequestProperty("apikey", HORDE_ANONYMOUS_KEY)
        setRequestProperty("Client-Agent", HORDE_CLIENT_AGENT)
        setRequestProperty("Accept", "application/json")
        instanceFollowRedirects = true
    }

internal suspend fun requestLocalStudioImage(
    context: Context,
    prompt: String,
    width: Int,
    height: Int,
    seed: Long = System.currentTimeMillis(),
    onProgress: (String) -> Unit = {}
): File = hordeRequestMutex.withLock {
    withContext(Dispatchers.IO) {
        val safeWidth = (width / 64).coerceIn(4, 8) * 64
        val safeHeight = (height / 64).coerceIn(4, 8) * 64
        val params = org.json.JSONObject()
            .put("width", safeWidth)
            .put("height", safeHeight)
            .put("steps", 15)
            .put("n", 1)
            .put("cfg_scale", 7.0)
            .put("seed", seed.toString())
            .put("sampler_name", "k_euler")
            .put("karras", true)
        val payload = org.json.JSONObject()
            .put("prompt", prompt)
            .put("params", params)
            .put("nsfw", true)
            .put("censor_nsfw", false)
            .put("trusted_workers", false)
            .put("r2", true)
            .put("dry_run", false)

        val submit = hordeConnection("$HORDE_API_BASE/v2/generate/async", "POST").apply {
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        val requestId: String
        try {
            submit.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = submit.responseCode
            if (status !in 200..299) throw IllegalStateException(hordeError(submit, status))
            val response = org.json.JSONObject(submit.inputStream.bufferedReader().use { it.readText() })
            requestId = response.optString("id")
            if (requestId.isBlank()) {
                throw IllegalStateException("AI Horde принял запрос без ID задания: ${response.optString("message")}")
            }
        } finally {
            submit.disconnect()
        }

        val startedAt = System.currentTimeMillis()
        var completed = false
        var lastQueueMessage = ""
        while (!completed) {
            if (System.currentTimeMillis() - startedAt > HORDE_MAX_WAIT_MS) {
                try { hordeConnection("$HORDE_API_BASE/v2/generate/status/$requestId", "DELETE").apply { responseCode; disconnect() } } catch (_: Exception) {}
                throw IllegalStateException("AI Horde не выдал фото за 5 минут. Вероятно, сейчас нет свободных бесплатных генераторов. Попробуй позже.")
            }
            delay(2000)
            val check = hordeConnection("$HORDE_API_BASE/v2/generate/check/$requestId")
            try {
                val status = check.responseCode
                if (status !in 200..299) throw IllegalStateException(hordeError(check, status))
                val state = org.json.JSONObject(check.inputStream.bufferedReader().use { it.readText() })
                if (state.optBoolean("faulted")) {
                    throw IllegalStateException("AI Horde не смог выполнить задание. Попробуй ещё раз или позже.")
                }
                completed = state.optBoolean("done")
                val waiting = state.optInt("waiting", 0)
                val processing = state.optInt("processing", 0)
                val finished = state.optInt("finished", 0)
                lastQueueMessage = "Очередь AI Horde: ожидание $waiting, выполняется $processing, готово $finished."
                onProgress(lastQueueMessage)
            } finally {
                check.disconnect()
            }
        }

        val resultConnection = hordeConnection("$HORDE_API_BASE/v2/generate/status/$requestId")
        val imageUrl: String
        try {
            val status = resultConnection.responseCode
            if (status !in 200..299) throw IllegalStateException(hordeError(resultConnection, status))
            val result = org.json.JSONObject(resultConnection.inputStream.bufferedReader().use { it.readText() })
            if (result.optBoolean("faulted")) {
                throw IllegalStateException("AI Horde завершил задание с ошибкой. ${result.optString("message")}")
            }
            val generations = result.optJSONArray("generations")
                ?: throw IllegalStateException("AI Horde завершил задание, но не вернул список изображений. $lastQueueMessage")
            if (generations.length() == 0) {
                throw IllegalStateException("AI Horde не вернул готовое изображение. $lastQueueMessage")
            }
            imageUrl = generations.getJSONObject(0).optString("img")
            if (imageUrl.isBlank()) throw IllegalStateException("AI Horde вернул пустую ссылку на изображение.")
        } finally {
            resultConnection.disconnect()
        }

        val imageConnection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30000
            readTimeout = 90000
            requestMethod = "GET"
            setRequestProperty("Accept", "image/*")
            instanceFollowRedirects = true
        }
        try {
            val status = imageConnection.responseCode
            val contentType = imageConnection.contentType.orEmpty().substringBefore(";").trim().lowercase()
            if (status !in 200..299) throw IllegalStateException("Не удалось скачать изображение с AI Horde (HTTP $status).")
            if (!contentType.startsWith("image/")) {
                throw IllegalStateException("AI Horde вернул файл неподдерживаемого типа: $contentType.")
            }
            val bitmap = imageConnection.inputStream.use { BitmapFactory.decodeStream(it) }
                ?: throw IllegalStateException("AI Horde вернул повреждённое изображение.")
            val folder = File(context.filesDir, "gallery").apply { mkdirs() }
            val output = File(folder, "localstudio_${System.currentTimeMillis()}.jpg")
            output.outputStream().use { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 94, stream)) {
                    bitmap.recycle()
                    throw IllegalStateException("Не удалось сохранить изображение в галерею.")
                }
            }
            bitmap.recycle()
            output
        } finally {
            imageConnection.disconnect()
        }
    }
}

internal fun localStudioGallery(context: Context): List<File> =
    File(context.filesDir, "gallery").listFiles()?.filter { it.isFile && it.extension.lowercase() in listOf("jpg", "jpeg", "png", "webp", "mp4") }?.sortedByDescending { it.lastModified() } ?: emptyList()

@Composable
internal fun ImageStudioScreen(context: Context, characters: List<Character>, initialPrompt: String, onSavePrompt: (String) -> Unit, onGenerated: () -> Unit) {
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf(initialPrompt) }
    var style by remember { mutableStateOf("Фотореализм") }
    var light by remember { mutableStateOf("Мягкий студийный свет") }
    var aspect by remember { mutableStateOf("Портрет 3:4") }
    var chosen by remember { mutableStateOf("Без персонажа") }
    var negative by remember { mutableStateOf("размыто, низкое качество, лишние пальцы, деформированные руки, водяные знаки") }
    var running by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var previews by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    var imageCount by remember { mutableIntStateOf(1) }
    var showPromptDetails by remember { mutableStateOf(false) }
    val size = when (aspect) {
        "Квадрат 1:1" -> 512 to 512
        "Пейзаж 4:3" -> 512 to 384
        "Широкий 16:9" -> 512 to 320
        else -> 448 to 576
    }
    val selectedCharacter = characters.firstOrNull { it.name == chosen }
    val fullPrompt = buildString {
        if (selectedCharacter != null) {
            appendLine("ФОТОРЕАЛИСТИЧНЫЙ КАДР. ГЛАВНЫЙ ОБЪЕКТ — ВЫМЫШЛЕННЫЙ ПЕРСОНАЖ, СТРОГО СОВЕРШЕННОЛЕТНИЙ, ВОЗРАСТ ${selectedCharacter.age} ЛЕТ.")
            appendLine("Изобрази именно этого вымышленного совершеннолетнего персонажа, а не случайную модель.")
            appendLine("Имя: ${selectedCharacter.name}. Возраст: ${selectedCharacter.age} лет.")
            appendLine("ВНЕШНОСТЬ ПЕРСОНАЖА (СОБЛЮДАТЬ): ${selectedCharacter.look}.")
            appendLine("ЖЁСТКАЯ ФИКСАЦИЯ ВНЕШНОСТИ: цвет волос, причёска, цвет глаз, черты лица, возраст и телосложение должны совпадать с анкетой. Не интерпретируй значения свободно и не заменяй их похожими.")
            appendLine("Если в анкете указаны чёрные волосы — волосы должны быть чёрными, не коричневыми и не светлыми. Размер груди, объём живота, талии, таза, ягодиц и бёдер соблюдай по значениям анкеты.")
            appendLine("Не добавляй никаких неуказанных фантазийных элементов: кошачьи/животные уши, хвост, рога, крылья, маску, украшения, татуировки, дополнительные конечности или необычные части тела. У персонажа обычные человеческие уши, если иное явно не указано.")
            appendLine("СОХРАНИ ВНЕШНОСТЬ И ПРОПОРЦИИ. Пользовательское описание ниже задаёт конкретную сцену, действие, одежду, позу, место и окружение. Изобрази именно указанное место и действие, не подменяй их случайной сценой.")
        }
        appendLine("СЦЕНА И ДЕЙСТВИЕ — ЭТО ГЛАВНОЕ ТРЕБОВАНИЕ ПОЛЬЗОВАТЕЛЯ:")
        appendLine(prompt.trim())
        appendLine("ВИЗУАЛЬНЫЙ СТИЛЬ: $style.")
        appendLine("ОСВЕЩЕНИЕ: $light.")
        appendLine("КАЧЕСТВО: реалистичная фотография, естественная анатомия, правдоподобное помещение и предметы, единая композиция. Персонаж выглядит взрослым. При конфликте художественного стиля с анкетой приоритет всегда у анкеты.")
        appendLine("ОБЯЗАТЕЛЬНО ИСКЛЮЧИТЬ: ребёнок, подросток, детские черты лица, несовершеннолетний, случайная смена персонажа, несоответствие заданному месту и действию.")
        if (negative.isNotBlank()) appendLine("ДОПОЛНИТЕЛЬНО ИСКЛЮЧИТЬ: $negative.")
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(22.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                    Spacer(Modifier.width(8.dp))
                    Text("AI-фотостудия", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                }
                Text("Настрой сцену и создай изображение. Результат автоматически сохранится во внутреннюю галерею.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (characters.isNotEmpty()) {
                    SimpleChoice("Персонаж", chosen, listOf("Без персонажа") + characters.map { it.name }) { chosen = it }
                }
                OutlinedTextField(prompt, { prompt = it; onSavePrompt(it) }, modifier = Modifier.fillMaxWidth(), minLines = 4, label = { Text("Описание изображения") }, placeholder = { Text("Взрослый вымышленный персонаж, одежда, поза, фон…") })
                SimpleChoice("Стиль", style, listOf("Фотореализм", "Кинематографичный", "3D-рендер", "Иллюстрация", "Аниме")) { style = it }
                SimpleChoice("Кадр", aspect, listOf("Портрет 3:4", "Квадрат 1:1", "Пейзаж 4:3", "Широкий 16:9")) { aspect = it }
                SimpleChoice("Количество разных вариантов", "$imageCount фото", listOf("1 фото", "2 фото", "3 фото", "4 фото")) { imageCount = it.substringBefore(" ").toIntOrNull() ?: 4 }
                SimpleChoice("Освещение", light, listOf("Мягкий студийный свет", "Золотой час", "Неоновый свет", "Дневной свет", "Драматичный свет")) { light = it }
                OutlinedTextField(negative, { negative = it }, modifier = Modifier.fillMaxWidth(), minLines = 2, label = { Text("Негативный запрос") })
                if (selectedCharacter != null) {
                    Text("Выбран персонаж: ${selectedCharacter.name}. Для максимально точного сходства нужен референс — один текст не гарантирует одинаковую внешность между генерациями.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                }
                Button(onClick = {
                    running = true
                    previews = emptyList()
                    status = "Готовлю $imageCount независимых вариантов…"
                    scope.launch {
                        try {
                            val generated = mutableListOf<Bitmap>()
                            repeat(imageCount) { index ->
                                status = if (index == 0) "Генерирую фото 1 из $imageCount…" else "Соблюдаю бесплатный интервал сервиса перед фото ${index + 1} из $imageCount…"

                                val variationPrompt = "$fullPrompt\nВАРИАНТ КАДРА ${index + 1}: сохрани все черты персонажа и требования сцены, измени только естественный ракурс камеры, небольшую вариацию позы и момент съёмки. Не меняй внешность, одежду или место."
                                val file = requestLocalStudioImage(context, variationPrompt, size.first, size.second, System.currentTimeMillis() + Random.nextLong(1, 9000000)) { queue -> status = "Фото ${index + 1} из $imageCount. $queue" }
                                val bitmap = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.absolutePath) }
                                if (bitmap != null) generated.add(bitmap)
                                previews = generated.toList()
                            }
                            status = "Готово: ${generated.size} фото сохранено в галерее."
                            onGenerated()
                        } catch (error: Exception) {
                            status = "Остановлено после ${previews.size} фото: ${error.message ?: "нет соединения"}"
                            onGenerated()
                        } finally { running = false }
                    }
                }, modifier = Modifier.fillMaxWidth(), enabled = prompt.isNotBlank() && !running) {
                    if (running) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.AutoAwesome, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (running) "Генерирую…" else "Сгенерировать изображение")
                }
                if (status.isNotBlank()) Text(status, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { showPromptDetails = !showPromptDetails }) { Text(if (showPromptDetails) "Скрыть технический промпт" else "Показать технический промпт") }
                if (showPromptDetails) Text(fullPrompt, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                previews.forEachIndexed { index, bitmap ->
                    Text("Вариант ${index + 1}", fontWeight = FontWeight.SemiBold)
                    Image(bitmap.asImageBitmap(), contentDescription = "Результат генерации ${index + 1}", modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp))
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(14.dp)) {
                Text("Бесплатный режим", fontWeight = FontWeight.Bold)
                Text("Нужен интернет. Запрос отправляется в публичную очередь AI Horde. Анонимные запросы бесплатны, но имеют низкий приоритет и могут долго ожидать свободного генератора. Файлы результата хранятся на телефоне.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SimpleChoice(label: String, selected: String, options: List<String>, onSelected: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(selected, modifier = Modifier.weight(1f))
                Text("⌄")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { option -> DropdownMenuItem(text = { Text(option) }, onClick = { onSelected(option); expanded = false }) }
            }
        }
    }
}

@Composable
internal fun LocalStudioGallery(context: Context, files: List<File>, onRefresh: () -> Unit) {
    if (files.isEmpty()) {
        Text("Галерея пока пуста. Создай первое изображение во вкладке «Студия».")
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            files.forEach { file ->
                val bitmap = remember(file.absolutePath, file.lastModified()) { BitmapFactory.decodeFile(file.absolutePath) }
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (file.extension.equals("mp4", ignoreCase = true)) {
                            androidx.compose.ui.viewinterop.AndroidView(factory = { ctx -> android.widget.VideoView(ctx).apply { setVideoURI(android.net.Uri.fromFile(file)); setMediaController(android.widget.MediaController(ctx).also { c -> c.setAnchorView(this) }) } }, modifier = Modifier.fillMaxWidth().height(240.dp))
                        } else if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = file.name, modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp))
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(file.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            IconButton(onClick = { file.delete(); onRefresh() }) { Icon(Icons.Default.Delete, contentDescription = "Удалить") }
                        }
                    }
                }
            }
        }
    }
}
