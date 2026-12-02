<?php
// ============================================================
// delete_post.php: remove your own post (POST only).
// Deleting with a plain link (GET) is dangerous: browsers and
// link previews can "visit" links on their own. So: POST + token.
// ============================================================
require 'db.php';
require 'auth.php';
require_login();

if ($_SERVER['REQUEST_METHOD'] !== 'POST') { header('Location: index.php'); exit; }
check_csrf();

// DELETE … WHERE id AND user_id: only your own post can match.
// Its comments go too, thanks to ON DELETE CASCADE in setup.sql.
db_query($conn, "DELETE FROM posts WHERE id = ? AND user_id = ?", "ii", [(int)($_POST['id'] ?? 0), current_user_id()]);

header('Location: index.php');
exit;
