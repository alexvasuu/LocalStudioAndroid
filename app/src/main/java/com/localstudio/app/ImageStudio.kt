package com.localstudio.app

import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import kotlin.random.Random

internal suspend fun requestAiHordeImage(
    context: Context,
    prompt: String,
    width: Int,
    height: Int,
    seed: Long = System.currentTimeMillis(),
    allowCommunitySharing: Boolean = false,
    referenceImage: File? = null,
    apiKey: String = context.getSharedPreferences("local_studio", Context.MODE_PRIVATE).getString("aihorde_api_key", "").orEmpty(),
    allowNsfw: Boolean = false,
    negativePrompt: String = "",
    onProgress: (String) -> Unit = {}
): File = withContext(Dispatchers.IO) {
    require(allowCommunitySharing) {
        "Сначала разреши отправку запроса в общедоступную сеть AI Horde. Там работают компьютеры добровольцев; анонимные запросы могут быть общедоступны."
    }
    // AI Horde documents 0000000000 as its anonymous key; a personal key is optional.
    val effectiveApiKey = apiKey.trim().ifBlank { "0000000000" }
    val submit = (URL("https://aihorde.net/api/v2/generate/async").openConnection() as HttpURLConnection).apply {
        connectTimeout = 30000
        readTimeout = 60000
        requestMethod = "POST"
        doOutput = true
        setRequestProperty("apikey", effectiveApiKey)
        setRequestProperty("Client-Agent", "Velora:1.1.0:https://github.com/alexvasuu/LocalStudioAndroid")
        setRequestProperty("Content-Type", "application/json; charset=utf-8")
        setRequestProperty("Accept", "application/json")
    }
    // Keep free-tier jobs within a conservative 512px long-side budget.
    // Preserve orientation while rounding dimensions down to Horde's 64px grid.
    val scale = minOf(1.0, 512.0 / maxOf(width, height).coerceAtLeast(1))
    // AI Horde expects worker-friendly dimensions; round to the nearest 64px
    // instead of always rounding down (which badly distorts 16:9 requests).
    val safeWidth = (((width * scale / 64.0).toInt().let { base ->
        if ((width * scale / 64.0) - base >= 0.5) base + 1 else base
    }) * 64).coerceIn(256, 512)
    val safeHeight = (((height * scale / 64.0).toInt().let { base ->
        if ((height * scale / 64.0) - base >= 0.5) base + 1 else base
    }) * 64).coerceIn(256, 512)
    val params = JSONObject()
        .put("width", safeWidth)
        .put("height", safeHeight)
        .put("steps", 12)
        .put("seed", seed.toString())
        .put("cfg_scale", 7.0)
        .put("n", 1)
    val request = JSONObject()
        .put("prompt", "$prompt ### ${listOf(negativePrompt.trim(), "blurry, low quality, deformed anatomy, extra fingers, watermark, inconsistent face, different person").filter { it.isNotBlank() }.joinToString(", ")}")
        .put("params", params)
        .put("allow_downgrade", true)
        .put("nsfw", allowNsfw)
        .put("censor_nsfw", !allowNsfw)
        .put("r2", true)
        .put("shared", true)
    referenceImage?.takeIf { it.exists() && it.length() > 0 }?.let { reference ->
        // Decode a bounded-size copy and send AI Horde-compatible WebP base64 for img2img.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(reference.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("Референс персонажа повреждён или имеет неподдерживаемый формат.")
        }
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 1024) sample *= 2
        val sourceBitmap = BitmapFactory.decodeFile(
            reference.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: throw IllegalStateException("Не удалось открыть референс персонажа.")
        val encoded = try {
            val output = java.io.ByteArrayOutputStream()
            if (!sourceBitmap.compress(Bitmap.CompressFormat.WEBP, 88, output)) {
                throw IllegalStateException("Не удалось подготовить WebP-референс персонажа.")
            }
            Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
        } finally {
            sourceBitmap.recycle()
        }
        request.put("source_image", encoded)
        request.put("source_processing", "img2img")
        params.put("denoising_strength", 0.22)
    }
    val requestId: String
    try {
        submit.outputStream.use { it.write(request.toString().toByteArray(Charsets.UTF_8)) }
        val status = submit.responseCode
        val body = (if (status in 200..299) submit.inputStream else submit.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (status !in 200..299) {
            val apiDetails = try {
                val errorJson = JSONObject(body)
                val rc = errorJson.optString("rc").takeIf { it.isNotBlank() && it != "null" }
                val message = errorJson.optString("message").take(240)
                val impossible = errorJson.optJSONObject("impossible_reason")?.toString()?.take(180)
                listOfNotNull(rc, message.takeIf { it.isNotBlank() }, impossible).joinToString(" — ")
            } catch (_: Exception) { body.take(240) }
            throw IllegalStateException(when (status) {
                400 -> "AI Horde отклонил параметры (HTTP 400). ${apiDetails.ifBlank { "Проверь описание и параметры." }}"
                401 -> "AI Horde не принял API-ключ (HTTP 401). Проверь, что вставлен личный ключ AI Horde, без пробелов."
                403 -> "AI Horde отказал в доступе (HTTP 403). Причина сервера: ${apiDetails.ifBlank { "сервер не прислал пояснение" }}"
                429 -> "AI Horde ограничил частоту запросов (HTTP 429). Подожди и попробуй позже. ${apiDetails}"
                in 500..599 -> "Сеть AI Horde временно недоступна (HTTP $status). ${apiDetails}"
                else -> "Ошибка AI Horde HTTP $status. ${apiDetails}"
            })
        }
        requestId = JSONObject(body).optString("id")
        if (requestId.isBlank()) throw IllegalStateException("AI Horde не вернул номер задания.")
    } finally {
        submit.disconnect()
    }

    var completed = false
    var lastQueuePosition = -1
    var lastProgressMessage = ""
    // AI Horde caches check responses for one second; poll every two seconds for useful,
    // low-noise progress updates without hammering the public service.
    for (attempt in 0 until 360) {
        delay(2000)
        val check = (URL("https://aihorde.net/api/v2/generate/check/$requestId").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            requestMethod = "GET"
            setRequestProperty("Client-Agent", "Velora:1.1.0:https://github.com/alexvasuu/LocalStudioAndroid")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val status = check.responseCode
            val body = (if (status in 200..299) check.inputStream else check.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) throw IllegalStateException("Не удалось проверить очередь AI Horde (HTTP $status).")
            val json = JSONObject(body)
            // The API exposes both the boolean done flag and finished count.
            val waiting = json.optInt("waiting", 0)
            val processing = json.optInt("processing", 0)
            val finished = json.optInt("finished", 0)
            completed = json.optBoolean("done", false) || finished >= 1
            lastQueuePosition = json.optInt("queue_position", lastQueuePosition)
            val waitSeconds = json.optInt("wait_time", -1)
            val possible = json.optBoolean("is_possible", true)
            val mightStall = json.optBoolean("might_stall", false)
            val progressMessage = when {
                completed -> "Изображение готово — загружаю его на телефон…"
                processing > 0 -> "Генератор уже обрабатывает запрос. Это этап создания изображения…"
                waiting > 0 && !possible -> "Задание в очереди, но сейчас нет подходящего свободного генератора. Ожидаю появления…"
                waiting > 0 -> {
                    val eta = if (waitSeconds >= 0) {
                        if (waitSeconds >= 60) "примерно ${waitSeconds / 60} мин" else "примерно ${waitSeconds} сек"
                    } else "время пока неизвестно"
                    "Ожидаю генератор: позиция ${lastQueuePosition.coerceAtLeast(0)}, оценка ожидания $eta" +
                        if (mightStall) ". Очередь может задержаться." else "…"
                }
                else -> "Задание принято AI Horde. Жду назначения генератора…"
            }
            if (progressMessage != lastProgressMessage) {
                lastProgressMessage = progressMessage
                onProgress(progressMessage)
            }
            if (json.optBoolean("faulted", false)) {
                val reason = listOf(
                    json.optString("fault_reason"),
                    json.optString("message"),
                    json.optString("processing")
                ).firstOrNull { it.isNotBlank() && it != "null" }.orEmpty()
                throw IllegalStateException(
                    "AI Horde завершил задание с ошибкой на стороне добровольного сервера." +
                        if (reason.isNotBlank()) " Причина: ${reason.take(220)}" else " Попробуй ещё раз или выбери другой запрос."
                )
            }
        } finally {
            check.disconnect()
        }
        if (completed) break
    }
    if (!completed) {
        throw IllegalStateException(
            if (lastQueuePosition >= 0) "Очередь AI Horde слишком длинная. Позиция в очереди: $lastQueuePosition. Попробуй позже."
            else "AI Horde не успел выполнить задание за 12 минут. Попробуй позже."
        )
    }

    val resultConnection = (URL("https://aihorde.net/api/v2/generate/status/$requestId").openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000
        readTimeout = 30000
        requestMethod = "GET"
        setRequestProperty("Client-Agent", "Velora:1.1.0:https://github.com/alexvasuu/LocalStudioAndroid")
        setRequestProperty("Accept", "application/json")
    }
    val imageUrl: String
    try {
        val status = resultConnection.responseCode
        val body = (if (status in 200..299) resultConnection.inputStream else resultConnection.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (status !in 200..299) throw IllegalStateException("Не удалось получить результат AI Horde (HTTP $status).")
        val generations = JSONObject(body).optJSONArray("generations")
        imageUrl = generations?.optJSONObject(0)?.optString("img").orEmpty()
        if (imageUrl.isBlank()) throw IllegalStateException("AI Horde завершил задание, но не вернул ссылку на изображение.")
    } finally {
        resultConnection.disconnect()
    }

    val imageConnection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20000
        readTimeout = 60000
        requestMethod = "GET"
        setRequestProperty("Accept", "image/*")
    }
    try {
        val status = imageConnection.responseCode
        if (status !in 200..299) throw IllegalStateException("Не удалось скачать изображение с сервера AI Horde (HTTP $status).")
        val contentType = imageConnection.contentType?.substringBefore(";")?.trim()?.lowercase().orEmpty()
        if (contentType.isNotBlank() && !contentType.startsWith("image/")) {
            throw IllegalStateException("AI Horde вернул не изображение (тип $contentType).")
        }
        val folder = File(context.filesDir, "gallery").apply { mkdirs() }
        val output = File(folder, "velora_" + System.currentTimeMillis() + ".jpg")
        val temporary = File(folder, output.name + ".download")
        try {
            imageConnection.inputStream.use { input ->
                temporary.outputStream().buffered().use { out ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 30L * 1024L * 1024L) {
                            throw IllegalStateException("Изображение AI Horde превышает допустимый размер 30 МБ.")
                        }
                        out.write(buffer, 0, count)
                    }
                    if (total == 0L) throw IllegalStateException("AI Horde вернул пустой файл.")
                }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temporary.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                throw IllegalStateException("AI Horde вернул файл, который Android не распознаёт как изображение.")
            }
            val bitmap = BitmapFactory.decodeFile(temporary.absolutePath)
                ?: throw IllegalStateException("Полученное изображение не удалось декодировать.")
            try {
                output.outputStream().use { stream ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 94, stream)) {
                        throw IllegalStateException("Не удалось сохранить изображение.")
                    }
                }
            } finally {
                bitmap.recycle()
            }
            output
        } catch (error: Exception) {
            output.delete()
            throw error
        } finally {
            temporary.delete()
        }
    } finally {
        imageConnection.disconnect()
    }
}


internal suspend fun requestLocalStudioImage(
    context: Context,
    prompt: String,
    width: Int,
    height: Int,
    seed: Long = System.currentTimeMillis(),
    allowCommunitySharing: Boolean = false,
    referenceImage: File? = null,
    apiKey: String = context.getSharedPreferences("local_studio", Context.MODE_PRIVATE).getString("aihorde_api_key", "").orEmpty(),
    providerMode: String = "Только AI Horde",
    comfyUrl: String = "",
    comfyCheckpoint: String = "",
    negativePrompt: String = "",
    allowNsfw: Boolean = false,
    onProgress: (String) -> Unit = {}
): File = requestAiHordeImage(
    context, prompt, width, height, seed, allowCommunitySharing, referenceImage, apiKey, allowNsfw, negativePrompt, onProgress
)

internal fun localStudioGallery(context: Context): List<File> =
    File(context.filesDir, "gallery").listFiles()?.filter { it.isFile && it.extension.lowercase() in listOf("jpg", "jpeg", "png", "webp", "mp4") }?.sortedByDescending { it.lastModified() } ?: emptyList()

@Composable
internal fun ImageStudioScreen(context: Context, characters: List<Character>, initialPrompt: String, onSavePrompt: (String) -> Unit, onGenerated: () -> Unit, onCharacterUpdated: (Character) -> Unit) {
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf(initialPrompt) }
    val prefs = remember { context.getSharedPreferences("local_studio", Context.MODE_PRIVATE) }
    var hordeApiKey by remember { mutableStateOf(prefs.getString("aihorde_api_key", "") ?: "") }
    var providerMode by remember { mutableStateOf("Только AI Horde") }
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
    var communitySharingAccepted by remember { mutableStateOf(context.getSharedPreferences("local_studio", Context.MODE_PRIVATE).getBoolean("aihorde_sharing_accepted", false)) }
    var adultContentAccepted by remember { mutableStateOf(prefs.getBoolean("aihorde_adult_accepted", false)) }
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
                OutlinedTextField(hordeApiKey, { hordeApiKey = it; prefs.edit().putString("aihorde_api_key", it.trim()).apply() }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Личный API-ключ AI Horde (необязательно)") }, placeholder = { Text("Вставь ключ с aihorde.net") }, visualTransformation = PasswordVisualTransformation())
                Text("Можно генерировать без регистрации через анонимный ключ AI Horde (очередь может быть медленнее). Личный бесплатный ключ повышает приоритет. Ключ Agnes AI сюда не подходит.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Разрешить общую очередь AI Horde", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Для бесплатного анонимного режима AI Horde используется общая обработка добровольцами и shared-режим передачи результата в набор данных. Не отправляй личные фотографии. Без согласия генерация не запускается.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = communitySharingAccepted,
                        onCheckedChange = { accepted ->
                            communitySharingAccepted = accepted
                            prefs.edit().putBoolean("aihorde_sharing_accepted", accepted).apply()
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Разрешить контент 18+", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Только вымышленные совершеннолетние персонажи. Запрос отправляется на общедоступные добровольные серверы; поддержка зависит от модели и работника.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = adultContentAccepted,
                        onCheckedChange = { accepted ->
                            adultContentAccepted = accepted
                            prefs.edit().putBoolean("aihorde_adult_accepted", accepted).apply()
                        }
                    )
                }
                OutlinedTextField(prompt, { prompt = it; onSavePrompt(it) }, modifier = Modifier.fillMaxWidth(), minLines = 4, label = { Text("Описание изображения") }, placeholder = { Text("Совершеннолетний вымышленный персонаж, одежда, поза, фон…") })
                SimpleChoice("Стиль", style, listOf("Фотореализм", "Кинематографичный", "3D-рендер", "Иллюстрация", "Аниме")) { style = it }
                SimpleChoice("Кадр", aspect, listOf("Портрет 3:4", "Квадрат 1:1", "Пейзаж 4:3", "Широкий 16:9")) { aspect = it }
                SimpleChoice("Количество разных вариантов", "$imageCount фото", listOf("1 фото", "2 фото", "3 фото", "4 фото")) { imageCount = it.substringBefore(" ").toIntOrNull() ?: 4 }
                SimpleChoice("Освещение", light, listOf("Мягкий студийный свет", "Золотой час", "Неоновый свет", "Дневной свет", "Драматичный свет")) { light = it }
                OutlinedTextField(negative, { negative = it }, modifier = Modifier.fillMaxWidth(), minLines = 2, label = { Text("Негативный запрос") })
                if (selectedCharacter != null && (selectedCharacter.age.toIntOrNull() ?: 0) < 18) {
                    Text("Генерация для персонажа младше 18 лет отключена. Для фотогенерации выбери совершеннолетнего персонажа.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (selectedCharacter != null) {
                    Text(if (selectedCharacter.referenceImagePath.isBlank()) "Для нового персонажа сначала создастся портрет, который сохранится как референс для следующих кадров." else "Для сохранения внешности используется референс персонажа в режиме img2img. Это повышает сходство, но не гарантирует пиксельную идентичность.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                }
                Button(onClick = {
                    running = true
                    previews = emptyList()
                    status = "Готовлю $imageCount независимых вариантов…"
                    scope.launch {
                        try {
                            val generated = mutableListOf<Bitmap>()
                            repeat(imageCount) { index ->
                                status = "Отправляю фото ${index + 1} из $imageCount в бесплатную облачную очередь…"
                                val reference = selectedCharacter?.referenceImagePath?.takeIf { it.isNotBlank() }?.let { File(it).takeIf(File::exists) }
                                val variationPrompt = if (reference == null && selectedCharacter != null) {
                                    "$fullPrompt\nСОЗДАЙ ПЕРВЫЙ ЧЁТКИЙ ПОРТРЕТ ПЕРСОНАЖА: лицо крупным планом, фронтальный ракурс, нейтральный фон, естественный свет. Это станет референсом для следующих изображений."
                                } else {
                                    "$fullPrompt\nВАРИАНТ КАДРА ${index + 1}: сохрани лицо и все черты персонажа по референсу; меняй только ракурс камеры, небольшую вариацию позы и момент съёмки. Не меняй внешность, одежду или место."
                                }
                                val file = requestLocalStudioImage(context, variationPrompt, size.first, size.second, System.currentTimeMillis() + Random.nextLong(1, 9000000), allowCommunitySharing = communitySharingAccepted, referenceImage = reference, apiKey = hordeApiKey, negativePrompt = negative, allowNsfw = adultContentAccepted, onProgress = { message -> status = message })
                                if (index == 0 && selectedCharacter != null && reference == null) {
                                    onCharacterUpdated(selectedCharacter.copy(referenceImagePath = file.absolutePath))
                                }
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
                }, modifier = Modifier.fillMaxWidth(), enabled = prompt.isNotBlank() && !running && communitySharingAccepted && (selectedCharacter == null || (selectedCharacter.age.toIntOrNull() ?: 0) >= 18)) {
                    if (running) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.AutoAwesome, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (running) "Генерирую…" else "Сгенерировать изображение")
                }
                if (!communitySharingAccepted && !running) {
                    Text(
                        "Чтобы запустить бесплатную генерацию, включи переключатель «Разрешить общую очередь AI Horde» выше. Личный API-ключ не обязателен.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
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
                Text("Бесплатная очередь AI Horde", fontWeight = FontWeight.Bold)
                Text("Работа зависит от добровольных серверов: ожидание может быть долгим, а доступность моделей меняется. Результаты сохраняются на телефоне. Анонимные задания могут быть общедоступны.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        Text("Галерея пока пуста. Создай первое изображение во вкладке «Фотостудия».")
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            files.forEach { file ->
                val bitmap by produceState<Bitmap?>(initialValue = null, file.absolutePath, file.lastModified()) {
                    value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.absolutePath) }
                }
                val loadedBitmap = bitmap
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (file.extension.equals("mp4", ignoreCase = true)) {
                            androidx.compose.ui.viewinterop.AndroidView(factory = { ctx -> android.widget.VideoView(ctx).apply { setVideoURI(android.net.Uri.fromFile(file)); setMediaController(android.widget.MediaController(ctx).also { c -> c.setAnchorView(this) }) } }, modifier = Modifier.fillMaxWidth().height(240.dp))
                        } else if (loadedBitmap != null) Image(loadedBitmap.asImageBitmap(), contentDescription = file.name, modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp))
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
