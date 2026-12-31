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
    duration: Int
): File = withContext(Dispatchers.IO) {
    require(apiKey.startsWith("sk_")) { "Введи действующий ключ Pollinations." }
    require(prompt.isNotBlank()) { "Опиши сцену для видео." }
    val endpoint = URL("https://gen.pollinations.ai/video/" + Uri.encode(prompt) + "?model=" + Uri.encode(model) + "&duration=" + duration)
    fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30000
            readTimeout = 300000
            requestMethod = "GET"
            instanceFollowRedirects = true
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Accept", "video/mp4,video/*;q=0.9,application/octet-stream;q=0.8,application/json;q=0.7")
            setRequestProperty("User-Agent", "VeloraAndroid/1.0.2")
        }

    var connection = open(endpoint.toString()).apply { setRequestProperty("Prefer", "respond-async") }
    var mediaBytes: ByteArray? = null
    try {
        val status = connection.responseCode
        if (status in 200..299 && status != 202) {
            val type = connection.contentType?.substringBefore(";")?.trim()?.lowercase().orEmpty()
            if (type.startsWith("video/") || type == "application/octet-stream") {
                mediaBytes = connection.inputStream.use { it.readBytes() }
            } else {
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val json = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
                val url = json.optString("url").ifBlank { json.optJSONArray("data")?.optJSONObject(0)?.optString("url").orEmpty() }
                if (url.isBlank()) throw IllegalStateException("Сервис принял запрос, но не вернул MP4 или ссылку на результат.")
                connection.disconnect()
                connection = open(url)
                val downloadStatus = connection.responseCode
                if (downloadStatus !in 200..299) throw IllegalStateException("Не удалось скачать видео (HTTP $downloadStatus).")
                mediaBytes = connection.inputStream.use { it.readBytes() }
            }
        } else if (status == 202) {
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
            val jobId = json.optString("id")
            if (jobId.isBlank()) throw IllegalStateException("Pollinations вернул 202, но не указал ID задания.")
            val location = connection.getHeaderField("Location")
            val statusUrl = if (!location.isNullOrBlank()) {
                if (location.startsWith("http")) location else "https://gen.pollinations.ai" + location
            } else "https://gen.pollinations.ai/v1/jobs/" + jobId
            connection.disconnect()
            var finished = false
            var failure = ""
            for (attempt in 0 until 60) {
                delay(5000)
                connection = open(statusUrl)
                val pollStatus = connection.responseCode
                val pollBody = (if (pollStatus in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (pollStatus !in 200..299) {
                    failure = "Не удалось проверить видео-задание (HTTP $pollStatus)."
                    break
                }
                val state = try { JSONObject(pollBody) } catch (_: Exception) { JSONObject() }
                when (state.optString("status").lowercase()) {
                    "succeeded", "completed", "success" -> { finished = true; break }
                    "failed", "error", "cancelled" -> {
                        failure = state.optString("error").ifBlank { "Видеомодель завершила задание с ошибкой." }
                        break
                    }
                }
                connection.disconnect()
            }
            if (!finished) throw IllegalStateException(failure.ifBlank { "Видео ещё не готово через 5 минут. Попробуй позже; повторный запуск может создать новый платный запрос." })
            connection.disconnect()
            connection = open("https://gen.pollinations.ai/v1/jobs/" + jobId + "/result")
            val resultStatus = connection.responseCode
            if (resultStatus !in 200..299) throw IllegalStateException("Задание завершено, но результат не удалось получить (HTTP $resultStatus).")
            val resultType = connection.contentType?.substringBefore(";")?.trim()?.lowercase().orEmpty()
            if (resultType.startsWith("video/") || resultType == "application/octet-stream") {
                mediaBytes = connection.inputStream.use { it.readBytes() }
            } else {
                val resultBody = connection.inputStream.bufferedReader().use { it.readText() }
                val resultJson = try { JSONObject(resultBody) } catch (_: Exception) { JSONObject() }
                val url = resultJson.optString("url").ifBlank { resultJson.optString("result_url") }
                if (url.isBlank()) throw IllegalStateException("Pollinations не вернул ссылку на MP4.")
                connection.disconnect()
                connection = open(url)
                val downloadStatus = connection.responseCode
                if (downloadStatus !in 200..299) throw IllegalStateException("Не удалось скачать готовое видео (HTTP $downloadStatus).")
                mediaBytes = connection.inputStream.use { it.readBytes() }
            }
        } else {
            val message = when (status) {
                401, 403 -> "Ключ API недействителен или не имеет доступа. Проверь ключ Pollinations."
                402 -> "Недостаточно баланса или модель требует оплату. Проверь баланс Pollinations."
                404 -> "Маршрут или выбранная модель видеогенерации не найдены (HTTP 404)."
                429 -> "Слишком много запросов. Подожди и попробуй снова."
                in 500..599 -> "Сервис видео временно недоступен (HTTP $status)."
                else -> "Ошибка видео API HTTP $status."
            }
            throw IllegalStateException(message)
        }
    } finally {
        connection.disconnect()
    }

    val bytes = mediaBytes ?: throw IllegalStateException("Сервис не вернул видеоданные.")
    if (bytes.size < 1024) throw IllegalStateException("Сервис вернул пустой или слишком маленький видеофайл.")
    val hasMp4Header = bytes.size >= 8 &&
        bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
        bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
    if (!hasMp4Header) throw IllegalStateException("Ответ сервиса не похож на MP4-видео.")
    val folder = File(context.filesDir, "gallery").apply { mkdirs() }
    val output = File(folder, "velora_video_" + System.currentTimeMillis() + ".mp4")
    output.outputStream().use { it.write(bytes) }
    output
}

@Composable
internal fun VideoStudioScreen(context: Context, initialPrompt: String, onGenerated: () -> Unit) {
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf(initialPrompt) }
    var apiKey by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("bytedance/seedance-2.0-fast") }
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
                Text("Создание коротких MP4-клипов по текстовому описанию. Видео генерируется внешней моделью Pollinations; стоимость зависит от модели и длительности.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it.trim() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Pollinations API key") },
                    placeholder = { Text("sk_…") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation()
                )
                Text("Ключ используется только в этой сессии и не сохраняется приложением. Получить его можно в кабинете Pollinations.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4,
                    label = { Text("Опиши видео") },
                    placeholder = { Text("Кто в кадре, что делает, движение камеры, место, свет, стиль…") }
                )
                VideoChoice("Модель", model, listOf(
                    "bytedance/seedance-2.0-fast",
                    "google/veo-3.1-fast",
                    "x-ai/grok-imagine-video-1.5-lite",
                    "alibaba/wan-2.6",
                    "kwaivgi/kling-v3.0-std"
                )) { model = it; duration = if (it == "google/veo-3.1-fast") 4 else 5 }
                VideoChoice("Длительность", "$duration секунд", if (model == "google/veo-3.1-fast") listOf("4 секунд", "6 секунд", "8 секунд") else listOf("4 секунд", "5 секунд", "6 секунд", "8 секунд", "10 секунд")) {
                    duration = it.substringBefore(" ").toIntOrNull() ?: 5
                }
                Button(
                    onClick = {
                        running = true
                        status = "Отправляю запрос видеомодели…"
                        result = null
                        scope.launch {
                            try {
                                val file = generateLocalStudioVideo(context, prompt.trim(), apiKey, model, duration)
                                result = file
                                status = "Видео готово и сохранено в локальную галерею."
                                onGenerated()
                            } catch (e: Exception) {
                                status = "Не удалось создать видео: ${e.message ?: "ошибка сервиса"}"
                            } finally { running = false }
                        }
                    },
                    enabled = !running && apiKey.startsWith("sk_") && prompt.isNotBlank(),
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
                Text("Важно о стоимости", fontWeight = FontWeight.Bold)
                Text("Видеогенерация не является бесплатной гарантированной функцией. Pollinations требует API-ключ; доступность и цена зависят от баланса, модели и длительности. Перед запуском проверь стоимость в кабинете провайдера.", style = MaterialTheme.typography.bodySmall)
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
