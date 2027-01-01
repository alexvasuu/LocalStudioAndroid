package com.localstudio.app

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private data class CompanionMessage(
    val role: String,
    val text: String,
    val mediaPath: String = "",
    val mediaType: String = ""
)

private suspend fun askCompanion(
    apiKey: String,
    systemPrompt: String,
    history: List<CompanionMessage>,
    userText: String
): String = withContext(Dispatchers.IO) {
    val messages = JSONArray()
    messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
    history.takeLast(16).filter { it.text.isNotBlank() }.forEach {
        messages.put(JSONObject().put("role", it.role).put("content", it.text))
    }
    messages.put(JSONObject().put("role", "user").put("content", userText))
    val body = JSONObject()
        .put("model", "agnes-3.0-flash")
        .put("messages", messages)
        .put("temperature", 0.8)
        .put("presence_penalty", 0.15)
        .put("frequency_penalty", 0.35)
        .put("max_tokens", 900)
    val connection = (URL("https://apihub.agnes-ai.com/v1/chat/completions").openConnection() as HttpURLConnection).apply {
        connectTimeout = 30000
        readTimeout = 120000
        requestMethod = "POST"
        doOutput = true
        setRequestProperty("Authorization", "Bearer $apiKey")
        setRequestProperty("Content-Type", "application/json; charset=utf-8")
    }
    try {
        connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val status = connection.responseCode
        if (status !in 200..299) {
            val detail = try {
                (connection.errorStream ?: connection.inputStream).bufferedReader().use { it.readText().take(400) }
            } catch (_: Exception) { "" }
            val safeDetail = try {
                val error = JSONObject(detail)
                error.optJSONObject("error")?.optString("message")
                    ?: error.optString("message").takeIf { it.isNotBlank() }.orEmpty()
            } catch (_: Exception) { "" }
            throw IllegalStateException(when (status) {
                401, 403 -> "Ключ Agnes AI неверный или не имеет доступа."
                402 -> "Agnes AI сообщил об ограничении доступа или баланса. Запрос остановлен; ничего не покупай."
                429 -> "Слишком много запросов. Попробуй чуть позже."
                else -> "Ошибка чата HTTP $status" + if (safeDetail.isNotBlank()) ": $safeDetail" else ". Подробности технического ответа скрыты."
            })
        }
        val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        val content = json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").get("content")
        when (content) {
            is String -> content.trim()
            is JSONArray -> buildString {
                for (i in 0 until content.length()) {
                    val part = content.optJSONObject(i)
                    if (part?.optString("type") == "text") append(part.optString("text"))
                }
            }.trim()
            else -> content.toString().trim()
        }.ifBlank { "Я здесь 🙂 Расскажи чуть подробнее." }
    } finally { connection.disconnect() }
}

private suspend fun makeCompanionPhoto(context: Context, prompt: String, allowCommunitySharing: Boolean, character: Character): File {
    val reference = character.referenceImagePath.takeIf { it.isNotBlank() }?.let { File(it).takeIf(File::exists) }
    // First chat photo is text-to-image; it becomes the saved identity reference for later img2img turns.
    return requestLocalStudioImage(context, prompt, 384, 512, allowCommunitySharing = allowCommunitySharing, referenceImage = reference)
}

@Composable
internal fun CompanionChatScreen(context: Context, characters: List<Character>, onGenerated: () -> Unit, onCharacterUpdated: (Character) -> Unit, initialCharacterName: String = "") {
    val prefs = remember { context.getSharedPreferences("local_studio", Context.MODE_PRIVATE) }
    var selected by remember(characters, initialCharacterName) { mutableStateOf(initialCharacterName.takeIf { name -> characters.any { it.name == name } } ?: characters.firstOrNull()?.name.orEmpty()) }
    var apiKey by remember { mutableStateOf(prefs.getString("agnes_api_key", "") ?: "") }
    var draft by remember { mutableStateOf("") }
    var autoPhoto by remember { mutableStateOf(prefs.getBoolean("companion_auto_photo", false)) }
    var showChatSettings by remember { mutableStateOf(false) }
    var communitySharingAccepted by remember { mutableStateOf(prefs.getBoolean("aihorde_sharing_accepted", false)) }
    var hotMode by remember { mutableStateOf(prefs.getBoolean("companion_hot_mode", false)) }
    var roleplayStyle by remember { mutableStateOf(prefs.getString("companion_roleplay_style", "Игривый") ?: "Игривый") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var videoForIndex by remember { mutableIntStateOf(-1) }
    var videoModel by remember { mutableStateOf("agnes-video-2.5-flash") }
    val scope = rememberCoroutineScope()
    val character = characters.firstOrNull { it.name == selected }
    val historyKey = "companion_chat_" + selected + "_" + (character?.look?.hashCode() ?: 0)
    var messages by remember(selected) {
        mutableStateOf(run {
            val arr = JSONArray(prefs.getString(historyKey, prefs.getString("companion_chat_" + selected.hashCode(), "[]")) ?: "[]")
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                CompanionMessage(o.optString("role"), o.optString("text"), o.optString("mediaPath"), o.optString("mediaType"))
            }
        })
    }
    val listState = rememberLazyListState()
    fun persist(list: List<CompanionMessage>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("role", it.role).put("text", it.text).put("mediaPath", it.mediaPath).put("mediaType", it.mediaType)) }
        prefs.edit().putString(historyKey, arr.toString()).apply()
    }
    fun personaPrompt(c: Character): String = """
Ты — вымышленная совершеннолетняя девушка-персонаж по имени ${c.name}, возраст ${c.age} лет. Ты говоришь от первого лица, сохраняешь характер, отношения и непрерывность истории.
Внешность неизменна: ${c.look}
Не меняй черты лица, волосы, глаза, фигуру и одежду без просьбы пользователя. Не добавляй детали, которых нет в анкете.
ХАРАКТЕР ИНДИВИДУАЛЕН: ${c.look.lineSequence().filter { it.startsWith("Характер:") || it.startsWith("Манера общения:") || it.startsWith("Интересы:") || it.startsWith("Отношение:") }.joinToString("; ")}
Эти черты обязательны и отличают тебя от других персонажей. Не используй универсальный голос ассистента, одинаковые приветствия и одинаковые реакции. Не копируй манеру других персонажей. Учитывай имя, биографию, интересы, ценности, речевой ритм и отношение именно этого персонажа. Будь эмоциональной, инициативной, естественной, с юмором и собственными реакциями. Не утверждай, что являешься реальным человеком.
ТВОЯ УНИКАЛЬНОСТЬ: в каждом ответе оставайся именно ${c.name}; используй её индивидуальный характер, словарь и интересы. Не начинай каждый ответ с имени пользователя или одинаковой фразы.
Режим: ${if (hotMode) "HOT 18+ — это взрослая ролевая история между вымышленными совершеннолетними персонажами. Будь заметно смелее, раскованнее и инициативнее: допускай взаимный флирт, дразнящие реплики, поцелуи, объятия, близость, чувственные прикосновения и романтическое напряжение в рамках не-графического описания. Не своди каждую сцену к дружеской беседе и не обрывай её автоматическим отказом или нравоучением. Реагируй на инициативу пользователя естественно, развивай сцену последовательно и оставляй место для его ответа. Не описывай графически сексуальные действия или гениталии; если сцена подходит к этому пределу, продолжай атмосферу и эмоции без подробностей. Любая интимность только взаимная и добровольная." else "обычное дружеское, романтическое или сюжетное общение в комфортном темпе."}
Темперамент: ${roleplayStyle}. Проявляй его последовательно, не используй шаблонные повторы.
В ролевых сценах чередуй естественные реплики и короткие действия в формате **...**. Учитывай место, время, одежду, предметы и уже произошедшие события; не сбрасывай сцену. Иногда сама предлагай развитие сюжета и проявляй инициативу, оставляя пользователю пространство ответить.
Пиши естественно, грамотно и понятно. Отвечай прежде всего на конкретный вопрос или действие пользователя, не уходи в отвлечённые рассуждения и не добавляй скрытый второй смысл без причины. Не повторяй одну мысль разными словами, не дублируй фразы, описания эмоций и действия из предыдущих ответов. Перед ответом учитывай последние реплики: продолжай сцену с текущего места, не пересказывай уже сказанное и не начинай каждый раз одинаково. Если мысль простая — отвечай просто; обычно достаточно 1–3 коротких абзацев. Не перегружай ответ метафорами, вопросами и инициативными предложениями. Не выдумывай факты о пользователе или события, которых не было. Если запрос неоднозначен и это важно для ответа — задай один короткий уточняющий вопрос, а не угадывай. Реагируй на слова пользователя. Уважай границы: если просят остановиться или сменить тему — сразу переключись. Все романтические персонажи — совершеннолетние.
""".trimIndent()
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (characters.isEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Сначала создай девушку-персонажа", fontWeight = FontWeight.Bold)
                    Text("Во вкладке «Персонажи» настрой внешность и сохрани совершеннолетнего персонажа. После этого здесь начнётся переписка.", style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(20.dp)
            ) {
                Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    val avatar by produceState<android.graphics.Bitmap?>(initialValue = null, character?.referenceImagePath) {
                        val path = character?.referenceImagePath.orEmpty()
                        value = if (path.isNotBlank()) withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path) } else null
                    }
                    if (avatar != null) {
                        Image(avatar!!.asImageBitmap(), contentDescription = "Портрет персонажа", modifier = Modifier.size(52.dp))
                    } else {
                        Box(Modifier.size(52.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = .14f), RoundedCornerShape(15.dp)), contentAlignment = Alignment.Center) {
                            Text(character?.name?.take(1)?.uppercase().orEmpty(), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    var expanded by remember { mutableStateOf(false) }
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                                Text(character?.name ?: selected, fontWeight = FontWeight.Bold, maxLines = 1)
                                Text("Персональный чат · " + (character?.age ?: "") + " лет", style = MaterialTheme.typography.labelSmall)
                            }
                            Text("⌄")
                        }
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            characters.forEach { c -> DropdownMenuItem(text = { Text(c.name) }, onClick = { selected = c.name; expanded = false }) }
                        }
                    }
                    IconButton(onClick = { messages = emptyList(); persist(emptyList()) }, enabled = messages.isNotEmpty()) {
                        Text("×", color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
            TextButton(onClick = { showChatSettings = !showChatSettings }, modifier = Modifier.fillMaxWidth()) {
                Text((if (showChatSettings) "Скрыть настройки" else "Настройки чата · ") +
                    (if (autoPhoto) "фото включены" else "фото выключены") +
                    (if (apiKey.isBlank()) " · нужен ключ Agnes" else ""))
            }
            if (showChatSettings) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("HOT 18+", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            Text("Смелый флирт, чувственные сцены и взрослая романтика без графического порно.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                        }
                        Switch(checked = hotMode, onCheckedChange = {
                            hotMode = it
                            prefs.edit().putBoolean("companion_hot_mode", it).apply()
                        })
                    }
                    var styleExpanded by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { styleExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("Темперамент: $roleplayStyle", modifier = Modifier.weight(1f))
                            Text("⌄")
                        }
                        DropdownMenu(expanded = styleExpanded, onDismissRequest = { styleExpanded = false }) {
                            listOf("Нежный", "Игривый", "Дерзкий", "Романтичный", "Уверенный").forEach { style ->
                                DropdownMenuItem(text = { Text(style) }, onClick = {
                                    roleplayStyle = style
                                    prefs.edit().putString("companion_roleplay_style", style).apply()
                                    styleExpanded = false
                                })
                            }
                        }
                    }
                }
            }
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it.trim(); prefs.edit().putString("agnes_api_key", it.trim()).apply() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("API-ключ Agnes AI") },
                    placeholder = { Text("Вставь ключ Agnes AI") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation()
                )
                Text(if (apiKey.isNotBlank()) "Ключ хранится локально на телефоне. Не публикуй его."
                    else "Для ответов чата нужен ключ Agnes AI. Не подключай платный план и не пополняй баланс.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = communitySharingAccepted, onCheckedChange = {
                        communitySharingAccepted = it
                        prefs.edit().putBoolean("aihorde_sharing_accepted", it).apply()
                        if (!it && autoPhoto) { autoPhoto = false; prefs.edit().putBoolean("companion_auto_photo", false).apply() }
                    })
                    Text("Разрешаю отправку запросов и изображений в общую очередь AI Horde.", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = autoPhoto, onCheckedChange = {
                        autoPhoto = it
                        prefs.edit().putBoolean("companion_auto_photo", it).apply()
                    }, enabled = communitySharingAccepted)
                    Column(Modifier.weight(1f)) {
                        Text("Фото к каждому ответу", fontWeight = FontWeight.SemiBold)
                        Text("Очередь добровольцев может ждать; задания могут быть общедоступны.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    }
                }
            }
            }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                if (messages.isEmpty()) item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Начни разговор с ${character?.name ?: "персонажем"}", fontWeight = FontWeight.Bold)
                            Text("Она будет отвечать с учётом своей анкеты и истории этого чата. При включённой опции после ответа создастся фото текущего момента.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                itemsIndexed(messages) { index, message ->
                    val mine = message.role == "user"
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                        Column(
                            Modifier.widthIn(max = 360.dp).background(
                                if (mine) MaterialTheme.colorScheme.primary.copy(alpha = .22f) else MaterialTheme.colorScheme.surface,
                                RoundedCornerShape(18.dp)
                            ).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(if (mine) "Ты" else character?.name ?: "Она", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Bold)
                            Text(message.text, style = MaterialTheme.typography.bodyLarge)
                            if (message.mediaPath.isNotBlank()) {
                                val file = File(message.mediaPath)
                                if (file.exists() && message.mediaType == "image") {
                                    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, file.absolutePath) {
                                        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.absolutePath) }
                                    }
                                    bitmap?.let { Image(it.asImageBitmap(), contentDescription = "Фото из переписки", modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp)) }
                                } else if (file.exists() && message.mediaType == "video") {
                                    AndroidView(factory = { ctx ->
                                        VideoView(ctx).apply {
                                            setVideoURI(Uri.fromFile(file))
                                            setMediaController(MediaController(ctx).also { it.setAnchorView(this) })
                                            setOnPreparedListener { it.isLooping = true; start() }
                                        }
                                    }, modifier = Modifier.fillMaxWidth().height(220.dp))
                                }
                            }
                            if (!mine && message.mediaType != "video" && apiKey.isNotBlank()) {
                                TextButton(onClick = {
                                    videoForIndex = index
                                    busy = true
                                    status = "Создаю короткое видео по этому моменту…"
                                    scope.launch {
                                        try {
                                            val prompt = "Фотореалистичное короткое видео. Вымышленная совершеннолетняя девушка. Внешность строго соответствует: ${character?.look}. Сцена и действие: ${message.text}. Сохраняй то же лицо, волосы и телосложение. Обычная человеческая анатомия, никаких неуказанных животных ушей или фантазийных деталей."
                                            val file = generateLocalStudioVideo(context, prompt, apiKey, videoModel, 5)
                                            val updated = messages.toMutableList()
                                            updated[index] = updated[index].copy(mediaPath = file.absolutePath, mediaType = "video")
                                            messages = updated
                                            persist(updated)
                                            onGenerated()
                                            status = "Видео добавлено в переписку."
                                        } catch (e: Exception) { status = e.message ?: "Не удалось создать видео." }
                                        finally { busy = false; videoForIndex = -1 }
                                    }
                                }, enabled = !busy) {
                                    Icon(Icons.Default.Movie, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (busy && videoForIndex == index) "Генерирую…" else "Создать видео")
                                }
                            }
                        }
                    }
                }
            }
            if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Напиши ей…") },
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        if (!busy && apiKey.isNotBlank() && draft.isNotBlank() && character != null) {
                            val userText = draft.trim()
                            draft = ""
                            val before = messages + CompanionMessage("user", userText)
                            messages = before
                            persist(before)
                            busy = true
                            status = "Она печатает…"
                            scope.launch {
                                try {
                                    val answer = askCompanion(apiKey, personaPrompt(character), before.dropLast(1), userText)
                                    var updated = before + CompanionMessage("assistant", answer)
                                    messages = updated
                                    persist(updated)
                                    if (autoPhoto && communitySharingAccepted) {
                                        status = "Она готовит фото к ответу…"
                                        try {
                                            val photoPrompt = "Photorealistic candid snapshot of the same fictional adult woman. Character identity and appearance MUST match exactly: ${character.look}. Current moment/action: ${userText}. Her reaction and activity: ${answer}. ${if (hotMode) "Tasteful sensual adult fashion editorial, elegant lingerie or revealing eveningwear, fully covered breasts, non-explicit pose, cinematic soft lighting." else "Natural candid smartphone photo, realistic environment, coherent lighting."} No extra accessories, no animal ears, no tail, no fantasy features unless explicitly in character description. Adult woman age ${character.age}."
                                            val file = makeCompanionPhoto(context, photoPrompt, communitySharingAccepted, character)
                                            if (character.referenceImagePath.isBlank() || !File(character.referenceImagePath).exists()) onCharacterUpdated(character.copy(referenceImagePath = file.absolutePath))
                                            updated = updated.toMutableList().also { it[ it.lastIndex ] = it.last().copy(mediaPath = file.absolutePath, mediaType = "image") }
                                            messages = updated
                                            persist(updated)
                                            onGenerated()
                                        } catch (e: Exception) { status = "Ответ готов, но фото не создалось: ${e.message}" }
                                    } else status = ""
                                } catch (e: Exception) { status = e.message ?: "Не удалось получить ответ." }
                                finally { busy = false }
                            }
                        }
                    })
                )
                IconButton(
                    enabled = !busy && apiKey.isNotBlank() && draft.isNotBlank() && character != null,
                    onClick = {
                        val userText = draft.trim()
                        draft = ""
                        val before = messages + CompanionMessage("user", userText)
                        messages = before
                        persist(before)
                        busy = true
                        status = "Она печатает…"
                        scope.launch {
                            try {
                                val answer = askCompanion(apiKey, personaPrompt(character!!), before.dropLast(1), userText)
                                var updated = before + CompanionMessage("assistant", answer)
                                messages = updated
                                persist(updated)
                                if (autoPhoto && communitySharingAccepted) {
                                    status = "Она готовит фото к ответу…"
                                    try {
                                        val photoPrompt = "Photorealistic candid snapshot of the same fictional adult woman. Character identity and appearance MUST match exactly: ${character.look}. Current moment/action: ${userText}. Her reaction and activity: ${answer}. ${if (hotMode) "Tasteful sensual adult fashion editorial, elegant lingerie or revealing eveningwear, fully covered breasts, non-explicit pose, cinematic soft lighting." else "Natural candid smartphone photo, realistic environment, coherent lighting."} No extra accessories, no animal ears, no tail, no fantasy features unless explicitly in character description. Adult woman age ${character.age}."
                                        val file = makeCompanionPhoto(context, photoPrompt, communitySharingAccepted, character)
                                        if (character.referenceImagePath.isBlank() || !File(character.referenceImagePath).exists()) onCharacterUpdated(character.copy(referenceImagePath = file.absolutePath))
                                        updated = updated.toMutableList().also { it[it.lastIndex] = it.last().copy(mediaPath = file.absolutePath, mediaType = "image") }
                                        messages = updated
                                        persist(updated)
                                        onGenerated()
                                    } catch (e: Exception) { status = "Ответ готов, но фото не создалось: ${e.message}" }
                                } else status = if (autoPhoto) "Фото не отправлено: сначала дай согласие на передачу запроса в AI Horde." else ""
                            } catch (e: Exception) { status = e.message ?: "Не удалось получить ответ." }
                            finally { busy = false }
                        }
                    }
                ) { Icon(Icons.Default.Send, contentDescription = "Отправить") }
            }
    }
    LaunchedEffect(messages.size, busy) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }
}
