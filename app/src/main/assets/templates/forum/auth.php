<?php
// ============================================================
// auth.php: sessions, login checks, safe output, form tokens.
// ============================================================

// A SESSION remembers who you are between page loads. PHP sets
// a cookie with a random ID, and keeps $_SESSION on the server.
if (session_status() === PHP_SESSION_NONE) {
    session_start();
}

// h(): escape text before printing it into HTML.
// Without this, a user could post "<script>…</script>" and it
// would RUN in everyone's browser (called "XSS").
function h($text) {
    return htmlspecialchars((string)$text, ENT_QUOTES, 'UTF-8');
}

function is_logged_in() {
    return isset($_SESSION['user_id']);
}

function current_user_id() {
    return $_SESSION['user_id'] ?? null;
}

function current_username() {
    return $_SESSION['username'] ?? null;
}

// Pages that need an account call this first.
// header('Location: …') tells the browser to go somewhere else.
function require_login() {
    if (!is_logged_in()) {
        header('Location: login.php?next=' . urlencode($_SERVER['REQUEST_URI']));
        exit;   // ALWAYS exit after a redirect, or the rest of the page still runs!
    }
}

// ------------------------------------------------------------
// CSRF protection ("cross-site request forgery").
// Another website could secretly submit a form to OUR site
// while you're logged in. To stop that, every form includes a
// secret token only our pages know, and we check it on submit.
// ------------------------------------------------------------
function csrf_token() {
    if (empty($_SESSION['csrf'])) {
        $_SESSION['csrf'] = bin2hex(random_bytes(16));   // 32 random hex characters
    }
    return $_SESSION['csrf'];
}

// Put this inside every <form method="post">.
function csrf_field() {
    return '<input type="hidden" name="csrf" value="' . h(csrf_token()) . '">';
}

// Call at the top of every POST handler.
function check_csrf() {
    if (!hash_equals(csrf_token(), $_POST['csrf'] ?? '')) {
        http_response_code(400);
        die('Form expired. Go back, reload the page and try again.');
    }
}
