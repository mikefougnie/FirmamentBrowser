<?php
/*
 * Firmament's "sendmail" for PHP's mail(): reads the message PHP pipes in and hands it to
 * Firmament's SMTP server on 127.0.0.1:2525. Recipients come from the To/Cc/Bcc headers
 * (as sendmail -t does) plus any addresses on the command line; -f sets the sender.
 */
$args = array_slice($argv, 1);
$from = ''; $rcpt = [];
for ($i = 0; $i < count($args); $i++) {
    $a = $args[$i];
    if ($a === '-f' && isset($args[$i + 1])) { $from = $args[++$i]; continue; }
    if (strpos($a, '-f') === 0 && strlen($a) > 2) { $from = substr($a, 2); continue; }
    if ($a !== '' && $a[0] === '-') continue;
    if (strpos($a, '@') !== false) $rcpt[] = $a;
}
$msg = stream_get_contents(STDIN);
$msg = preg_replace("/\r?\n/", "\r\n", $msg);
[$head] = explode("\r\n\r\n", $msg, 2) + [''];
$head = preg_replace("/\r\n[ \t]+/", ' ', $head);   // unfold
$addrs = function ($v) { preg_match_all('/[^\s<>,;"]+@[^\s<>,;"]+/', $v, $m); return $m[0]; };
foreach (explode("\r\n", $head) as $h) {
    if (preg_match('/^(To|Cc|Bcc):\s*(.*)$/i', $h, $m)) $rcpt = array_merge($rcpt, $addrs($m[2]));
    if ($from === '' && preg_match('/^From:\s*(.*)$/i', $h, $m)) { $f = $addrs($m[1]); $from = $f[0] ?? ''; }
}
// Bcc must not travel in the message itself: drop it (and its folded lines) from the header.
[$rawHead, $rawBody] = explode("\r\n\r\n", $msg, 2) + ['', ''];
$keep = []; $skip = false;
foreach (explode("\r\n", $rawHead) as $l) {
    if ($l !== '' && ($l[0] === ' ' || $l[0] === "\t")) { if (!$skip) $keep[] = $l; continue; }
    $skip = (bool)preg_match('/^Bcc:/i', $l);
    if (!$skip) $keep[] = $l;
}
$msg = implode("\r\n", $keep) . "\r\n\r\n" . $rawBody;
$rcpt = array_values(array_unique($rcpt));
if (!$rcpt) { fwrite(STDERR, "fm-sendmail: no recipients\n"); exit(1); }
if ($from === '') $from = 'www@localhost';

$s = @fsockopen('127.0.0.1', 2525, $errno, $errstr, 10);
if (!$s) { fwrite(STDERR, "fm-sendmail: Firmament's mail server isn't running ($errstr)\n"); exit(1); }
$read = function () use ($s) { $r = ''; while (($l = fgets($s, 1024)) !== false) { $r .= $l; if (strlen($l) < 4 || $l[3] === ' ') break; } return $r; };
$cmd = function ($c, $want) use ($s, $read) { fwrite($s, $c . "\r\n"); $r = $read(); if ((int)substr($r, 0, 3) !== $want) { fwrite(STDERR, "fm-sendmail: $c → $r"); exit(1); } return $r; };
$read();
$cmd('EHLO localhost', 250);
if (getenv('FM_SMTP_KEY')) $cmd('AUTH PLAIN ' . base64_encode("\0php\0" . getenv('FM_SMTP_KEY')), 235);
$cmd("MAIL FROM:<$from>", 250);
foreach ($rcpt as $r) $cmd("RCPT TO:<$r>", 250);
$cmd('DATA', 354);
$body = preg_replace('/^\./m', '..', $msg);
fwrite($s, rtrim($body, "\r\n") . "\r\n.\r\n");
$r = $read();
fwrite($s, "QUIT\r\n"); fclose($s);
exit((int)substr($r, 0, 3) === 250 ? 0 : 1);
