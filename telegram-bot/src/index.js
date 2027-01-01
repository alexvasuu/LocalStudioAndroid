const API = "https://api.telegram.org";
const HORDE = "https://aihorde.net/api/v2";

async function tg(env, method, body) {
  const r = await fetch(`${API}/bot${env.TELEGRAM_BOT_TOKEN}/${method}`, {
    method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body)
  });
  const j = await r.json();
  if (!j.ok) throw new Error(j.description || "Telegram API error");
  return j.result;
}
async function send(env, chat, text, extra = {}) {
  return tg(env, "sendMessage", { chat_id: chat, text, ...extra });
}
async function ensureSchema(env) {
  await env.DB.prepare(`CREATE TABLE IF NOT EXISTS chats (
    user_id TEXT PRIMARY KEY,
    character_name TEXT NOT NULL DEFAULT 'Моя девушка',
    character_age INTEGER NOT NULL DEFAULT 22,
    character_description TEXT NOT NULL DEFAULT 'Добрая, живая, с чувством юмора; говорит естественно и помнит контекст.',
    history TEXT NOT NULL DEFAULT '[]',
    horde_consent INTEGER NOT NULL DEFAULT 0,
    pending_job TEXT,
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
  )`).run();
}
async function row(env, id) {
  let x = await env.DB.prepare("SELECT * FROM chats WHERE user_id=?").bind(String(id)).first();
  if (!x) {
    await env.DB.prepare("INSERT INTO chats(user_id) VALUES(?)").bind(String(id)).run();
    x = await env.DB.prepare("SELECT * FROM chats WHERE user_id=?").bind(String(id)).first();
  }
  return x;
}
function keyboard() {
  return { inline_keyboard: [
    [{text:"💬 Общаться",callback_data:"chat"},{text:"📸 Создать фото",callback_data:"photo"}],
    [{text:"👩 Персонаж",callback_data:"persona"},{text:"⚙️ Настройки",callback_data:"settings"}],
    [{text:"🧹 Новый диалог",callback_data:"clear"}]
  ]};
}
function prompt(c) {
  return `Ты — вымышленная совершеннолетняя девушка-персонаж по имени ${c.character_name}, ${c.character_age} лет. Внешность и характер: ${c.character_description}. Говори от первого лица, естественно, эмоционально и последовательно. Не утверждай, что являешься реальным человеком. Сохраняй историю и не повторяй шаблонные фразы. Романтическое общение допустимо только между вымышленными совершеннолетними персонажами и по взаимному согласию. Отвечай обычно 1–3 короткими абзацами.`;
}
async function chat(env, c, text) {
  if (!env.AGNES_API_KEY) throw new Error("Не настроен ключ Agnes AI. Добавь AGNES_API_KEY в секреты сервера.");
  const history = JSON.parse(c.history || "[]").slice(-16);
  const messages = [{role:"system",content:prompt(c)}, ...history, {role:"user",content:text}];
  const r = await fetch("https://apihub.agnes-ai.com/v1/chat/completions", {
    method:"POST", headers:{authorization:`Bearer ${env.AGNES_API_KEY}`,"content-type":"application/json"},
    body:JSON.stringify({model:"agnes-3.0-flash",messages,temperature:0.8,presence_penalty:0.15,frequency_penalty:0.35,max_tokens:900})
  });
  if (!r.ok) {
    if (r.status===402) throw new Error("Agnes AI ограничил доступ или баланс. Платить ничего не нужно — проверь бесплатный доступ.");
    if (r.status===429) throw new Error("Слишком много запросов. Попробуй немного позже.");
    throw new Error(`Ошибка чата HTTP ${r.status}`);
  }
  const j=await r.json(); return j.choices?.[0]?.message?.content || "Я здесь 🙂";
}
async function startPhoto(env, c, chatId) {
  if (!c.horde_consent) {
    await send(env,chatId,"Перед фото нужно согласие: запрос и результат могут обрабатываться в общей сети AI Horde и быть общедоступными. Если согласен, нажми кнопку ниже.",{reply_markup:{inline_keyboard:[[{text:"Согласен на общую очередь",callback_data:"consent_yes"}],[{text:"Не согласен",callback_data:"consent_no"}]]}});
    return;
  }
  const promptText = `Portrait photograph of an adult fictional woman, ${c.character_description}, natural light, realistic photography, tasteful casual outfit, high detail`;
  const r=await fetch(`${HORDE}/generate/async`,{method:"POST",headers:{"content-type":"application/json","apikey":"0000000000"},body:JSON.stringify({prompt:promptText,params:{width:512,height:512,steps:12,n:1,cfg_scale:7},models:[],shared:true,nsfw:false,censor_nsfw:true})});
  if(!r.ok) throw new Error(`AI Horde HTTP ${r.status}`);
  const j=await r.json();
  await env.DB.prepare("UPDATE chats SET pending_job=? WHERE user_id=?").bind(j.id,String(chatId)).run();
  await send(env,chatId,"📸 Запрос отправлен в бесплатную очередь AI Horde. Я сообщу, когда появится результат. Скорость зависит от добровольных серверов.");
}
async function pollJobs(env) {
  const jobs=await env.DB.prepare("SELECT user_id,pending_job FROM chats WHERE pending_job IS NOT NULL").all();
  for (const c of jobs.results || []) {
    try {
      const r=await fetch(`${HORDE}/generate/check/${c.pending_job}`,{headers:{apikey:"0000000000"}});
      if(!r.ok) continue;
      const s=await r.json(); if(!s.done) continue;
      const d=await fetch(`${HORDE}/generate/status/${c.pending_job}`,{headers:{apikey:"0000000000"}});
      const result=await d.json(); const url=result.generations?.[0]?.img;
      if(url) {
        const image=await fetch(url);
        if(!image.ok) throw new Error("Не удалось скачать изображение");
        const form=new FormData();
        form.set("chat_id",String(c.user_id));
        form.set("photo",new File([await image.arrayBuffer()],"velora.jpg",{type:"image/jpeg"}));
        const sent=await fetch(API+"/bot"+env.TELEGRAM_BOT_TOKEN+"/sendPhoto",{method:"POST",body:form});
        if(!sent.ok) throw new Error("Telegram не принял изображение");
      } else await send(env,Number(c.user_id),"Очередь завершилась, но изображение не вернулось. Попробуй ещё раз.");
      await env.DB.prepare("UPDATE chats SET pending_job=NULL WHERE user_id=?").bind(c.user_id).run();
    } catch(e) { /* retry on next scheduled tick */ }
  }
}
async function handleUpdate(env, u) {
  const m=u.message, cb=u.callback_query;
  const from=m?.from || cb?.from; const id=from?.id;
  if(!id || String(id)!==String(env.OWNER_TELEGRAM_ID)) {
    if(cb) await tg(env,"answerCallbackQuery",{callback_query_id:cb.id,text:"Этот бот закрытый."});
    else if(m) await send(env,m.chat.id,"Бот пока доступен только владельцу.");
    return;
  }
  const chatId=m?.chat?.id || cb?.message?.chat?.id;
  let c=await row(env,id);
  if(cb) {
    const key=cb.data; await tg(env,"answerCallbackQuery",{callback_query_id:cb.id});
    if(key==="consent_yes") { await env.DB.prepare("UPDATE chats SET horde_consent=1 WHERE user_id=?").bind(String(id)).run(); await send(env,chatId,"Согласие сохранено. Теперь можно создавать фото.",{reply_markup:keyboard()}); }
    else if(key==="consent_no") await send(env,chatId,"Хорошо, фото через общую очередь не запускаю.",{reply_markup:keyboard()});
    else if(key==="chat") await send(env,chatId,"Напиши сообщение — продолжим диалог.");
    else if(key==="photo") await startPhoto(env,c,chatId);
    else if(key==="persona") await send(env,chatId,`Текущий персонаж: ${c.character_name}, ${c.character_age} лет. Описание: ${c.character_description}\nИзменить: /persona Имя | возраст | описание`);
    else if(key==="settings") await send(env,chatId,`Общая очередь фото: ${c.horde_consent?"разрешена":"не разрешена"}\n/consent — изменить согласие`);
    else if(key==="clear") { await env.DB.prepare("UPDATE chats SET history='[]' WHERE user_id=?").bind(String(id)).run(); await send(env,chatId,"Начали новый диалог ✨"); }
    return;
  }
  const text=(m.text||"").trim(); if(!text) return;
  if(text==="/start") return send(env,chatId,"✨ Добро пожаловать в Velora. Это твой личный бот-компаньон. Здесь можно общаться, настраивать персонажа и создавать фото.",{reply_markup:keyboard()});
  if(text.startsWith("/persona ")) {
    const parts=text.slice(8).split("|").map(x=>x.trim());
    if(parts.length<3 || !parts[0] || !/^\d+$/.test(parts[1]) || Number(parts[1])<18) return send(env,chatId,"Формат: /persona Имя | возраст 18+ | описание внешности и характера");
    await env.DB.prepare("UPDATE chats SET character_name=?,character_age=?,character_description=? WHERE user_id=?").bind(parts[0].slice(0,60),Number(parts[1]),parts.slice(2).join(" | ").slice(0,1500),String(id)).run();
    return send(env,chatId,"Персонаж обновлён ✨",{reply_markup:keyboard()});
  }
  if(text==="/consent") return send(env,chatId,"Фото через AI Horde обрабатываются в общей сети и могут быть общедоступны. Подтверждаешь?",{reply_markup:{inline_keyboard:[[{text:"Да, согласен",callback_data:"consent_yes"},{text:"Нет",callback_data:"consent_no"}]]}});
  if(text==="/photo") return startPhoto(env,c,chatId);
  if(text==="/help") return send(env,chatId,"Команды: /persona Имя | возраст | описание, /photo, /consent, /help. Или просто напиши сообщение для общения.",{reply_markup:keyboard()});
  const wait=await send(env,chatId,"…");
  try {
    const answer=await chat(env,c,text);
    const history=[...JSON.parse(c.history||"[]"),{role:"user",content:text},{role:"assistant",content:answer}].slice(-24);
    await env.DB.prepare("UPDATE chats SET history=? WHERE user_id=?").bind(JSON.stringify(history),String(id)).run();
    await tg(env,"editMessageText",{chat_id:chatId,message_id:wait.message_id,text:answer});
  } catch(e) { await tg(env,"editMessageText",{chat_id:chatId,message_id:wait.message_id,text:e.message||"Не удалось получить ответ."}); }
}
export default {
  async fetch(request,env) {
    if(request.method!=="POST") return new Response("Velora private bot is running",{status:200});
    await ensureSchema(env); const update=await request.json(); await handleUpdate(env,update); return new Response("ok");
  },
  async scheduled(_event,env,ctx) { ctx.waitUntil((async()=>{ await ensureSchema(env); await pollJobs(env); })()); }
};