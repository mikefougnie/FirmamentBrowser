<?php
// ============================================================
// config.php: the ONLY file you need to edit when you move
// this forum to a real web host.
// ============================================================

// ---- Database ----------------------------------------------
// In Firmament these point at the phone's built-in MariaDB
// (MySQL-compatible): host 127.0.0.1, port 3307, user root, no password.
//
// On your web host, replace them with the values from your
// hosting panel (often host "localhost" and port 3306).
$DB_HOST = '127.0.0.1';
$DB_PORT = 3307;
$DB_NAME = '{{DB_NAME}}';
$DB_USER = 'root';
$DB_PASS = getenv('FM_DB_PASSWORD') ?: '';

// ---- Site --------------------------------------------------
$SITE_NAME      = 'Learning Forum';
$POSTS_PER_PAGE = 10;     // how many posts the home page shows at once
