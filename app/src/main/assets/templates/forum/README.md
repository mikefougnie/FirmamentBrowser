# Learning Forum

A small PHP + MySQL forum written to be **read and changed**. Every file explains itself in comments.
It has accounts, login, posts (new / edit / delete), comments, profiles with a bio, and pagination.

## Files
| File | What it does | Concepts |
|---|---|---|
| `setup.sql` | Creates the tables | CREATE TABLE, PRIMARY KEY, FOREIGN KEY, CASCADE |
| `config.php` | Database and site settings (the only file to edit for a live host) | |
| `db.php` | Opens the connection; `db_query()` helper | mysqli, **prepared statements** |
| `auth.php` | Sessions, `h()` escaping, login checks, CSRF tokens | sessions, XSS, CSRF |
| `header.php` / `footer.php` | Shared page top and bottom | `require` |
| `index.php` | Post list with authors and comment counts, paginated | JOIN, LEFT JOIN, COUNT, GROUP BY, LIMIT/OFFSET |
| `register.php` | Sign up | INSERT, `password_hash()` |
| `login.php` / `logout.php` | Sessions in and out | SELECT, `password_verify()`, redirects |
| `post.php` | One post, its comments, reply box | Post/Redirect/Get |
| `new_post.php` | Write a post | INSERT, `mysqli_insert_id()` |
| `edit_post.php` | Edit your own post | UPDATE … WHERE, authentication vs **authorization** |
| `delete_post.php` | Delete your own post | DELETE, why deletes use POST |
| `profile.php` | A user's page and bio | UPDATE on another table |
| `style.css` | Looks (light and dark) | CSS variables, `prefers-color-scheme` |

## In Firmament
It's ready to run: the project's database was created and `setup.sql` already ran.
Tap **Open site**, sign up, and post. Edit any file in **Files**, then **Save + reload site**.
Look at the data in **SQL Editor** (database `{{DB_NAME}}`).

## Putting it on your web host
1. In your hosting panel, create a MySQL database and user.
2. Open phpMyAdmin there, choose the database, then the **SQL** tab, paste `setup.sql`, and press **Go**.
3. Edit `config.php` with the host, port (usually 3306), database name, user and password from the panel.
4. Upload the `.php` files and `style.css` with **Firmament → Deploy** (FTP/SFTP) to your `public_html` folder.
   Don't upload `setup.sql` or this README (add them to the deploy profile's *Skip* list).

## Things to try
- **Categories:** a `categories` table, a `category_id` column in `posts`, a JOIN on the home page.
- **Delete comments:** your own, or any comment on your post (authorization again!).
- **Search:** `WHERE title LIKE ?` with `'%' . $q . '%'`.
- **Likes:** a `likes (user_id, post_id)` table with a UNIQUE key on both columns.
- **Admins:** an `is_admin` column; let admins delete anything.
- **Markdown or images:** what new security problems appear?
