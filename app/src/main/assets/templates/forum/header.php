<?php
// ============================================================
// header.php: top of every page (included, not visited).
// Set $page_title before including it.
// ============================================================
?>
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <title><?= h($page_title ?? $SITE_NAME) ?> · <?= h($SITE_NAME) ?></title>
    <link rel="stylesheet" href="style.css">
</head>
<body>
<header>
    <a class="brand" href="index.php"><?= h($SITE_NAME) ?></a>
    <nav>
        <?php if (is_logged_in()): ?>
            <a href="new_post.php">+ New post</a>
            <a href="profile.php?id=<?= (int)current_user_id() ?>"><?= h(current_username()) ?></a>
            <a href="logout.php">Log out</a>
        <?php else: ?>
            <a href="login.php">Log in</a>
            <a href="register.php">Sign up</a>
        <?php endif; ?>
    </nav>
</header>
<main>
