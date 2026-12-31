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

internal suspend fun generateLocalStudioVideo(
    context: Context,
    prompt: String,
    apiKey: String,
    model: String,
    duration: Int
): File = withContext(Dispatchers.IO) {
    val encoded = Uri.encode(prompt)
    val endpoint = URL("https://gen.pollinations.ai/video/$encoded?model=$model&duration=$duration")
    val connection = (endpoint.openConnection() as HttpURLConnection).apply {
        connectTimeout = 30000
        readTimeout = 300000
        requestMethod = "GET"
        instanceFollowRedirects = true
        setRequestProperty("Authorization", "Bearer $apiKey")
        setRequestProperty("Accept", "video/mp4,video/*;q=0.9,application/octet-stream;q=0.8")
        setRequestProperty("User-Agent", "VeloraAndroid/1.0.0")
    }
    try {
        val status = connection.responseCode
        if (status !in 200..299) {
            val detail = try {
                connection.errorStream?.bufferedReader()?.use { it.readText().take(500) }
            } catch (_: Exception) { null }
            val message = when (status) {
                401, 403 -> "Ключ API недействителен или не имеет доступа. Проверь ключ Pollinations."
                402 -> "Недостаточно баланса или модель требует оплату. Проверь тариф и баланс Pollinations."
                429 -> "Слишком много запросов. Подожди и попробуй снова."
                in 500..599 -> "Сервис видео временно недоступен (HTTP $status)."
                404 -> "HTTP 404: маршрут видеогенерации не найден у провайдера. Проверь актуальность выбранной модели и API."\n                else -> "Ошибка видео API HTTP " + status + (detail?.let { ": " + it } ?: ".")
            }
            throw IllegalStateException(message)
        }
        val contentType = connection.contentType?.substringBefore(";")?.trim()?.lowercase().orEmpty()
        if (contentType.isNotBlank() && !(contentType.startsWith("video/") || contentType == "application/octet-stream")) {
            val detail = connection.inputStream.bufferedReader().use { it.readText().take(400) }
            throw IllegalStateException("Вместо видео сервис вернул " + contentType + if (detail.isNotBlank()) ": $detail" else ".")
        }
        val bytes = connection.inputStream.use { it.readBytes() }
        if (bytes.size < 1024) throw IllegalStateException("Сервис вернул пустой или слишком маленький видеофайл.")
        val hasMp4Header = bytes.size >= 8 &&
            bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        if (!hasMp4Header) throw IllegalStateException("Ответ сервиса не похож на MP4-видео. Проверь модель и доступ к видеогенерации.")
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
