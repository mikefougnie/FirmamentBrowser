<?php
/**
 * Firmament legacy PHP layer: lets PHP 5 / 7 code run on PHP 8.5.
 * Loaded before a site's script when the site has "Legacy PHP" on.
 *
 *  1. Removed functions come back (mysql_*, ereg*, split, each, create_function, magic quotes,
 *     session_register, call_user_method, money_format, $HTTP_*_VARS…).
 *  2. Source that no longer compiles is fixed as it loads ($s{0} offsets, __autoload,
 *     (unset)/(real) casts), and calls that became fatal errors behave as before
 *     (count()/sizeof() on non-arrays, implode() with swapped arguments,
 *     array_key_exists() on objects).
 *  3. Deprecation notices are hidden.
 */
if (defined('FM_LEGACY')) return;
define('FM_LEGACY', 1);
error_reporting(E_ALL & ~E_DEPRECATED & ~E_USER_DEPRECATED & ~E_NOTICE & ~E_WARNING);

// ============================================================================ 2. source fixes
final class FmLegacyFile
{
    public $context;
    private $h;
    private $dirH;
    private static $cacheDir;

    private static function native(callable $fn)
    {
        stream_wrapper_restore('file');
        try { return $fn(); } finally { stream_wrapper_unregister('file'); stream_wrapper_register('file', __CLASS__); }
    }

    /** Rewrite PHP source with the tokenizer so only real code changes, never strings or comments. */
    public static function rewrite(string $src): string
    {
        if (!preg_match('/\{|count|sizeof|implode|join|__autoload|key_exists|\(\s*(unset|real)\s*\)/i', $src)) return $src;
        $t = @token_get_all($src); $n = count($t);
        $skip = [T_WHITESPACE, T_COMMENT, T_DOC_COMMENT];
        $prev = function ($i) use ($t, $skip) { for ($j = $i - 1; $j >= 0; $j--) { if (is_array($t[$j]) && in_array($t[$j][0], $skip, true)) continue; return $j; } return -1; };
        $next = function ($i) use ($t, $n, $skip) { for ($j = $i + 1; $j < $n; $j++) { if (is_array($t[$j]) && in_array($t[$j][0], $skip, true)) continue; return $j; } return -1; };
        $id = function ($j) use ($t) { return $j >= 0 && is_array($t[$j]) ? $t[$j][0] : null; };
        $ch = function ($j) use ($t) { return $j >= 0 && !is_array($t[$j]) ? $t[$j] : null; };
        $low = function ($j) use ($t) { return $j >= 0 && is_array($t[$j]) ? strtolower($t[$j][1]) : null; };
        $funcs = ['count' => '\\fm_legacy_count', 'sizeof' => '\\fm_legacy_count', 'implode' => '\\fm_legacy_implode', 'join' => '\\fm_legacy_implode',
                  'array_key_exists' => '\\fm_legacy_ake', 'key_exists' => '\\fm_legacy_ake'];
        $memberOps = [T_OBJECT_OPERATOR, T_DOUBLE_COLON, T_FUNCTION, T_CONST, T_NEW];
        if (defined('T_NULLSAFE_OBJECT_OPERATOR')) $memberOps[] = T_NULLSAFE_OBJECT_OPERATOR;
        $propMods = [T_PUBLIC, T_PRIVATE, T_PROTECTED, T_VAR, T_STATIC];
        if (defined('T_READONLY')) $propMods[] = T_READONLY;
        $out = []; $close = [];
        for ($i = 0; $i < $n; $i++) {
            $tok = $t[$i];
            if (is_array($tok)) {
                $k = $tok[0];
                // "{$x}" and "${x}" in strings: their closing } is a plain token; keep it a brace.
                if ($k === T_CURLY_OPEN || $k === T_DOLLAR_OPEN_CURLY_BRACES) { $close[] = '}'; $out[] = $tok[1]; continue; }
                // (real) and (unset) casts: PHP 8 still reads them as cast tokens, then refuses them.
                if ($k === T_DOUBLE_CAST && preg_match('/real/i', $tok[1])) { $out[] = '(float)'; continue; }
                if (defined('T_UNSET_CAST') && $k === T_UNSET_CAST) { $out[] = 'true ? null : '; continue; }
                if ($k === T_STRING || (defined('T_NAME_FULLY_QUALIFIED') && $k === T_NAME_FULLY_QUALIFIED)) {
                    $name = strtolower(ltrim($tok[1], '\\'));
                    $p = $prev($i);
                    if ($name === '__autoload' && $id($p) === T_FUNCTION) { $out[] = 'fm_legacy_user_autoload'; continue; }
                    if (isset($funcs[$name]) && $ch($next($i)) === '(' && !in_array($id($p), $memberOps, true)) { $out[] = $funcs[$name]; continue; }
                }
                $out[] = $tok[1]; continue;
            }
            if ($tok === '(') {
                // (real) and (unset) casts, removed in PHP 8.
                $a = $next($i); $b = $a >= 0 ? $next($a) : -1;
                if ($ch($b) === ')' && ($low($a) === 'real' || $id($a) === T_UNSET)) {
                    $out[] = $low($a) === 'real' ? '(float)' : 'true ? null : ';
                    $i = $b; continue;
                }
            }
            if ($tok === '{') {
                // $var{…}, $a[1]{…}, $obj->prop{…}: string/array offsets with braces (removed in PHP 8).
                $p = $prev($i); $offset = false;
                if ($id($p) === T_VARIABLE) {
                    $pp = $prev($p);   // not a typed/declared property with PHP 8.4 hooks
                    $offset = !in_array($id($pp), $propMods, true) && !in_array($id($pp), [T_STRING, T_ARRAY, T_CALLABLE], true) && $ch($pp) !== '?' && $ch($pp) !== '|';
                } elseif ($ch($p) === ']') $offset = true;
                elseif ($id($p) === T_STRING && in_array($id($prev($p)), [T_OBJECT_OPERATOR], true)) $offset = true;
                if ($offset) { $out[] = '['; $close[] = ']'; } else { $out[] = '{'; $close[] = '}'; }
                continue;
            }
            if ($tok === '}') { $out[] = $close ? array_pop($close) : '}'; continue; }
            $out[] = $tok;
        }
        return implode('', $out);
    }

    // ---- file:// passthrough, with PHP sources rewritten on the way in ----
    public function stream_open($path, $mode, $options, &$opened)
    {
        $isPhp = strpbrk($mode, 'waxc+') === false && preg_match('/\.(php|phtml|inc|module|theme|install)$/i', $path);
        if ($isPhp) {
            // Rewritten files are cached until they change (rewriting on every request is slow on a phone).
            $code = self::native(function () use ($path) {
                $st = @stat($path); if (!$st) return false;
                $dir = sys_get_temp_dir() . '/fm-legacy';
                $cache = $dir . '/' . md5($path . '|' . $st['mtime'] . '|' . $st['size'] . '|3') . '.php';
                if (is_file($cache)) return file_get_contents($cache);
                $src = @file_get_contents($path); if ($src === false) return false;
                $out = FmLegacyFile::rewrite($src);
                if (!is_dir($dir)) @mkdir($dir, 0700, true);
                @file_put_contents($cache . '.tmp', $out) && @rename($cache . '.tmp', $cache);
                return $out;
            });
            if ($code === false) return false;
            $this->h = fopen('php://memory', 'w+'); fwrite($this->h, $code); rewind($this->h);
            return true;
        }
        $ctx = $this->context;
        $this->h = self::native(function () use ($path, $mode, $options, $ctx) {
            $use = (bool)($options & STREAM_USE_PATH);
            return $ctx ? @fopen($path, $mode, $use, $ctx) : @fopen($path, $mode, $use);
        });
        if (!$this->h && ($options & STREAM_REPORT_ERRORS)) trigger_error("fopen($path): Failed to open stream", E_USER_WARNING);
        return (bool)$this->h;
    }
    public function stream_read($n) { return fread($this->h, $n); }
    public function stream_write($d) { return fwrite($this->h, $d); }
    public function stream_tell() { return ftell($this->h); }
    public function stream_eof() { return feof($this->h); }
    public function stream_seek($o, $w) { return fseek($this->h, $o, $w) === 0; }
    public function stream_flush() { return fflush($this->h); }
    public function stream_close() { if ($this->h) fclose($this->h); }
    public function stream_stat() { return fstat($this->h); }
    public function stream_truncate($s) { return ftruncate($this->h, $s); }
    public function stream_lock($op) { return flock($this->h, $op); }
    public function stream_set_option($o, $a, $b) { return false; }
    public function stream_cast($as) { return $this->h; }
    public function stream_metadata($path, $option, $value)
    {
        return self::native(function () use ($path, $option, $value) {
            switch ($option) {
                case STREAM_META_TOUCH: return touch($path, $value[0] ?? time(), $value[1] ?? time());
                case STREAM_META_OWNER_NAME: case STREAM_META_OWNER: return @chown($path, $value);
                case STREAM_META_GROUP_NAME: case STREAM_META_GROUP: return @chgrp($path, $value);
                case STREAM_META_ACCESS: return chmod($path, $value);
            }
            return false;
        });
    }
    public function url_stat($path, $flags)
    {
        return self::native(function () use ($path, $flags) {
            if (!file_exists($path)) return false;
            return ($flags & STREAM_URL_STAT_LINK) ? @lstat($path) : @stat($path);
        });
    }
    public function unlink($p) { return self::native(function () use ($p) { return @unlink($p); }); }
    public function rename($a, $b) { return self::native(function () use ($a, $b) { return @rename($a, $b); }); }
    public function mkdir($p, $m, $o) { return self::native(function () use ($p, $m, $o) { return @mkdir($p, $m, (bool)($o & STREAM_MKDIR_RECURSIVE)); }); }
    public function rmdir($p, $o) { return self::native(function () use ($p) { return @rmdir($p); }); }
    public function dir_opendir($p, $o) { $this->dirH = self::native(function () use ($p) { return @opendir($p); }); return (bool)$this->dirH; }
    public function dir_readdir() { return readdir($this->dirH); }
    public function dir_rewinddir() { rewinddir($this->dirH); return true; }
    public function dir_closedir() { closedir($this->dirH); return true; }
}
stream_wrapper_unregister('file');
stream_wrapper_register('file', 'FmLegacyFile');

// Calls that became fatal errors in PHP 8, with their old behaviour.
function fm_legacy_count($v, $mode = COUNT_NORMAL) { return is_array($v) || $v instanceof Countable ? count($v, $mode) : ($v === null ? 0 : 1); }
function fm_legacy_implode($a, $b = null)
{
    if ($b === null) return is_array($a) ? implode($a) : (string)$a;
    if (is_array($a) && !is_array($b)) return implode((string)$b, $a);   // old (pieces, glue) order
    return implode((string)$a, is_array($b) ? $b : [$b]);
}
function fm_legacy_ake($k, $a) { return is_object($a) ? property_exists($a, (string)$k) || isset($a->$k) : (is_array($a) && array_key_exists($k, $a)); }
spl_autoload_register(function ($c) { if (function_exists('fm_legacy_user_autoload')) fm_legacy_user_autoload($c); });

// ============================================================================ 1. removed functions
// ---- old request globals ----
$GLOBALS['HTTP_GET_VARS'] = &$_GET; $GLOBALS['HTTP_POST_VARS'] = &$_POST; $GLOBALS['HTTP_COOKIE_VARS'] = &$_COOKIE;
$GLOBALS['HTTP_SERVER_VARS'] = &$_SERVER; $GLOBALS['HTTP_ENV_VARS'] = &$_ENV; $GLOBALS['HTTP_POST_FILES'] = &$_FILES;
if (!isset($HTTP_RAW_POST_DATA)) $GLOBALS['HTTP_RAW_POST_DATA'] = file_get_contents('php://input');

if (!function_exists('get_magic_quotes_gpc')) { function get_magic_quotes_gpc() { return false; } }
if (!function_exists('get_magic_quotes_runtime')) { function get_magic_quotes_runtime() { return false; } }
if (!function_exists('set_magic_quotes_runtime')) { function set_magic_quotes_runtime($v) { return true; } }
if (!function_exists('magic_quotes_runtime')) { function magic_quotes_runtime($v) { return true; } }

// ---- each(), create_function(), call_user_method() ----
if (!function_exists('each')) {
    function each(&$a) {
        $k = key($a); if ($k === null) return false;
        $v = current($a); next($a);
        return [1 => $v, 'value' => $v, 0 => $k, 'key' => $k];
    }
}
if (!function_exists('create_function')) {
    function create_function($args, $code) {
        static $n = 0; $name = 'fm_lambda_' . (++$n);
        eval("function $name($args) { $code }");
        return $name;
    }
}
if (!function_exists('call_user_method')) { function call_user_method($m, &$o, ...$a) { return call_user_func_array([$o, $m], $a); } }
if (!function_exists('call_user_method_array')) { function call_user_method_array($m, &$o, $a) { return call_user_func_array([$o, $m], $a); } }

// ---- ereg family (POSIX regex) and split ----
function fm_legacy_posix($p, $i = false) { return '/' . str_replace('/', '\\/', $p) . '/' . ($i ? 'i' : ''); }
if (!function_exists('ereg')) { function ereg($p, $s, &$r = null) { $x = preg_match(fm_legacy_posix($p), (string)$s, $r); return $x ? max(1, strlen($r[0] ?? '')) : false; } }
if (!function_exists('eregi')) { function eregi($p, $s, &$r = null) { $x = preg_match(fm_legacy_posix($p, true), (string)$s, $r); return $x ? max(1, strlen($r[0] ?? '')) : false; } }
if (!function_exists('ereg_replace')) { function ereg_replace($p, $rep, $s) { return preg_replace(fm_legacy_posix($p), preg_replace('/\\\\(\d)/', '\\$$1', $rep), (string)$s); } }
if (!function_exists('eregi_replace')) { function eregi_replace($p, $rep, $s) { return preg_replace(fm_legacy_posix($p, true), preg_replace('/\\\\(\d)/', '\\$$1', $rep), (string)$s); } }
if (!function_exists('split')) { function split($p, $s, $l = -1) { return preg_split(fm_legacy_posix($p), (string)$s, $l); } }
if (!function_exists('spliti')) { function spliti($p, $s, $l = -1) { return preg_split(fm_legacy_posix($p, true), (string)$s, $l); } }
if (!function_exists('sql_regcase')) { function sql_regcase($s) { return preg_replace_callback('/[a-z]/i', function ($m) { return '[' . strtoupper($m[0]) . strtolower($m[0]) . ']'; }, $s); } }

// ---- sessions ----
if (!function_exists('session_register')) {
    function session_register(...$names) { if (session_status() !== PHP_SESSION_ACTIVE) @session_start(); foreach ($names as $n) { if (!isset($_SESSION[$n])) $_SESSION[$n] = $GLOBALS[$n] ?? null; $GLOBALS[$n] = &$_SESSION[$n]; } return true; }
    function session_is_registered($n) { return isset($_SESSION[$n]); }
    function session_unregister($n) { unset($_SESSION[$n]); return true; }
}

// ---- odds and ends ----
if (!function_exists('money_format')) { function money_format($f, $n) { return number_format((float)$n, 2); } }
if (!function_exists('fgetss')) { function fgetss($h, $len = null, $allowed = null) { $l = $len === null ? fgets($h) : fgets($h, $len); return $l === false ? false : strip_tags($l, $allowed); } }
if (!function_exists('restore_include_path')) { function restore_include_path() { ini_restore('include_path'); } }
if (!function_exists('convert_cyr_string')) { function convert_cyr_string($s, $from, $to) { return $s; } }
if (!function_exists('hebrevc')) { function hebrevc($s, $max = 0) { return nl2br($s); } }
if (!function_exists('mysql_escape_string')) { function mysql_escape_string($s) { return addslashes((string)$s); } }
if (!function_exists('get_class_vars_compat')) { /* placeholder to keep the list tidy */ }

// ---- mysql_* (removed in PHP 7) on top of mysqli ----
if (!function_exists('mysql_connect')) {
    if (!defined('MYSQL_ASSOC')) { define('MYSQL_ASSOC', MYSQLI_ASSOC); define('MYSQL_NUM', MYSQLI_NUM); define('MYSQL_BOTH', MYSQLI_BOTH); define('MYSQL_CLIENT_COMPRESS', 32); }
    $GLOBALS['__fm_mysql_last'] = null;
    function fm_mysql_link($l = null) {
        if ($l instanceof mysqli) return $l;
        if ($GLOBALS['__fm_mysql_last'] instanceof mysqli) return $GLOBALS['__fm_mysql_last'];
        return mysql_connect();
    }
    function mysql_connect($host = null, $user = null, $pass = null, $new = false, $flags = 0) {
        mysqli_report(MYSQLI_REPORT_OFF);
        $host = $host ?: ini_get('mysql.default_host') ?: '127.0.0.1';
        $port = (int)(ini_get('mysqli.default_port') ?: 3307); $socket = null;
        if (preg_match('/^(.*):(\d+)$/', $host, $m)) { $host = $m[1]; $port = (int)$m[2]; }
        elseif (preg_match('/^(.*):(\/.*)$/', $host, $m)) { $host = $m[1]; $socket = $m[2]; }
        if ($host === 'localhost') $host = '127.0.0.1';   // Firmament's MariaDB listens on 127.0.0.1
        $l = @mysqli_connect($host, $user ?? ini_get('mysql.default_user') ?: 'root', $pass ?? '', '', $port, $socket);
        if (!$l) { $GLOBALS['__fm_mysql_err'] = [mysqli_connect_errno(), mysqli_connect_error()]; return false; }
        @mysqli_set_charset($l, 'utf8mb4');
        return $GLOBALS['__fm_mysql_last'] = $l;
    }
    function mysql_pconnect($h = null, $u = null, $p = null, $f = 0) { return mysql_connect($h, $u, $p, false, $f); }
    function mysql_select_db($db, $l = null) { return mysqli_select_db(fm_mysql_link($l), $db); }
    function mysql_query($q, $l = null) { $r = mysqli_query(fm_mysql_link($l), $q); return $r; }
    function mysql_unbuffered_query($q, $l = null) { return mysqli_query(fm_mysql_link($l), $q, MYSQLI_USE_RESULT); }
    function mysql_db_query($db, $q, $l = null) { $k = fm_mysql_link($l); mysqli_select_db($k, $db); return mysqli_query($k, $q); }
    function mysql_fetch_array($r, $t = MYSQLI_BOTH) { $x = $r instanceof mysqli_result ? mysqli_fetch_array($r, $t) : null; return $x === null ? false : $x; }
    function mysql_fetch_assoc($r) { $x = $r instanceof mysqli_result ? mysqli_fetch_assoc($r) : null; return $x === null ? false : $x; }
    function mysql_fetch_row($r) { $x = $r instanceof mysqli_result ? mysqli_fetch_row($r) : null; return $x === null ? false : $x; }
    function mysql_fetch_object($r, $c = 'stdClass', $p = []) { $x = $r instanceof mysqli_result ? ($p ? mysqli_fetch_object($r, $c, $p) : mysqli_fetch_object($r, $c)) : null; return $x === null ? false : $x; }
    function mysql_fetch_lengths($r) { return mysqli_fetch_lengths($r); }
    function mysql_fetch_field($r, $i = null) { if ($i !== null) mysqli_field_seek($r, $i); return mysqli_fetch_field($r); }
    function mysql_num_rows($r) { return $r instanceof mysqli_result ? mysqli_num_rows($r) : false; }
    function mysql_num_fields($r) { return mysqli_num_fields($r); }
    function mysql_field_name($r, $i) { $f = mysqli_fetch_field_direct($r, $i); return $f ? $f->name : false; }
    function mysql_field_table($r, $i) { $f = mysqli_fetch_field_direct($r, $i); return $f ? $f->table : false; }
    function mysql_field_len($r, $i) { $f = mysqli_fetch_field_direct($r, $i); return $f ? $f->length : false; }
    function mysql_field_type($r, $i) { $f = mysqli_fetch_field_direct($r, $i); if (!$f) return false; $m = [1 => 'int', 2 => 'int', 3 => 'int', 4 => 'real', 5 => 'real', 7 => 'timestamp', 8 => 'int', 9 => 'int', 10 => 'date', 11 => 'time', 12 => 'datetime', 13 => 'year', 246 => 'real', 252 => 'blob', 253 => 'string', 254 => 'string']; return $m[$f->type] ?? 'unknown'; }
    function mysql_field_flags($r, $i) { $f = mysqli_fetch_field_direct($r, $i); return $f ? trim(($f->flags & 1 ? 'not_null ' : '') . ($f->flags & 2 ? 'primary_key ' : '') . ($f->flags & 512 ? 'auto_increment' : '')) : false; }
    function mysql_field_seek($r, $i) { return mysqli_field_seek($r, $i); }
    function mysql_data_seek($r, $i) { return mysqli_data_seek($r, $i); }
    function mysql_result($r, $row, $field = 0) {
        if (!($r instanceof mysqli_result) || !mysqli_data_seek($r, $row)) return false;
        $x = mysqli_fetch_array($r, MYSQLI_BOTH); if (!$x) return false;
        if (is_string($field) && strpos($field, '.') !== false) $field = substr($field, strrpos($field, '.') + 1);
        return $x[$field] ?? false;
    }
    function mysql_free_result($r) { if ($r instanceof mysqli_result) mysqli_free_result($r); return true; }
    function mysql_affected_rows($l = null) { return mysqli_affected_rows(fm_mysql_link($l)); }
    function mysql_insert_id($l = null) { return mysqli_insert_id(fm_mysql_link($l)); }
    function mysql_real_escape_string($s, $l = null) { return mysqli_real_escape_string(fm_mysql_link($l), (string)$s); }
    function mysql_error($l = null) { $k = $l instanceof mysqli ? $l : $GLOBALS['__fm_mysql_last']; return $k ? mysqli_error($k) : ($GLOBALS['__fm_mysql_err'][1] ?? ''); }
    function mysql_errno($l = null) { $k = $l instanceof mysqli ? $l : $GLOBALS['__fm_mysql_last']; return $k ? mysqli_errno($k) : ($GLOBALS['__fm_mysql_err'][0] ?? 0); }
    function mysql_close($l = null) { $k = $l instanceof mysqli ? $l : $GLOBALS['__fm_mysql_last']; if ($k === $GLOBALS['__fm_mysql_last']) $GLOBALS['__fm_mysql_last'] = null; return $k ? mysqli_close($k) : false; }
    function mysql_set_charset($c, $l = null) { return mysqli_set_charset(fm_mysql_link($l), $c); }
    function mysql_client_encoding($l = null) { return mysqli_character_set_name(fm_mysql_link($l)); }
    function mysql_ping($l = null) { return mysqli_ping(fm_mysql_link($l)); }
    function mysql_stat($l = null) { return mysqli_stat(fm_mysql_link($l)); }
    function mysql_info($l = null) { return mysqli_info(fm_mysql_link($l)); }
    function mysql_thread_id($l = null) { return mysqli_thread_id(fm_mysql_link($l)); }
    function mysql_get_server_info($l = null) { return mysqli_get_server_info(fm_mysql_link($l)); }
    function mysql_get_host_info($l = null) { return mysqli_get_host_info(fm_mysql_link($l)); }
    function mysql_get_proto_info($l = null) { return mysqli_get_proto_info(fm_mysql_link($l)); }
    function mysql_get_client_info() { return mysqli_get_client_info(); }
    function mysql_create_db($db, $l = null) { return mysqli_query(fm_mysql_link($l), 'CREATE DATABASE `' . str_replace('`', '', $db) . '`'); }
    function mysql_drop_db($db, $l = null) { return mysqli_query(fm_mysql_link($l), 'DROP DATABASE `' . str_replace('`', '', $db) . '`'); }
    function mysql_list_dbs($l = null) { return mysqli_query(fm_mysql_link($l), 'SHOW DATABASES'); }
    function mysql_list_tables($db, $l = null) { return mysqli_query(fm_mysql_link($l), 'SHOW TABLES FROM `' . str_replace('`', '', $db) . '`'); }
    function mysql_list_fields($db, $t, $l = null) { return mysqli_query(fm_mysql_link($l), 'SELECT * FROM `' . str_replace('`', '', $db) . '`.`' . str_replace('`', '', $t) . '` LIMIT 0'); }
    function mysql_list_processes($l = null) { return mysqli_query(fm_mysql_link($l), 'SHOW PROCESSLIST'); }
    function mysql_tablename($r, $i) { return mysql_result($r, $i, 0); }
    function mysql_db_name($r, $i, $f = 0) { return mysql_result($r, $i, $f); }
}
