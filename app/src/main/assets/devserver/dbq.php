<?php
/**
 * Firmament database query backend (run with the PHP CLI).
 *
 * Reads a JSON request on stdin, runs the SQL, prints JSON:
 *   {"sets":[{"columns":[…],"rows":[[…]],"affected":n,"insertId":n}], "error":"…"|null, "ms":n, "server":"…"}
 * SQL NULL comes back as JSON null. Several statements may be sent at once.
 *
 * Request: {"driver":"mysql"|"sqlite", "sql":"…" | "sqlFile":"/path",
 *           mysql:  "host","port","socket","user","password","database","ssl"
 *           sqlite: "file"}
 */
error_reporting(E_ALL & ~E_DEPRECATED & ~E_WARNING);
ini_set('memory_limit', '1024M');
$MAX_ROWS = 20000;
$req = json_decode(stream_get_contents(STDIN), true) ?: [];
$sql = isset($req['sqlFile']) ? file_get_contents($req['sqlFile']) : ($req['sql'] ?? '');
$out = ['sets' => [], 'error' => null, 'ms' => 0, 'server' => ''];
$t0 = microtime(true);

function finish($out, $t0) {
    $out['ms'] = (int)round((microtime(true) - $t0) * 1000);
    echo json_encode($out, JSON_INVALID_UTF8_SUBSTITUTE | JSON_UNESCAPED_UNICODE | JSON_PARTIAL_OUTPUT_ON_ERROR);
    exit;
}

/** Split SQL into statements, respecting quotes, comments and CREATE TRIGGER … BEGIN … END. */
function split_sql($s) {
    $out = []; $cur = ''; $n = strlen($s); $depth = 0;
    for ($i = 0; $i < $n; $i++) {
        $c = $s[$i];
        if ($c === '-' && ($s[$i + 1] ?? '') === '-') { $j = strpos($s, "\n", $i); $j = $j === false ? $n : $j; $cur .= substr($s, $i, $j - $i); $i = $j - 1; continue; }
        if ($c === '#') { $j = strpos($s, "\n", $i); $j = $j === false ? $n : $j; $i = $j - 1; continue; }
        if ($c === '/' && ($s[$i + 1] ?? '') === '*') { $j = strpos($s, '*/', $i + 2); $j = $j === false ? $n : $j + 2; $cur .= substr($s, $i, $j - $i); $i = $j - 1; continue; }
        if ($c === "'" || $c === '"' || $c === '`' || $c === '[') {
            $end = $c === '[' ? ']' : $c; $j = $i + 1;
            while ($j < $n) { if ($s[$j] === '\\' && $c !== '`' && $c !== '[') { $j += 2; continue; } if ($s[$j] === $end) { if (($s[$j + 1] ?? '') === $end && $c !== '[') { $j += 2; continue; } break; } $j++; }
            $cur .= substr($s, $i, $j - $i + 1); $i = $j; continue;
        }
        if (ctype_alpha($c) && ($i === 0 || !ctype_alnum($s[$i - 1]) && $s[$i - 1] !== '_')) {
            if (strncasecmp(substr($s, $i, 5), 'BEGIN', 5) === 0 && !ctype_alnum($s[$i + 5] ?? ' ') && preg_match('/CREATE\s+(TEMP\w*\s+)?TRIGGER/i', $cur)) $depth++;
            if (strncasecmp(substr($s, $i, 3), 'END', 3) === 0 && !ctype_alnum($s[$i + 3] ?? ' ') && $depth > 0) $depth--;
        }
        if ($c === ';' && $depth === 0) { if (trim($cur) !== '') $out[] = $cur; $cur = ''; continue; }
        $cur .= $c;
    }
    if (trim($cur) !== '') $out[] = $cur;
    return $out;
}

// ---------------------------------------------------------------- MySQL / MariaDB
if (($req['driver'] ?? 'mysql') === 'mysql') {
    mysqli_report(MYSQLI_REPORT_OFF);
    $m = mysqli_init();
    $m->options(MYSQLI_OPT_CONNECT_TIMEOUT, 12);
    $flags = 0;
    if (!empty($req['ssl'])) { $m->ssl_set(null, null, null, null, null); $flags |= MYSQLI_CLIENT_SSL | MYSQLI_CLIENT_SSL_DONT_VERIFY_SERVER_CERT; }
    $ok = @$m->real_connect($req['host'] ?? '127.0.0.1', $req['user'] ?? 'root', $req['password'] ?? '',
        ($req['database'] ?? '') ?: null, (int)($req['port'] ?? 3306), ($req['socket'] ?? '') ?: null, $flags);
    if (!$ok) { $out['error'] = 'Connection failed: ' . mysqli_connect_error(); finish($out, $t0); }
    $m->set_charset('utf8mb4');
    $out['server'] = $m->server_info;
    if (trim($sql) === '') finish($out, $t0);
    if ($m->multi_query($sql)) {
        do {
            $res = $m->store_result();
            if ($res instanceof mysqli_result) {
                $cols = array_map(fn($f) => $f->name, $res->fetch_fields());
                $rows = []; $i = 0;
                while (($r = $res->fetch_row()) !== null) { if (++$i > $MAX_ROWS) { $out['truncated'] = true; break; } $rows[] = $r; }
                $out['sets'][] = ['columns' => $cols, 'rows' => $rows, 'total' => $res->num_rows];
                $res->free();
            } elseif ($m->field_count === 0) {
                $out['sets'][] = ['columns' => [], 'rows' => [], 'affected' => $m->affected_rows, 'insertId' => $m->insert_id];
            }
        } while ($m->more_results() && $m->next_result());
    }
    if ($m->errno) $out['error'] = 'ERROR ' . $m->errno . ' (' . $m->sqlstate . '): ' . $m->error;
    finish($out, $t0);
}

// ---------------------------------------------------------------- SQLite
$file = $req['file'] ?? '';
if ($file === '') { $out['error'] = 'No SQLite file'; finish($out, $t0); }
try {
    $db = new SQLite3($file);
    $db->enableExceptions(true);
    $db->busyTimeout(5000);
    $db->exec('PRAGMA foreign_keys = ON');
    $out['server'] = 'SQLite ' . SQLite3::version()['versionString'];
    foreach (split_sql($sql) as $stmt) {
        $st = $db->prepare($stmt);
        $r = $st->execute();
        if ($r->numColumns() > 0) {
            $cols = []; for ($c = 0; $c < $r->numColumns(); $c++) $cols[] = $r->columnName($c);
            $rows = []; $i = 0;
            while (($row = $r->fetchArray(SQLITE3_NUM)) !== false) {
                if (++$i > $MAX_ROWS) { $out['truncated'] = true; break; }
                $rows[] = array_map(fn($v) => $v === null ? null : (string)$v, $row);
            }
            $out['sets'][] = ['columns' => $cols, 'rows' => $rows];
        } else {
            $out['sets'][] = ['columns' => [], 'rows' => [], 'affected' => $db->changes(), 'insertId' => $db->lastInsertRowID()];
        }
        $r->finalize();
    }
} catch (Throwable $e) {
    $out['error'] = 'SQLite: ' . $e->getMessage();
}
finish($out, $t0);
