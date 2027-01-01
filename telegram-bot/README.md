# Velora — личный Telegram-бот

Приватный бот с allowlist по Telegram user ID, диалогом с персонажем, настройкой персонажа и фото через бесплатную очередь AI Horde.

## Важные ограничения и приватность
- Бот отвечает только Telegram ID из `OWNER_TELEGRAM_ID`.
- Для текстового общения требуется собственный ключ Agnes AI с доступным бесплатным тарифом. Платные тарифы не включаются и не предполагаются.
- Фото используют общую добровольную сеть AI Horde. Запросы и изображения могут быть общедоступны. Бот спрашивает отдельное согласие до первой отправки.
- Очередь AI Horde может быть долгой или недоступной; бот не может ускорить добровольных работников.
- Персонажи должны быть вымышленными и совершеннолетними.
- Telegram Bot API принимает фото как multipart или URL; перед публичным развёртыванием проверить доставку фото через sendPhoto. Этот MVP пока сохраняет архитектуру polling задач, но требует интеграционного теста доставки бинарного изображения.

## Настройка
1. Создать бота через @BotFather и сохранить токен.
2. Создать Cloudflare Worker и D1 database (бесплатные лимиты Cloudflare могут меняться).
3. Выполнить `wrangler d1 execute velora-private --remote --file=telegram-bot/schema.sql`.
4. В `wrangler.toml` заменить `database_id` на ID D1.
5. Добавить секреты Worker: `TELEGRAM_BOT_TOKEN`, `OWNER_TELEGRAM_ID`, `AGNES_API_KEY`.
6. Развернуть Worker и установить webhook: `https://api.telegram.org/bot<TOKEN>/setWebhook?url=<WORKER_URL>`.

## Запуск локально
`cd telegram-bot && npm install && npx wrangler dev`

Не коммить токены или ключи в Git.
