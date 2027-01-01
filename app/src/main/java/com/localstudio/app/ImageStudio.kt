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

private val pollinationsRequestMutex = Mutex()
private const val POLLINATIONS_MIN_INTERVAL_MS = 46000L
private const val POLLINATIONS_LAST_REQUEST_KEY = "pollinations_last_request_at"

internal suspend fun requestLocalStudioImage(context: Context, prompt: String, width: Int, height: Int, seed: Long = System.currentTimeMillis()): File = pollinationsRequestMutex.withLock {
    withContext(Dispatchers.IO) {
    // Keep the anonymous per-IP cooldown across app restarts, not just in process memory.
    val prefs = context.getSharedPreferences("local_studio", Context.MODE_PRIVATE)
    val now = System.currentTimeMillis()
    val lastRequestAt = prefs.getLong(POLLINATIONS_LAST_REQUEST_KEY, 0L)
    val remaining = if (lastRequestAt > 0L) {
        (POLLINATIONS_MIN_INTERVAL_MS - (now - lastRequestAt)).coerceIn(0L, POLLINATIONS_MIN_INTERVAL_MS)
    } else 0L
    if (remaining > 0L) delay(remaining)
    prefs.edit().putLong(POLLINATIONS_LAST_REQUEST_KEY, System.currentTimeMillis()).apply()
    val encoded = URLEncoder.encode(prompt, "UTF-8").replace("+", "%20")
    // Classic free Pollinations endpoint: one image per ~45 seconds per IP; no API key.
    val endpoint = URL("https://image.pollinations.ai/prompt/$encoded?width=$width&height=$height&seed=$seed&nologo=true")
    val connection = (endpoint.openConnection() as HttpURLConnection).apply {
        connectTimeout = 30000
        readTimeout = 180000
        requestMethod = "GET"
        setRequestProperty("Accept", "image/*")
        setRequestProperty("User-Agent", "LocalStudioAndroid/0.8")
        instanceFollowRedirects = true
    }
    try {
        val status = connection.responseCode
        val contentType = connection.contentType.orEmpty().substringBefore(";").trim().lowercase()
        if (status !in 200..299) {
            val retryAfter = connection.getHeaderField("Retry-After")
            val detail = try {
                (connection.errorStream ?: connection.inputStream).bufferedReader().use { it.readText().take(350) }
            } catch (_: Exception) { "" }
            val wait = if (retryAfter.isNullOrBlank()) "" else "Повтори через $retryAfter сек. "
            val message = when (status) {
                402 -> "Бесплатный лимит Pollinations исчерпан. $wait$detail"
                429 -> "Слишком много запросов. $wait$detail"
                in 500..599 -> "Pollinations временно недоступен (HTTP $status). $detail"
                else -> "Pollinations вернул HTTP $status. $detail"
            }
            throw IllegalStateException(message)
        }
        if (!contentType.startsWith("image/")) {
            val body = try { connection.inputStream.bufferedReader().use { it.readText().take(350) } } catch (_: Exception) { "" }
            throw IllegalStateException("Вместо изображения сервис вернул $contentType (HTTP $status). ${body.ifBlank { "Проверь лимит бесплатных запросов и доступность Pollinations." }}")
        }
        val bitmap = connection.inputStream.use { BitmapFactory.decodeStream(it) }
            ?: throw IllegalStateException("Ответ помечен как $contentType, но изображение повреждено или не поддерживается.")
        val folder = File(context.filesDir, "gallery").apply { mkdirs() }
        val output = File(folder, "localstudio_${System.currentTimeMillis()}.jpg")
        output.outputStream().use { stream ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 94, stream)) throw IllegalStateException("Не удалось сохранить файл.")
        }
        bitmap.recycle()
        output
    } finally { connection.disconnect() }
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
    var imageCount by remember { mutableIntStateOf(4) }
    var showPromptDetails by remember { mutableStateOf(false) }
    val size = when (aspect) {
        "Квадрат 1:1" -> 768 to 768
        "Пейзаж 4:3" -> 768 to 576
        "Широкий 16:9" -> 768 to 432
        else -> 576 to 768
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
                                val file = requestLocalStudioImage(context, variationPrompt, size.first, size.second, System.currentTimeMillis() + Random.nextLong(1, 9000000))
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
                Text("Нужен интернет. Текст запроса отправляется внешнему сервису Pollinations. Бесплатный классический режим ограничен примерно одним изображением за 45 секунд и размером до 768 px; стабильность не гарантируется. Файлы результата хранятся на телефоне.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
