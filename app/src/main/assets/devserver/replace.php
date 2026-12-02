<?php
/**
 * Search & replace across a database, safe for PHP-serialized data.
 *
 * Moving a site (e.g. https://example.com -> http://127.0.0.1:8080) breaks plain
 * find/replace in WordPress and similar apps, because serialized strings store their
 * length. This unserializes, replaces, and re-serializes so lengths stay correct.
 */
$port = (int)getenv('FM_DB_PORT');
$db = new mysqli('127.0.0.1', 'root', '', '', $port);
$db->set_charset('utf8mb4');

function fm_rep($v, $s, $r) {
    if (is_string($v)) {
        if ($v !== '' && preg_match('/^(a|O|s|i|d|b|N):/', $v)) {
            $u = @unserialize($v, ['allowed_classes' => false]);
            if ($u !== false || $v === 'b:0;') {
                if (!fm_has_incomplete($u)) return serialize(fm_rep($u, $s, $r));
                return fm_fix_lengths(str_replace($s, $r, $v));
            }
        }
        return str_replace($s, $r, $v);
    }
    if (is_array($v)) { $o = []; foreach ($v as $k => $x) $o[is_string($k) ? str_replace($s, $r, $k) : $k] = fm_rep($x, $s, $r); return $o; }
    if (is_object($v)) { foreach (get_object_vars($v) as $k => $x) $v->$k = fm_rep($x, $s, $r); return $v; }
    return $v;
}
function fm_has_incomplete($v) {
    if ($v instanceof __PHP_Incomplete_Class) return true;
    if (is_array($v) || is_object($v)) foreach ((array)$v as $x) if (fm_has_incomplete($x)) return true;
    return false;
}
/** Recompute s:N:"..." lengths after a raw replace (fallback for objects of unknown classes). */
function fm_fix_lengths($ser) {
    return preg_replace_callback('/s:(\d+):"(.*?)";(?=[}a-zA-Z]|$)/s', function ($m) {
        return 's:' . strlen($m[2]) . ':"' . $m[2] . '";';
    }, $ser);
}

$dbs = [];
foreach ($db->query('SHOW DATABASES')->fetch_all() as $row)
    if (!in_array($row[0], ['mysql', 'information_schema', 'performance_schema', 'sys'])) $dbs[] = $row[0];

$sel = $_POST['db'] ?? ($dbs[0] ?? '');
$search = $_POST['search'] ?? ''; $replace = $_POST['replace'] ?? '';
$dry = !isset($_POST['run']);
$report = [];
if ($search !== '' && in_array($sel, $dbs, true)) {
    $db->select_db($sel);
    foreach ($db->query('SHOW TABLES')->fetch_all() as $t) {
        $table = $t[0]; $qt = '`' . str_replace('`', '``', $table) . '`';
        $cols = $db->query("SHOW COLUMNS FROM $qt")->fetch_all(MYSQLI_ASSOC);
        $pk = array_column(array_filter($cols, fn($c) => $c['Key'] === 'PRI'), 'Field');
        $text = array_column(array_filter($cols, fn($c) => preg_match('/char|text|blob|json/i', $c['Type'])), 'Field');
        if (!$text) continue;
        if (!$pk) { $report[] = "$table: skipped (no primary key)"; continue; }
        $where = implode(' OR ', array_map(fn($c) => '`' . $c . "` LIKE '%" . $db->real_escape_string(addcslashes($search, '%_')) . "%'", $text));
        $rows = $db->query("SELECT * FROM $qt WHERE $where");
        $n = 0;
        while ($row = $rows->fetch_assoc()) {
            $set = [];
            foreach ($text as $c) {
                if ($row[$c] === null) continue;
                $new = fm_rep($row[$c], $search, $replace);
                if ($new !== $row[$c]) $set[] = '`' . $c . "`='" . $db->real_escape_string($new) . "'";
            }
            if (!$set) continue;
            $n++;
            if (!$dry) {
                $cond = implode(' AND ', array_map(fn($k) => '`' . $k . "`='" . $db->real_escape_string($row[$k]) . "'", $pk));
                $db->query("UPDATE $qt SET " . implode(',', $set) . " WHERE $cond");
            }
        }
        if ($n) $report[] = "$table: $n row" . ($n > 1 ? 's' : '') . ($dry ? ' would change' : ' changed');
    }
    if (!$report) $report[] = 'No matches.';
}
$h = fn($s) => htmlspecialchars($s, ENT_QUOTES);
?><!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Search &amp; replace</title>
<style>body{font:15px system-ui;margin:16px;max-width:720px}input,select,button{font:inherit;padding:8px;width:100%;box-sizing:border-box;margin:4px 0 12px}
.row{display:flex;gap:8px}.row button{flex:1}pre{background:#f4f4f4;padding:10px;white-space:pre-wrap}</style>
<h2>Search &amp; replace in a database</h2>
<p>Safe for serialized data (WordPress options, widgets, etc.). Preview first, then run.</p>
<form method="post">
<label>Database</label><select name="db"><?php foreach ($dbs as $d) echo '<option' . ($d === $sel ? ' selected' : '') . '>' . $h($d) . '</option>'; ?></select>
<label>Find</label><input name="search" value="<?= $h($search) ?>" placeholder="https://example.com">
<label>Replace with</label><input name="replace" value="<?= $h($replace) ?>" placeholder="http://127.0.0.1:8080">
<div class="row"><button name="preview">Preview</button><button name="run" onclick="return confirm('Change the database now?')">Run</button></div>
</form>
<?php if ($report) echo '<pre>' . ($dry ? "Preview (nothing changed yet):\n" : "Done:\n") . $h(implode("\n", $report)) . '</pre>'; ?>
