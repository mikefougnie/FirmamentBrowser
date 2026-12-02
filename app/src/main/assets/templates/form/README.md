# Message board: a simple form

One page that uses all four web languages together:

| File | Language | What it does |
|---|---|---|
| `setup.sql` | SQL | Creates the `messages` table (already done for you in Firmament) |
| `config.php` | PHP | Database settings (change these on a real host) |
| `index.php` | PHP + SQL + HTML | Shows the form, checks it, saves it (INSERT) and lists messages (SELECT) |
| `script.js` | JavaScript | Checks fields as you type, counts characters, blocks bad sends |
| `style.css` | CSS | Layout, colours, dark mode, error styles |

Database: `{{DB_NAME}}`. Look at the rows in **SQL Editor**.

## Try this
- Add a **phone** field: a column in `setup.sql` (or `ALTER TABLE messages ADD phone VARCHAR(30)` in SQL Editor), an input, a check in PHP *and* JS, and add it to the INSERT.
- Add a **delete** button next to each message (hint: `DELETE FROM messages WHERE id = ?`, sent with POST).
- Show messages **oldest first**, or only the last 5.
- Change `--accent` in `style.css`, then **Save + reload site**.
- Open the inspector (F12) to see the `console.log` from `script.js`.
