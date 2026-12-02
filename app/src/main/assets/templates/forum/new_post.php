<?php
// ============================================================
// new_post.php: write a new post (logged-in users only).
// ============================================================
require 'db.php';
require 'auth.php';
require_login();

$error = '';
$title = $body = '';

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    check_csrf();
    $title = trim($_POST['title'] ?? '');
    $body  = trim($_POST['body'] ?? '');
    if ($title === '' || $body === '') {
        $error = 'Both a title and some text are needed.';
    } elseif (mb_strlen($title) > 200) {
        $error = 'Titles can be at most 200 characters.';
    } else {
        db_query($conn, "INSERT INTO posts (user_id, title, body) VALUES (?, ?, ?)",
            "iss", [current_user_id(), $title, $body]);
        header('Location: post.php?id=' . mysqli_insert_id($conn));
        exit;
    }
}

$page_title = 'New post';
require 'header.php';
?>
<h1>New post</h1>
<?php if ($error): ?><p class="error"><?= h($error) ?></p><?php endif; ?>
<form method="post" class="card">
    <?= csrf_field() ?>
    <label>Title <input name="title" value="<?= h($title) ?>" maxlength="200" required></label>
    <label>Text <textarea name="body" rows="8" required><?= h($body) ?></textarea></label>
    <button>Publish</button>
</form>
<?php require 'footer.php'; ?>
