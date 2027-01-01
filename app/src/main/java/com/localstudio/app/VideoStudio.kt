package com.localstudio.app

import android.content.Context
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

internal suspend fun generateLocalStudioVideo(
    context: Context,
    prompt: String,
    apiKey: String,
    model: String,
    duration: Int,
    onProgress: (String) -> Unit = {}
): File = withContext(Dispatchers.IO) {
    require(apiKey.isNotBlank()) { "Введи API-ключ Agnes AI." }
    require(prompt.isNotBlank()) { "Опиши сцену для видео." }
    require(model == "agnes-video-2.5-flash") { "Выбрана неподдерживаемая модель." }

    fun open(url: String, method: String = "GET"): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30000
            readTimeout = if (method == "POST") 180000 else 45000
            requestMethod = method
            instanceFollowRedirects = true
            setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "VeloraAndroid/1.1.3")
        }

    fun responseText(connection: HttpURLConnection): String =
        (if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()

    val payload = JSONObject()
        .put("model", "agnes-video-2.5-flash")
        .put("prompt", prompt.trim())
        .put("seconds", duration.coerceIn(4, 12).toString())
        .put("mode", "text")
        .put("size", "720P")
        .put("aspect_ratio", "16:9")
        .put("n", 1)

    var videoId = ""
    var lastUnavailableDetail = ""
    val createBackoffs = listOf(8_000L, 20_000L, 45_000L)
    for (createAttempt in 0..createBackoffs.size) {
        onProgress(if (createAttempt == 0) "Отправляю запрос Agnes AI…" else "Agnes AI перегружен. Повторная попытка $createAttempt из 3 после паузы…")
        val create = open("https://apihub.agnes-ai.com/v1/videos", "POST")
        var code = -1
        var body = ""
        try {
            create.doOutput = true
            create.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            create.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            code = create.responseCode
            body = responseText(create)
        } finally { create.disconnect() }
        if (code in 200..299) {
            val created = JSONObject(body)
            videoId = created.optString("video_id").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            if (videoId.isBlank()) throw IllegalStateException("Agnes AI принял запрос, но не вернул video_id. Ответ: ${body.take(300)}")
            break
        }
        val detail = try {
            val json = JSONObject(body)
            listOf(json.optString("detail"), json.optString("message"), json.optJSONObject("error")?.optString("message").orEmpty(), json.optString("request_id"))
                .filter { it.isNotBlank() && it != "null" }.distinct().joinToString(" — ").take(500)
        } catch (_: Exception) { body.take(500) }
        if (code == 503 && createAttempt < createBackoffs.size) {
            lastUnavailableDetail = detail
            delay(createBackoffs[createAttempt])
            continue
        }
        throw IllegalStateException(when (code) {
            401, 403 -> "Agnes AI отклонил API-ключ. Проверь ключ в аккаунте Agnes AI."
            402 -> "Agnes AI вернул HTTP 402: для этого аккаунта сейчас нет доступной бесплатной квоты и сервис требует баланс/оплату. Velora не будет списывать деньги или переключать платную модель. $detail"
            429 -> "Agnes AI ограничил частоту запросов (HTTP 429). Подожди и попробуй позже. $detail"
            400, 422 -> "Agnes AI отклонил параметры видео: ${detail.ifBlank { "проверь описание и длительность." }}"
            503 -> "Agnes AI остаётся перегружен после трёх повторных попыток. Это ограничение сервера, а не зависание Velora. ${detail.ifBlank { lastUnavailableDetail }}"
            in 500..599 -> "Сервис Agnes AI временно недоступен (HTTP $code). $detail"
            else -> "Ошибка Agnes AI HTTP $code. $detail"
        })
    }
    if (videoId.isBlank()) throw IllegalStateException("Agnes AI не создал задание после повторных попыток.")
    var videoUrl = ""
    var failure = ""
    var completed = false
    for (attempt in 0 until 300) {
        delay(2000)
        if (attempt == 0 || attempt % 10 == 0) onProgress("Задание принято Agnes AI. Проверяю готовность видео… ${attempt / 30} мин")
        val poll = open("https://apihub.agnes-ai.com/agnesapi?video_id=" + Uri.encode(videoId) + "&model_name=agnes-video-2.5-flash")
        try {
            val code = poll.responseCode
            val body = responseText(poll)
            if (code !in 200..299) {
                if (code == 408 || code == 429 || code == 500 || code == 502 || code == 503 || code == 504 || code == 520 || code == 522 || code == 524) {
                    delay((1500L * (1L shl (attempt / 4).coerceAtMost(3))).coerceAtMost(12000L))
                    continue
                }
                val detail = try {
                    val error = JSONObject(body)
                    listOf(error.optString("message"), error.optString("detail"), error.optString("request_id"))
                        .filter { it.isNotBlank() && it != "null" }.distinct().joinToString(" — ").take(400)
                } catch (_: Exception) { body.take(400) }
                throw IllegalStateException(when (code) {
                    401, 403 -> "Agnes AI отклонил ключ при проверке видео."
                    402 -> "Agnes AI требует платный баланс даже для проверки задания. Ничего не покупай."
                    else -> "Не удалось проверить видео Agnes AI (HTTP $code). ${detail}"
                })
            }
            val state = try { JSONObject(body) } catch (_: Exception) {
                throw IllegalStateException("Agnes AI вернул некорректный ответ о состоянии видео.")
            }
            val stateName = state.optString("status").lowercase()
            when (stateName) {
                "completed", "succeeded", "success" -> {
                    videoUrl = state.optString("url")
                        .ifBlank { state.optJSONObject("metadata")?.optString("url").orEmpty() }
                    completed = videoUrl.isNotBlank()
                    if (!completed) failure = "Задание завершено, но Agnes AI не вернул ссылку на MP4."
                    break
                }
                "failed", "error", "cancelled" -> {
                    val error = state.opt("error")
                    failure = when (error) {
                        is JSONObject -> error.optString("message").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                        else -> error?.toString()?.takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                    }.ifBlank { "Agnes AI не смог завершить генерацию." }
                    break
                }
            }
            // Some gateway responses expose progress before status settles.
            if (state.optInt("progress", 0) >= 100 && state.optString("url").isNotBlank()) {
                videoUrl = state.optString("url")
                completed = true
                break
            }
        } finally {
            poll.disconnect()
        }
    }
    if (!completed) {
        throw IllegalStateException(failure.ifBlank { "Видео не готово за 10 минут. Задание не отправлялось повторно; попробуй позже." })
    }

    onProgress("Видео готово. Скачиваю MP4 на телефон…")
    val download = open(videoUrl)
    val folder = File(context.filesDir, "gallery").apply { mkdirs() }
    val output = File(folder, "velora_video_" + System.currentTimeMillis() + ".mp4")
    try {
        download.setRequestProperty("Accept", "video/mp4,video/*,application/octet-stream")
        val code = download.responseCode
        if (code !in 200..299) throw IllegalStateException("Не удалось скачать готовое видео (HTTP $code).")
        val type = download.contentType?.substringBefore(";")?.trim()?.lowercase().orEmpty()
        if (type.isNotBlank() && !type.startsWith("video/") && type != "application/octet-stream") {
            throw IllegalStateException("Agnes AI вернул файл неподдерживаемого типа: $type.")
        }
        val declaredLength = download.contentLengthLong
        if (declaredLength > 250L * 1024L * 1024L) throw IllegalStateException("Видео превышает лимит загрузки 250 МБ.")
        var total = 0L
        download.inputStream.use { input ->
            output.outputStream().buffered().use { out ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > 250L * 1024L * 1024L) throw IllegalStateException("Видео превышает лимит загрузки 250 МБ.")
                    out.write(buffer, 0, count)
                }
            }
        }
        if (total < 1024L) throw IllegalStateException("Agnes AI вернул пустой или слишком маленький видеофайл.")
        val header = ByteArray(8)
        val validMp4 = java.io.RandomAccessFile(output, "r").use { file ->
            file.seek(4)
            file.read(header, 0, 4) == 4 &&
                header[0] == 'f'.code.toByte() && header[1] == 't'.code.toByte() &&
                header[2] == 'y'.code.toByte() && header[3] == 'p'.code.toByte()
        }
        if (!validMp4) throw IllegalStateException("Ответ Agnes AI не похож на MP4-видео.")
        output
    } catch (error: Exception) {
        output.delete()
        throw error
    } finally {
        download.disconnect()
    }
}

@Composable
internal fun VideoStudioScreen(context: Context, initialPrompt: String, onGenerated: () -> Unit) {
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf(initialPrompt) }
    val prefs = remember { context.getSharedPreferences("local_studio", Context.MODE_PRIVATE) }
    var apiKey by remember { mutableStateOf(prefs.getString("agnes_api_key", "") ?: "") }
    var model by remember { mutableStateOf("agnes-video-2.5-flash") }
    var duration by remember { mutableIntStateOf(5) }
    var running by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<File?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row {
                    Icon(Icons.Default.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                    Spacer(Modifier.width(8.dp))
                    Text("AI-видеостудия", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                }
                Text("Agnes Video 2.5 Flash · 720P. Бесплатный доступ зависит от действующих условий и квоты аккаунта; сервис может вернуть HTTP 402 и потребовать баланс. Velora не выполняет оплату и не пополняет счёт автоматически.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it.trim(); prefs.edit().putString("agnes_api_key", it.trim()).apply() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Бесплатный API-ключ Agnes AI") },
                    placeholder = { Text("Вставь ключ Agnes AI") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation()
                )
                Text("Ключ сохраняется локально в данных приложения. У Agnes AI есть временные бесплатные предложения, но API может потребовать квоту или баланс. Если появится HTTP 402, бесплатная генерация для этого аккаунта сейчас недоступна — не пополняй баланс ради проверки.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4,
                    label = { Text("Опиши видео") },
                    placeholder = { Text("Кто в кадре, что делает, движение камеры, место, свет, стиль…") }
                )
                Text("Модель: Agnes Video 2.5 Flash · 720P", style = MaterialTheme.typography.bodyMedium)
                VideoChoice("Длительность", "$duration секунд", listOf("4 секунд", "5 секунд", "6 секунд", "8 секунд", "10 секунд", "12 секунд")) {
                    duration = it.substringBefore(" ").toIntOrNull() ?: 5
                }
                Button(
                    onClick = {
                        running = true
                        status = "Отправляю запрос видеомодели…"
                        result = null
                        scope.launch {
                            try {
                                val file = generateLocalStudioVideo(context, prompt.trim(), apiKey, model, duration, onProgress = { message -> status = message })
                                result = file
                                status = "Видео готово и сохранено в локальную галерею."
                                onGenerated()
                            } catch (e: Exception) {
                                status = "Не удалось создать видео: ${e.message ?: "ошибка сервиса"}"
                            } finally { running = false }
                        }
                    },
                    enabled = !running && apiKey.isNotBlank() && prompt.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (running) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.Movie, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (running) "Генерирую видео…" else "Создать видео")
                }
                if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                result?.let { file ->
                    Text(file.name, fontWeight = FontWeight.SemiBold)
                    AndroidView(
                        factory = { viewContext ->
                            VideoView(viewContext).apply {
                                setVideoURI(Uri.fromFile(file))
                                setMediaController(MediaController(viewContext).also { it.setAnchorView(this) })
                                setOnPreparedListener { it.isLooping = true; start() }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(260.dp)
                    )
                }
            }
        }
        Card {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Доступ и ограничения", fontWeight = FontWeight.Bold)
                Text("Провайдер публиковал временную акцию с нулевой ценой для модели Flash, но это не гарантирует бесплатную квоту каждому аккаунту. HTTP 402 означает, что текущий аккаунт/ключ не имеет доступного бесплатного баланса. Velora остановит запрос и не переключится на платную модель.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun VideoChoice(label: String, selected: String, options: List<String>, onSelected: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium)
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
