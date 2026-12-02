import { EditorView, basicSetup } from "codemirror";
import { EditorState, Compartment } from "@codemirror/state";
import { keymap } from "@codemirror/view";
import { indentWithTab } from "@codemirror/commands";
import { html } from "@codemirror/lang-html";
import { css } from "@codemirror/lang-css";
import { javascript } from "@codemirror/lang-javascript";
import { php } from "@codemirror/lang-php";
import { sql, MySQL } from "@codemirror/lang-sql";
import { json } from "@codemirror/lang-json";
import { xml } from "@codemirror/lang-xml";
import { oneDark } from "@codemirror/theme-one-dark";
import { openSearchPanel } from "@codemirror/search";

const langs = { html: () => html(), css: () => css(), js: () => javascript(), php: () => php(),
  sql: () => sql({ dialect: MySQL }), json: () => json(), xml: () => xml(), text: () => [] };

/** Create an editor. lang: html|css|js|php|sql|json|xml|text */
function create(parent, doc, lang, onChange) {
  const language = new Compartment(), wrap = new Compartment();
  const view = new EditorView({
    parent,
    state: EditorState.create({
      doc: doc || "",
      extensions: [basicSetup, keymap.of([indentWithTab]), oneDark,
        language.of((langs[lang] || langs.text)()), wrap.of([]),
        EditorView.updateListener.of(u => { if (u.docChanged && onChange) onChange(); })],
    }),
  });
  return {
    view,
    get: () => view.state.doc.toString(),
    set: (t) => view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: t } }),
    setLang: (l) => view.dispatch({ effects: language.reconfigure((langs[l] || langs.text)()) }),
    setWrap: (on) => view.dispatch({ effects: wrap.reconfigure(on ? EditorView.lineWrapping : []) }),
    selection: () => { const s = view.state.selection.main; return view.state.sliceDoc(s.from, s.to); },
    insert: (t) => view.dispatch(view.state.replaceSelection(t)),
    find: () => openSearchPanel(view),
  };
}
/** Guess language from URL / mime. */
function guessLang(url, mime) {
  const s = ((mime || "") + " " + (url || "")).toLowerCase();
  if (/php/.test(s)) return "php";
  if (/sql/.test(s)) return "sql";
  if (/css/.test(s)) return "css";
  if (/json/.test(s)) return "json";
  if (/javascript|ecmascript|\.m?js\b/.test(s)) return "js";
  if (/xml|svg/.test(s)) return "xml";
  if (/html|^\s*$/.test(s) || /\/$/.test(url || "")) return "html";
  return "text";
}
window.CM = { create, guessLang };
