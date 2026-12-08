<?php
// ============================================================
// config.php: database settings. The only file to change when
// you move this to a real web host.
// In Firmament: host 127.0.0.1, port 3307, user root. The password is in FM_DB_PASSWORD.
// ============================================================
$DB_HOST = '127.0.0.1';
$DB_PORT = 3307;
$DB_NAME = '{{DB_NAME}}';
$DB_USER = 'root';
$DB_PASS = getenv('FM_DB_PASSWORD') ?: '';
