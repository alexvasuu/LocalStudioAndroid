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

private const val ZHIPU_BASE = "https://open.bigmodel.cn/api/paas/v4"

private fun zhipuError(code: Int, detail: String): String = when (code) {
    401, 403 -> "Ключ Zhipu неверный или не имеет доступа. Проверь API Key в кабинете."
    402 -> "Провайдер отклонил запрос по оплате/квоте. Для CogVideoX-Flash заявлена нулевая цена, но доступность зависит от аккаунта."
    429 -> "Достигнут лимит запросов Zhipu. Подожди и повтори."
    in 500..599 -> "Сервис Zhipu временно недоступен (HTTP $code): $detail"
    else -> "Ошибка Zhipu HTTP $code: $detail"
}

private fun readZhipuError(connection: HttpURLConnection): String =
    try { (connection.errorStream ?: connection.inputStream).bufferedReader().use { it.readText().take(700) } }
    catch (_: Exception) { "Подробности ошибки недоступны." }

private fun saveVideo(context: Context, connection: HttpURLConnection): File {
    val contentType = connection.contentType.orEmpty().substringBefore(";").trim().lowercase()
    if (contentType.isNotBlank() && !contentType.startsWith("video/") && contentType != "application/octet-stream") {
        val detail = try { (connection.errorStream ?: connection.inputStream).bufferedReader().use { it.readText().take(350) } } catch (_: Exception) { "" }
        throw IllegalStateException("Ожидался MP4, но сервис вернул $contentType. ${detail.ifBlank { "Проверь доступ к модели." }}")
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
    onProgress: (String) -> Unit
): File = withContext(Dispatchers.IO) {
    val submit = (URL("$ZHIPU_BASE/videos/generations").openConnection() as HttpURLConnection).apply {
        connectTimeout = 30000
        readTimeout = 60000
        requestMethod = "POST"
        doOutput = true
        setRequestProperty("Authorization", "Bearer $apiKey")
        setRequestProperty("Content-Type", "application/json; charset=utf-8")
        setRequestProperty("Accept", "application/json")
    }
    try {
        val body = JSONObject()
            .put("model", "cogvideox-flash")
            .put("prompt", prompt.take(512))
            .put("quality", "speed")
            .put("size", "720x480")
        submit.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = submit.responseCode
        if (code !in 200..299) throw IllegalStateException(zhipuError(code, readZhipuError(submit)))
        val submitted = JSONObject(submit.inputStream.bufferedReader().use { it.readText() })
        val taskId = submitted.optString("id")
        if (taskId.isBlank() || taskId == "null") {
            throw IllegalStateException("Zhipu не вернул ID задания: ${submitted}")
        }
        withContext(Dispatchers.Main) { onProgress("CogVideoX-Flash принял задачу. Генерирую видео…") }

        val statusUrl = URL("$ZHIPU_BASE/async-result/$taskId")
        var videoUrl: String? = null
        var failure: String? = null
        var attempt = 0
        while (attempt < 240 && videoUrl == null && failure == null) {
            Thread.sleep(5000)
            val poll = (statusUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000
                readTimeout = 30000
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $apiKey")
                setRequestProperty("Accept", "application/json")
            }
            try {
                val pollCode = poll.responseCode
                if (pollCode !in 200..299) throw IllegalStateException(zhipuError(pollCode, readZhipuError(poll)))
                val resultJson = JSONObject(poll.inputStream.bufferedReader().use { it.readText() })
                when (resultJson.optString("task_status").uppercase()) {
                    "SUCCESS" -> {
                        val videos = resultJson.optJSONArray("video_result")
                        videoUrl = videos?.optJSONObject(0)?.optString("url")?.takeIf { it.isNotBlank() && it != "null" }
                        if (videoUrl == null) failure = "Задание завершено, но Zhipu не вернул ссылку на MP4."
                    }
                    "FAIL" -> failure = resultJson.optString("error").ifBlank { "Модель не смогла завершить генерацию." }
                    else -> {
                        val seconds = (attempt + 1) * 5
                        withContext(Dispatchers.Main) { onProgress("CogVideoX-Flash генерирует… ${seconds / 60} мин. ${seconds % 60} сек.") }
                    }
                }
            } finally { poll.disconnect() }
            attempt++
        }
        if (failure != null) throw IllegalStateException(failure!!)
        if (videoUrl == null) throw IllegalStateException("Ожидание превысило 20 минут. Попробуй позже; повторный запуск создаст новое задание.")
        withContext(Dispatchers.Main) { onProgress("Видео готово. Скачиваю MP4 на телефон…") }
        val download = (URL(videoUrl!!).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30000
            readTimeout = 300000
            requestMethod = "GET"
        }
        try {
            val downloadCode = download.responseCode
            if (downloadCode !in 200..299) throw IllegalStateException("Не удалось скачать результат (HTTP $downloadCode): ${readZhipuError(download)}")
            saveVideo(context, download)
        } finally { download.disconnect() }
    } finally { submit.disconnect() }
}

@Composable
internal fun VideoStudioScreen(context: Context, initialPrompt: String, onGenerated: () -> Unit) {
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf(initialPrompt) }
    var apiKey by remember { mutableStateOf("") }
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
                Text("CogVideoX-Flash от Zhipu. Запрос отправляется напрямую в асинхронный API; после завершения MP4 скачивается в галерею. Нужен API-ключ, доступность бесплатного режима зависит от аккаунта и квот.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it.trim() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Zhipu API Key") },
                    placeholder = { Text("Вставь ключ из BigModel") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation()
                )
                Text("CogVideoX-Flash публично указывается как модель с нулевой ценой, но Zhipu может ограничивать доступ по аккаунту или квотам. Не пополняй баланс ради обхода ошибки 402 — приложение не переключается на платные модели.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4,
                    label = { Text("Опиши видео (до 512 символов)") },
                    placeholder = { Text("Кто в кадре, что делает, движение камеры, место, свет, стиль…") }
                )
                Button(
                    onClick = {
                        running = true
                        status = "Отправляю запрос в CogVideoX-Flash…"
                        result = null
                        scope.launch {
                            try {
                                val file = generateLocalStudioVideo(context, prompt.trim(), apiKey) { status = it }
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
                    Text(if (running) "Генерирую видео…" else "Создать бесплатное видео")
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
                Text("О бесплатном режиме", fontWeight = FontWeight.Bold)
                Text("Запрашивается только CogVideoX-Flash. API-ключ обязателен; бесплатный доступ и квоты зависят от аккаунта. Приложение не переключается на платные модели и не должно требовать пополнения; если провайдер вернёт ошибку оплаты (HTTP 402), генерация остановится.", style = MaterialTheme.typography.bodySmall)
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
