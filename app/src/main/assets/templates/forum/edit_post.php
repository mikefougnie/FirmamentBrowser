<?php
// ============================================================
// edit_post.php?id=N: change your own post.
//
// Two different checks happen here:
//  - AUTHENTICATION: are you logged in?        (require_login)
//  - AUTHORIZATION:  is this post YOURS?       (the user_id check)
// Forgetting the second one is a classic security bug.
// ============================================================
require 'db.php';
require 'auth.php';
require_login();

$post_id = (int)($_GET['id'] ?? $_POST['id'] ?? 0);
$post = mysqli_fetch_assoc(db_query($conn, "SELECT * FROM posts WHERE id = ?", "i", [$post_id]));

if (!$post || $post['user_id'] != current_user_id()) {
    http_response_code(403);
    die('You can only edit your own posts. <a href="index.php">Back</a>');
}

$error = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    check_csrf();
    $title = trim($_POST['title'] ?? '');
    $body  = trim($_POST['body'] ?? '');
    if ($title === '' || $body === '') {
        $error = 'Both a title and some text are needed.';
    } else {
        // UPDATE … WHERE: without the WHERE, EVERY post would change!
        // We also match user_id, so even a crafted request can't edit others' posts.
        db_query($conn, "UPDATE posts SET title = ?, body = ?, updated_at = NOW() WHERE id = ? AND user_id = ?",
            "ssii", [$title, $body, $post_id, current_user_id()]);
        header("Location: post.php?id=$post_id");
        exit;
    }
    $post['title'] = $title; $post['body'] = $body;   // keep what they typed
}

$page_title = 'Edit post';
require 'header.php';
?>
<h1>Edit post</h1>
<?php if ($error): ?><p class="error"><?= h($error) ?></p><?php endif; ?>
<form method="post" class="card">
    <?= csrf_field() ?>
    <input type="hidden" name="id" value="<?= $post_id ?>">
    <label>Title <input name="title" value="<?= h($post['title']) ?>" maxlength="200" required></label>
    <label>Text <textarea name="body" rows="8" required><?= h($post['body']) ?></textarea></label>
    <button>Save changes</button> <a href="post.php?id=<?= $post_id ?>">Cancel</a>
</form>
<?php require 'footer.php'; ?>
