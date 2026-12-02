<?php
/** Opens Adminer already signed in to Firmament's local MariaDB. */
if (!isset($_GET['username']) && !isset($_POST['auth'])) {
    $_POST['auth'] = [
        'driver' => 'server', 'server' => '127.0.0.1:' . (int)getenv('FM_DB_PORT'),
        'username' => 'root', 'password' => '', 'db' => '', 'permanent' => 1,
    ];
}
function adminer_object() {
    $base = class_exists('Adminer\\Adminer') ? 'Adminer\\Adminer' : 'Adminer';
    $port = (int)getenv('FM_DB_PORT');
    if (!class_exists('FmAdminer')) eval('class FmAdminer extends \\' . $base . ' {
        function name() { return "Firmament DB"; }
        function credentials() { return array("127.0.0.1:' . $port . '", "root", ""); }
        function login($login, $password) { return true; }
    }');
    return new FmAdminer;
}
include getenv('FM_TOOLS') . '/adminer.php';
