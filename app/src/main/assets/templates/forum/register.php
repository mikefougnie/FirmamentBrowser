<?php
// ============================================================
// register.php: create an account.
// The same file shows the form (GET) and handles it (POST).
// ============================================================
require 'db.php';
require 'auth.php';

$error = '';
$username = '';

if ($_SERVER['REQUEST_METHOD'] === 'POST') {          // the form was submitted
    check_csrf();
    $username = trim($_POST['username'] ?? '');
    $password = $_POST['password'] ?? '';

    // ---- Validate: never trust what the browser sends --------
    if (!preg_match('/^[A-Za-z0-9_]{3,30}$/', $username)) {
        $error = 'Username: 3–30 letters, numbers or _.';
    } elseif (strlen($password) < 8) {
        $error = 'Password must be at least 8 characters.';
    } else {
        // Is the name taken? (SELECT … WHERE with a placeholder)
        $taken = db_query($conn, "SELECT id FROM users WHERE username = ?", "s", [$username]);
        if (mysqli_num_rows($taken) > 0) {
            $error = 'That username is taken.';
        } else {
            // password_hash() turns the password into a one-way scramble.
            // Even we can't read it back, but password_verify() can check it.
            $hash = password_hash($password, PASSWORD_DEFAULT);
            db_query($conn, "INSERT INTO users (username, password) VALUES (?, ?)", "ss", [$username, $hash]);

            // Log them straight in. mysqli_insert_id() = the id MySQL just made.
            session_regenerate_id(true);     // new session id on login (stops "session fixation")
            $_SESSION['user_id']  = mysqli_insert_id($conn);
            $_SESSION['username'] = $username;
            header('Location: index.php');
            exit;
        }
    }
}

$page_title = 'Sign up';
require 'header.php';
?>
<h1>Create an account</h1>
<?php if ($error): ?><p class="error"><?= h($error) ?></p><?php endif; ?>
<form method="post" class="card">
    <?= csrf_field() ?>
    <label>Username <input name="username" value="<?= h($username) ?>" required autocomplete="username"></label>
    <label>Password <input type="password" name="password" required minlength="8" autocomplete="new-password"></label>
    <button>Sign up</button>
</form>
<p>Already have an account? <a href="login.php">Log in</a></p>
<?php require 'footer.php'; ?>
