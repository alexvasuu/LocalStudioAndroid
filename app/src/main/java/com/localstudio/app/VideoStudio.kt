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
    duration: Int
): File = withContext(Dispatchers.IO) {
    require(apiKey.isNotBlank()) { "Введи бесплатный API-ключ Agnes AI." }
    require(prompt.isNotBlank()) { "Опиши сцену для видео." }
    require(model == "agnes-video-2.5-flash") { "Выбрана неподдерживаемая модель." }

    fun open(url: String, method: String = "GET"): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30000
            readTimeout = 180000
            requestMethod = method
            instanceFollowRedirects = true
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Accept", "application/json,video/mp4,video/*;q=0.9,application/octet-stream;q=0.8")
            setRequestProperty("User-Agent", "VeloraAndroid/1.1.0")
        }

    var connection = open("https://apihub.agnes-ai.com/v1/videos", "POST")
    var videoUrl = ""
    try {
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        val payload = JSONObject()
            .put("model", "agnes-video-2.5-flash")
            .put("prompt", prompt)
            .put("seconds", duration.coerceIn(4, 12).toString())
            .put("mode", "text")
            .put("size", "720P")
            .put("aspect_ratio", "16:9")
            .put("n", 1)
        connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
        val status = connection.responseCode
        val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (status !in 200..299) {
            val detail = try {
                val json = JSONObject(body)
                listOf(
                    json.optString("detail"),
                    json.optString("message"),
                    json.optJSONObject("error")?.optString("message").orEmpty(),
                    json.optString("request_id")
                ).filter { it.isNotBlank() && it != "null" }.distinct().joinToString(" — ").take(500)
            } catch (_: Exception) { body.take(500) }
            throw IllegalStateException(when (status) {
                401, 403 -> "Agnes AI отклонил ключ. Проверь бесплатный API-ключ."
                402 -> "Agnes AI требует баланс или платный доступ (HTTP 402). Несмотря на временную акцию, этот аккаунт сейчас не получил бесплатную генерацию. Ничего не покупай: Velora остановила запрос."
                429 -> "Agnes AI ограничил частоту запросов (HTTP 429). Подожди и попробуй позже."
                400, 422 -> "Agnes AI отклонил параметры видео: " + detail.ifBlank { "проверь описание и длительность." }
                503 -> "Очередь видеогенерации Agnes AI переполнена (HTTP 503). Попробуй позже."
                in 500..599 -> "Сервис Agnes AI временно недоступен (HTTP $status)." + if (detail.isNotBlank()) " $detail" else ""
                else -> "Ошибка Agnes AI HTTP $status."
            })
        }
        val created = JSONObject(body)
        val videoId = created.optString("video_id")
        if (videoId.isBlank()) throw IllegalStateException("Agnes AI не вернул video_id для задания.")
        connection.disconnect()

        var completed = false
        var failure = ""
        for (attempt in 0 until 180) {
            delay(2000)
            connection = open("https://apihub.agnes-ai.com/agnesapi?video_id=" + Uri.encode(videoId) + "&model_name=agnes-video-2.5-flash")
            val pollStatus = connection.responseCode
            val pollBody = (if (pollStatus in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (pollStatus !in 200..299) {
                if (pollStatus == 408 || pollStatus == 429 || pollStatus == 500 || pollStatus == 502 || pollStatus == 503 || pollStatus == 504) {
                    connection.disconnect()
                    delay((2000L * (1L shl (attempt / 3).coerceAtMost(3))).coerceAtMost(15000L))
                    continue
                }
                val detail = try {
                    val error = JSONObject(pollBody)
                    listOf(error.optString("message"), error.optString("detail"), error.optString("request_id"))
                        .filter { it.isNotBlank() && it != "null" }.distinct().joinToString(" — ").take(400)
                } catch (_: Exception) { pollBody.take(400) }
                throw IllegalStateException(when (pollStatus) {
                    401, 403 -> "Agnes AI отклонил ключ при проверке видео."
                    402 -> "Agnes AI требует баланс или платный доступ даже для проверки задания. Ничего не покупай."
                    in 500..599 -> "Сбой сервера при проверке видео Agnes AI (HTTP $pollStatus)." + if (detail.isNotBlank()) " $detail" else ""
                    else -> "Не удалось проверить статус видео Agnes AI (HTTP $pollStatus)." + if (detail.isNotBlank()) " $detail" else ""
                })
            }
            val state = try { JSONObject(pollBody) } catch (_: Exception) { JSONObject() }
            when (state.optString("status").lowercase()) {
                "completed", "succeeded", "success" -> {
                    videoUrl = state.optString("url").ifBlank { state.optJSONObject("metadata")?.optString("url").orEmpty() }
                    completed = videoUrl.isNotBlank()
                    if (!completed) failure = "Задание завершено, но ссылка на MP4 отсутствует."
                    break
                }
                "failed", "error", "cancelled" -> {
                    failure = state.optJSONObject("error")?.optString("message")
                        ?.takeIf { it.isNotBlank() && it != "null" }
                        ?: state.optString("error").takeIf { it.isNotBlank() && it != "null" }
                        ?: "Agnes AI не смог завершить генерацию."
                    break
                }
            }
            connection.disconnect()
        }
        if (!completed) throw IllegalStateException(failure.ifBlank { "Видео не готово за 6 минут. Можно попробовать позже; повторно запрос автоматически не отправляется." })
        connection.disconnect()
        connection = open(videoUrl)
        val downloadStatus = connection.responseCode
        if (downloadStatus !in 200..299) throw IllegalStateException("Не удалось скачать готовое видео (HTTP $downloadStatus).")
        val type = connection.contentType?.substringBefore(";")?.trim()?.lowercase().orEmpty()
        if (type.isNotBlank() && !type.startsWith("video/") && type != "application/octet-stream") {
            throw IllegalStateException("Agnes AI вернул файл неподдерживаемого типа: $type.")
        }
        val bytes = connection.inputStream.use { it.readBytes() }
        if (bytes.size < 1024) throw IllegalStateException("Agnes AI вернул пустой или слишком маленький видеофайл.")
        val hasMp4Header = bytes.size >= 8 &&
            bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        if (!hasMp4Header) throw IllegalStateException("Ответ Agnes AI не похож на MP4-видео.")
        val folder = File(context.filesDir, "gallery").apply { mkdirs() }
        val output = File(folder, "velora_video_" + System.currentTimeMillis() + ".mp4")
        output.outputStream().use { it.write(bytes) }
        output
    } finally {
        connection.disconnect()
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
                                val file = generateLocalStudioVideo(context, prompt.trim(), apiKey, model, duration)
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
