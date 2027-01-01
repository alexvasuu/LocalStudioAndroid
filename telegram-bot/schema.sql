CREATE TABLE IF NOT EXISTS chats (
  user_id TEXT PRIMARY KEY,
  character_name TEXT NOT NULL DEFAULT 'Моя девушка',
  character_age INTEGER NOT NULL DEFAULT 22,
  character_description TEXT NOT NULL DEFAULT 'Добрая, живая, с чувством юмора; говорит естественно и помнит контекст.',
  history TEXT NOT NULL DEFAULT '[]',
  horde_consent INTEGER NOT NULL DEFAULT 0,
  pending_job TEXT,
  created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);