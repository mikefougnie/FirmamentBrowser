-- ============================================================
-- setup.sql: creates the forum's tables.
--
-- In Firmament this runs automatically when you create the
-- project from the template. On a real host, paste it into
-- phpMyAdmin's SQL tab (or SQL Editor) once.
-- ============================================================

-- ------------------------------------------------------------
-- USERS: one row per account.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS users (
    id         INT AUTO_INCREMENT PRIMARY KEY,   -- unique number for each user, made by MySQL
    username   VARCHAR(50)  NOT NULL UNIQUE,     -- UNIQUE: no two users can share a name
    password   VARCHAR(255) NOT NULL,            -- a HASH of the password, never the password itself
    bio        TEXT,                             -- optional "about me" text (NULL until set)
    joined_at  DATETIME DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- ------------------------------------------------------------
-- POSTS: one row per forum thread.
-- user_id links to users.id; that link is a FOREIGN KEY.
-- ON DELETE CASCADE: deleting a user deletes their posts too.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS posts (
    id          INT AUTO_INCREMENT PRIMARY KEY,
    user_id     INT          NOT NULL,
    title       VARCHAR(200) NOT NULL,
    body        TEXT         NOT NULL,
    created_at  DATETIME DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME NULL,                   -- set when the post is edited
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- ------------------------------------------------------------
-- COMMENTS: one row per reply, belonging to a post and a user.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS comments (
    id          INT AUTO_INCREMENT PRIMARY KEY,
    post_id     INT  NOT NULL,
    user_id     INT  NOT NULL,
    body        TEXT NOT NULL,
    created_at  DATETIME DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (post_id) REFERENCES posts(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Note: MySQL automatically adds an INDEX for each FOREIGN KEY column,
-- which keeps "find the comments for post X" fast even with many rows.
