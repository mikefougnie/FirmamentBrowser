<?php
// ============================================================
// login.php: check a username + password, start a session.
// ============================================================
require 'db.php';
require 'auth.php';

$error = '';
// Where to go after logging in (only allow local pages, to avoid
// being used to bounce people to other sites).
$next = $_GET['next'] ?? $_POST['next'] ?? 'index.php';
if (!preg_match('/^[A-Za-z0-9_\/.?=&%-]*$/', $next) || str_contains($next, '//')) $next = 'index.php';

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    check_csrf();
    $result = db_query($conn, "SELECT id, username, password FROM users WHERE username = ?", "s", [trim($_POST['username'] ?? '')]);
    $user = mysqli_fetch_assoc($result);   // null if no such user

    // password_verify() compares the typed password with the stored hash.
    if ($user && password_verify($_POST['password'] ?? '', $user['password'])) {
        session_regenerate_id(true);
        $_SESSION['user_id']  = (int)$user['id'];
        $_SESSION['username'] = $user['username'];
        header('Location: ' . $next);
        exit;
    }
    // Same message either way, so nobody can test which usernames exist.
    $error = 'Wrong username or password.';
}

$page_title = 'Log in';
require 'header.php';
?>
<h1>Log in</h1>
<?php if ($error): ?><p class="error"><?= h($error) ?></p><?php endif; ?>
<form method="post" class="card">
    <?= csrf_field() ?>
    <input type="hidden" name="next" value="<?= h($next) ?>">
    <label>Username <input name="username" required autocomplete="username"></label>
    <label>Password <input type="password" name="password" required autocomplete="current-password"></label>
    <button>Log in</button>
</form>
<p>New here? <a href="register.php">Create an account</a></p>
<?php require 'footer.php'; ?>
