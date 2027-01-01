package com.localstudio.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

private val Ink = Color(0xFF100D19)
private val Panel = Color(0xFF211A2D)
private val Accent = Color(0xFFD49AFF)
private val Pink = Color(0xFFFF70C8)
private val Muted = Color(0xFFB8ADC5)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("local_studio", MODE_PRIVATE)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, secondary = Pink, background = Ink, surface = Panel, onBackground = Color.White, onSurface = Color.White)) {
                StudioApp(
                    context = this,
                    loadCharacters = {
                        val array = JSONArray(prefs.getString("characters", "[]"))
                        (0 until array.length()).mapNotNull { i ->
                            val item = array.getJSONObject(i)
                            val age = item.optString("age").toIntOrNull() ?: 0
                            if (age < 18) null else Character(item.optString("name"), age.toString(), item.optString("look"), item.optBoolean("adultConfirmed", false), item.optString("referenceImagePath"))
                        }
                    },
                    saveCharacters = { list ->
                        val array = JSONArray()
                        list.filter { (it.age.toIntOrNull() ?: 0) >= 18 }.forEach { c -> array.put(JSONObject().put("name", c.name).put("age", c.age).put("look", c.look).put("adultConfirmed", c.adultConfirmed).put("referenceImagePath", c.referenceImagePath)) }
                        prefs.edit().putString("characters", array.toString()).apply()
                    },
                    loadPrompt = { prefs.getString("last_prompt", "") ?: "" },
                    savePrompt = { prefs.edit().putString("last_prompt", it).apply() },
                    loadAdultUserConfirmation = { prefs.getBoolean("adult_user_confirmed_18_plus", false) },
                    saveAdultUserConfirmation = { confirmed -> prefs.edit().putBoolean("adult_user_confirmed_18_plus", confirmed).apply() }
                )
            }
        }
    }
}

internal data class Character(val name: String, val age: String, val look: String, val adultConfirmed: Boolean = false, val referenceImagePath: String = "")

@Composable
private fun StudioApp(
    context: Context,
    loadCharacters: () -> List<Character>,
    saveCharacters: (List<Character>) -> Unit,
    loadPrompt: () -> String,
    savePrompt: (String) -> Unit,
    loadAdultUserConfirmation: () -> Boolean,
    saveAdultUserConfirmation: (Boolean) -> Unit
) {
    var adultUserConfirmed by remember { mutableStateOf(loadAdultUserConfirmation()) }
    var tab by remember { mutableIntStateOf(0) }
    var activeCharacterName by remember { mutableStateOf("") }
    var characters by remember { mutableStateOf(loadCharacters()) }
    var showCreate by remember { mutableStateOf(false) }
    var editingCharacter by remember { mutableStateOf<Character?>(null) }
    var gallery by remember { mutableStateOf(localStudioGallery(context)) }
    val titles = listOf("Твой мир", "Фотостудия", "Мои персонажи", "Галерея", "Видеостудия", "Настройки")
    Scaffold(
        containerColor = Ink,
        bottomBar = {
            NavigationBar(containerColor = Panel, tonalElevation = 0.dp) {
                val nav = listOf(
                    Triple("Чат", Icons.Default.AutoAwesome, 0),
                    Triple("Фото", Icons.Default.CameraAlt, 1),
                    Triple("Герои", Icons.Default.Person, 2),
                    Triple("Галерея", Icons.Default.Collections, 3),
                    Triple("Видео", Icons.Default.AutoAwesome, 4),
                    Triple("Ещё", Icons.Default.Settings, 5)
                )
                nav.forEach { item ->
                    NavigationBarItem(selected = tab == item.third, onClick = { tab = item.third },
                        icon = { Icon(item.second, contentDescription = item.first) },
                        label = { Text(item.first, maxLines = 1) })
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).background(Ink).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).background(Accent.copy(alpha = .16f), RoundedCornerShape(15.dp)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.AutoAwesome, null, tint = Pink, modifier = Modifier.size(25.dp))
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text("VELORA", color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge)
                    Text("YOUR AI CREATIVE WORLD", color = Accent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                }
                Surface(color = Panel, shape = RoundedCornerShape(50)) {
                    Text("1.1.0", Modifier.padding(horizontal = 12.dp, vertical = 7.dp), color = Accent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
            if (tab != 0) {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(24.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(titles[tab], color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(
                            listOf(
                                "Общайся, создавай истории и развивай отношения с персонажами.",
                                "Превращай идеи и образы персонажей в изображения.",
                                "Твои герои, их внешность, характер и личные истории.",
                                "Все созданные изображения и видео в одном месте.",
                                "Создавай короткие видео из текстовых сцен.",
                                "Приватность, хранение и параметры Velora."
                            )[tab],
                            color = Muted, style = MaterialTheme.typography.bodySmall
                        )
                        if (tab == 2) {
                            Surface(color = Accent.copy(alpha = .13f), shape = RoundedCornerShape(50)) {
                                Text(characters.size.toString() + " персонажей · 18+", Modifier.padding(horizontal = 10.dp, vertical = 5.dp), color = Accent, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    0 -> CompanionChatScreen(context, characters, onGenerated = { gallery = localStudioGallery(context) }, onCharacterUpdated = { updated -> characters = characters.map { if (it.name == updated.name) updated else it }; saveCharacters(characters) }, initialCharacterName = activeCharacterName)
                    1 -> ImageStudioScreen(context, characters, loadPrompt(), savePrompt, onGenerated = { gallery = localStudioGallery(context) }, onCharacterUpdated = { updated -> characters = characters.map { if (it.name == updated.name) updated else it }; saveCharacters(characters) })
                    2 -> CharactersScreen(characters, onCreate = { showCreate = true }, onEdit = { editingCharacter = it },
                        onChat = { target -> activeCharacterName = target.name; tab = 0 },
                        onDelete = { target -> characters = characters.filterNot { it == target }; saveCharacters(characters) })
                    3 -> LocalStudioGallery(context, gallery, onRefresh = { gallery = localStudioGallery(context) })
                    4 -> VideoStudioScreen(context, loadPrompt(), onGenerated = { gallery = localStudioGallery(context) })
                    else -> VerolaSettingsScreen(context)
                }
            }
        }
    }
    if (!adultUserConfirmed) {
        Box(Modifier.fillMaxSize().background(Ink))
        AlertDialog(onDismissRequest = {}, title = { Text("Подтверждение возраста 18+") },
            text = { Text("Velora предназначено для совершеннолетних. Подтверди, что тебе исполнилось 18 лет. Это самостоятельное подтверждение, а не проверка документа или личности. Персонажи для генерации также должны быть вымышленными взрослыми людьми.") },
            confirmButton = { TextButton(onClick = { saveAdultUserConfirmation(true); adultUserConfirmed = true }) { Text("Мне есть 18 лет") } },
            dismissButton = { TextButton(onClick = { (context as? ComponentActivity)?.finish() }) { Text("Мне нет 18") } })
    }
    if (showCreate && adultUserConfirmed) {
        CreateCharacterDialog(onDismiss = { showCreate = false }, onCreate = { c ->
            characters = characters + c; saveCharacters(characters); showCreate = false; tab = 2
        })
    }
    editingCharacter?.takeIf { adultUserConfirmed }?.let { current ->
        CreateCharacterDialog(initial = current, onDismiss = { editingCharacter = null }, onCreate = { updated ->
            characters = characters.map { if (it == current) updated else it }; saveCharacters(characters); editingCharacter = null
        })
    }
}

@Composable
private fun CharactersScreen(characters: List<Character>, onCreate: () -> Unit, onEdit: (Character) -> Unit, onChat: (Character) -> Unit, onDelete: (Character) -> Unit) {
    var query by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<Character?>(null) }
    var profile by remember { mutableStateOf<Character?>(null) }
    val filtered = remember(characters, query) { characters.filter { it.name.contains(query, true) || it.look.contains(query, true) } }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = onCreate, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Icon(Icons.Default.AutoAwesome, null); Spacer(Modifier.width(8.dp)); Text("Создать персонажа")
        }
        OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text("Найти персонажа…") }, leadingIcon = { Icon(Icons.Default.Person, null, tint = Muted) },
            shape = RoundedCornerShape(16.dp))
        if (filtered.isEmpty()) {
            EmptyState(if (characters.isEmpty()) "Твоя история начинается здесь" else "Ничего не найдено",
                if (characters.isEmpty()) "Создай первого героя: задай внешность, характер и стиль общения." else "Попробуй другое имя или описание.")
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 14.dp)) {
                items(filtered) { c ->
                    Card(onClick = { profile = c }, modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            val avatar by produceState<Bitmap?>(initialValue = null, c.referenceImagePath) {
                                value = if (c.referenceImagePath.isNotBlank()) withContext(Dispatchers.IO) { BitmapFactory.decodeFile(c.referenceImagePath) } else null
                            }
                            if (avatar != null) Image(avatar!!.asImageBitmap(), "Портрет " + c.name, modifier = Modifier.size(76.dp))
                            else Box(Modifier.size(76.dp).background(Accent.copy(alpha = .14f), RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Person, null, tint = Accent, modifier = Modifier.size(34.dp))
                            }
                            Spacer(Modifier.width(13.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(c.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                Text(c.age + " лет · вымышленный персонаж", color = Accent, style = MaterialTheme.typography.labelSmall)
                                Text(c.look.lineSequence().firstOrNull { it.startsWith("Характер:") }?.substringAfter(":")?.trim() ?: c.look.take(90),
                                    color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                            }
                            Icon(Icons.Default.AutoAwesome, null, tint = Pink, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
    profile?.let { c ->
        AlertDialog(onDismissRequest = { profile = null }, title = { Text(c.name, fontWeight = FontWeight.Bold) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(c.age + " лет · совершеннолетний вымышленный персонаж", color = Accent, style = MaterialTheme.typography.labelMedium)
                Text(c.look, color = Muted, style = MaterialTheme.typography.bodySmall)
            } },
            confirmButton = { TextButton(onClick = { profile = null; onChat(c) }) { Text("Открыть чат") } },
            dismissButton = { Row {
                TextButton(onClick = { profile = null; onEdit(c) }) { Text("Изменить") }
                TextButton(onClick = { profile = null; deleteTarget = c }) { Text("Удалить", color = Pink) }
            } })
    }
    deleteTarget?.let { target ->
        AlertDialog(onDismissRequest = { deleteTarget = null }, title = { Text("Удалить персонажа?") },
            text = { Text("«" + target.name + "» будет удалён из списка. Уже сохранённые фотографии и переписка не удаляются.") },
            confirmButton = { TextButton(onClick = { onDelete(target); deleteTarget = null }, colors = ButtonDefaults.textButtonColors(contentColor = Pink)) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Отмена") } })
    }
}

@Composable
private fun SettingsScreen() {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("Твои данные", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("Персонажи, переписки и галерея хранятся локально на этом устройстве. API-ключи сохраняются в локальных настройках приложения.", color = Muted)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("Бесплатные провайдеры", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("AI Horde зависит от доступности добровольных worker-компьютеров. Очередь может быть долгой, а некоторые запросы могут требовать kudos. Agnes AI может временно ограничивать модели или доступ к видео. Velora не пополняет баланс и не выполняет оплату.", color = Muted)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("Приватность и безопасность", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("Для генерации данные передаются выбранному внешнему сервису. Перед включением AI Horde ознакомься с условиями общей очереди: анонимные задания могут быть общедоступны. Поддерживаются только вымышленные совершеннолетние персонажи.", color = Muted)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("О приложении", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("Velora 1.1.0 Global Update · Android 8.0+", color = Accent, fontWeight = FontWeight.SemiBold)
                Text("CREATE · CHAT · IMAGINE", color = Muted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun EmptyState(title: String, subtitle: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.Collections, null, tint = Accent, modifier = Modifier.size(36.dp))
            Spacer(Modifier.height(12.dp))
            Text(title, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(subtitle, color = Muted)
        }
    }
}

@Composable
private fun CreateCharacterDialog(initial: Character? = null, onDismiss: () -> Unit, onCreate: (Character) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sampleBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var sampleFile by remember { mutableStateOf(initial?.referenceImagePath?.takeIf { it.isNotBlank() }?.let { java.io.File(it).takeIf(java.io.File::exists) }) }
    LaunchedEffect(initial?.referenceImagePath) {
        val existing = sampleFile
        if (sampleBitmap == null && existing != null) {
            sampleBitmap = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(existing.absolutePath) }
        }
    }
    var sampleLoading by remember { mutableStateOf(false) }
    var sampleMessage by remember { mutableStateOf("") }
    var communitySharingAccepted by remember { mutableStateOf(context.getSharedPreferences("local_studio", Context.MODE_PRIVATE).getBoolean("aihorde_sharing_accepted", false)) }
    fun oldValue(label: String, fallback: String = ""): String {
        val source = initial?.look ?: return fallback
        return source.lineSequence().firstOrNull { it.startsWith("$label:") }?.substringAfter(":")?.trim() ?: fallback
    }
    fun oldNumber(label: String, fallback: Float): Float = oldValue(label, fallback.toString()).substringBefore("/").trim().toFloatOrNull() ?: fallback
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var age by remember { mutableStateOf(initial?.age ?: "25") }
    var skin by remember { mutableStateOf(oldValue("Кожа", "Светлая")) }
    var hairColor by remember { mutableStateOf(oldValue("Цвет волос", "Каштановые")) }
    var hairstyle by remember { mutableStateOf(oldValue("Причёска", "Длинные, слегка волнистые")) }
    var eyes by remember { mutableStateOf(oldValue("Глаза", "Карие")) }
    var face by remember { mutableStateOf(oldValue("Лицо", "Естественные черты")) }
    var height by remember { mutableFloatStateOf(oldNumber("Рост", 170f)) }
    var chestSize by remember { mutableFloatStateOf(oldNumber("Грудь", 5f)) }
    var chestFirmness by remember { mutableStateOf(oldValue("Упругость груди", "Средняя")) }
    var chestShape by remember { mutableStateOf(oldValue("Форма груди", "Естественная")) }
    var chestPosition by remember { mutableStateOf(oldValue("Положение груди", "Естественное")) }
    var glutes by remember { mutableFloatStateOf(oldNumber("Ягодицы", 5f)) }
    var thighs by remember { mutableFloatStateOf(oldNumber("Бёдра", 5f)) }
    var waist by remember { mutableFloatStateOf(oldNumber("Талия", 5f)) }
    var hips by remember { mutableFloatStateOf(oldNumber("Ширина таза", 5f)) }
    var belly by remember { mutableFloatStateOf(oldNumber("Живот", 5f)) }
    var build by remember { mutableStateOf(oldValue("Комплекция", "Средняя")) }
    var clothing by remember { mutableStateOf(oldValue("Одежда", "Повседневная")) }
    var accessories by remember { mutableStateOf(oldValue("Аксессуары", "Без аксессуаров")) }
    var extra by remember { mutableStateOf(oldValue("Дополнительно", if (initial?.look?.contains(":") == true) "" else initial?.look ?: "")) }
    var personality by remember { mutableStateOf(oldValue("Характер", "Добрая, уверенная, с чувством юмора")) }
    var speechStyle by remember { mutableStateOf(oldValue("Манера общения", "Живая, тёплая, естественная")) }
    var interests by remember { mutableStateOf(oldValue("Интересы", "Музыка, прогулки, кино")) }
    var relationship by remember { mutableStateOf(oldValue("Отношение", "Дружелюбное знакомство")) }
    var previewMode by remember { mutableStateOf(false) }
    var adultConfirmed by remember { mutableStateOf((initial?.age?.toIntOrNull() ?: 25) >= 18) }
    val bodyValues = listOf("Грудь" to chestSize, "Ягодицы" to glutes, "Бёдра" to thighs, "Талия" to waist, "Ширина таза" to hips, "Живот" to belly)
    val description = listOf(
        "Кожа: $skin", "Цвет волос: $hairColor", "Причёска: $hairstyle", "Глаза: $eyes", "Лицо: $face", "Рост: ${height.toInt()}",
        "Грудь: ${chestSize.toInt()} / 10", "Форма груди: $chestShape", "Упругость груди: $chestFirmness", "Положение груди: $chestPosition",
        "Ягодицы: ${glutes.toInt()} / 10", "Бёдра: ${thighs.toInt()} / 10", "Талия: ${waist.toInt()} / 10", "Ширина таза: ${hips.toInt()} / 10", "Живот: ${belly.toInt()} / 10", "Комплекция: $build", "Одежда: $clothing", "Аксессуары: $accessories", "Характер: $personality", "Манера общения: $speechStyle", "Интересы: $interests", "Отношение: $relationship", "Дополнительно: $extra"
    ).joinToString("\n")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (previewMode) "Проверка персонажа" else if (initial == null) "Создать персонажа" else "Редактировать персонажа") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 590.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (previewMode) {
                    Text("Предварительный просмотр", color = Pink, fontWeight = FontWeight.Bold)
                    Text("Персонаж должен быть вымышленным взрослым человеком. Возраст 18+ проверяется по анкете.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    Text(if (adultConfirmed) "Возраст персонажа: $age лет — можно продолжить." else "Укажи возраст не менее 18 лет.", color = if (adultConfirmed) Accent else Pink, fontWeight = FontWeight.SemiBold)
                    Text("Это подтверждение включает только доступные взрослые настройки приложения и не снимает ограничения выбранного сервиса генерации.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    Text("Пробный образ создаётся через бесплатную очередь AI Horde на компьютерах добровольцев. Анонимные задания могут передаваться для общего использования.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = communitySharingAccepted, onCheckedChange = {
                            communitySharingAccepted = it
                            context.getSharedPreferences("local_studio", Context.MODE_PRIVATE).edit().putBoolean("aihorde_sharing_accepted", it).apply()
                        })
                        Text("Согласен отправить описание персонажа и получить изображение через AI Horde.", style = MaterialTheme.typography.bodySmall)
                    }
                    BodyPreview(skin, chestSize, waist, hips, glutes, thighs, belly)
                    Button(onClick = {
                        sampleLoading = true
                        sampleMessage = "Создаю пробный образ…"
                        scope.launch {
                            try {
                                val prompt = "Фотореалистичный портрет вымышленного совершеннолетнего персонажа, возраст $age лет. Внешность и параметры: $description. Нейтральная студийная поза, полный рост, простой спокойный фон. Точно соблюдай внешность и пропорции из описания. Персонаж однозначно взрослый."
                                val file = requestLocalStudioImage(context, prompt, 576, 768, allowCommunitySharing = communitySharingAccepted)
                                sampleFile = file
                                sampleBitmap = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.absolutePath) }
                                sampleMessage = "Пробный образ готов. Если всё устраивает, сохрани персонажа."
                            } catch (e: Exception) { sampleMessage = "Не удалось создать пробный образ: ${e.message ?: "ошибка сервиса"}" }
                            finally { sampleLoading = false }
                        }
                    }, modifier = Modifier.fillMaxWidth(), enabled = !sampleLoading && communitySharingAccepted && (age.toIntOrNull() ?: 0) >= 18 && adultConfirmed) {
                        if (sampleLoading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Icon(Icons.Default.AutoAwesome, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (sampleLoading) "Генерирую…" else "Сгенерировать пробный образ")
                    }
                    if (sampleMessage.isNotBlank()) Text(sampleMessage, color = Muted, style = MaterialTheme.typography.bodySmall)
                    sampleBitmap?.let { Image(it.asImageBitmap(), contentDescription = "Пробный образ персонажа", modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) }
                    Text("Параметры фигуры", color = Pink, fontWeight = FontWeight.Bold)
                    bodyValues.forEach { (label, value) -> Text("$label: ${value.toInt()}/10", style = MaterialTheme.typography.bodySmall) }
                    Text("Рост: ${height.toInt()} см", style = MaterialTheme.typography.bodySmall)
                    Text("Если пропорции не подходят, вернись к настройкам и поправь ползунки.", color = Muted, style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("Основное", color = Pink, fontWeight = FontWeight.Bold)
                    OutlinedTextField(name, { name = it }, label = { Text("Имя персонажа") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(age, { value ->
                        age = value.filter(Char::isDigit).take(3)
                        adultConfirmed = (age.toIntOrNull() ?: 0) >= 18
                    }, label = { Text("Возраст (18+)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Divider()
                    Text("Внешность", color = Pink, fontWeight = FontWeight.Bold)
                    CharacterChoice("Оттенок кожи", skin, listOf("Очень светлая", "Светлая", "Светло-смуглая", "Оливковая", "Смуглая", "Тёмная")) { skin = it }
                    CharacterChoice("Цвет волос", hairColor, listOf("Чёрные", "Тёмно-каштановые", "Каштановые", "Русые", "Блонд", "Рыжие", "Седые", "Необычный цвет")) { hairColor = it }
                    OutlinedTextField(hairstyle, { hairstyle = it }, label = { Text("Причёска") }, modifier = Modifier.fillMaxWidth())
                    CharacterChoice("Цвет глаз", eyes, listOf("Голубые", "Серые", "Зелёные", "Карие", "Янтарные", "Разные")) { eyes = it }
                    OutlinedTextField(face, { face = it }, label = { Text("Черты лица") }, modifier = Modifier.fillMaxWidth())
                    Divider()
                    Text("Форма тела и пропорции", color = Pink, fontWeight = FontWeight.Bold)
                    Text("Настраиваем именно внешний силуэт, а не отдельные мышцы.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    Text("Рост: ${height.toInt()} см")
                    Slider(value = height, onValueChange = { height = it }, valueRange = 140f..210f, steps = 69)
                    MuscleSlider("Объём груди", chestSize) { chestSize = it }
                    CharacterChoice("Форма груди", chestShape, listOf("Естественная", "Округлая", "Каплевидная", "Широкая")) { chestShape = it }
                    CharacterChoice("Упругость груди", chestFirmness, listOf("Упругая", "Средняя", "Мягкая")) { chestFirmness = it }
                    CharacterChoice("Положение груди", chestPosition, listOf("Высокое", "Естественное", "Слегка опущенное")) { chestPosition = it }
                    MuscleSlider("Объём ягодиц", glutes) { glutes = it }
                    MuscleSlider("Ширина и объём бёдер", thighs) { thighs = it }
                    MuscleSlider("Ширина талии", waist) { waist = it }
                    MuscleSlider("Ширина таза", hips) { hips = it }
                    MuscleSlider("Объём живота", belly) { belly = it }
                    CharacterChoice("Общая комплекция", build, listOf("Стройная", "Средняя", "Пышная", "Плотная", "Спортивная")) { build = it }
                    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.padding(10.dp)) {
                            Text("Быстрый просмотр пропорций", color = Pink, fontWeight = FontWeight.Bold)
                            BodyPreview(skin, chestSize, waist, hips, glutes, thighs, belly)
                            Text("Нажми «Проверить персонажа», чтобы открыть отдельный экран проверки перед сохранением.", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Divider()
                    Text("Одежда и детали", color = Pink, fontWeight = FontWeight.Bold)
                    OutlinedTextField(clothing, { clothing = it }, label = { Text("Одежда и стиль") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(accessories, { accessories = it }, label = { Text("Аксессуары") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(extra, { extra = it }, label = { Text("Особые приметы / дополнительно") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                    Divider()
                    Text("Личность для ИИ-чата", color = Pink, fontWeight = FontWeight.Bold)
                    OutlinedTextField(personality, { personality = it }, label = { Text("Характер") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(speechStyle, { speechStyle = it }, label = { Text("Манера общения") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(interests, { interests = it }, label = { Text("Интересы и увлечения") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                    CharacterChoice("Отношение к пользователю", relationship, listOf("Дружелюбное знакомство", "Близкая подруга", "Романтический интерес", "Уже давно вместе", "Нейтральное общение")) { relationship = it }
                }
            }
        },
        confirmButton = {
            if (previewMode) TextButton(enabled = name.isNotBlank() && (age.toIntOrNull() ?: 0) >= 18 && adultConfirmed, onClick = { onCreate(Character(name.trim(), age, description, true, sampleFile?.absolutePath ?: initial?.referenceImagePath.orEmpty())) }) { Text("Всё верно — сохранить") }
            else TextButton(enabled = name.isNotBlank() && (age.toIntOrNull() ?: 0) >= 18, onClick = { previewMode = true }) { Text("Проверить персонажа") }
        },
        dismissButton = {
            if (previewMode) TextButton(onClick = { previewMode = false }) { Text("Изменить параметры") }
            else TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
private fun MuscleSlider(label: String, value: Float, onChange: (Float) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text("${value.toInt()}/10", color = Accent, fontWeight = FontWeight.Bold)
        }
        Slider(value = value, onValueChange = onChange, valueRange = 1f..10f, steps = 8)
    }
}

@Composable
private fun BodyPreview(skin: String, chest: Float, waist: Float, hips: Float, glutes: Float, thighs: Float, belly: Float) {
    val bodyColor = when (skin) {
        "Очень светлая" -> Color(0xFFFFDEC9)
        "Светлая" -> Color(0xFFEFC3A5)
        "Светло-смуглая" -> Color(0xFFD9A27D)
        "Оливковая" -> Color(0xFFC28B63)
        "Смуглая" -> Color(0xFF986044)
        else -> Color(0xFF68412F)
    }
    Canvas(Modifier.fillMaxWidth().height(260.dp)) {
        val cx = size.width / 2f
        val u = size.width / 420f
        val top = size.height * .04f
        fun w(v: Float, base: Float) = base * (.72f + v / 10f * .56f) * u
        val shoulder = 43f * u
        val bust = w(chest, 34f)
        val middle = w(waist, 27f)
        val pelvis = w(hips, 36f)
        val seat = w(glutes, 38f)
        val leg = w(thighs, 18f)
        val tummy = w(belly, 1f)
        drawOval(bodyColor, Offset(cx-17f*u,top), Size(34f*u,39f*u))
        drawRoundRect(bodyColor, Offset(cx-9f*u,top+36f*u), Size(18f*u,22f*u), CornerRadius(7f*u))
        drawRoundRect(bodyColor, Offset(cx-shoulder,top+53f*u), Size(shoulder*2,62f*u), CornerRadius(24f*u))
        drawOval(bodyColor, Offset(cx-bust,top+67f*u), Size(bust*2,49f*u))
        drawRoundRect(bodyColor, Offset(cx-middle,top+108f*u), Size(middle*2+tummy,43f*u), CornerRadius(18f*u))
        drawOval(bodyColor, Offset(cx-pelvis,top+142f*u), Size(pelvis*2,55f*u))
        drawOval(bodyColor, Offset(cx-seat,top+150f*u), Size(seat*2,48f*u))
        listOf(-1f,1f).forEach { side ->
            drawRoundRect(bodyColor, Offset(cx+side*(shoulder+3f*u)-8f*u,top+76f*u), Size(16f*u,76f*u), CornerRadius(9f*u))
            drawRoundRect(bodyColor, Offset(cx+side*15f*u-leg/2f,top+184f*u), Size(leg,54f*u), CornerRadius(leg/2f))
            drawRoundRect(bodyColor, Offset(cx+side*15f*u-9f*u,top+231f*u), Size(18f*u,25f*u), CornerRadius(8f*u))
        }
        drawLine(Color.White.copy(alpha=.22f), Offset(cx,top+112f*u), Offset(cx,top+145f*u), strokeWidth=1.2f*u)
    }
}
@Composable
private fun CharacterChoice(label: String, selected: String, options: List<String>, onSelected: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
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
