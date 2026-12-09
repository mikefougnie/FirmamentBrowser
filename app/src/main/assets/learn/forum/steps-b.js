// Steps 13 to 25 of "Build a forum". index.html loads this after steps-a.js.
(function () {
  var L = window.Lesson;
  var S = L.state;

  // The id of a post the check just created, read back from the database.
  function makePost(title, body) {
    L.sql("INSERT INTO learning_forum.posts (user_id, title, body) SELECT id, '" + title + "', '" + body + "' FROM learning_forum.users WHERE username = '" + S.user + "' LIMIT 1");
    return L.newestPostId(title);
  }

  window.LESSON_STEPS.push(
    {
      title: 'Log out',
      popup: 'session_destroy() forgets the signed-in user. After that, pages that need a login send the visitor to login.php.',
      file: 'logout.php',
      code: `<?php
// Forget the signed-in user, then go to the home page.
session_start();
session_destroy();
header('Location: index.php');
exit;
`,
      check: function (text) {
        var e = L.save('logout.php', text);
        if (e) return L.bad('Could not save logout.php: ' + e);
        if (!S.user) return L.bad('Register and log in during the earlier steps first.');
        if (!L.login(S.user, S.password)) return L.bad('Could not log in before testing the logout.');
        var r = L.get('/logout.php');
        if (r.status === 302 && r.location.indexOf('index.php') !== -1) {
          return L.ok('Logging out works. The page sends the visitor back to the home page.');
        }
        return L.bad('logout.php should redirect to index.php (status ' + r.status + ').');
      }
    },
    {
      title: 'Guard the pages',
      popup: 'auth.php is loaded by every page that needs a user. require_login() sends a signed-out visitor to the login page and stops the page from running.',
      file: 'auth.php',
      code: `<?php
// Shared login check. Pages that need a signed-in user call require_login() first.
session_start();

function current_user_id() {
    return $_SESSION['user_id'] ?? null;
}

function require_login() {
    if (current_user_id() === null) {
        header('Location: login.php');
        exit;
    }
}
`,
      check: function (text) {
        var e = L.save('auth.php', text);
        if (e) return L.bad('Could not save auth.php: ' + e);
        if (text.indexOf('function require_login') === -1 || text.indexOf('login.php') === -1) {
          return L.bad('auth.php needs require_login(), and it should send visitors to login.php.');
        }
        return L.ok('auth.php is saved. The pages that need a user will call require_login() first.');
      }
    },
    {
      title: 'List the posts',
      popup: 'The home page runs a query that joins posts to their authors and lists the newest first. Its text is printed as it is for now. Escaping comes in step 21 and 23.',
      file: 'index.php',
      code: `<?php
require 'db.php';
require 'header.php';

$posts = $pdo->query(
    'SELECT posts.id, posts.title, posts.created_at, users.username
     FROM posts JOIN users ON users.id = posts.user_id
     ORDER BY posts.created_at DESC'
)->fetchAll();
?>
<h1>Latest posts</h1>
<?php foreach ($posts as $post): ?>
  <div class="post">
    <h2><a href="post.php?id=<?= $post['id'] ?>"><?= $post['title'] ?></a></h2>
    <p class="muted">by <?= $post['username'] ?> on <?= $post['created_at'] ?></p>
  </div>
<?php endforeach; ?>
<?php if (!$posts): ?><p>No posts yet.</p><?php endif; ?>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('index.php', text);
        if (e) return L.bad('Could not save index.php: ' + e);
        var ins = L.sql("INSERT INTO learning_forum.posts (user_id, title, body) SELECT id, 'Welcome to the forum', 'First post' FROM learning_forum.users LIMIT 1");
        var r = L.get('/');
        if (r.status === 200 && r.body.indexOf('Welcome to the forum') !== -1) {
          return L.ok('The home page lists the posts from the database.');
        }
        return L.bad('The home page does not show a post yet. Check the query and the foreach loop. Database said: ' + ins);
      }
    },
    {
      title: 'Write a post',
      popup: 'The new post form only works for a signed-in user. require_login() runs first. After saving, the page sends you to the new post. lastInsertId() gives the id of the row just added.',
      file: 'new_post.php',
      code: `<?php
require 'db.php';
require 'auth.php';
require_login();

$error = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    $title = trim($_POST['title'] ?? '');
    $body = trim($_POST['body'] ?? '');

    if ($title === '' || $body === '') {
        $error = 'Please add a title and a message.';
    } else {
        $stmt = $pdo->prepare('INSERT INTO posts (user_id, title, body) VALUES (?, ?, ?)');
        $stmt->execute([current_user_id(), $title, $body]);
        header('Location: post.php?id=' . $pdo->lastInsertId());
        exit;
    }
}

require 'header.php';
?>
<h2>New post</h2>
<?php if ($error): ?><p class="error"><?= $error ?></p><?php endif; ?>
<form method="post">
  <label>Title <input name="title"></label>
  <label>Message <textarea name="body" rows="6"></textarea></label>
  <button>Publish</button>
</form>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('new_post.php', text);
        if (e) return L.bad('Could not save new_post.php: ' + e);
        if (!S.user) return L.bad('Register a user in an earlier step first.');
        L.forget();
        var anon = L.post('/new_post.php', { title: 'Anonymous', body: 'Should be refused' });
        if (anon.status !== 302 || anon.location.indexOf('login.php') === -1) {
          return L.bad('A visitor who is not signed in should be sent to login.php.');
        }
        if (!L.login(S.user, S.password)) return L.bad('Could not log in to test posting.');
        S.postTitle = 'Hello from my first post';
        var r = L.post('/new_post.php', { title: S.postTitle, body: 'Testing the new post form.' });
        var m = r.location.match(/post\.php\?id=(\d+)/);
        if (r.status !== 302 || !m) return L.bad('Publishing did not redirect to the new post (status ' + r.status + ').');
        S.postId = m[1];
        return L.ok('Your post is published. A visitor who is not signed in was sent to log in.');
      }
    },
    {
      title: 'Show one post',
      popup: 'post.php reads the id from the web address, ?id=5 for example, and loads that row. If no post has that id, it answers with a 404 page.',
      file: 'post.php',
      code: `<?php
require 'db.php';

$id = (int) ($_GET['id'] ?? 0);
$stmt = $pdo->prepare(
    'SELECT posts.*, users.username
     FROM posts JOIN users ON users.id = posts.user_id
     WHERE posts.id = ?'
);
$stmt->execute([$id]);
$post = $stmt->fetch();

if (!$post) {
    http_response_code(404);
    exit('That post does not exist.');
}

require 'header.php';
?>
<article class="post">
  <h2><?= $post['title'] ?></h2>
  <p class="muted">by <?= $post['username'] ?> on <?= $post['created_at'] ?></p>
  <p><?= nl2br($post['body']) ?></p>
</article>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('post.php', text);
        if (e) return L.bad('Could not save post.php: ' + e);
        if (!S.postId) return L.bad('Publish a post in the last step first.');
        var r = L.get('/post.php?id=' + S.postId);
        if (r.status !== 200 || r.body.indexOf(S.postTitle) === -1) {
          return L.bad('The post page does not show the post (status ' + r.status + ').');
        }
        var missing = L.get('/post.php?id=999999');
        if (missing.status !== 404) return L.bad('A post that does not exist should give a 404 page.');
        return L.ok('The post page shows the post, and a missing id gives a 404.');
      }
    },
    {
      title: 'Add comments',
      popup: 'Comments go in the comments table. The same post.php now takes a POST: it saves the comment and sends the visitor back to the post. The form only shows to signed-in users.',
      file: 'post.php',
      code: `<?php
require 'db.php';
require 'auth.php';

$id = (int) ($_GET['id'] ?? 0);

// A comment was sent: save it, then show the post again.
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    require_login();
    $text = trim($_POST['body'] ?? '');
    if ($text !== '') {
        $stmt = $pdo->prepare('INSERT INTO comments (post_id, user_id, body) VALUES (?, ?, ?)');
        $stmt->execute([$id, current_user_id(), $text]);
    }
    header('Location: post.php?id=' . $id);
    exit;
}

$stmt = $pdo->prepare(
    'SELECT posts.*, users.username
     FROM posts JOIN users ON users.id = posts.user_id
     WHERE posts.id = ?'
);
$stmt->execute([$id]);
$post = $stmt->fetch();

if (!$post) {
    http_response_code(404);
    exit('That post does not exist.');
}

$stmt = $pdo->prepare(
    'SELECT comments.body, comments.created_at, users.username
     FROM comments JOIN users ON users.id = comments.user_id
     WHERE comments.post_id = ?
     ORDER BY comments.created_at'
);
$stmt->execute([$id]);
$comments = $stmt->fetchAll();

require 'header.php';
?>
<article class="post">
  <h2><?= $post['title'] ?></h2>
  <p class="muted">by <?= $post['username'] ?> on <?= $post['created_at'] ?></p>
  <p><?= nl2br($post['body']) ?></p>
</article>

<h3>Comments</h3>
<?php foreach ($comments as $c): ?>
  <div class="post">
    <p class="muted"><?= $c['username'] ?> said:</p>
    <p><?= nl2br($c['body']) ?></p>
  </div>
<?php endforeach; ?>

<?php if (current_user_id() !== null): ?>
<form method="post">
  <textarea name="body" rows="3"></textarea>
  <button>Add comment</button>
</form>
<?php else: ?>
  <p><a href="login.php">Log in</a> to comment.</p>
<?php endif; ?>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('post.php', text);
        if (e) return L.bad('Could not save post.php: ' + e);
        if (!S.postId) return L.bad('Publish a post in an earlier step first.');
        if (!L.login(S.user, S.password)) return L.bad('Could not log in to comment.');
        var r = L.post('/post.php?id=' + S.postId, { body: 'Nice post, thanks' });
        if (r.status !== 302 || r.location.indexOf('post.php') === -1) {
          return L.bad('Sending a comment should redirect back to the post (status ' + r.status + ').');
        }
        var page = L.get('/post.php?id=' + S.postId);
        if (page.body.indexOf('Nice post, thanks') === -1) return L.bad('The comment does not show on the post.');
        return L.ok('Comments save and show under the post.');
      }
    },
    {
      title: 'Edit your post',
      popup: 'edit_post.php loads the post and checks that the signed-in user wrote it. Anyone else gets a 403 error. The ids are cast to int because PDO returns numbers as text, and text does not compare equal to a number.',
      file: 'edit_post.php',
      code: `<?php
require 'db.php';
require 'auth.php';
require_login();

$id = (int) ($_GET['id'] ?? 0);
$stmt = $pdo->prepare('SELECT * FROM posts WHERE id = ?');
$stmt->execute([$id]);
$post = $stmt->fetch();

// Only the author may edit a post.
if (!$post || (int) $post['user_id'] !== (int) current_user_id()) {
    http_response_code(403);
    exit('You can only edit your own posts.');
}

$error = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    $title = trim($_POST['title'] ?? '');
    $body = trim($_POST['body'] ?? '');

    if ($title === '' || $body === '') {
        $error = 'Please add a title and a message.';
    } else {
        $stmt = $pdo->prepare('UPDATE posts SET title = ?, body = ? WHERE id = ?');
        $stmt->execute([$title, $body, $id]);
        header('Location: post.php?id=' . $id);
        exit;
    }
}

require 'header.php';
?>
<h2>Edit post</h2>
<?php if ($error): ?><p class="error"><?= e($error) ?></p><?php endif; ?>
<form method="post">
  <label>Title <input name="title" value="<?= e($post['title']) ?>"></label>
  <label>Message <textarea name="body" rows="6"><?= e($post['body']) ?></textarea></label>
  <button>Save changes</button>
</form>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('edit_post.php', text);
        if (e) return L.bad('Could not save edit_post.php: ' + e);
        if (!S.postId) return L.bad('Publish a post in an earlier step first.');
        if (!L.login(S.user, S.password)) return L.bad('Could not log in to edit.');
        var r = L.post('/edit_post.php?id=' + S.postId, { title: 'Edited title', body: 'Edited message.' });
        if (r.status !== 302 || r.location.indexOf('post.php') === -1) {
          return L.bad('Saving the edit should redirect to the post (status ' + r.status + ').');
        }
        var page = L.get('/post.php?id=' + S.postId);
        if (page.body.indexOf('Edited title') === -1) return L.bad('The post page does not show the new title.');
        S.postTitle = 'Edited title';
        S.user2 = 'other' + Date.now().toString(36);
        L.register(S.user2, 'secret123');
        if (!L.login(S.user2, 'secret123')) return L.bad('Could not log in as a second test user.');
        var other = L.post('/edit_post.php?id=' + S.postId, { title: 'Hacked', body: 'Not allowed' });
        if (other.status !== 403) return L.bad('Another user could edit the post (status ' + other.status + ').');
        return L.ok('Authors can edit their posts. Another user gets a 403 error.');
      }
    },
    {
      title: 'Delete with a token',
      popup: 'Deleting by a plain link is risky: another site could make your browser open it. The confirm page makes a random token and stores it in the session. The delete only runs when the form sends the same token back. hash_equals() compares them safely.',
      file: 'delete_post.php',
      code: `<?php
require 'db.php';
require 'auth.php';
require_login();

$id = (int) ($_GET['id'] ?? $_POST['id'] ?? 0);
$stmt = $pdo->prepare('SELECT * FROM posts WHERE id = ?');
$stmt->execute([$id]);
$post = $stmt->fetch();

if (!$post || (int) $post['user_id'] !== (int) current_user_id()) {
    http_response_code(403);
    exit('You can only delete your own posts.');
}

// The token ties the delete to the form this session showed.
if (empty($_SESSION['csrf'])) {
    $_SESSION['csrf'] = bin2hex(random_bytes(16));
}

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    if (!hash_equals($_SESSION['csrf'], $_POST['csrf'] ?? '')) {
        http_response_code(403);
        exit('Your form expired. Open the page again and retry.');
    }
    $pdo->prepare('DELETE FROM posts WHERE id = ?')->execute([$id]);
    header('Location: index.php');
    exit;
}

require 'header.php';
?>
<h2>Delete this post?</h2>
<p><?= e($post['title']) ?></p>
<form method="post">
  <input type="hidden" name="id" value="<?= (int) $id ?>">
  <input type="hidden" name="csrf" value="<?= e($_SESSION['csrf']) ?>">
  <button>Yes, delete it</button>
</form>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('delete_post.php', text);
        if (e) return L.bad('Could not save delete_post.php: ' + e);
        if (!S.user) return L.bad('Register and log in during the earlier steps first.');
        var id = makePost('Delete me', 'Temporary post');
        if (!id) return L.bad('Could not create a post to test the delete.');
        if (!L.login(S.user, S.password)) return L.bad('Could not log in to test the delete.');
        var form = L.get('/delete_post.php?id=' + id);
        var m = form.body.match(/name="csrf" value="([0-9a-f]+)"/);
        if (form.status !== 200 || !m) return L.bad('The confirm page should show a form with a csrf token (status ' + form.status + ').');
        var noToken = L.post('/delete_post.php?id=' + id, { id: id });
        if (noToken.status !== 403) return L.bad('Deleting without the token should be refused with 403.');
        var r = L.post('/delete_post.php?id=' + id, { id: id, csrf: m[1] });
        if (r.status !== 302) return L.bad('Deleting with the token should redirect (status ' + r.status + ').');
        var left = L.lastNumber(L.sql('SELECT COUNT(*) FROM learning_forum.posts WHERE id = ' + id));
        if (left !== '0') return L.bad('The post is still in the database.');
        return L.ok('The post was deleted. Without the token, the delete was refused.');
      }
    },
    {
      title: 'Escape what you print',
      popup: 'Anything a user types can contain HTML, such as <i>. e() turns those characters into safe text, so they show as written and do not run. post.php prints the title, the author, the body and the comments, so wrap each one in e(). The check posts a title with tags in it to test this.',
      file: 'post.php',
      code: `<?php
require 'db.php';
require 'auth.php';

$id = (int) ($_GET['id'] ?? 0);

// A comment was sent: save it, then show the post again.
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    require_login();
    $text = trim($_POST['body'] ?? '');
    if ($text !== '') {
        $stmt = $pdo->prepare('INSERT INTO comments (post_id, user_id, body) VALUES (?, ?, ?)');
        $stmt->execute([$id, current_user_id(), $text]);
    }
    header('Location: post.php?id=' . $id);
    exit;
}

$stmt = $pdo->prepare(
    'SELECT posts.*, users.username
     FROM posts JOIN users ON users.id = posts.user_id
     WHERE posts.id = ?'
);
$stmt->execute([$id]);
$post = $stmt->fetch();

if (!$post) {
    http_response_code(404);
    exit('That post does not exist.');
}

$stmt = $pdo->prepare(
    'SELECT comments.body, comments.created_at, users.username
     FROM comments JOIN users ON users.id = comments.user_id
     WHERE comments.post_id = ?
     ORDER BY comments.created_at'
);
$stmt->execute([$id]);
$comments = $stmt->fetchAll();

require 'header.php';
?>
<article class="post">
  <h2><?= e($post['title']) ?></h2>
  <p class="muted">by <?= e($post['username']) ?> on <?= e($post['created_at']) ?></p>
  <p><?= nl2br(e($post['body'])) ?></p>
</article>

<h3>Comments</h3>
<?php foreach ($comments as $c): ?>
  <div class="post">
    <p class="muted"><?= e($c['username']) ?> said:</p>
    <p><?= nl2br(e($c['body'])) ?></p>
  </div>
<?php endforeach; ?>

<?php if (current_user_id() !== null): ?>
<form method="post">
  <textarea name="body" rows="3"></textarea>
  <button>Add comment</button>
</form>
<?php else: ?>
  <p><a href="login.php">Log in</a> to comment.</p>
<?php endif; ?>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('post.php', text);
        if (e) return L.bad('Could not save post.php: ' + e);
        var id = makePost('<i>tag</i>', 'Escape test');
        if (!id) return L.bad('Could not create the test post.');
        var r = L.get('/post.php?id=' + id);
        if (r.body.indexOf('<i>tag</i>') !== -1) return L.bad('The title is printed as HTML. Wrap it in e().');
        if (r.body.indexOf('&lt;i&gt;tag') === -1) return L.bad('The escaped title did not show. Check the title line uses e().');
        return L.ok('The title shows as plain text. Its tags were escaped, so they cannot run.');
      }
    },
    {
      title: 'Build a profile page',
      popup: 'profile.php shows the signed-in user and their posts. It uses the same guard as the other pages, so a visitor who is signed out is sent to login.php.',
      file: 'profile.php',
      code: `<?php
require 'db.php';
require 'auth.php';
require_login();

$stmt = $pdo->prepare('SELECT id, title, created_at FROM posts WHERE user_id = ? ORDER BY created_at DESC');
$stmt->execute([current_user_id()]);
$mine = $stmt->fetchAll();

require 'header.php';
?>
<h2>Your profile</h2>
<p>Signed in as <strong><?= e($_SESSION['username']) ?></strong>.</p>
<p>You have <?= count($mine) ?> post(s).</p>
<?php foreach ($mine as $post): ?>
  <div class="post">
    <h3><a href="post.php?id=<?= (int) $post['id'] ?>"><?= e($post['title']) ?></a></h3>
    <p class="muted"><?= e($post['created_at']) ?></p>
  </div>
<?php endforeach; ?>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('profile.php', text);
        if (e) return L.bad('Could not save profile.php: ' + e);
        if (!S.user) return L.bad('Register and log in during the earlier steps first.');
        if (!L.login(S.user, S.password)) return L.bad('Could not log in to see the profile.');
        var r = L.get('/profile.php');
        if (r.status !== 200 || r.body.indexOf(S.user) === -1 || r.body.indexOf('You have') === -1) {
          return L.bad('The profile page should show your username and post count (status ' + r.status + ').');
        }
        L.forget();
        var out = L.get('/profile.php');
        if (out.status !== 302 || out.location.indexOf('login.php') === -1) {
          return L.bad('A visitor who is signed out should be sent to login.php.');
        }
        return L.ok('The profile page works, and it asks signed-out visitors to log in.');
      }
    },
    {
      title: 'Paginate the posts',
      popup: 'Pagination shows five posts at a time. LIMIT says how many rows to take, and OFFSET says how many to skip. The check adds six test posts so there is a second page.',
      file: 'index.php',
      code: `<?php
require 'db.php';
require 'header.php';

$perPage = 5;
$page = max(1, (int) ($_GET['page'] ?? 1));
$offset = ($page - 1) * $perPage;

$stmt = $pdo->prepare(
    'SELECT posts.id, posts.title, posts.created_at, users.username
     FROM posts JOIN users ON users.id = posts.user_id
     ORDER BY posts.created_at DESC
     LIMIT ? OFFSET ?'
);
$stmt->bindValue(1, $perPage, PDO::PARAM_INT);
$stmt->bindValue(2, $offset, PDO::PARAM_INT);
$stmt->execute();
$posts = $stmt->fetchAll();

$total = (int) $pdo->query('SELECT COUNT(*) FROM posts')->fetchColumn();
$pages = max(1, (int) ceil($total / $perPage));
?>
<h1>Latest posts</h1>
<p class="muted">Page <?= $page ?> of <?= $pages ?></p>

<?php foreach ($posts as $post): ?>
  <div class="post">
    <h2><a href="post.php?id=<?= (int) $post['id'] ?>"><?= e($post['title']) ?></a></h2>
    <p class="muted">by <?= e($post['username']) ?> on <?= e($post['created_at']) ?></p>
  </div>
<?php endforeach; ?>
<?php if (!$posts): ?><p>No posts yet.</p><?php endif; ?>

<p>
  <?php if ($page > 1): ?><a href="index.php?page=<?= $page - 1 ?>">Newer</a><?php endif; ?>
  <?php if ($page < $pages): ?> <a href="index.php?page=<?= $page + 1 ?>">Older</a><?php endif; ?>
</p>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('index.php', text);
        if (e) return L.bad('Could not save index.php: ' + e);
        for (var n = 1; n <= 6; n++) {
          L.sql("INSERT INTO learning_forum.posts (user_id, title, body) SELECT id, 'Paged post " + n + "', 'Page test' FROM learning_forum.users LIMIT 1");
        }
        var second = L.get('/?page=2');
        if (second.status !== 200 || second.body.indexOf('Page 2 of') === -1) {
          return L.bad('Page 2 did not show. Check $page, the OFFSET and the page count.');
        }
        return L.ok('Page 2 works. The home page now moves through the posts five at a time.');
      }
    },
    {
      title: 'Explain the errors',
      popup: 'Good forms tell people what to fix. This version of register.php checks the username and the password length, and refuses a name that is already taken. Each message is printed with e().',
      file: 'register.php',
      code: `<?php
require 'db.php';

$errors = [];
$username = trim($_POST['username'] ?? '');
$password = $_POST['password'] ?? '';

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    if (!preg_match('/^[A-Za-z0-9_]{3,30}$/', $username)) {
        $errors[] = 'Username must be 3 to 30 letters, numbers or underscores.';
    }
    if (strlen($password) < 8) {
        $errors[] = 'Password must be at least 8 characters.';
    }
    if (!$errors) {
        $taken = $pdo->prepare('SELECT id FROM users WHERE username = ?');
        $taken->execute([$username]);
        if ($taken->fetch()) {
            $errors[] = 'That username is already taken.';
        }
    }
    if (!$errors) {
        $stmt = $pdo->prepare('INSERT INTO users (username, password) VALUES (?, ?)');
        $stmt->execute([$username, password_hash($password, PASSWORD_DEFAULT)]);
        header('Location: login.php');
        exit;
    }
}

require 'header.php';
?>
<h2>Create an account</h2>
<?php foreach ($errors as $err): ?><p class="error"><?= e($err) ?></p><?php endforeach; ?>
<form method="post">
  <label>Username <input name="username" value="<?= e($username) ?>"></label>
  <label>Password <input name="password" type="password"></label>
  <button>Register</button>
</form>
<?php require 'footer.php'; ?>
`,
      check: function (text) {
        var e = L.save('register.php', text);
        if (e) return L.bad('Could not save register.php: ' + e);
        var short = L.register('valid_' + Date.now().toString(36).slice(-6), 'abc');
        if (short.status !== 200 || short.body.indexOf('at least 8') === -1) {
          return L.bad('A short password should show: Password must be at least 8 characters.');
        }
        var badName = L.register('bad name!', 'longenough1');
        if (badName.body.indexOf('3 to 30') === -1) return L.bad('An invalid username should show the rule.');
        if (!S.user) return L.bad('Register a user in an earlier step first.');
        var taken = L.register(S.user, 'longenough1');
        if (taken.status !== 200 || taken.body.indexOf('already taken') === -1) {
          return L.bad('A username that exists should be refused with a message.');
        }
        return L.ok('Each mistake now gets a clear message, and nothing is saved until the form is right.');
      }
    },
    {
      title: 'Final review',
      popup: 'The final review checks the forum you built: the pages load, visitors who are signed out are sent to log in, and user text is shown as plain text. Press Save and check. Nothing new is typed in this step.',
      file: null,
      code: null,
      check: function () {
        var problems = [];
        function expect(label, passed) { if (!passed) problems.push(label); }

        expect('the home page loads', L.get('/').status === 200);
        expect('the login page loads', L.get('/login.php').status === 200);
        expect('the register page loads', L.get('/register.php').status === 200);
        expect('the stylesheet loads', L.get('/style.css').status === 200);

        L.forget();
        expect('the profile page asks for a login', L.get('/profile.php').status === 302);
        expect('the new post page asks for a login', L.get('/new_post.php').status === 302);

        var id = makePost('<b>review</b>', 'Final check');
        if (!id) {
          problems.push('a test post could not be created');
        } else {
          var home = L.get('/');
          var page = L.get('/post.php?id=' + id);
          expect('the home page escapes titles', home.body.indexOf('<b>review</b>') === -1 && home.body.indexOf('&lt;b&gt;review') !== -1);
          expect('the post page escapes titles', page.body.indexOf('<b>review</b>') === -1 && page.body.indexOf('&lt;b&gt;review') !== -1);
        }

        if (problems.length) {
          return L.bad('Some checks failed: ' + problems.join('; ') + '. Fix those pages, then press Save and check again.');
        }
        return L.ok('Every page loads, the logins are enforced, and user text is shown safely. Your forum is complete.');
      }
    }
  );
})();
