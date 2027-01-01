package com.localstudio.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.io.OutputStreamWriter
import java.util.concurrent.atomic.AtomicBoolean

class VerolaBotService : Service() {
    private val running = AtomicBoolean(false)
    @Volatile private var worker: Thread? = null
    private val prefs by lazy { getSharedPreferences("local_studio", MODE_PRIVATE) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            running.set(false)
            worker?.interrupt()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val channel = "verola_bot"
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel(channel, "Verola — Telegram", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = PendingIntent.getService(this, 7, Intent(this, VerolaBotService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification: Notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, channel).setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("Verola подключена к Telegram")
                .setContentText("Бот отвечает, пока эта служба включена")
                .addAction(Notification.Action.Builder(null, "Остановить", stopIntent).build()).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("Verola подключена к Telegram").setContentText("Бот работает").build()
        }
        startForeground(701, notification)
        if (running.compareAndSet(false, true)) {
            worker = Thread { pollTelegram() }.also { it.name = "VerolaTelegramPolling"; it.start() }
        }
        return START_STICKY
    }

    private fun pollTelegram() {
        val token = prefs.getString("verola_telegram_token", "").orEmpty()
        val owner = prefs.getString("verola_owner_id", "").orEmpty()
        if (token.isBlank() || owner.isBlank()) {
            running.set(false); stopSelf(); return
        }
        try { request(token, "POST", "deleteWebhook", JSONObject().put("drop_pending_updates", false)) } catch (_: Exception) {}
        var offset = prefs.getLong("verola_update_offset", 0L)
        while (running.get() && !Thread.currentThread().isInterrupted) {
            try {
                val updates = request(token, "GET", "getUpdates?timeout=25&allowed_updates=%5B%22message%22%5D&offset=$offset", null)
                    .optJSONArray("result") ?: JSONArray()
                for (i in 0 until updates.length()) {
                    if (!running.get()) break
                    val update = updates.optJSONObject(i) ?: continue
                    offset = update.optLong("update_id", offset) + 1
                    prefs.edit().putLong("verola_update_offset", offset).apply()
                    val msg = update.optJSONObject("message") ?: continue
                    val chat = msg.optJSONObject("chat") ?: continue
                    val from = msg.optJSONObject("from") ?: continue
                    val chatId = chat.optLong("id")
                    if (from.optLong("id").toString() != owner) {
                        send(token, chatId, "Этот бот закрытый. Доступ разрешён только владельцу.")
                        continue
                    }
                    val text = msg.optString("text", "").trim()
                    if (text.isBlank()) { send(token, chatId, "Пока я принимаю только текстовые сообщения."); continue }
                    when {
                        text == "/start" || text == "/help" ->
                            send(token, chatId, "Привет! Я Verola, локальный Telegram-бот внутри Velora. Напиши мне сообщение — отвечу через Agnes AI. Команды: /help, /reset.")
                        text == "/reset" -> {
                            prefs.edit().remove("verola_history").apply()
                            send(token, chatId, "История диалога очищена.")
                        }
                        text.startsWith("/persona") ->
                            send(token, chatId, "Профили персонажей пока не подключены к Telegram-версии. Обычный диалог уже работает.")
                        else -> send(token, chatId, askAgnes(text))
                    }
                }
            } catch (e: Exception) {
                if (running.get()) try { Thread.sleep(4000) } catch (_: InterruptedException) { break }
            }
        }
        running.set(false)
        stopSelf()
    }

    private fun askAgnes(userText: String): String {
        val key = prefs.getString("agnes_api_key", "").orEmpty()
        if (key.isBlank()) return "Добавь ключ Agnes AI в настройках Velora, затем перезапусти Verola."
        val history = try { JSONArray(prefs.getString("verola_history", "[]")) } catch (_: Exception) { JSONArray() }
        history.put(JSONObject().put("role", "user").put("content", userText))
        while (history.length() > 16) history.remove(0)
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content",
            "Ты Verola — дружелюбный русскоязычный ИИ-компаньон. Отвечай естественно и полезно."))
        for (i in 0 until history.length()) messages.put(history.getJSONObject(i))
        val body = JSONObject().put("model", "agnes-3.0-flash").put("messages", messages).put("temperature", 0.8)
        val result = requestUrl("https://apihub.agnes-ai.com/v1/chat/completions", "POST", body,
            mapOf("Authorization" to "Bearer $key"))
        val answer = result.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?.optString("content").orEmpty().ifBlank { "Не удалось получить ответ от ИИ." }
        history.put(JSONObject().put("role", "assistant").put("content", answer))
        while (history.length() > 16) history.remove(0)
        prefs.edit().putString("verola_history", history.toString()).apply()
        return answer
    }

    private fun send(token: String, chatId: Long, text: String) {
        val safe = if (text.length > 3900) text.take(3900) + "…" else text
        request(token, "POST", "sendMessage", JSONObject().put("chat_id", chatId).put("text", safe))
    }

    private fun request(token: String, method: String, path: String, body: JSONObject?): JSONObject =
        requestUrl("https://api.telegram.org/bot$token/$path", method, body)

    private fun requestUrl(url: String, method: String, body: JSONObject?, headers: Map<String, String> = emptyMap()): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 20000
            connection.readTimeout = 45000
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
            if (body != null) {
                connection.doOutput = true
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(response)
            if (code !in 200..299 || !json.optBoolean("ok", true)) throw IllegalStateException(json.optString("description", "HTTP $code"))
            return json
        } finally { connection.disconnect() }
    }

    override fun onDestroy() {
        running.set(false)
        worker?.interrupt()
        prefs.edit().putBoolean("verola_running", false).apply()
        super.onDestroy()
    }

    companion object { const val ACTION_STOP = "com.localstudio.app.VEROLA_STOP" }
}
