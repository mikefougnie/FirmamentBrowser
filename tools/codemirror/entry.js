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
import { Prec } from "@codemirror/state";

let sqlSchema = {};
const langs = { html: () => html(), css: () => css(), js: () => javascript(), php: () => php({ baseLanguage: html().language }),
  sql: () => sql({ dialect: MySQL, schema: sqlSchema, upperCaseKeywords: true }), json: () => json(), xml: () => xml(), text: () => [] };

/** Create an editor. lang: html|css|js|php|sql|json|xml|text. onRun: called on Ctrl/Cmd+Enter. */
function create(parent, doc, lang, onChange, onRun) {
  const language = new Compartment(), wrap = new Compartment();
  let curLang = lang;
  const view = new EditorView({
    parent,
    state: EditorState.create({
      doc: doc || "",
      extensions: [basicSetup, keymap.of([indentWithTab]),
        document.documentElement.dataset.theme === "light" ? [] : oneDark,
        Prec.highest(keymap.of([{ key: "Mod-Enter", run: () => { if (onRun) onRun(); return !!onRun; } }])),
        language.of((langs[lang] || langs.text)()), wrap.of([]),
        EditorView.updateListener.of(u => { if (u.docChanged && onChange) onChange(); })],
    }),
  });
  return {
    view,
    get: () => view.state.doc.toString(),
    set: (t) => view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: t } }),
    setLang: (l) => { curLang = l; view.dispatch({ effects: language.reconfigure((langs[l] || langs.text)()) }); },
    /** {table: [columns]} for SQL autocomplete. */
    setSchema: (schema) => { sqlSchema = schema || {}; if (curLang === "sql") view.dispatch({ effects: language.reconfigure(langs.sql()) }); },
    /** Selected text, or the statement under the cursor (between semicolons / blank lines). */
    statement: () => {
      const st = view.state, sel = st.selection.main;
      if (!sel.empty) return st.sliceDoc(sel.from, sel.to);
      const text = st.doc.toString(), pos = sel.head;
      let a = text.lastIndexOf(";", pos - 1) + 1, b = text.indexOf(";", pos);
      if (b < 0) b = text.length; else b++;
      return text.slice(a, b).trim() || text.trim();
    },
    focus: () => view.focus(),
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
