<?php
// ============================================================
// profile.php?id=N: a user's page, their posts, and (if it's
// you) a box to edit your bio.
// ============================================================
require 'db.php';
require 'auth.php';

$profile_id = (int)($_GET['id'] ?? current_user_id() ?? 0);
$user = mysqli_fetch_assoc(db_query($conn, "SELECT id, username, bio, joined_at FROM users WHERE id = ?", "i", [$profile_id]));

if (!$user) {
    http_response_code(404);
    die('No such user. <a href="index.php">Back</a>');
}

$is_own = is_logged_in() && current_user_id() == $user['id'];
$saved = false;

// ---- Saving the bio (only allowed on your own profile) ------
if ($_SERVER['REQUEST_METHOD'] === 'POST' && $is_own) {
    check_csrf();
    $bio = trim($_POST['bio'] ?? '');
    db_query($conn, "UPDATE users SET bio = ? WHERE id = ?", "si", [$bio, current_user_id()]);
    $user['bio'] = $bio;
    $saved = true;
}

// ---- Their posts, newest first, with comment counts ---------
$posts = db_query($conn,
    "SELECT p.id, p.title, p.created_at, COUNT(c.id) AS comment_count
       FROM posts p LEFT JOIN comments c ON c.post_id = p.id
      WHERE p.user_id = ?
      GROUP BY p.id
      ORDER BY p.created_at DESC",
    "i", [$profile_id]);

$page_title = $user['username'];
require 'header.php';
?>
<h1><?= h($user['username']) ?></h1>
<p class="muted">Member since <?= h($user['joined_at']) ?></p>

<h2>About</h2>
<?php if ($user['bio']): ?>
    <div class="card"><?= nl2br(h($user['bio'])) ?></div>
<?php else: ?>
    <p class="muted">No bio yet.</p>
<?php endif; ?>

<?php if ($is_own): ?>
    <?php if ($saved): ?><p class="ok">Saved.</p><?php endif; ?>
    <form method="post" class="card">
        <?= csrf_field() ?>
        <label>Edit your bio <textarea name="bio" rows="4"><?= h($user['bio'] ?? '') ?></textarea></label>
        <button>Save bio</button>
    </form>
<?php endif; ?>

<h2>Posts</h2>
<?php if (mysqli_num_rows($posts) === 0): ?>
    <p class="muted">No posts yet.</p>
<?php else: ?>
    <ul>
    <?php while ($p = mysqli_fetch_assoc($posts)): ?>
        <li><a href="post.php?id=<?= (int)$p['id'] ?>"><?= h($p['title']) ?></a>
            <span class="muted">· <?= h($p['created_at']) ?> · <?= (int)$p['comment_count'] ?> comments</span></li>
    <?php endwhile; ?>
    </ul>
<?php endif; ?>

<?php require 'footer.php'; ?>
