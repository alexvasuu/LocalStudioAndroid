package com.localstudio.app

import android.app.*
import android.content.Intent
import android.os.Build
import android.os.IBinder
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.io.OutputStreamWriter
import java.util.concurrent.atomic.AtomicBoolean

class VerolaBotService : Service() {
    private val active = AtomicBoolean(false)
    @Volatile private var poller: Thread? = null
    private val prefs by lazy { getSharedPreferences("local_studio", MODE_PRIVATE) }
    private val channel = "verola_bot"
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            active.set(false); poller?.interrupt(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(channel, "Verola Telegram", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 7, Intent(this, VerolaBotService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val nb = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel)
            else @Suppress("DEPRECATION") Notification.Builder(this)
        startForeground(701, nb.setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("Verola · Telegram")
            .setContentText("Подключение к Telegram…").setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Остановить", stop).build()).build())
        if (active.compareAndSet(false, true)) poller = Thread({ runBot() }, "VerolaPolling").also { it.start() }
        return START_NOT_STICKY
    }

    private fun notifyStatus(text: String) {
        val nb = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel)
            else @Suppress("DEPRECATION") Notification.Builder(this)
        getSystemService(NotificationManager::class.java).notify(701,
            nb.setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("Verola · Telegram")
                .setContentText(text).setOngoing(true).build())
    }

    private fun runBot() {
        val token = prefs.getString("verola_telegram_token", "").orEmpty().trim()
        val owner = prefs.getString("verola_owner_id", "").orEmpty().trim()
        try {
            require(token.isNotBlank() && owner.isNotBlank()) { "В настройках не заполнены токен или Telegram ID." }
            val me = telegram(token, "GET", "getMe", null).getJSONObject("result")
            val botName = me.optString("username", "bot")
            telegram(token, "POST", "deleteWebhook", JSONObject().put("drop_pending_updates", false))
            val webAppUrl = prefs.getString("verola_webapp_url", "").orEmpty().trim()
            if (webAppUrl.startsWith("https://")) {
                telegram(token, "POST", "setChatMenuButton", JSONObject()
                    .put("menu_button", JSONObject().put("type", "web_app").put("text", "Открыть Verola")
                        .put("web_app", JSONObject().put("url", webAppUrl))))
            }
            prefs.edit().putBoolean("verola_running", true).apply()
            notifyStatus("@$botName подключена · жду сообщения")
            var offset = prefs.getLong("verola_update_offset", 0L)
            while (active.get() && !Thread.currentThread().isInterrupted) {
                try {
                    val updates = telegram(token, "GET",
                        "getUpdates?timeout=25&offset=$offset&allowed_updates=%5B%22message%22%5D", null)
                        .optJSONArray("result") ?: JSONArray()
                    for (i in 0 until updates.length()) {
                        if (!active.get()) break
                        val u = updates.getJSONObject(i)
                        offset = u.optLong("update_id", offset - 1) + 1
                        // Save the offset before any early-continue path, so malformed or
                        // unauthorized updates are not processed repeatedly after reconnect.
                        prefs.edit().putLong("verola_update_offset", offset).apply()
                        val msg = u.optJSONObject("message") ?: continue
                        val from = msg.optJSONObject("from") ?: continue
                        val chatId = msg.optJSONObject("chat")?.optLong("id") ?: continue
                        if (from.optLong("id").toString() != owner) {
                            send(token, chatId, "Этот бот закрытый. Доступ разрешён только владельцу.")
                            continue
                        }
                        val webData = msg.optJSONObject("web_app_data")?.optString("data", "").orEmpty()
                        val incoming = if (webData.isNotBlank()) {
                            try { JSONObject(webData).optString("text", "").trim() } catch (_: Exception) { webData.trim() }
                        } else msg.optString("text", "").trim()
                        val reply = when {
                            incoming.isBlank() -> "Пока я принимаю текстовые сообщения."
                            incoming == "/start" || incoming == "/help" -> {
                                val url = prefs.getString("verola_webapp_url", "").orEmpty().trim()
                                val greeting = "Привет! Я Verola 💜 Напиши мне сообщение — отвечу через Agnes AI.\\nКоманды: /help, /status, /reset."
                                if (url.startsWith("https://")) sendWithWebApp(token, chatId,
                                    "Привет! Я Verola 💜 Открой приложение кнопкой ниже или напиши мне здесь.", url)
                                else send(token, chatId, greeting)
                                continue
                            }
                            incoming == "/status" -> "Я подключена к Telegram. ИИ-ключ " +
                                (if (prefs.getString("agnes_api_key", "").isNullOrBlank()) "не задан" else "сохранён") + "."
                            incoming == "/reset" -> { prefs.edit().remove("verola_history").apply(); "История диалога очищена." }
                            incoming.startsWith("/") -> "Неизвестная команда. Напиши /help."
                            else -> try { askAgnes(incoming) } catch (e: Exception) {
                                "Не удалось получить ответ ИИ: " + (e.message?.take(180) ?: "ошибка сервиса") + ". Проверь ключ Agnes AI."
                            }
                        }
                        send(token, chatId, reply)
                        prefs.edit().putLong("verola_update_offset", offset).apply()
                    }
                } catch (e: InterruptedException) { break }
                catch (e: Exception) {
                    if (active.get()) {
                        notifyStatus("Ошибка связи, повторное подключение…")
                        try { Thread.sleep(5000) } catch (_: InterruptedException) { break }
                    }
                }
            }
        } catch (e: Exception) {
            notifyStatus("Не подключена: " + (e.message?.take(120) ?: "проверь настройки"))
        } finally {
            active.set(false); prefs.edit().putBoolean("verola_running", false).apply()
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        }
    }

    private fun askAgnes(text: String): String {
        val key = prefs.getString("agnes_api_key", "").orEmpty().trim()
        require(key.isNotBlank()) { "добавь ключ Agnes AI в настройках Velora" }
        val history = try { JSONArray(prefs.getString("verola_history", "[]")) } catch (_: Exception) { JSONArray() }
        val messages = JSONArray().put(JSONObject().put("role", "system")
            .put("content", "Ты Verola — дружелюбный русскоязычный ИИ-компаньон. Отвечай естественно, тепло и по существу."))
        for (i in 0 until history.length()) messages.put(history.getJSONObject(i))
        messages.put(JSONObject().put("role", "user").put("content", text))
        val result = call("https://apihub.agnes-ai.com/v1/chat/completions", "POST",
            JSONObject().put("model", "agnes-3.0-flash").put("messages", messages).put("temperature", 0.8),
            mapOf("Authorization" to "Bearer " + key))
        val answer = result.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?.optString("content").orEmpty().trim()
        require(answer.isNotBlank()) { "Agnes AI вернул пустой ответ" }
        history.put(JSONObject().put("role", "user").put("content", text))
        history.put(JSONObject().put("role", "assistant").put("content", answer))
        while (history.length() > 16) history.remove(0)
        prefs.edit().putString("verola_history", history.toString()).apply()
        return answer
    }

    private fun sendWithWebApp(token: String, chatId: Long, text: String, url: String) {
        // Inline Web App buttons provide Telegram initData; reply-keyboard Web App buttons do not.
        val button = JSONObject().put("text", "Открыть Verola")
            .put("web_app", JSONObject().put("url", url))
        val row = JSONArray().put(button)
        val markup = JSONObject().put("inline_keyboard", JSONArray().put(row))
        telegram(token, "POST", "sendMessage", JSONObject().put("chat_id", chatId)
            .put("text", text).put("reply_markup", markup))
    }
    private fun send(token: String, chatId: Long, text: String) {
        telegram(token, "POST", "sendMessage", JSONObject().put("chat_id", chatId)
            .put("text", if (text.length > 3900) text.take(3900) + "…" else text))
    }
    private fun telegram(token: String, method: String, path: String, body: JSONObject?) =
        call("https://api.telegram.org/bot" + token + "/" + path, method, body)
    private fun call(url: String, method: String, body: JSONObject?, headers: Map<String, String> = emptyMap()): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method; c.connectTimeout = 15000; c.readTimeout = 40000
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                OutputStreamWriter(c.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = JSONObject(raw)
            check(code in 200..299 && json.optBoolean("ok", true)) {
                json.optString("description", "HTTP " + code)
            }
            return json
        } finally { c.disconnect() }
    }
    override fun onDestroy() {
        active.set(false); poller?.interrupt()
        prefs.edit().putBoolean("verola_running", false).apply()
        super.onDestroy()
    }
    companion object { const val ACTION_STOP = "com.localstudio.app.VEROLA_STOP" }
}
