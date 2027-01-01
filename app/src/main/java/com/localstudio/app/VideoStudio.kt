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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val POLLINATIONS_BASE = "https://gen.pollinations.ai"

private fun apiError(status: Int, detail: String): String = when (status) {
    400 -> "Запрос отклонён (HTTP 400): $detail"
    401, 403 -> "Ключ API недействителен или не имеет доступа. Нужен секретный ключ sk_ с разрешением на выбранную модель."
    402 -> "Недостаточно доступного баланса или модель требует оплату. Проверь баланс и лимит ключа Pollinations."
    404 -> "Задание не найдено или срок хранения результата истёк."
    409 -> "Результат ещё не готов. Приложение продолжит проверку."
    429 -> "Слишком много запросов. Подожди и попробуй снова."
    in 500..599 -> "Сервис видео временно неисправен (HTTP $status): $detail"
    else -> "Ошибка API HTTP $status: $detail"
}

private fun readError(connection: HttpURLConnection): String {
    return try {
        (connection.errorStream ?: connection.inputStream).bufferedReader().use { it.readText().take(700) }
    } catch (_: Exception) { "Подробности ошибки недоступны." }
}

private fun saveVideo(context: Context, connection: HttpURLConnection): File {
    val contentType = connection.contentType.orEmpty().substringBefore(";").trim().lowercase()
    if (contentType.isNotBlank() && !contentType.startsWith("video/") && contentType != "application/octet-stream") {
        val detail = try { (connection.errorStream ?: connection.inputStream).bufferedReader().use { it.readText().take(350) } } catch (_: Exception) { "" }
        throw IllegalStateException("Ожидался MP4, но сервис вернул $contentType. ${detail.ifBlank { "Проверь доступ к модели и баланс API." }}")
    }
    val folder = File(context.filesDir, "gallery").apply { mkdirs() }
    val output = File(folder, "localstudio_video_${System.currentTimeMillis()}.mp4")
    try {
        connection.inputStream.use { input -> output.outputStream().use { out -> input.copyTo(out) } }
        if (output.length() < 1024) throw IllegalStateException("Сервис вернул пустой или слишком маленький видеофайл.")
        val header = ByteArray(12)
        val bytesRead = output.inputStream().use { it.read(header) }
        if (bytesRead < 8 || String(header, 4, 4, Charsets.US_ASCII) != "ftyp") {
            throw IllegalStateException("Ответ сервиса не является корректным MP4-файлом. Файл не добавлен в галерею.")
        }
        return output
    } catch (error: Exception) {
        output.delete()
        throw error
    }
}

internal suspend fun generateLocalStudioVideo(
    context: Context,
    prompt: String,
    apiKey: String,
    model: String,
    duration: Int,
    onProgress: (String) -> Unit
): File = withContext(Dispatchers.IO) {
    val encoded = URLEncoder.encode(prompt, "UTF-8")
    val endpoint = URL("$POLLINATIONS_BASE/video/$encoded?model=${URLEncoder.encode(model, "UTF-8")}&duration=$duration")
    val submit = (endpoint.openConnection() as HttpURLConnection).apply {
        connectTimeout = 30000
        readTimeout = 60000
        requestMethod = "GET"
        setRequestProperty("Authorization", "Bearer $apiKey")
        setRequestProperty("Accept", "video/mp4, application/json")
        setRequestProperty("Prefer", "respond-async")
        setRequestProperty("User-Agent", "VeloraAndroid/1.0")
    }

    try {
        val submitStatus = submit.responseCode
        if (submitStatus == HttpURLConnection.HTTP_OK) {
            // Cached generations may be returned immediately as an MP4.
            return@withContext saveVideo(context, submit)
        }
        if (submitStatus != 202) {
            throw IllegalStateException(apiError(submitStatus, readError(submit)))
        }

        val jobId = JSONObject(submit.inputStream.bufferedReader().use { it.readText() }).optString("id")
        if (jobId.isBlank() || jobId == "null") {
            throw IllegalStateException("Pollinations вернул ответ 202 без идентификатора задания.")
        }

        withContext(Dispatchers.Main) { onProgress("Задание принято. Жду завершения генерации…") }
        val statusUrl = URL("$POLLINATIONS_BASE/v1/jobs/$jobId")
        // Jobs are asynchronous; poll every five seconds for up to 30 minutes.
        var completed = false
        var failedMessage: String? = null
        var attempt = 0
        while (attempt < 360 && !completed && failedMessage == null) {
            Thread.sleep(5000)
            val statusConnection = (statusUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000
                readTimeout = 30000
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $apiKey")
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = statusConnection.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException(apiError(code, readError(statusConnection)))
                }
                val job = JSONObject(statusConnection.inputStream.bufferedReader().use { it.readText() })
                when (job.optString("status").lowercase()) {
                    "succeeded" -> {
                        completed = true
                        withContext(Dispatchers.Main) { onProgress("Видео готово. Загружаю MP4 на телефон…") }
                    }
                    "failed", "cancelled", "canceled" -> {
                        failedMessage = job.optString("error").ifBlank { "Задание завершилось с ошибкой на стороне модели." }
                    }
                    else -> {
                        val elapsed = (attempt + 1) * 5
                        withContext(Dispatchers.Main) { onProgress("Видео генерируется… Прошло ${elapsed / 60} мин. ${elapsed % 60} сек.") }
                    }
                }
            } finally { statusConnection.disconnect() }
            attempt++
        }

        if (failedMessage != null) throw IllegalStateException(failedMessage!!)
        if (!completed) throw IllegalStateException("Генерация не завершилась за 30 минут. Задание могло продолжиться на стороне сервиса; проверь историю Pollinations перед повторным запуском.")

        val resultUrl = URL("$POLLINATIONS_BASE/v1/jobs/$jobId/result")
        val download = (resultUrl.openConnection() as HttpURLConnection).apply {
            connectTimeout = 30000
            readTimeout = 300000
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Accept", "video/mp4")
        }
        try {
            val code = download.responseCode
            if (code !in 200..299) throw IllegalStateException(apiError(code, readError(download)))
            saveVideo(context, download)
        } finally { download.disconnect() }
    } finally { submit.disconnect() }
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
                Text("Создание MP4-клипов по описанию. Долгие запросы выполняются в фоновом задании Pollinations: приложение проверяет статус и скачивает видео после завершения.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it.trim() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Pollinations API key") },
                    placeholder = { Text("sk_…") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation()
                )
                Text("Ключ используется только в этой сессии и не сохраняется приложением. Для видеомоделей нужен секретный ключ sk_; генерация может списывать баланс.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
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
                )) { model = it }
                VideoChoice("Длительность", "$duration секунд", listOf("4 секунд", "5 секунд", "6 секунд", "8 секунд", "10 секунд")) {
                    duration = it.substringBefore(" ").toIntOrNull() ?: 5
                }
                Button(
                    onClick = {
                        running = true
                        status = "Отправляю запрос видеомодели…"
                        result = null
                        scope.launch {
                            try {
                                val file = generateLocalStudioVideo(context, prompt.trim(), apiKey, model, duration) { status = it }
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
