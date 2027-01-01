import { readFile, writeFile, rename } from "node:fs/promises";

const envText = await readFile(new URL("./.env", import.meta.url), "utf8").catch(() => "");
for (const line of envText.split(/\\r?\\n/)) {
  const match = line.match(/^\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(.*?)\\s*$/);
  if (!match || match[1] in process.env) continue;
  let value = match[2];
  if ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith("'") && value.endsWith("'"))) value = value.slice(1, -1);
  process.env[match[1]] = value;
}

const API = "https://api.telegram.org";
const HORDE = "https://aihorde.net/api/v2";
const TOKEN = process.env.TELEGRAM_BOT_TOKEN;
const OWNER = process.env.OWNER_TELEGRAM_ID;
const AGNES_KEY = process.env.AGNES_API_KEY;
const STATE_FILE = new URL("./data.json", import.meta.url);

if (!TOKEN || !OWNER) {
  console.error("Заполни TELEGRAM_BOT_TOKEN и OWNER_TELEGRAM_ID в файле .env.");
  process.exit(1);
}

async function loadState() {
  try { return JSON.parse(await readFile(STATE_FILE, "utf8")); }
  catch { return { users: {}, offset: 0 }; }
}
let state = await loadState();
let saving = Promise.resolve();
function save() {
  saving = saving.then(async () => {
    const tmp = new URL("./data.json.tmp", import.meta.url);
    await writeFile(tmp, JSON.stringify(state, null, 2), "utf8");
    await rename(tmp, STATE_FILE);
  });
  return saving;
}
function getUser(id) {
  const key = String(id);
  if (!state.users[key]) state.users[key] = {
    character_name: "Моя девушка",
    character_age: 22,
    character_description: "Добрая, живая, с чувством юмора; говорит естественно и помнит контекст.",
    history: [],
    horde_consent: false,
    pending_job: null
  };
  return state.users[key];
}
async function tg(method, body) {
  const r = await fetch(`${API}/bot${TOKEN}/${method}`, {
    method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body)
  });
  const j = await r.json();
  if (!j.ok) throw new Error(j.description || `Telegram API ${method} failed`);
  return j.result;
}
const send = (chatId, text, extra = {}) => tg("sendMessage", { chat_id: chatId, text, ...extra });
const keyboard = () => ({ inline_keyboard: [
  [{text:"💬 Общаться",callback_data:"chat"},{text:"📸 Создать фото",callback_data:"photo"}],
  [{text:"👩 Персонаж",callback_data:"persona"},{text:"⚙️ Настройки",callback_data:"settings"}],
  [{text:"🧹 Новый диалог",callback_data:"clear"}]
]});
function systemPrompt(c) {
  return `Ты — вымышленная совершеннолетняя девушка-персонаж по имени ${c.character_name}, ${c.character_age} лет. Внешность и характер: ${c.character_description}. Говори от первого лица, естественно, эмоционально и последовательно. Не утверждай, что являешься реальным человеком. Сохраняй историю и не повторяй шаблонные фразы. Романтическое общение допустимо только между вымышленными совершеннолетними персонажами и по взаимному согласию. Отвечай обычно 1–3 короткими абзацами.`;
}
async function chat(c, userText) {
  if (!AGNES_KEY) throw new Error("Не задан AGNES_API_KEY в .env. Для общения нужен доступный ключ Agnes AI; бесплатная квота провайдера не гарантируется.");
  const messages = [{ role: "system", content: systemPrompt(c) }, ...c.history.slice(-16), { role: "user", content: userText }];
  const r = await fetch("https://apihub.agnes-ai.com/v1/chat/completions", {
    method: "POST",
    headers: { authorization: `Bearer ${AGNES_KEY}`, "content-type": "application/json" },
    body: JSON.stringify({ model: "agnes-3.0-flash", messages, temperature: 0.8, presence_penalty: 0.15, frequency_penalty: 0.35, max_tokens: 900 })
  });
  if (!r.ok) {
    if (r.status === 402) throw new Error("Agnes AI отклонил запрос: бесплатный доступ недоступен или исчерпан. Ничего автоматически не оплачивается.");
    if (r.status === 429) throw new Error("Слишком много запросов. Попробуй немного позже.");
    throw new Error(`Ошибка Agnes AI HTTP ${r.status}`);
  }
  const j = await r.json();
  return j.choices?.[0]?.message?.content || "Я здесь 🙂";
}
async function startPhoto(c, chatId) {
  if (!c.horde_consent) {
    return send(chatId, "Перед фото нужно согласие: запрос и результат могут обрабатываться в общей сети AI Horde и быть общедоступными. Если согласен, нажми кнопку ниже.", {
      reply_markup: { inline_keyboard: [[{text:"Согласен на общую очередь",callback_data:"consent_yes"}],[{text:"Не согласен",callback_data:"consent_no"}]] }
    });
  }
  if (c.pending_job) return send(chatId, "Предыдущий запрос ещё обрабатывается. Дождёмся его результата 🙂");
  const prompt = `Portrait photograph of an adult fictional woman, ${c.character_description}, natural light, realistic photography, tasteful outfit, high detail`;
  const r = await fetch(`${HORDE}/generate/async`, {
    method: "POST", headers: { "content-type": "application/json", apikey: "0000000000" },
    body: JSON.stringify({ prompt, params: { width: 512, height: 512, steps: 12, n: 1, cfg_scale: 7 }, models: [], shared: true, nsfw: false, censor_nsfw: true })
  });
  if (!r.ok) throw new Error(`AI Horde HTTP ${r.status}`);
  const j = await r.json();
  c.pending_job = j.id;
  await save();
  await send(chatId, "📸 Запрос отправлен в бесплатную общую очередь AI Horde. Я проверю результат, пока программа запущена. Скорость зависит от добровольных серверов.");
}
async function pollPhotoJobs() {
  for (const [userId, c] of Object.entries(state.users)) {
    if (!c.pending_job) continue;
    try {
      const id = c.pending_job;
      const check = await fetch(`${HORDE}/generate/check/${id}`, { headers: { apikey: "0000000000" } });
      if (!check.ok || !(await check.json()).done) continue;
      const status = await fetch(`${HORDE}/generate/status/${id}`, { headers: { apikey: "0000000000" } });
      if (!status.ok) continue;
      const result = await status.json();
      const url = result.generations?.[0]?.img;
      if (url) await tg("sendPhoto", { chat_id: Number(userId), photo: url, caption: "Готово ✨" });
      else await send(Number(userId), "Очередь завершилась, но изображение не вернулось. Попробуй ещё раз.");
      c.pending_job = null;
      await save();
    } catch (e) { console.error("Ошибка проверки фото:", e.message); }
  }
}
async function handleUpdate(u) {
  const m = u.message;
  const cb = u.callback_query;
  const from = m?.from || cb?.from;
  if (!from) return;
  if (String(from.id) !== String(OWNER)) {
    if (cb) await tg("answerCallbackQuery", { callback_query_id: cb.id, text: "Этот бот закрытый." });
    else if (m) await send(m.chat.id, "Бот пока доступен только владельцу.");
    return;
  }
  const chatId = m?.chat?.id || cb?.message?.chat?.id;
  const c = getUser(from.id);
  if (cb) {
    await tg("answerCallbackQuery", { callback_query_id: cb.id });
    switch (cb.data) {
      case "consent_yes": c.horde_consent = true; await save(); return send(chatId, "Согласие сохранено. Теперь можно создавать фото.", { reply_markup: keyboard() });
      case "consent_no": return send(chatId, "Хорошо, фото через общую очередь не запускаю.", { reply_markup: keyboard() });
      case "chat": return send(chatId, "Напиши сообщение — продолжим диалог.");
      case "photo": return startPhoto(c, chatId);
      case "persona": return send(chatId, `Текущий персонаж: ${c.character_name}, ${c.character_age} лет. Описание: ${c.character_description}\nИзменить: /persona Имя | возраст | описание`);
      case "settings": return send(chatId, `Общая очередь фото: ${c.horde_consent ? "разрешена" : "не разрешена"}\n/consent — изменить согласие`);
      case "clear": c.history = []; await save(); return send(chatId, "Начали новый диалог ✨");
    }
    return;
  }
  const text = (m.text || "").trim();
  if (!text) return;
  if (text === "/start") return send(chatId, "✨ Добро пожаловать в Verola. Это твой личный бот-компаньон. Здесь можно общаться, настраивать персонажа и создавать фото.", { reply_markup: keyboard() });
  if (text.startsWith("/persona ")) {
    const parts = text.slice(8).split("|").map(x => x.trim());
    if (parts.length < 3 || !parts[0] || !/^\d+$/.test(parts[1]) || Number(parts[1]) < 18) return send(chatId, "Формат: /persona Имя | возраст 18+ | описание внешности и характера");
    c.character_name = parts[0].slice(0, 60);
    c.character_age = Number(parts[1]);
    c.character_description = parts.slice(2).join(" | ").slice(0, 1500);
    await save();
    return send(chatId, "Персонаж обновлён ✨", { reply_markup: keyboard() });
  }
  if (text === "/consent") return send(chatId, "Фото через AI Horde обрабатываются в общей сети и могут быть общедоступны. Подтверждаешь?", { reply_markup: { inline_keyboard: [[{text:"Да, согласен",callback_data:"consent_yes"},{text:"Нет",callback_data:"consent_no"}]] } });
  if (text === "/photo") return startPhoto(c, chatId);
  if (text === "/help") return send(chatId, "Команды: /persona Имя | возраст | описание, /photo, /consent, /help. Или просто напиши сообщение для общения.", { reply_markup: keyboard() });
  const wait = await send(chatId, "…");
  try {
    const answer = await chat(c, text);
    c.history = [...c.history, { role: "user", content: text }, { role: "assistant", content: answer }].slice(-24);
    await save();
    await tg("editMessageText", { chat_id: chatId, message_id: wait.message_id, text: answer });
  } catch (e) {
    await tg("editMessageText", { chat_id: chatId, message_id: wait.message_id, text: e.message || "Не удалось получить ответ." });
  }
}

console.log("Verola запускается. Остановка: Ctrl+C.");
await tg("deleteWebhook", { drop_pending_updates: false });
console.log("Telegram подключён. Бот принимает сообщения; окно терминала должно оставаться открытым.");
let lastPhotoPoll = 0;
while (true) {
  try {
    const updates = await tg("getUpdates", { offset: state.offset, timeout: 30, allowed_updates: ["message", "callback_query"] });
    for (const update of updates) {
      state.offset = update.update_id + 1;
      await save();
      try { await handleUpdate(update); }
      catch (e) { console.error("Ошибка обработки сообщения:", e.message); }
    }
  } catch (e) {
    console.error("Связь с Telegram временно потеряна:", e.message);
    await new Promise(resolve => setTimeout(resolve, 4000));
  }
  if (Date.now() - lastPhotoPoll > 15000) {
    lastPhotoPoll = Date.now();
    await pollPhotoJobs();
  }
}
