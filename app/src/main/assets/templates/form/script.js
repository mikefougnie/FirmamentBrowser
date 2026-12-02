// ============================================================
// script.js: runs in the visitor's browser.
// It checks the form while you type and counts characters.
// The server (index.php) checks again, because JavaScript can
// be switched off or bypassed.
// ============================================================

const form = document.getElementById('message-form');
const message = form.elements.message;
const chars = document.getElementById('chars');

// Show or clear the error text under a field.
function showError(field, text) {
  form.querySelector(`.error[data-for="${field}"]`).textContent = text;
  form.elements[field].classList.toggle('invalid', text !== '');
}

// The same rules as the server, written in JavaScript.
function check(field) {
  const value = form.elements[field].value.trim();
  if (field === 'name' && value === '') return 'Please enter your name.';
  if (field === 'email' && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value)) return 'That email doesn\'t look right.';
  if (field === 'message' && value === '') return 'Please write a message.';
  return '';
}

// Live character counter.
function updateCounter() {
  chars.textContent = message.value.length;
  chars.parentElement.classList.toggle('near-limit', message.value.length > 450);
}
message.addEventListener('input', updateCounter);
updateCounter();

// Check each field when you leave it ("blur").
['name', 'email', 'message'].forEach(field => {
  form.elements[field].addEventListener('blur', () => showError(field, check(field)));
});

// On submit: check everything; stop the send if anything's wrong.
form.addEventListener('submit', event => {
  let ok = true;
  ['name', 'email', 'message'].forEach(field => {
    const error = check(field);
    showError(field, error);
    if (error) ok = false;
  });
  if (!ok) {
    event.preventDefault();                       // don't send the form
    form.querySelector('.invalid')?.focus();      // jump to the first problem
  }
});

console.log('script.js loaded. Open the inspector (F12) to see this.');
