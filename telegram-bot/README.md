# Velora — личный Telegram-бот

Приватный бот с allowlist по Telegram user ID, диалогом с персонажем, настройкой персонажа и фото через бесплатную очередь AI Horde.

## Ограничения и приватность
- Бот отвечает только Telegram ID из `OWNER_TELEGRAM_ID`.
- Для текстового общения требуется ключ Agnes AI с доступным бесплатным тарифом. Платный тариф не предполагается; бесплатный доступ и квоты провайдера не гарантируются.
- Фото используют общую добровольную сеть AI Horde. Запросы и изображения могут быть общедоступны; бот спрашивает отдельное согласие до первой отправки.
- Очередь AI Horde может быть долгой или недоступной.
- Персонажи должны быть вымышленными и совершеннолетними.
- D1-таблица создаётся автоматически при первом обращении к Worker.

## Развёртывание без API-токена GitHub Actions
1. В Cloudflare открой **Workers & Pages → Create application → Connect to Git**.
2. Подключи GitHub и выбери репозиторий `alexvasuu/LocalStudioAndroid`, ветку `telegram-private-bot`.
3. Укажи Root directory: `telegram-bot`; Build command: `npm install`; Deploy command: `npx wrangler deploy`. **Не добавляй `cd telegram-bot &&` к этим командам.** Если в логе появляется `/bin/sh: cd: can't cd to telegram-bot`, это означает, что Cloudflare уже выполняет команды внутри `telegram-bot`: просто убери `cd telegram-bot &&` из обоих полей. Cloudflare Workers Builds может автоматически создать собственный токен развёртывания — вручную создавать API Token не нужно.
4. После первого развёртывания открой Worker **verola-bot → Settings → Variables and Secrets** и добавь секреты:
   - `TELEGRAM_BOT_TOKEN` — токен от @BotFather;
   - `OWNER_TELEGRAM_ID` — твой числовой Telegram ID;
   - `AGNES_API_KEY` — ключ Agnes AI (если бесплатный доступ доступен).
5. Проверь, что D1 binding `DB` привязан к базе `verola-db` (ID уже указан в `wrangler.toml`).
6. Скопируй URL Worker и установи Telegram webhook, открыв в браузере адрес:
   `https://api.telegram.org/bot<TELEGRAM_BOT_TOKEN>/setWebhook?url=<WORKER_URL>`
   Подставь свои значения, не отправляй токен в чат и не публикуй ссылку.
7. Напиши боту `/start`.

## Автоматические обновления
После подключения Git Cloudflare будет собирать и развёртывать изменения из ветки `telegram-private-bot`. GitHub Actions с Cloudflare API-токеном больше не нужен.

## Локальный запуск
`cd telegram-bot && npm install && npx wrangler dev`

Не коммить токены или ключи в Git.
