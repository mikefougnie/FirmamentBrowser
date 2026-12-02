<?php
// ============================================================
// db.php: opens ONE database connection that every page uses.
// Pages do:  require 'db.php';   and then use $conn.
// ============================================================

require __DIR__ . '/config.php';

// Turn MySQL errors into PHP exceptions, so mistakes show up
// loudly while you learn instead of failing silently.
mysqli_report(MYSQLI_REPORT_ERROR | MYSQLI_REPORT_STRICT);

try {
    // mysqli is PHP's built-in MySQL library.
    $conn = mysqli_connect($DB_HOST, $DB_USER, $DB_PASS, $DB_NAME, $DB_PORT);
} catch (mysqli_sql_exception $e) {
    // die() stops the page and prints a message.
    die('<p>Database connection failed: ' . htmlspecialchars($e->getMessage()) .
        '<br>Check the settings in <code>config.php</code>.</p>');
}

// utf8mb4 = full Unicode (emoji included).
mysqli_set_charset($conn, 'utf8mb4');

// ------------------------------------------------------------
// db_query(): a small helper for PREPARED STATEMENTS.
//
// NEVER paste user input straight into SQL. That's how
// "SQL injection" attacks work. Instead we send the SQL with ?
// placeholders, and the values separately. MySQL can never
// confuse the values for SQL code.
//
//   db_query($conn, "SELECT * FROM users WHERE id = ?", "i", [$id]);
//
// $types: one letter per ? : i = integer, s = string, d = decimal
// Returns a result (for SELECT) or true (for INSERT/UPDATE/DELETE).
// ------------------------------------------------------------
function db_query($conn, $sql, $types = '', $params = []) {
    $stmt = mysqli_prepare($conn, $sql);
    if ($types !== '') {
        mysqli_stmt_bind_param($stmt, $types, ...$params);   // ... spreads the array into arguments
    }
    mysqli_stmt_execute($stmt);
    $result = mysqli_stmt_get_result($stmt);              // false for non-SELECT queries
    return $result === false ? true : $result;
}
