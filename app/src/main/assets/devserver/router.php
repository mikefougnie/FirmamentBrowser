<?php
/**
 * Firmament dev-server router for PHP's built-in server.
 *
 * The server's document root is the whole /www folder; every folder in it is a site:
 *   /www/example1.com/   →  http://example1.com.localhost:8080/
 *   /www/example2.com/   →  http://example2.com.localhost:8080/
 * http://127.0.0.1:8080/ serves the site picked last (Projects, the playground…), or a list
 * of all sites when none is picked. /__firmament/use/<site> picks one from the browser.
 *
 * PHP's built-in server ignores .htaccess, so "pretty URL" sites (WordPress, Laravel, most
 * frameworks) would 404. Real files are served directly and every other request goes to the
 * nearest index.php, which is what their rewrite rules do.
 */
$tools = getenv('FM_TOOLS');
$www = rtrim(getenv('FM_WWW') ?: $_SERVER['DOCUMENT_ROOT'], '/');
$uri = urldecode(parse_url($_SERVER['REQUEST_URI'], PHP_URL_PATH) ?? '/');
$port = (int)($_SERVER['SERVER_PORT'] ?? 8080);

function fm_h($s) { return htmlspecialchars((string)$s, ENT_QUOTES, 'UTF-8'); }

// ---------------- safety ----------------
// Only names that mean "this phone": stops DNS rebinding (a website renaming itself to
// 127.0.0.1 to read your local sites and databases).
$fm_host = strtolower(preg_replace('/:\d+$/', '', $_SERVER['HTTP_HOST'] ?? '127.0.0.1'));
if (!($fm_host === '127.0.0.1' || $fm_host === 'localhost' || $fm_host === '[::1]' || substr($fm_host, -10) === '.localhost')) {
    http_response_code(421); header('Content-Type: text/plain'); echo "Firmament's server only answers to 127.0.0.1 and *.localhost."; return true;
}
// Firmament's tools (Adminer, search & replace, phpinfo) need the key Firmament puts in their
// links; it becomes a same-site-only cookie. Other apps on the phone and websites can't use them.
function fm_key_ok() {
    $k = (string)getenv('FM_KEY');
    if ($k === '') return true;
    if (isset($_GET['fmk']) && hash_equals($k, (string)$_GET['fmk'])) {
        setcookie('fmk', $k, ['path' => '/__firmament/', 'httponly' => true, 'samesite' => 'Strict']);
        return true;
    }
    return isset($_COOKIE['fmk']) && hash_equals($k, (string)$_COOKIE['fmk']);
}
function fm_need_key() {
    if (fm_key_ok()) return false;
    http_response_code(403); header('Content-Type: text/html; charset=utf-8');
    echo '<!doctype html><meta name="viewport" content="width=device-width, initial-scale=1"><body style="font:16px system-ui,sans-serif;margin:20px">',
        '<h2>Open this from Firmament</h2><p>For your safety, Firmament\'s database tools only open from Firmament\'s own menu (Developer › Database), not from other apps or websites.</p>';
    return true;
}
/** Settings switches (Legacy PHP, warnings, web root) only from Firmament or the site itself, never from another website. */
function fm_cross_site() {
    $sfs = $_SERVER['HTTP_SEC_FETCH_SITE'] ?? '';
    if ($sfs !== 'cross-site') return false;
    $ref = $_SERVER['HTTP_REFERER'] ?? ($_SERVER['HTTP_ORIGIN'] ?? '');
    return strpos($ref, 'https://appassets.androidplatform.net/') !== 0;
}
function fm_back() { $b = (string)($_GET['back'] ?? '/'); return ($b !== '' && $b[0] === '/' && (strlen($b) < 2 || ($b[1] !== '/' && $b[1] !== '\\'))) ? $b : '/'; }
function fm_site_ok($www, $s) { return $s !== '' && $s[0] !== '.' && strpos($s, '/') === false && is_dir("$www/$s"); }

// ---------------- Firmament tools ----------------
if (strpos($uri, '/__firmament/') === 0 && strpos($uri, '/__firmament/webroot/') !== 0 && strpos($uri, '/__firmament/legacy/') !== 0 && strpos($uri, '/__firmament/errors/') !== 0 && strpos($uri, '/__firmament/https/') !== 0) {   // webroot/, legacy/, errors/ and https/ are per site: handled below
    $tool = trim(substr($uri, strlen('/__firmament/')), '/');
    if ($tool === 'pen' || strpos($tool, 'pen/') === 0) {          // playground PHP pen
        $pen = getenv('FM_PEN') . '/index.php';
        chdir(dirname($pen));
        $_SERVER['SCRIPT_FILENAME'] = $pen; $_SERVER['SCRIPT_NAME'] = $_SERVER['PHP_SELF'] = '/__firmament/pen/index.php';
        require $pen; return true;
    }
    if (strpos($tool, 'use/') === 0) {                               // pick the site for 127.0.0.1
        $s = substr($tool, 4);
        if (fm_site_ok($www, $s)) { file_put_contents("$tools/default-site", $s); header('Location: /'); return true; }
        http_response_code(404); echo 'No such site'; return true;
    }
    switch ($tool) {
        case 'adminer': if (fm_need_key()) return true; require $tools . '/adminer-wrapper.php'; return true;
        case 'replace': if (fm_need_key()) return true; require $tools . '/replace.php'; return true;
        case 'info':    if (fm_need_key()) return true; phpinfo(INFO_GENERAL | INFO_CONFIGURATION | INFO_MODULES); return true;
        case 'sites':   $site = ''; goto listing;
    }
    http_response_code(404); echo 'Unknown Firmament tool'; return true;
}

// ---------------- which site? ----------------
$host = strtolower(preg_replace('/:\d+$/', '', $_SERVER['HTTP_HOST'] ?? ''));
$site = '';
if (substr($host, -10) === '.localhost') {
    $site = substr($host, 0, -10);
    if (!fm_site_ok($www, $site)) {
        // Folder names are matched case-insensitively (hosts are lower case).
        foreach (scandir($www) as $d) if (strtolower($d) === $site && fm_site_ok($www, $d)) { $site = $d; break; }
        if (!fm_site_ok($www, $site)) { http_response_code(404); echo '<h1>No site /www/' . fm_h($site) . '/</h1><p><a href="http://127.0.0.1:' . $port . '/__firmament/sites">All sites</a></p>'; return true; }
    }
} else {
    $site = trim((string)@file_get_contents("$tools/default-site"));
    if (!fm_site_ok($www, $site)) $site = '';
}

listing:
if ($site === '') {
    header('Content-Type: text/html; charset=utf-8');
    echo '<!doctype html><meta name="viewport" content="width=device-width, initial-scale=1"><title>/www</title>',
         '<style>body{font:16px system-ui,sans-serif;margin:16px;max-width:720px}a{color:#1d99f3}li{margin:10px 0}small{color:#777}</style>',
         '<h1>/www</h1><p>Each folder is a site. Tap one to serve it here.</p><ul>';
    $any = false;
    foreach (scandir($www) as $d) if (fm_site_ok($www, $d)) {
        $any = true;
        echo '<li><a href="/__firmament/use/', rawurlencode($d), '"><b>', fm_h($d), '/</b></a><br><small>also at ',
             '<a href="http://', fm_h(strtolower($d)), '.localhost:', $port, '/">', fm_h(strtolower($d)), '.localhost:', $port, '</a></small></li>';
    }
    echo $any ? '</ul>' : '</ul><p>No sites yet. Create one in Firmament → Projects.</p>';
    return true;
}

// ---------------- the site's web root ----------------
$siteDir = "$www/$site";
$cfg = @json_decode((string)@file_get_contents("$siteDir/.firmament.json"), true) ?: [];
// Pretend HTTPS (on unless switched off for this site): the site sees an HTTPS request, as at its
// host, while Firmament carries it over plain HTTP on the phone. /__firmament/https/on|off switches it.
if (preg_match('#^/__firmament/https/(on|off)#', $uri, $hm)) {
    if (!fm_cross_site()) { $cfg['https'] = $hm[1] === 'on'; @file_put_contents("$siteDir/.firmament.json", json_encode($cfg, JSON_PRETTY_PRINT | JSON_UNESCAPED_SLASHES)); }
    header('Location: ' . fm_back()); return true;
}
if ($cfg['https'] ?? true) {
    $_SERVER['HTTPS'] = 'on'; $_SERVER['REQUEST_SCHEME'] = 'https'; $_SERVER['HTTP_X_FORWARDED_PROTO'] = 'https';
}
// /__firmament/webroot/<folder> (from the 404 page below): serve this site from that folder.
if (strpos($uri, '/__firmament/') === 0 && fm_cross_site()) { http_response_code(403); echo 'Not from another website.'; return true; }
if (strpos($uri, '/__firmament/webroot/') === 0) {
    $want = trim(substr($uri, strlen('/__firmament/webroot/')), '/');
    $real = realpath("$siteDir/$want");
    if ($want === '' || ($real && is_dir($real) && strpos($real, realpath($siteDir) . '/') === 0)) {
        $cfg['docroot'] = $want === '' ? '.' : $want;
        @file_put_contents("$siteDir/.firmament.json", json_encode($cfg, JSON_PRETTY_PRINT | JSON_UNESCAPED_SLASHES));
    }
    header('Location: /'); return true;
}
// /__firmament/errors/on|off: show PHP warnings and notices in this site's pages.
if (preg_match('#^/__firmament/errors/(on|off)#', $uri, $lm)) {
    $cfg['showErrors'] = $lm[1] === 'on';
    @file_put_contents("$siteDir/.firmament.json", json_encode($cfg, JSON_PRETTY_PRINT | JSON_UNESCAPED_SLASHES));
    header('Location: ' . fm_back()); return true;
}
// /__firmament/legacy/on|off: this site's "Legacy PHP" (old PHP 5/7 code on PHP 8).
if (preg_match('#^/__firmament/legacy/(on|off)#', $uri, $lm)) {
    $cfg['legacyPhp'] = $lm[1] === 'on';
    @file_put_contents("$siteDir/.firmament.json", json_encode($cfg, JSON_PRETTY_PRINT | JSON_UNESCAPED_SLASHES));
    header('Location: ' . fm_back()); return true;
}
$root = !empty($cfg['docroot']) ? "$siteDir/" . trim($cfg['docroot'], '/') : (is_file("$siteDir/public/index.php") ? "$siteDir/public" : $siteDir);
$root = rtrim(realpath($root) ?: $siteDir, '/');
$_SERVER['DOCUMENT_ROOT'] = $root;
$_SERVER['FIRMAMENT_SITE'] = $site;

// PHP scripts are not run here: the router hands their path back so the bottom of this file
// can run them at the top level. Run inside a function, apps that use `global $x` at file
// level (Textpattern, WordPress) would lose their variables and break.
function fm_run($file, $scriptName) {
    $_SERVER['SCRIPT_FILENAME'] = $file;
    $_SERVER['SCRIPT_NAME'] = $_SERVER['PHP_SELF'] = $scriptName;
    return $file;
}
/** A 404 that explains itself: what the web root holds, and any folder below that looks like the real site. */
function fm_not_found($uri, $site, $siteDir, $root) {
    $rel = trim(substr($root, strlen(rtrim(realpath($siteDir) ?: $siteDir, '/'))), '/');
    echo '<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1"><style>body{font:15px system-ui,sans-serif;margin:16px;line-height:1.45;color:#222}',
         'code{background:#eee;padding:1px 4px;border-radius:3px}a.b{display:inline-block;background:#3daee9;color:#fff;padding:9px 14px;border-radius:8px;text-decoration:none;margin:4px 0}',
         'li{margin:3px 0}.m{color:#777;font-size:13px}</style>';
    echo '<h1>404</h1><p>Not found: <code>', fm_h($uri), '</code> in <code>/www/', fm_h($site), '/', $rel === '' ? '' : fm_h($rel) . '/', '</code></p>';
    if ($uri !== '/' && $uri !== '') return;
    // The front page is missing: look for the folder that really holds the site.
    $found = [];
    $scan = function ($dir, $depth) use (&$scan, &$found, $siteDir) {
        foreach (@scandir($dir) ?: [] as $d) {
            if ($d[0] === '.' || $d === '__MACOSX' || !is_dir("$dir/$d")) continue;
            foreach (['index.php', 'home.php', 'index.html', 'index.htm'] as $ix)
                if (is_file("$dir/$d/$ix")) { $found[] = [trim(substr("$dir/$d", strlen($siteDir)), '/'), $ix]; continue 2; }
            if ($depth < 2) $scan("$dir/$d", $depth + 1);
        }
    };
    $scan($root, 0);
    echo '<p>There is no <code>index.php</code>, <code>home.php</code> or <code>index.html</code> in this folder, so the site has no front page.</p>';
    if ($found) {
        echo '<p><b>The site looks like it is one folder down.</b> This happens when a zip or folder is imported with an extra folder around it. Tap to serve the site from there:</p>';
        foreach (array_slice($found, 0, 6) as $f)
            echo '<a class="b" href="/__firmament/webroot/', implode('/', array_map('rawurlencode', explode('/', $f[0]))), '">Use /', fm_h($f[0]), '/ as the web root</a> <span class="m">(has ', fm_h($f[1]), ')</span><br>';
        echo '<p class="m">Or tidy it up: in Sites › Files, long-press that folder, tap ⋯ and choose <b>Move its contents up here</b>, then reload.</p>';
    }
    $items = array_values(array_filter(@scandir($root) ?: [], function ($d) { return $d !== '.' && $d !== '..' && $d !== '.firmament.json'; }));
    echo '<p class="m">This folder holds: ', $items ? fm_h(implode(', ', array_slice($items, 0, 40))) . (count($items) > 40 ? ', …' : '') : '<i>nothing</i>', '</p>';
    if ($rel !== '') echo '<p class="m">The web root is set to <code>/', fm_h($rel), '/</code>. <a href="/__firmament/webroot/">Serve from the top folder instead</a>.</p>';
}
/** Apache's DirectoryIndex from the nearest .htaccess (e.g. "home.php index.php"), else the usual names. */
function fm_indexes($dir, $root) {
    for ($d = $dir; ; $d = dirname($d)) {
        $ht = @file_get_contents("$d/.htaccess");
        if ($ht !== false && preg_match('/^\s*DirectoryIndex\s+(.+)$/mi', $ht, $m))
            return array_values(array_unique(array_merge(preg_split('/\s+/', trim($m[1])), ['index.php', 'index.html', 'index.htm'])));
        if ($d === $root || strlen($d) <= strlen($root)) break;
    }
    return ['index.php', 'index.html', 'index.htm'];
}
function fm_static($file) {
    static $types = [
        'html' => 'text/html; charset=utf-8', 'htm' => 'text/html; charset=utf-8', 'css' => 'text/css; charset=utf-8',
        'js' => 'text/javascript; charset=utf-8', 'mjs' => 'text/javascript; charset=utf-8', 'json' => 'application/json',
        'map' => 'application/json', 'txt' => 'text/plain; charset=utf-8', 'md' => 'text/plain; charset=utf-8',
        'xml' => 'application/xml', 'svg' => 'image/svg+xml', 'png' => 'image/png', 'jpg' => 'image/jpeg', 'jpeg' => 'image/jpeg',
        'gif' => 'image/gif', 'webp' => 'image/webp', 'avif' => 'image/avif', 'ico' => 'image/x-icon', 'bmp' => 'image/bmp',
        'woff' => 'font/woff', 'woff2' => 'font/woff2', 'ttf' => 'font/ttf', 'otf' => 'font/otf', 'eot' => 'application/vnd.ms-fontobject',
        'mp4' => 'video/mp4', 'webm' => 'video/webm', 'mp3' => 'audio/mpeg', 'ogg' => 'audio/ogg', 'wav' => 'audio/wav',
        'pdf' => 'application/pdf', 'zip' => 'application/zip', 'wasm' => 'application/wasm', 'csv' => 'text/csv; charset=utf-8',
        'webmanifest' => 'application/manifest+json', 'sql' => 'text/plain; charset=utf-8',
    ];
    $ext = strtolower(pathinfo($file, PATHINFO_EXTENSION));
    header('Content-Type: ' . ($types[$ext] ?? 'application/octet-stream'));
    header('Content-Length: ' . filesize($file));
    header('Cache-Control: no-cache');                 // edits show up on reload
    header('Last-Modified: ' . gmdate('D, d M Y H:i:s', filemtime($file)) . ' GMT');
    if ($_SERVER['REQUEST_METHOD'] !== 'HEAD') readfile($file);
    return true;
}
function fm_serve($file, $uri) {
    return preg_match('/\.(php|phtml)$/i', $file) ? fm_run($file, $uri) : fm_static($file);
}

$fm_target = null;
$path = realpath($root . $uri);
if ($path !== false && ($path === $root || strpos($path, $root . '/') === 0)) {
    if (basename($path) === '.firmament.json') { http_response_code(403); echo 'Forbidden'; return true; }
    if (is_file($path)) { $fm_target = fm_serve($path, $uri); goto run; }
    if (is_dir($path)) {
        if (substr($uri, -1) !== '/') {                 // /dir → /dir/ so relative links work
            $q = parse_url($_SERVER['REQUEST_URI'], PHP_URL_QUERY);
            header('Location: ' . $uri . '/' . ($q ? "?$q" : ''), true, 301); return true;
        }
        foreach (fm_indexes($path, $root) as $ix)
            if ($ix !== '' && strpos($ix, '/') === false && is_file("$path/$ix")) { $fm_target = fm_serve("$path/$ix", rtrim($uri, '/') . "/$ix"); goto run; }
    }
}

// Front controller: walk up to the nearest index.php (what .htaccess rewrites usually do).
$dir = $uri;
do {
    $dir = rtrim(str_replace('\\', '/', dirname($dir)), '/');
    $candidate = $root . $dir . '/index.php';
    if (is_file($candidate)) { $fm_target = fm_run($candidate, $dir . '/index.php'); goto run; }
} while ($dir !== '');

http_response_code(404);
fm_not_found($uri, $site, $siteDir, $root);
return true;

run:
if (!is_string($fm_target)) return true;       // a static file, already sent
chdir(dirname($fm_target));
// Legacy PHP: removed functions and old syntax work again (see legacy.php).
if (!empty($cfg['legacyPhp'])) require_once $tools . '/legacy.php';
// Like a real web host, warnings and notices go to the log (Server logs), not into the page: printed
// in the middle of a header or footer they break its HTML and scripts (menus stop opening, footers vanish).
// "Show PHP warnings in pages" turns them back on for a site. A fatal error still shows, in a box.
$GLOBALS['__fm_show'] = !empty($cfg['showErrors']);
ini_set('display_errors', $GLOBALS['__fm_show'] ? '1' : '0');
$GLOBALS['__fm_uri'] = $uri; $GLOBALS['__fm_legacy'] = !empty($cfg['legacyPhp']); $GLOBALS['__fm_root'] = $root;
register_shutdown_function(function () {
    $e = error_get_last();
    if (!$e || !in_array($e['type'], [E_ERROR, E_PARSE, E_COMPILE_ERROR, E_CORE_ERROR, E_USER_ERROR, E_RECOVERABLE_ERROR], true)) return;
    $old = !$GLOBALS['__fm_legacy'] && preg_match('/undefined function (mysql_|ereg|eregi|split|each|create_function|get_magic_quotes|set_magic_quotes|session_register|call_user_method|money_format)|curly brace|has been removed|__autoload|count\(\): Argument|implode\(\)|array_key_exists\(\): Argument|cast has been removed/i', $e['message']);
    $back = urlencode($GLOBALS['__fm_uri'] ?? '/');
    $file = str_replace($GLOBALS['__fm_root'] . '/', '', $e['file']);
    // A database that's missing or empty (a site zip imported without its .sql) is the usual cause.
    $dbMsg = preg_match("/Table '[^']+' doesn't exist|Unknown database|SQLSTATE\\[42S02\\]|\\[1049\\]|Access denied for user|\\[1045\\]|\\[2002\\]|Connection refused|No such file or directory/i", $e['message']);
    $why = $dbMsg ? "This site's database is missing or empty. Import the site's .sql dump: Firmament › Sites › this site's ⋮ › Import database (.sql)." : '';
    // Stylesheets (Textpattern's css.php and the like): a box can't show there, so the page gets a banner instead.
    $script = (string)($_SERVER['SCRIPT_NAME'] ?? '');
    if (stripos((string)($_SERVER['HTTP_ACCEPT'] ?? ''), 'text/css') === 0 || preg_match('/css\.php$/i', $script)) {
        if (!headers_sent()) { while (ob_get_level()) ob_end_clean(); header('Content-Type: text/css; charset=utf-8'); }
        $t = ($why ?: 'A stylesheet (' . basename($script) . ') failed: ' . $e['message']) . ' The page is unstyled until this is fixed.';
        echo "\n/* Firmament: $script failed: ", str_replace('*/', '* /', $e['message']), " */\n",
            'html::before{content:', json_encode($t, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES), ';display:block;position:relative;z-index:2147483647;font:15px/1.4 system-ui,sans-serif;padding:12px 14px;margin:8px;border-radius:10px;background:#fff8e1;color:#222;border:1px solid #f0c36d;white-space:pre-wrap}';
        return;
    }
    $h = function ($x) { return htmlspecialchars((string)$x, ENT_QUOTES, 'UTF-8'); };
    echo '<div style="all:initial;display:block;font:15px system-ui,sans-serif;margin:16px;padding:14px;border-radius:10px;background:#fff8e1;color:#222;border:1px solid #f0c36d;position:relative;z-index:2147483647">';
    if ($old) echo '<b>This site was written for an older PHP.</b><br>Firmament can run it with <b>Legacy PHP</b>, which brings back removed functions (mysql_*, ereg, each…) and old syntax.',
        '<br><a href="/__firmament/legacy/on?back=', $back, '" style="display:inline-block;margin:10px 0;padding:8px 14px;background:#3daee9;color:#fff;border-radius:6px;text-decoration:none">Turn on Legacy PHP for this site</a><br>';
    if ($why) echo '<b>', $h($why), '</b><br><br>';
    if (!$GLOBALS['__fm_show']) echo '<b>PHP error</b> in ', $h($file), ' line ', (int)$e['line'], ':<br><code style="white-space:pre-wrap;word-break:break-word">', $h(strtok($e['message'], "\n")), '</code>';
    echo '</div>';
});
// Leave the app a clean global scope, as Apache would.
unset($tools, $www, $uri, $port, $host, $site, $siteDir, $cfg, $root, $path, $dir, $candidate, $ix, $q, $d, $lm);
require $fm_target;
return true;
