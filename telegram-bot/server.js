import http from "node:http";
import { createHmac, timingSafeEqual } from "node:crypto";

const PORT = Number(process.env.PORT || 3000);
const OWNER_ID = String(process.env.OWNER_TELEGRAM_ID || "");
const BOT_TOKEN = process.env.TELEGRAM_BOT_TOKEN || "";
const AGNES_KEY = process.env.AGNES_API_KEY || "";
const ALLOWED_ORIGIN = "https://alexvasuu.github.io";
const MAX_BODY = 64 * 1024;
const rate = new Map();

function json(res, status, value, origin) {
  res.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
    "access-control-allow-origin": origin === ALLOWED_ORIGIN ? ALLOWED_ORIGIN : "null",
    "vary": "Origin"
  });
  res.end(JSON.stringify(value));
}
function verifyInitData(initData) {
  if (!BOT_TOKEN || !OWNER_ID || !initData) return null;
  const params = new URLSearchParams(initData);
  const hash = params.get("hash");
  const authDate = Number(params.get("auth_date") || 0);
  if (!hash || !/^([a-f0-9]{64})$/i.test(hash)) return null;
  const nowSeconds = Math.floor(Date.now() / 1000);\n  if (!authDate || authDate > nowSeconds + 30 || nowSeconds - authDate > 86400) return null;
  params.delete("hash");
  params.delete("signature");
  const checkString = [...params.entries()].sort(([a], [b]) => a.localeCompare(b)).map(([k, v]) => `${k}=${v}`).join("\n");
  const secret = createHmac("sha256", BOT_TOKEN).update("WebAppData").digest();
  const expected = createHmac("sha256", secret).update(checkString).digest("hex");
  const a = Buffer.from(expected, "hex"), b = Buffer.from(hash, "hex");
  if (a.length !== b.length || !timingSafeEqual(a, b)) return null;
  let user;
  try { user = JSON.parse(params.get("user") || "null"); } catch { return null; }
  if (!user?.id || String(user.id) !== OWNER_ID) return null;
  return user;
}
function readBody(req) {
  return new Promise((resolve, reject) => {
    let data = "";
    req.on("data", chunk => {
      data += chunk;
      if (Buffer.byteLength(data) > MAX_BODY) {
        reject(new Error("Слишком большой запрос"));
        req.destroy();
      }
    });
    req.on("end", () => {
      try { resolve(JSON.parse(data || "{}")); } catch { reject(new Error("Некорректный JSON")); }
    });
    req.on("error", reject);
  });
}
function systemPrompt() {
  return "Ты — Verola, личный AI-собеседник пользователя. Говори по-русски естественно, тепло и с характером, помни контекст переданной истории. Не утверждай, что являешься реальным человеком. Если пользователь просит создать персонажа, он должен быть вымышленным совершеннолетним человеком. Отвечай обычно 1–3 короткими абзацами.";
}
async function handle(req, res) {
  const origin = req.headers.origin || "";
  if (req.method === "OPTIONS") {
    res.writeHead(204, {
      "access-control-allow-origin": origin === ALLOWED_ORIGIN ? ALLOWED_ORIGIN : "null",
      "access-control-allow-methods": "POST, OPTIONS",
      "access-control-allow-headers": "content-type",
      "access-control-max-age": "600",
      "vary": "Origin"
    });
    return res.end();
  }
  const url = new URL(req.url, "http://localhost");
  if (req.method === "GET" && url.pathname === "/health") {
    return json(res, 200, { ok: true, service: "verola-miniapp-api" }, origin);
  }
  if (req.method !== "POST" || url.pathname !== "/api/chat") {
    return json(res, 404, { error: "Not found" }, origin);
  }
  if (origin !== ALLOWED_ORIGIN) return json(res, 403, { error: "Недопустимый источник запроса." }, origin);
  let body;
  try { body = await readBody(req); } catch (e) { return json(res, 400, { error: e.message }, origin); }
  const user = verifyInitData(body.initData);
  if (!user) return json(res, 401, { error: "Не удалось подтвердить Telegram. Закрой Mini App и открой его заново из бота." }, origin);
  if (!AGNES_KEY) return json(res, 503, { error: "На сервере не настроен ключ Agnes AI." }, origin);
  const now = Date.now();
  const previous = rate.get(String(user.id)) || [];
  const recent = previous.filter(t => now - t < 60000);
  if (recent.length >= 15) return json(res, 429, { error: "Слишком много сообщений подряд. Подожди минуту." }, origin);
  recent.push(now); rate.set(String(user.id), recent);
  const messages = Array.isArray(body.messages) ? body.messages.slice(-16) : [];
  const safe = messages.filter(m => ["user", "assistant"].includes(m?.role) && typeof m?.content === "string")
    .map(m => ({ role: m.role, content: m.content.slice(0, 3500) }));
  if (!safe.length || safe[safe.length - 1].role !== "user") {
    return json(res, 400, { error: "Пустое сообщение." }, origin);
  }
  try {
    const response = await fetch("https://apihub.agnes-ai.com/v1/chat/completions", {
      method: "POST",
      headers: { authorization: `Bearer ${AGNES_KEY}`, "content-type": "application/json" },
      body: JSON.stringify({
        model: "agnes-3.0-flash",
        messages: [{ role: "system", content: systemPrompt() }, ...safe],
        temperature: 0.8, presence_penalty: 0.15, frequency_penalty: 0.35, max_tokens: 900
      }),
      signal: AbortSignal.timeout(45000)
    });
    if (response.status === 402) return json(res, 402, { error: "Agnes AI отклонил запрос: бесплатный доступ недоступен или исчерпан. Автоматической оплаты нет." }, origin);
    if (response.status === 429) return json(res, 429, { error: "Agnes AI временно ограничил частоту запросов. Попробуй позже." }, origin);
    if (!response.ok) return json(res, 502, { error: `Ошибка Agnes AI HTTP ${response.status}` }, origin);
    const data = await response.json();
    const answer = data.choices?.[0]?.message?.content;
    if (typeof answer !== "string" || !answer.trim()) throw new Error("Пустой ответ Agnes AI");
    return json(res, 200, { reply: answer }, origin);
  } catch (e) {
    return json(res, 502, { error: e.name === "TimeoutError" ? "Agnes AI отвечает слишком долго. Попробуй ещё раз." : "Не удалось получить ответ от Agnes AI." }, origin);
  }
}
http.createServer((req, res) => { handle(req, res).catch(() => json(res, 500, { error: "Внутренняя ошибка сервера." }, req.headers.origin || "")); })
  .listen(PORT, "0.0.0.0", () => console.log(`Verola Mini App API listening on ${PORT}`));
