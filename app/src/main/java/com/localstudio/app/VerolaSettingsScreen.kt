package com.localstudio.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color

@Composable
internal fun VerolaSettingsScreen(context: Context) {
    val prefs = remember { context.getSharedPreferences("local_studio", Context.MODE_PRIVATE) }
    var token by remember { mutableStateOf(prefs.getString("verola_telegram_token", "").orEmpty()) }
    var owner by remember { mutableStateOf(prefs.getString("verola_owner_id", "").orEmpty()) }
    var webAppUrl by remember { mutableStateOf(prefs.getString("verola_webapp_url", "").orEmpty()) }
    var running by remember { mutableStateOf(prefs.getBoolean("verola_running", false)) }
    var status by remember { mutableStateOf("Токен и Telegram ID сохраняются только на этом телефоне.") }
    val startBot = {
        prefs.edit().putString("verola_telegram_token", token.trim())
            .putString("verola_owner_id", owner.trim())
            .putString("verola_webapp_url", webAppUrl.trim()).apply()
        ContextCompat.startForegroundService(context, Intent(context, VerolaBotService::class.java))
        prefs.edit().putBoolean("verola_running", true).apply()
        running = true
        status = "Запуск… Открой Telegram и отправь боту /start."
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startBot() else status = "Разреши уведомления, чтобы Android мог показывать работу фоновой службы."
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF211A2D)), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Verola · Telegram-бот", style = MaterialTheme.typography.titleLarge, color = Color.White)
                Text("Бот работает прямо с телефона через Telegram Long Polling. Для Mini App нужен опубликованный HTTPS-адрес; запросы из окна будут передаваться боту, а ответы приходить в чат Telegram.", color = Color(0xFFB8ADC5))
                OutlinedTextField(token, { token = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Токен от BotFather") }, visualTransformation = PasswordVisualTransformation())
                OutlinedTextField(owner, { owner = it.filter(Char::isDigit) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Твой Telegram ID (цифры)") })
                OutlinedTextField(webAppUrl, { webAppUrl = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("HTTPS-адрес Mini App (когда будет опубликован)") })
                Text("Для ответов ИИ используется ключ Agnes AI, уже сохранённый в настройках Velora.", color = Color(0xFFB8ADC5), style = MaterialTheme.typography.bodySmall)
                Text(status, color = Color(0xFFD49AFF), style = MaterialTheme.typography.bodySmall)
                if (!running) Button(onClick = {
                    if (token.isBlank() || owner.isBlank()) status = "Заполни токен и Telegram ID."
                    else if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else startBot()
                }, modifier = Modifier.fillMaxWidth()) { Text("Запустить Verola") }
                else Button(onClick = {
                    context.stopService(Intent(context, VerolaBotService::class.java))
                    prefs.edit().putBoolean("verola_running", false).apply()
                    running = false
                    status = "Бот остановлен."
                }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8A456E))) { Text("Остановить бота") }
                Text("Важно: телефон должен иметь интернет. Энергосбережение может приостанавливать фоновую работу. Ключ Agnes AI нужен для ИИ-ответов; бесплатность и лимиты зависят от самого провайдера.", color = Color(0xFFB8ADC5), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
