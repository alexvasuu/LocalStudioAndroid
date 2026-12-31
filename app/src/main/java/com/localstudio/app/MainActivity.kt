package com.localstudio.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

private val Ink = Color(0xFF171522)
private val Panel = Color(0xFF242131)
private val Accent = Color(0xFFB69CFF)
private val Muted = Color(0xFFAAA5BA)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("local_studio", MODE_PRIVATE)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Ink, surface = Panel, onBackground = Color.White, onSurface = Color.White)) {
                StudioApp(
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
                    }
                )
            }
        }
    }
}

private data class Character(val name: String, val age: String, val look: String)

@Composable
private fun StudioApp(loadCharacters: () -> List<Character>, saveCharacters: (List<Character>) -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    var characters by remember { mutableStateOf(loadCharacters()) }
    var showCreate by remember { mutableStateOf(false) }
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
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(22.dp))
            Text("LOCAL STUDIO", color = Accent, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Text(listOf("Твоя творческая студия", "Мои персонажи", "Галерея", "Настройки")[tab], style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(18.dp))
            when (tab) {
                0 -> StudioScreen(onCreate = { showCreate = true }, characterCount = characters.size)
                1 -> CharactersScreen(characters, onCreate = { showCreate = true })
                2 -> EmptyState("Галерея пока пуста", "Здесь будут храниться созданные изображения. Генератор ещё не подключён.")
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
}

@Composable
private fun StudioScreen(onCreate: () -> Unit, characterCount: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.padding(20.dp)) {
                Text("Создавай собственные образы", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("Сохраняй вымышленных совершеннолетних персонажей и собирай для них описания внешности и стиля.", color = Muted)
                Spacer(Modifier.height(18.dp))
                Button(onClick = onCreate, modifier = Modifier.fillMaxWidth()) { Text("＋  Создать персонажа") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard("Персонажи", characterCount.toString(), Modifier.weight(1f))
            StatCard("Генератор", "Не подключён", Modifier.weight(1f))
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp)) {
                Text("Следующий этап", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("Подключение локальной модели генерации изображений. Сейчас это оболочка и менеджер персонажей, а не AI-генератор.", color = Muted)
            }
        }
    }
}

@Composable
private fun StatCard(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(title, color = Muted)
            Spacer(Modifier.height(8.dp))
            Text(value, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun CharactersScreen(characters: List<Character>, onCreate: () -> Unit) {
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
                Text("Персонажи сохраняются локально на устройстве. Сервер и аккаунт не требуются.", color = Muted)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(18.dp)) {
                Text("Версия", fontWeight = FontWeight.Bold)
                Text("Local Studio 0.1.0 • Android 8.0+", color = Muted)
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
private fun CreateCharacterDialog(onDismiss: () -> Unit, onCreate: (Character) -> Unit) {
    var name by remember { mutableStateOf("") }
    var age by remember { mutableStateOf("25") }
    var look by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новый персонаж") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Имя персонажа") }, singleLine = true)
                OutlinedTextField(age, { age = it.filter(Char::isDigit).take(3) }, label = { Text("Возраст (18+)") }, singleLine = true)
                OutlinedTextField(look, { look = it }, label = { Text("Внешность и стиль") }, minLines = 2)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && (age.toIntOrNull() ?: 0) >= 18, onClick = {
                onCreate(Character(name.trim(), age, look.trim().ifBlank { "Описание не добавлено" }))
            }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}
