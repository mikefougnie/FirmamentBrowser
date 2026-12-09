// Steps 1 to 12 of "Build a forum". index.html loads this before steps-b.js.
(function () {
  var L = window.Lesson;
  var S = L.state;
  var FOOTER = `</main>
<footer class="site-footer">Built step by step in Firmament.</footer>
</body>
</html>
`;

  // Names of the tables from the list that do not exist yet.
  function missingTables(names) {
    var out = L.sql("SELECT table_name FROM information_schema.tables WHERE table_schema = 'learning_forum'");
    return names.filter(function (n) { return out.indexOf(n) === -1; });
  }

  // Save a SQL file, run it, then confirm the tables it should create are there.
  function runTables(file, text, names) {
    var e = L.save(file, text);
    if (e) return L.bad('Could not save ' + file + ': ' + e);
    var out = L.runSql(file);
    var missing = missingTables(names);
    if (missing.length === 0) return null;
    return L.bad('The table ' + missing.join(', ') + ' was not created. The server said:\n' + (out || 'nothing'));
  }

  window.LESSON_STEPS.push(
    {
      title: 'Create your project',
      popup: 'Firmament makes a project called learning-tutorial on your local server. You will add a file to it in each step. Press Save and check to create it.',
      file: null,
      code: null,
      check: function () {
        var r = JSON.parse(Fm.project());
        return r.ok ? L.ok('Your project is ready. Its files are in Server files, under learning-tutorial.') : L.bad(r.error);
      }
    },
    {
      title: 'Make a hello page',
      popup: 'PHP runs on the server. Code between <?php and ?> runs there, and echo sends text to the browser. Trace over the gray text, then press Save and check.',
      file: 'index.php',
      code: '<?php\necho "<h1>Hello, forum</h1>";\n',
      check: function (text) {
        var e = L.save('index.php', text);
        if (e) return L.bad('Could not save index.php: ' + e);
        var r = L.get('/');
        if (r.body.indexOf('Hello, forum') !== -1) return L.ok('The page says "Hello, forum". PHP ran on the server.');
        return L.bad('The page did not show "Hello, forum" (status ' + r.status + '). The echo line needs quotes and a semicolon at the end.');
      }
    },
    {
      title: 'Create the database',
      popup: "A database stores your forum's users, posts and comments. This step saves a small SQL file that creates one called learning_forum, runs it on the local MariaDB server, and checks that it exists.",
      file: 'setup/create_database.sql',
      code: 'CREATE DATABASE IF NOT EXISTS learning_forum;\n',
      check: function (text) {
        var e = L.save('setup/create_database.sql', text);
        if (e) return L.bad('Could not save the SQL file: ' + e);
        var out = L.runSql('setup/create_database.sql');
        var dbs = L.sql('SHOW DATABASES');
        if (dbs.indexOf('learning_forum') !== -1) return L.ok('The learning_forum database exists.');
        return L.bad('learning_forum was not found. The server said:\n' + (out || dbs));
      }
    },
    {
      title: 'Create the users table',
      popup: 'A table is a grid of rows. Each user gets one row: an id, a username, and a password hash. The UNIQUE word stops two users from taking the same name. The password is never stored as typed.',
      file: 'setup/create_users.sql',
      code: `USE learning_forum;

CREATE TABLE IF NOT EXISTS users (
  id INT AUTO_INCREMENT PRIMARY KEY,
  username VARCHAR(30) NOT NULL UNIQUE,
  password VARCHAR(255) NOT NULL,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP
);
`,
      check: function (text) {
        var r = runTables('setup/create_users.sql', text, ['users']);
        return r || L.ok('The users table exists.');
      }
    },
    {
      title: 'Create the posts table',
      popup: 'Each post belongs to one user. The user_id column points at a row in users. FOREIGN KEY makes the database refuse a post for a user that does not exist.',
      file: 'setup/create_posts.sql',
      code: `USE learning_forum;

CREATE TABLE IF NOT EXISTS posts (
  id INT AUTO_INCREMENT PRIMARY KEY,
  user_id INT NOT NULL,
  title VARCHAR(120) NOT NULL,
  body TEXT NOT NULL,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
);
`,
      check: function (text) {
        var r = runTables('setup/create_posts.sql', text, ['posts']);
        return r || L.ok('The posts table exists and every post points at a user.');
      }
    },
    {
      title: 'Create the comments table',
      popup: 'Comments work like posts, but each one points at a post and a user. ON DELETE CASCADE means that when a post is deleted, its comments go with it.',
      file: 'setup/create_comments.sql',
      code: `USE learning_forum;

CREATE TABLE IF NOT EXISTS comments (
  id INT AUTO_INCREMENT PRIMARY KEY,
  post_id INT NOT NULL,
  user_id INT NOT NULL,
  body TEXT NOT NULL,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (post_id) REFERENCES posts (id) ON DELETE CASCADE,
  FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
);
`,
      check: function (text) {
        var r = runTables('setup/create_comments.sql', text, ['comments']);
        return r || L.ok('The comments table exists. All three tables are ready.');
      }
    },
    {
      title: 'Write the settings file',
      popup: 'config.php holds the settings for this forum: where the database is, its name, and the user that connects. The user is learner, which can only reach learning_forum. Firmament creates that user with a generated password and fills in {{DB_PASS}} when you press Save and check.',
      file: 'config.php',
      code: `<?php
// Database settings. Every page that talks to the database loads this file.
$DB_HOST = '127.0.0.1';
$DB_PORT = 3307;
$DB_NAME = 'learning_forum';
$DB_USER = 'learner';
$DB_PASS = '{{DB_PASS}}';
`,
      check: function (text) {
        if (text.indexOf("'learner'") === -1) return L.bad("config.php should use the learner user: $DB_USER = 'learner';");
        var filled = text.replace('{{DB_PASS}}', L.dbPassword());
        if (filled.indexOf('{{DB_PASS}}') !== -1) return L.bad('config.php still has the {{DB_PASS}} placeholder.');
        var e = L.save('config.php', filled);
        if (e) return L.bad('Could not save config.php: ' + e);
        var r = L.get('/config.php');
        if (r.status === 200) return L.ok('config.php is saved with the learner user and its password.');
        return L.bad('config.php did not load (status ' + r.status + ').');
      }
    },
    {
      title: 'Connect to the database',
      popup: 'PDO is PHP\'s way to talk to a database. Prepared statements keep user text separate from the SQL, which stops SQL injection. db.php is loaded by every page that needs the database.',
      file: 'db.php',
      code: `<?php
require __DIR__ . '/config.php';

try {
    $pdo = new PDO(
        "mysql:host=$DB_HOST;port=$DB_PORT;dbname=$DB_NAME;charset=utf8mb4",
        $DB_USER,
        $DB_PASS,
        [
            PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
            PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
        ]
    );
} catch (PDOException $e) {
    http_response_code(500);
    exit('Database connection failed.');
}
`,
      check: function (text) {
        var e = L.save('db.php', text);
        if (e) return L.bad('Could not save db.php: ' + e);
        var r = L.get('/db.php');
        if (r.status === 200 && !/error|failed|fatal|warning/i.test(r.body)) {
          return L.ok('db.php connects to learning_forum.');
        }
        return L.bad('db.php did not connect (status ' + r.status + '). The server said: ' + r.body.slice(0, 300));
      }
    },
    {
      title: 'Write the header and footer',
      popup: 'header.php starts every page and holds the e() helper. e() escapes text before it is printed, so a post cannot inject HTML. Firmament also writes footer.php, which closes each page.',
      file: 'header.php',
      code: `<?php
// Shared top of every page. Each page starts with: require 'header.php';
// e() escapes text before it is printed, so it cannot break the page.
function e($text) {
    return htmlspecialchars((string) $text, ENT_QUOTES, 'UTF-8');
}
?>
<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Forum</title>
</head>
<body>
<header class="site-header">
  <a href="index.php">Forum</a>
  <nav>
    <a href="new_post.php">New post</a> ·
    <a href="login.php">Log in</a> ·
    <a href="register.php">Register</a>
  </nav>
</header>
<main class="container">
`,
      check: function (text) {
        var e = L.save('header.php', text);
        if (e) return L.bad('Could not save header.php: ' + e);
        if (text.indexOf('<!DOCTYPE html>') === -1 || text.indexOf('function e(') === -1) {
          return L.bad('header.php needs the <!DOCTYPE html> line and the e() function.');
        }
        var f = L.save('footer.php', FOOTER);
        if (f) return L.bad('Could not save footer.php: ' + f);
        return L.ok('header.php is saved, and footer.php was written for you to close each page.');
      }
    },
    {
      title: 'Style the pages',
      popup: 'CSS sets how the page looks. Each rule picks elements with a selector, then sets properties. Press Save and check to save style.css. The check also adds the link to it in header.php, inside <head>.',
      file: 'style.css',
      code: `body { margin: 0; font-family: system-ui, sans-serif; background: #f6f6f4; color: #222; }
.site-header { background: #fff; border-bottom: 1px solid #ddd; padding: 12px 16px; display: flex; justify-content: space-between; }
.site-header a { font-weight: 700; color: #222; text-decoration: none; }
.container { max-width: 760px; margin: 0 auto; padding: 16px; }
.post { background: #fff; border: 1px solid #ddd; border-radius: 8px; padding: 12px 14px; margin: 12px 0; }
.post h2 { margin: 0 0 4px; font-size: 18px; }
.muted { color: #666; font-size: 13px; }
.error { background: #fbe9e7; color: #7a2418; padding: 8px 10px; border-radius: 6px; }
input, textarea { width: 100%; box-sizing: border-box; padding: 8px; margin: 4px 0 10px; border: 1px solid #bbb; border-radius: 6px; font: inherit; }
button { padding: 8px 14px; border-radius: 6px; border: 0; background: #2d6cdf; color: #fff; font: inherit; cursor: pointer; }
.site-footer { text-align: center; color: #777; font-size: 13px; padding: 24px 16px; }
`,
      check: function (text) {
        var e = L.save('style.css', text);
        if (e) return L.bad('Could not save style.css: ' + e);
        var r = L.get('/style.css');
        if (r.status !== 200 || r.body.indexOf('{') === -1) return L.bad('style.css did not load (status ' + r.status + ').');
        var header = L.read('header.php');
        if (header.indexOf('style.css') === -1) {
          if (header.indexOf('</head>') === -1) return L.bad('header.php has no </head> line to add the stylesheet to.');
          var h = L.save('header.php', header.replace('</head>', '  <link rel="stylesheet" href="style.css">\n</head>'));
          if (h) return L.bad('Could not update header.php: ' + h);
          return L.ok('style.css is live. The check added the stylesheet link to header.php for you.');
        }
        return L.ok('style.css is live and header.php links to it.');
      }
    },
    {
      title: 'Register a user',
      popup: 'The register page takes a username and password. password_hash() turns the password into a one-way hash, and only the hash goes into the database. The page sends the visitor to the login page when it is done.',
      file: 'register.php',
      code: `<?php
require 'db.php';

$error = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    $username = trim($_POST['username'] ?? '');
    $password = $_POST['password'] ?? '';

    if ($username === '' || $password === '') {
        $error = 'Please fill in both fields.';
    } else {
        $stmt = $pdo->prepare('INSERT INTO users (username, password) VALUES (?, ?)');
        $stmt->execute([$username, password_hash($password, PASSWORD_DEFAULT)]);
        header('Location: login.php');
        exit;
    }
}

require 'header.php';
?>
<h2>Create an account</h2>
<?php if ($error): ?><p class="error"><?= e($error) ?></p><?php endif; ?>
<form method="post">
  <label>Username <input name="username"></label>
  <label>Password <input name="password" type="password"></label>
  <button>Register</button>
</form>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('register.php', text);
        if (e) return L.bad('Could not save register.php: ' + e);
        S.user = 'tester' + Date.now().toString(36);
        S.password = 'secret123';
        var r = L.register(S.user, S.password);
        if (r.status !== 302 || r.location.indexOf('login.php') === -1) {
          return L.bad('Registering did not send you to login.php (status ' + r.status + '). Check the form fields and the INSERT line.');
        }
        var out = L.sql("SELECT password FROM learning_forum.users WHERE username = '" + S.user + "'");
        if (out.indexOf('$2y$') === -1) return L.bad('The user was saved, but the password was not stored as a password_hash() hash.');
        return L.ok('Registered "' + S.user + '". The database holds a hash, not the password.');
      }
    },
    {
      title: 'Log in',
      popup: 'login.php checks the typed password with password_verify(). When it matches, session_start() gives this visitor a session, and the user id is stored in $_SESSION. The browser keeps the session in a cookie.',
      file: 'login.php',
      code: `<?php
require 'db.php';
session_start();

$error = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    $username = trim($_POST['username'] ?? '');
    $password = $_POST['password'] ?? '';

    $stmt = $pdo->prepare('SELECT id, password FROM users WHERE username = ?');
    $stmt->execute([$username]);
    $user = $stmt->fetch();

    if ($user && password_verify($password, $user['password'])) {
        session_regenerate_id(true);
        $_SESSION['user_id'] = $user['id'];
        $_SESSION['username'] = $username;
        header('Location: index.php');
        exit;
    }
    $error = 'Wrong username or password.';
}

require 'header.php';
?>
<h2>Log in</h2>
<?php if ($error): ?><p class="error"><?= e($error) ?></p><?php endif; ?>
<form method="post">
  <label>Username <input name="username"></label>
  <label>Password <input name="password" type="password"></label>
  <button>Log in</button>
</form>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('login.php', text);
        if (e) return L.bad('Could not save login.php: ' + e);
        if (!S.user) return L.bad('Register a user in the last step first.');
        if (!L.login(S.user, S.password)) {
          return L.bad('Logging in with the right password did not send you to index.php. Check password_verify() and the Location line.');
        }
        var wrong = L.post('/login.php', { username: S.user, password: 'wrong-password' });
        if (wrong.status !== 200 || wrong.body.indexOf('Wrong username') === -1) {
          return L.bad('A wrong password should show the error message and stay on the login page.');
        }
        return L.ok('Login works, and a wrong password is refused. The session cookie now identifies you.');
      }
    }
  );
})();
