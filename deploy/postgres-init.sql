-- Выполняется при первом старте пустого тома PostgreSQL (docker-entrypoint-initdb.d).
-- Две независимые базы (architecture.md, §2): shop — истина по балансам магазина,
-- operator — истина по операциям мока оператора. Владелец — учётная запись из POSTGRES_USER.
CREATE DATABASE shop;
CREATE DATABASE operator;
