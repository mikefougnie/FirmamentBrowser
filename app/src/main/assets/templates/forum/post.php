<?php
// ============================================================
// post.php?id=N: one post, its comments, and a reply box.
// ============================================================
require 'db.php';
require 'auth.php';

$post_id = (int)($_GET['id'] ?? 0);

// ---- Adding a comment (POST) -------------------------------
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    require_login();
    check_csrf();
    $body = trim($_POST['body'] ?? '');
    if ($body !== '') {
        db_query($conn, "INSERT INTO comments (post_id, user_id, body) VALUES (?, ?, ?)",
            "iis", [$post_id, current_user_id(), $body]);
    }
    // "Post/Redirect/Get": redirect after a POST so refreshing the
    // page doesn't submit the comment twice. #comments jumps down.
    header("Location: post.php?id=$post_id#comments");
    exit;
}

// ---- Load the post with its author -------------------------
$post = mysqli_fetch_assoc(db_query($conn,
    "SELECT p.*, u.username FROM posts p JOIN users u ON u.id = p.user_id WHERE p.id = ?",
    "i", [$post_id]));

if (!$post) {
    http_response_code(404);
    $page_title = 'Not found';
    require 'header.php';
    echo '<h1>Post not found</h1><p><a href="index.php">Back to the forum</a></p>';
    require 'footer.php';
    exit;
}

// ---- Load the comments, oldest first ------------------------
$comments = db_query($conn,
    "SELECT c.body, c.created_at, u.id AS author_id, u.username
       FROM comments c JOIN users u ON u.id = c.user_id
      WHERE c.post_id = ?
      ORDER BY c.created_at, c.id",
    "i", [$post_id]);

$is_author = is_logged_in() && current_user_id() == $post['user_id'];

$page_title = $post['title'];
require 'header.php';
?>
<article class="card">
    <h1><?= h($post['title']) ?></h1>
    <p class="muted">
        by <a href="profile.php?id=<?= (int)$post['user_id'] ?>"><?= h($post['username']) ?></a>
        · <?= h($post['created_at']) ?>
        <?php if ($post['updated_at']): ?>· edited <?= h($post['updated_at']) ?><?php endif; ?>
    </p>
    <?php // nl2br turns line breaks into <br> AFTER escaping, so it's still safe ?>
    <div class="body"><?= nl2br(h($post['body'])) ?></div>

    <?php if ($is_author): ?>
    <div class="actions">
        <a href="edit_post.php?id=<?= $post_id ?>">Edit</a>
        <form method="post" action="delete_post.php" onsubmit="return confirm('Delete this post and its comments?')">
            <?= csrf_field() ?>
            <input type="hidden" name="id" value="<?= $post_id ?>">
            <button class="danger">Delete</button>
        </form>
    </div>
    <?php endif; ?>
</article>

<h2 id="comments"><?= mysqli_num_rows($comments) ?> comment<?= mysqli_num_rows($comments) == 1 ? '' : 's' ?></h2>

<?php while ($c = mysqli_fetch_assoc($comments)): ?>
    <div class="comment">
        <p class="muted"><a href="profile.php?id=<?= (int)$c['author_id'] ?>"><?= h($c['username']) ?></a> · <?= h($c['created_at']) ?></p>
        <div><?= nl2br(h($c['body'])) ?></div>
    </div>
<?php endwhile; ?>

<?php if (is_logged_in()): ?>
    <form method="post" class="card">
        <?= csrf_field() ?>
        <label>Add a comment <textarea name="body" rows="3" required></textarea></label>
        <button>Post comment</button>
    </form>
<?php else: ?>
    <p><a href="login.php?next=<?= urlencode("post.php?id=$post_id") ?>">Log in</a> to comment.</p>
<?php endif; ?>

<?php require 'footer.php'; ?>
