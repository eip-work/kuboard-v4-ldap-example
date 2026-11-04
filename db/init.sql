-- Kuboard database bootstrap.
-- Mounted at /docker-entrypoint-initdb.d/init.sql; the MariaDB entrypoint only
-- runs this on an empty data directory (i.e. the first `docker compose up`).
CREATE DATABASE IF NOT EXISTS kuboard DEFAULT CHARACTER SET = 'utf8mb4' DEFAULT COLLATE = 'utf8mb4_unicode_ci';
CREATE USER IF NOT EXISTS 'kuboard'@'%' IDENTIFIED BY 'kuboardpwd';
GRANT ALL PRIVILEGES ON kuboard.* TO 'kuboard'@'%';
FLUSH PRIVILEGES;