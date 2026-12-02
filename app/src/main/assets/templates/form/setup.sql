-- ============================================================
-- setup.sql: the one table this sample needs.
-- (Firmament runs this for you when it creates the project.)
-- ============================================================
CREATE TABLE IF NOT EXISTS messages (
    id          INT AUTO_INCREMENT PRIMARY KEY,   -- MySQL numbers each row for us
    name        VARCHAR(80)  NOT NULL,
    email       VARCHAR(120) NOT NULL,
    message     VARCHAR(500) NOT NULL,
    created_at  DATETIME DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- One example row so the list isn't empty the first time.
INSERT INTO messages (name, email, message) VALUES
    ('Firmament', 'hello@example.com', 'Welcome! Fill in the form to add your own message.');
