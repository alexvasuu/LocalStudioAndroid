package com.localstudio.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
                        List(array.length()) { i ->
                            val item = array.getJSONObject(i)
                            Character(item.optString("name"), item.optString("age"), item.optString("look"))
                        }
                    },
                    saveCharacters = { list ->
                        val array = JSONArray()
                        list.forEach { c -> array.put(JSONObject().put("name", c.name).put("age", c.age).put("look", c.look)) }
                        prefs.edit().putString("characters", array.toString()).apply()
                    },
                    loadPrompt = { prefs.getString("last_prompt", "") ?: "" },
                    savePrompt = { prefs.edit().putString("last_prompt", it).apply() }
                )
            }
        }
    }
}

internal data class Character(val name: String, val age: String, val look: String)

@Composable
private fun StudioApp(
    context: Context,
    loadCharacters: () -> List<Character>,
    saveCharacters: (List<Character>) -> Unit,
    loadPrompt: () -> String,
    savePrompt: (String) -> Unit
) {
    var tab by remember { mutableIntStateOf(0) }
    var characters by remember { mutableStateOf(loadCharacters()) }
    var showCreate by remember { mutableStateOf(false) }
    var editingCharacter by remember { mutableStateOf<Character?>(null) }
    var gallery by remember { mutableStateOf(localStudioGallery(context)) }
    Scaffold(
        containerColor = Ink,
        bottomBar = {
            NavigationBar(containerColor = Panel) {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Icon(Icons.Default.AutoAwesome, null) }, label = { Text("Студия") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Icon(Icons.Default.Person, null) }, label = { Text("Персонажи") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Icon(Icons.Default.Collections, null) }, label = { Text("Галерея") })
                NavigationBarItem(selected = tab == 3, onClick = { tab = 3 }, icon = { Icon(Icons.Default.Settings, null) }, label = { Text("Настройки") })
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp)) {
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(42.dp).background(Accent.copy(alpha = .18f), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.CameraAlt, null, tint = Pink, modifier = Modifier.size(24.dp))
                }
                Column {
                    Text("LOCAL STUDIO", color = Accent, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Black)
                    Text("CREATE • STYLE • SAVE", color = Muted, style = MaterialTheme.typography.labelSmall)
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(listOf("Твоя творческая студия", "Мои персонажи", "Галерея", "Настройки")[tab], style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            when (tab) {
                0 -> ImageStudioScreen(context, characters, loadPrompt(), savePrompt, onGenerated = { gallery = localStudioGallery(context) })
                1 -> CharactersScreen(characters, onCreate = { showCreate = true }, onEdit = { editingCharacter = it })
                2 -> LocalStudioGallery(context, gallery, onRefresh = { gallery = localStudioGallery(context) })
                else -> SettingsScreen()
            }
        }
    }
    if (showCreate) {
        CreateCharacterDialog(onDismiss = { showCreate = false }, onCreate = { c ->
            characters = characters + c
            saveCharacters(characters)
            showCreate = false
            tab = 1
        })
    }
    editingCharacter?.let { current ->
        CreateCharacterDialog(initial = current, onDismiss = { editingCharacter = null }, onCreate = { updated ->
            characters = characters.map { if (it === current || it == current) updated else it }
            saveCharacters(characters)
            editingCharacter = null
        })
    }
}

@Composable
private fun StudioScreen(onCreate: () -> Unit, characterCount: Int, initialPrompt: String, onSavePrompt: (String) -> Unit) {
    val context = LocalContext.current
    var description by remember { mutableStateOf(initialPrompt) }
    var style by remember { mutableStateOf("Фотореализм") }
    var framing by remember { mutableStateOf("Портрет 3:4") }
    var lighting by remember { mutableStateOf("Мягкий студийный свет") }
    var negative by remember { mutableStateOf("размыто, низкое качество, лишние пальцы, деформированные руки, водяные знаки") }
    val prompt = remember(description, style, framing, lighting) {
        listOf(description.trim(), "Стиль: $style", "Кадр: $framing", "Освещение: $lighting", "Высокая детализация, естественная анатомия, качественная композиция").filter { it.isNotBlank() }.joinToString(", ")
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(22.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoAwesome, null, tint = Pink)
                    Spacer(Modifier.width(8.dp))
                    Text("Конструктор изображения", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                }
                Text("Собери подробное техническое задание для генератора. Черновик сохраняется на телефоне.", color = Muted, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(description, { description = it; onSavePrompt(it) }, modifier = Modifier.fillMaxWidth(), label = { Text("Опиши желаемое изображение") }, minLines = 4, placeholder = { Text("Например: вымышленная взрослая модель, образ, одежда, поза, фон…") })
                ChoiceField("Стиль", style, listOf("Фотореализм", "Кинематографичный", "3D-рендер", "Иллюстрация", "Аниме")) { style = it }
                ChoiceField("Формат", framing, listOf("Портрет 3:4", "Квадрат 1:1", "Пейзаж 4:3", "Широкий 16:9")) { framing = it }
                ChoiceField("Свет", lighting, listOf("Мягкий студийный свет", "Золотой час", "Неоновый свет", "Естественный дневной", "Драматичный свет")) { lighting = it }
                OutlinedTextField(negative, { negative = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Что исключить") }, minLines = 2)
                Button(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Local Studio prompt", "$prompt\nНегативный запрос: $negative"))
                }, modifier = Modifier.fillMaxWidth(), enabled = description.isNotBlank()) {
                    Icon(Icons.Default.ContentCopy, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Скопировать готовый промпт")
                }
                OutlinedButton(onClick = { description = ""; onSavePrompt("") }, modifier = Modifier.fillMaxWidth()) { Text("Очистить описание") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatCard("Персонажи", characterCount.toString(), Modifier.weight(1f))
            StatCard("Версия", "0.4.0", Modifier.weight(1f))
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(14.dp)) {
                Text("Важно о генерации", fontWeight = FontWeight.Bold, color = Pink)
                Text("Это рабочий конструктор промптов, а не встроенная генерация картинок. Для настоящего создания изображений нужно отдельно встроить модель и проверить, потянет ли её телефон. Ничего не отправляется в облако.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ChoiceField(title: String, selected: String, options: List<String>, onSelected: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(title, color = Muted, style = MaterialTheme.typography.labelMedium)
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(selected, modifier = Modifier.weight(1f))
                Text("⌄")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { option ->
                    DropdownMenuItem(text = { Text(option) }, onClick = { onSelected(option); expanded = false })
                }
            }
        }
    }
}

@Composable
private fun StatCard(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(title, color = Muted)
            Spacer(Modifier.height(6.dp))
            Text(value, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun CharactersScreen(characters: List<Character>, onCreate: () -> Unit, onEdit: (Character) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = onCreate, modifier = Modifier.fillMaxWidth()) { Text("＋  Новый персонаж") }
        if (characters.isEmpty()) EmptyState("Пока здесь пусто", "Создай первого персонажа — он сохранится на этом телефоне.")
        else LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(characters) { c ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(46.dp).background(Accent.copy(alpha = .18f), CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Person, null, tint = Accent)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(c.name, fontWeight = FontWeight.Bold)
                            Text(c.age + " лет • " + c.look, color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { onEdit(c) }) { Text("Изменить") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(18.dp)) {
                Text("Хранение данных", fontWeight = FontWeight.Bold)
                Text("Профили персонажей и галерея хранятся на устройстве. Для генерации изображений нужен интернет: текст запроса отправляется внешнему сервису.", color = Muted)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(18.dp)) {
                Text("Версия", fontWeight = FontWeight.Bold)
                Text("Local Studio 0.4.0 • Android 8.0+", color = Muted)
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
    var shoulders by remember { mutableFloatStateOf(oldNumber("Плечи", 5f)) }
    var traps by remember { mutableFloatStateOf(oldNumber("Трапеции", 5f)) }
    var deltoids by remember { mutableFloatStateOf(oldNumber("Дельтовидные мышцы", 5f)) }
    var chest by remember { mutableFloatStateOf(oldNumber("Грудные мышцы", 5f)) }
    var back by remember { mutableFloatStateOf(oldNumber("Спина", 5f)) }
    var biceps by remember { mutableFloatStateOf(oldNumber("Бицепсы", 5f)) }
    var triceps by remember { mutableFloatStateOf(oldNumber("Трицепсы", 5f)) }
    var forearms by remember { mutableFloatStateOf(oldNumber("Предплечья", 5f)) }
    var abs by remember { mutableFloatStateOf(oldNumber("Пресс", 5f)) }
    var obliques by remember { mutableFloatStateOf(oldNumber("Косые мышцы живота", 5f)) }
    var waist by remember { mutableFloatStateOf(oldNumber("Талия", 5f)) }
    var glutes by remember { mutableFloatStateOf(oldNumber("Ягодичные мышцы", 5f)) }
    var thighs by remember { mutableFloatStateOf(oldNumber("Бёдра", 5f)) }
    var quadriceps by remember { mutableFloatStateOf(oldNumber("Квадрицепсы", 5f)) }
    var hamstrings by remember { mutableFloatStateOf(oldNumber("Бицепс бедра", 5f)) }
    var calves by remember { mutableFloatStateOf(oldNumber("Икры", 5f)) }
    var clothing by remember { mutableStateOf(oldValue("Одежда", "Повседневная")) }
    var accessories by remember { mutableStateOf(oldValue("Аксессуары", "Без аксессуаров")) }
    var extra by remember { mutableStateOf(oldValue("Дополнительно", if (initial?.look?.contains(":") == true) "" else initial?.look ?: "")) }
    var previewMode by remember { mutableStateOf(false) }
    val bodyValues = listOf("Плечи" to shoulders, "Трапеции" to traps, "Дельтовидные мышцы" to deltoids, "Грудные мышцы" to chest, "Широчайшие мышцы спины" to back, "Бицепсы" to biceps, "Трицепсы" to triceps, "Предплечья" to forearms, "Пресс" to abs, "Косые мышцы живота" to obliques, "Талия" to waist, "Ягодичные мышцы" to glutes, "Бёдра" to thighs, "Квадрицепсы" to quadriceps, "Бицепс бедра" to hamstrings, "Икры" to calves)
    val description = listOf(
        "Кожа: $skin", "Цвет волос: $hairColor", "Причёска: $hairstyle", "Глаза: $eyes", "Лицо: $face", "Рост: ${height.toInt()}",
        "Плечи: ${shoulders.toInt()} / 10", "Трапеции: ${traps.toInt()} / 10", "Дельтовидные мышцы: ${deltoids.toInt()} / 10", "Трицепсы: ${triceps.toInt()} / 10", "Косые мышцы живота: ${obliques.toInt()} / 10", "Квадрицепсы: ${quadriceps.toInt()} / 10", "Бицепс бедра: ${hamstrings.toInt()} / 10", "Грудные мышцы: ${chest.toInt()} / 10", "Спина: ${back.toInt()} / 10",
        "Бицепсы: ${biceps.toInt()} / 10", "Предплечья: ${forearms.toInt()} / 10", "Пресс: ${abs.toInt()} / 10",
        "Талия: ${waist.toInt()} / 10", "Ягодичные мышцы: ${glutes.toInt()} / 10", "Бёдра: ${thighs.toInt()} / 10",
        "Икры: ${calves.toInt()} / 10", "Одежда: $clothing", "Аксессуары: $accessories", "Дополнительно: $extra"
    ).joinToString("\n")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (previewMode) "Проверка персонажа" else if (initial == null) "Создать персонажа" else "Редактировать персонажа") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 590.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (previewMode) {
                    Text("Предварительный просмотр", color = Pink, fontWeight = FontWeight.Bold)
                    Text("Схематичная проверка пропорций по выбранным параметрам. Это не готовая фотография и не 3D-модель.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    BodyPreview(skin, shoulders, traps, deltoids, chest, back, biceps, triceps, forearms, abs, obliques, waist, glutes, thighs, quadriceps, hamstrings, calves)
                    Text("Параметры фигуры", color = Pink, fontWeight = FontWeight.Bold)
                    bodyValues.forEach { (label, value) -> Text("$label: ${value.toInt()}/10", style = MaterialTheme.typography.bodySmall) }
                    Text("Рост: ${height.toInt()} см", style = MaterialTheme.typography.bodySmall)
                    Text("Если пропорции не подходят, вернись к настройкам и поправь ползунки.", color = Muted, style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("Основное", color = Pink, fontWeight = FontWeight.Bold)
                    OutlinedTextField(name, { name = it }, label = { Text("Имя персонажа") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(age, { age = it.filter(Char::isDigit).take(3) }, label = { Text("Возраст (18+)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Divider()
                    Text("Внешность", color = Pink, fontWeight = FontWeight.Bold)
                    CharacterChoice("Оттенок кожи", skin, listOf("Очень светлая", "Светлая", "Светло-смуглая", "Оливковая", "Смуглая", "Тёмная")) { skin = it }
                    CharacterChoice("Цвет волос", hairColor, listOf("Чёрные", "Тёмно-каштановые", "Каштановые", "Русые", "Блонд", "Рыжие", "Седые", "Необычный цвет")) { hairColor = it }
                    OutlinedTextField(hairstyle, { hairstyle = it }, label = { Text("Причёска") }, modifier = Modifier.fillMaxWidth())
                    CharacterChoice("Цвет глаз", eyes, listOf("Голубые", "Серые", "Зелёные", "Карие", "Янтарные", "Разные")) { eyes = it }
                    OutlinedTextField(face, { face = it }, label = { Text("Черты лица") }, modifier = Modifier.fillMaxWidth())
                    Divider()
                    Text("Детальная настройка мышц и пропорций", color = Pink, fontWeight = FontWeight.Bold)
                    Text("Каждая группа регулируется отдельно. 1 — минимальный объём, 10 — выраженный объём.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    Text("Рост: ${height.toInt()} см")
                    Slider(value = height, onValueChange = { height = it }, valueRange = 140f..210f, steps = 69)
                    MuscleSlider("Плечи", shoulders) { shoulders = it }
                    MuscleSlider("Трапеции", traps) { traps = it }
                    MuscleSlider("Дельтовидные мышцы", deltoids) { deltoids = it }
                    MuscleSlider("Грудные мышцы", chest) { chest = it }
                    MuscleSlider("Спина и ширина корпуса", back) { back = it }
                    MuscleSlider("Бицепсы", biceps) { biceps = it }
                    MuscleSlider("Трицепсы", triceps) { triceps = it }
                    MuscleSlider("Предплечья", forearms) { forearms = it }
                    MuscleSlider("Пресс", abs) { abs = it }
                    MuscleSlider("Косые мышцы живота", obliques) { obliques = it }
                    MuscleSlider("Талия", waist) { waist = it }
                    MuscleSlider("Ягодичные мышцы", glutes) { glutes = it }
                    MuscleSlider("Бёдра", thighs) { thighs = it }
                    MuscleSlider("Квадрицепсы", quadriceps) { quadriceps = it }
                    MuscleSlider("Бицепс бедра", hamstrings) { hamstrings = it }
                    MuscleSlider("Икры", calves) { calves = it }
                    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.padding(10.dp)) {
                            Text("Быстрый просмотр пропорций", color = Pink, fontWeight = FontWeight.Bold)
                            BodyPreview(skin, shoulders, traps, deltoids, chest, back, biceps, triceps, forearms, abs, obliques, waist, glutes, thighs, quadriceps, hamstrings, calves)
                            Text("Нажми «Проверить персонажа», чтобы открыть отдельный экран проверки перед сохранением.", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Divider()
                    Text("Одежда и детали", color = Pink, fontWeight = FontWeight.Bold)
                    OutlinedTextField(clothing, { clothing = it }, label = { Text("Одежда и стиль") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(accessories, { accessories = it }, label = { Text("Аксессуары") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(extra, { extra = it }, label = { Text("Особые приметы / дополнительно") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            if (previewMode) TextButton(enabled = name.isNotBlank() && (age.toIntOrNull() ?: 0) >= 18, onClick = { onCreate(Character(name.trim(), age, description)) }) { Text("Всё верно — сохранить") }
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
private fun BodyPreview(skin: String, shoulders: Float, traps: Float, deltoids: Float, chest: Float, back: Float, biceps: Float, triceps: Float, forearms: Float, abs: Float, obliques: Float, waist: Float, glutes: Float, thighs: Float, quadriceps: Float, hamstrings: Float, calves: Float) {
    val bodyColor = when (skin) {
        "Очень светлая" -> Color(0xFFFFDEC9)
        "Светлая" -> Color(0xFFEFC3A5)
        "Светло-смуглая" -> Color(0xFFD9A27D)
        "Оливковая" -> Color(0xFFC28B63)
        "Смуглая" -> Color(0xFF986044)
        else -> Color(0xFF68412F)
    }
    Canvas(Modifier.fillMaxWidth().height(250.dp)) {
        val cx = size.width / 2f
        val u = size.width / 420f
        val top = size.height * 0.06f
        fun factor(v: Float) = 0.72f + v / 10f * 0.56f
        val sh = 40f * u * factor(shoulders)
        val cw = 30f * u * factor(chest)
        val ww = 24f * u * (1.42f - waist / 20f)
        val hw = 28f * u * factor(glutes)
        val aw = 9f * u * factor(biceps)
        val fw = 7f * u * factor(forearms)
        val tw = 12f * u * factor(thighs)
        val kw = 8f * u * factor(calves)
        val head = 18f * u
        drawOval(bodyColor, Offset(cx - head, top), Size(head * 2f, head * 2.2f))
        drawRoundRect(bodyColor, Offset(cx - 8f*u, top + 39f*u), Size(16f*u, 18f*u), CornerRadius(5f*u))
        drawRoundRect(bodyColor, Offset(cx - sh, top + 53f*u), Size(sh*2f, 35f*u), CornerRadius(16f*u))
        drawRoundRect(bodyColor, Offset(cx - cw, top + 65f*u), Size(cw*2f, 45f*u), CornerRadius(14f*u))
        drawRoundRect(bodyColor, Offset(cx - ww, top + 106f*u), Size(ww*2f, 39f*u), CornerRadius(10f*u))
        drawRoundRect(bodyColor, Offset(cx - hw, top + 140f*u), Size(hw*2f, 33f*u), CornerRadius(12f*u))
        listOf(-1f, 1f).forEach { side ->
            drawRoundRect(bodyColor, Offset(cx + side*(sh + 2f*u) - aw/2f, top + 77f*u), Size(aw, 48f*u), CornerRadius(aw))
            drawRoundRect(bodyColor, Offset(cx + side*(sh + 5f*u) - fw/2f, top + 119f*u), Size(fw, 43f*u), CornerRadius(fw))
            drawOval(bodyColor, Offset(cx + side*(sh + 5f*u) - 6f*u, top + 157f*u), Size(12f*u, 15f*u))
            drawRoundRect(bodyColor, Offset(cx + side*13f*u - tw/2f, top + 169f*u), Size(tw, 47f*u), CornerRadius(tw))
            drawRoundRect(bodyColor, Offset(cx + side*13f*u - kw/2f, top + 211f*u), Size(kw, 31f*u), CornerRadius(kw))
        }
        // Visual cues for muscle definition; silhouette remains schematic.
        val detail = Color.Black.copy(alpha = 0.12f + abs / 100f)
        drawLine(detail, Offset(cx, top + 70f*u), Offset(cx, top + 137f*u), strokeWidth = 1.5f*u)
        drawLine(Color.White.copy(alpha = 0.12f + back / 100f), Offset(cx - cw*0.55f, top + 91f*u), Offset(cx + cw*0.55f, top + 91f*u), strokeWidth = 1.5f*u)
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
