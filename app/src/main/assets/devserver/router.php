<?php
/**
 * Firmament dev-server router for PHP's built-in server.
 *
 * PHP's built-in server ignores .htaccess, so "pretty URL" sites (WordPress, Laravel,
 * most frameworks) would 404. This router serves real files directly and sends every
 * other request to the nearest index.php, which is what their rewrite rules do.
 * It also serves Firmament's tools under /__firmament/.
 */
$tools = getenv('FM_TOOLS');
$uri = urldecode(parse_url($_SERVER['REQUEST_URI'], PHP_URL_PATH) ?? '/');

if (strpos($uri, '/__firmament/') === 0) {
    $tool = trim(substr($uri, strlen('/__firmament/')), '/');
    if ($tool === 'pen' || strpos($tool, 'pen/') === 0) {          // playground PHP pen
        $pen = getenv('FM_PEN') . '/index.php';
        chdir(dirname($pen));
        $_SERVER['SCRIPT_FILENAME'] = $pen; $_SERVER['SCRIPT_NAME'] = $_SERVER['PHP_SELF'] = '/__firmament/pen/index.php';
        require $pen; return true;
    }
    switch ($tool) {
        case 'adminer': require $tools . '/adminer-wrapper.php'; return true;
        case 'replace': require $tools . '/replace.php'; return true;
        case 'info':    phpinfo(); return true;
    }
    http_response_code(404); echo 'Unknown Firmament tool'; return true;
}

$root = rtrim(realpath($_SERVER['DOCUMENT_ROOT']), '/');
$path = realpath($root . $uri);

function fm_run_index($file, $scriptName) {
    chdir(dirname($file));
    $_SERVER['SCRIPT_FILENAME'] = $file;
    $_SERVER['SCRIPT_NAME'] = $_SERVER['PHP_SELF'] = $scriptName;
    require $file;
    return true;
}

if ($path !== false && strpos($path, $root) === 0) {
    if (is_file($path)) return false;                 // real file: let PHP serve or execute it
    if (is_dir($path)) {
        $dirUri = rtrim($uri, '/');
        if (is_file("$path/index.php")) return fm_run_index("$path/index.php", "$dirUri/index.php");
        if (is_file("$path/index.html") || is_file("$path/index.htm")) return false;
    }
}

// Front controller: walk up to the nearest index.php (what .htaccess rewrites usually do).
$dir = $uri;
do {
    $dir = rtrim(str_replace('\\', '/', dirname($dir)), '/');
    $candidate = $root . $dir . '/index.php';
    if (is_file($candidate)) return fm_run_index($candidate, $dir . '/index.php');
} while ($dir !== '');

http_response_code(404);
echo '<h1>404</h1><p>Not found: ' . htmlspecialchars($uri) . '</p>';
return true;
