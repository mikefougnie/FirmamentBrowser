<?php
// ============================================================
// index.php: one page that shows a form, saves what's sent
// (PHP + SQL), and lists the saved messages.
//   style.css → how it looks     script.js → live checks in the browser
// ============================================================
require __DIR__ . '/config.php';

// Turn database mistakes into clear errors while you learn.
mysqli_report(MYSQLI_REPORT_ERROR | MYSQLI_REPORT_STRICT);
$conn = mysqli_connect($DB_HOST, $DB_USER, $DB_PASS, $DB_NAME, $DB_PORT);
mysqli_set_charset($conn, 'utf8mb4');

// h(): make text safe to print inside HTML (stops <script> injection).
function h($s) { return htmlspecialchars((string)$s, ENT_QUOTES, 'UTF-8'); }

$errors = [];
$form = ['name' => '', 'email' => '', 'message' => ''];

// ---- 1. Was the form submitted? ----------------------------
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    // trim() removes spaces at the ends.
    $form['name']    = trim($_POST['name'] ?? '');
    $form['email']   = trim($_POST['email'] ?? '');
    $form['message'] = trim($_POST['message'] ?? '');

    // ---- 2. Check it on the SERVER (script.js checks too, but
    //         anyone can switch JavaScript off, so never rely on it).
    if ($form['name'] === '')                                   $errors['name'] = 'Please enter your name.';
    if (!filter_var($form['email'], FILTER_VALIDATE_EMAIL))      $errors['email'] = 'That email doesn\'t look right.';
    if ($form['message'] === '')                                $errors['message'] = 'Please write a message.';
    if (mb_strlen($form['message']) > 500)                      $errors['message'] = 'Keep it under 500 characters.';

    // ---- 3. Save it with a PREPARED STATEMENT --------------
    // The ? placeholders keep the values separate from the SQL,
    // so nothing a visitor types can change the query.
    if (!$errors) {
        $stmt = mysqli_prepare($conn, 'INSERT INTO messages (name, email, message) VALUES (?, ?, ?)');
        mysqli_stmt_bind_param($stmt, 'sss', $form['name'], $form['email'], $form['message']);
        mysqli_stmt_execute($stmt);

        // Redirect after saving, so refreshing doesn't send it twice.
        header('Location: ?sent=1');
        exit;
    }
}

// ---- 4. Read the newest messages ---------------------------
$messages = mysqli_query($conn, 'SELECT name, message, created_at FROM messages ORDER BY id DESC LIMIT 20');
$count    = mysqli_fetch_row(mysqli_query($conn, 'SELECT COUNT(*) FROM messages'))[0];
?>
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <title>Message board</title>
    <link rel="stylesheet" href="style.css">
</head>
<body>
<main>
    <h1>Message board</h1>
    <p class="muted">A tiny PHP + MySQL + JavaScript + CSS sample. Open the files and change things!</p>

    <?php if (isset($_GET['sent'])): ?>
        <p class="notice">Thanks, your message was saved.</p>
    <?php endif; ?>

    <!-- novalidate: we do our own checks in script.js so you can see how. -->
    <form method="post" id="message-form" novalidate>
        <label>Name
            <input name="name" value="<?= h($form['name']) ?>" maxlength="80">
            <small class="error" data-for="name"><?= h($errors['name'] ?? '') ?></small>
        </label>
        <label>Email
            <input name="email" type="email" value="<?= h($form['email']) ?>" maxlength="120">
            <small class="error" data-for="email"><?= h($errors['email'] ?? '') ?></small>
        </label>
        <label>Message
            <textarea name="message" rows="4" maxlength="500"><?= h($form['message']) ?></textarea>
            <small class="counter"><span id="chars">0</span> / 500</small>
            <small class="error" data-for="message"><?= h($errors['message'] ?? '') ?></small>
        </label>
        <button type="submit">Send</button>
    </form>

    <h2><?= (int)$count ?> message<?= $count == 1 ? '' : 's' ?></h2>
    <?php while ($m = mysqli_fetch_assoc($messages)): ?>
        <article class="card">
            <strong><?= h($m['name']) ?></strong>
            <span class="muted"><?= h($m['created_at']) ?></span>
            <p><?= nl2br(h($m['message'])) ?></p>
        </article>
    <?php endwhile; ?>
</main>
<script src="script.js"></script>
</body>
</html>
