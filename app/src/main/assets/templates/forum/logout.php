<?php
// ============================================================
// logout.php: forget who you are, then go home.
// ============================================================
require 'auth.php';
$_SESSION = [];          // empty the session data
session_destroy();       // and delete it on the server
header('Location: index.php');
exit;
