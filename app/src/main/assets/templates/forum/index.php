<?php
// ============================================================
// index.php: the home page. Lists posts, newest first,
// with each author's name and how many comments it has.
// ============================================================
require 'db.php';
require 'auth.php';

// ---- Pagination: which page are we on? ---------------------
// $_GET holds values from the URL, e.g. index.php?page=2
// (int) turns anything weird into a number (bad input → 0).
$page   = max(1, (int)($_GET['page'] ?? 1));
$offset = ($page - 1) * $POSTS_PER_PAGE;

// ---- The main query ----------------------------------------
// JOIN  users: fetch the author's name in the same query.
// LEFT JOIN comments + COUNT + GROUP BY: count comments per post.
//   (LEFT means "keep posts that have zero comments".)
// LIMIT/OFFSET: just one page of results.
$posts = db_query($conn,
    "SELECT p.id, p.title, p.created_at, u.id AS author_id, u.username,
            COUNT(c.id) AS comment_count
       FROM posts p
       JOIN users u        ON u.id = p.user_id
       LEFT JOIN comments c ON c.post_id = p.id
      GROUP BY p.id
      ORDER BY p.created_at DESC, p.id DESC
      LIMIT ? OFFSET ?",
    "ii", [$POSTS_PER_PAGE, $offset]);

// Total number of posts, to know how many pages there are.
$total = (int)mysqli_fetch_row(db_query($conn, "SELECT COUNT(*) FROM posts"))[0];
$pages = max(1, (int)ceil($total / $POSTS_PER_PAGE));

$page_title = 'Home';
require 'header.php';
?>
<h1>Latest posts</h1>

<?php if (mysqli_num_rows($posts) === 0): ?>
    <p class="muted">No posts yet. <?= is_logged_in() ? '<a href="new_post.php">Write the first one!</a>' : '<a href="register.php">Sign up</a> to write the first one.' ?></p>
<?php endif; ?>

<?php // mysqli_fetch_assoc() gives one row at a time as an array like ['title' => '…'] ?>
<?php while ($p = mysqli_fetch_assoc($posts)): ?>
    <article class="card">
        <h2><a href="post.php?id=<?= (int)$p['id'] ?>"><?= h($p['title']) ?></a></h2>
        <p class="muted">
            by <a href="profile.php?id=<?= (int)$p['author_id'] ?>"><?= h($p['username']) ?></a>
            · <?= h($p['created_at']) ?>
            · <?= (int)$p['comment_count'] ?> comment<?= $p['comment_count'] == 1 ? '' : 's' ?>
        </p>
    </article>
<?php endwhile; ?>

<?php if ($pages > 1): ?>
<nav class="pager">
    <?php if ($page > 1): ?><a href="?page=<?= $page - 1 ?>">‹ Newer</a><?php endif; ?>
    <span>Page <?= $page ?> of <?= $pages ?></span>
    <?php if ($page < $pages): ?><a href="?page=<?= $page + 1 ?>">Older ›</a><?php endif; ?>
</nav>
<?php endif; ?>

<?php require 'footer.php'; ?>
