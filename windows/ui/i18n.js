// UI text. The Rust side picks the language (Windows display language, see src-tauri/src/i18n.rs) and sets
// window.LANG before this runs. To add a language, copy the "en" block (and add it in i18n.rs too).
const STRINGS = {
  en: {
    offlineTip: "Server unreachable – showing the last known state", clearDone: "Clear done",
    hide: "Hide (bring it back from the tray icon)", addEnter: "Add and press Enter", name: "Name",
    start: "Start", weeksShort: "wk", add: "Add", noServer: "Can't reach the server", nothing: "Nothing to do",
    del: "Delete", setupHeading: "List server address",
    setupHelp: "Address of the listy-web page, e.g. <code>http://myserver:8770</code> (over Tailscale).",
    save: "Save", checking: "Checking…", edit: "Edit", cancel: "Cancel", title: "Title", noteText: "Text",
    list: "List", dated: "List with dates", note: "Note", withDates: "Items have dates", create: "Create",
    really: "Really delete?", newHeading: "New",
    conflict: "This was changed elsewhere meanwhile. Save again to replace that version with yours.",
    span: (n, u) => u === "w" ? `${n} ${n === 1 ? "week" : "weeks"}` : `${n} ${n === 1 ? "day" : "days"}`,
  },
  pl: {
    offlineTip: "Serwer niedostępny – pokazuję ostatni znany stan", clearDone: "Usuń zrobione",
    hide: "Ukryj (przywrócisz z ikony w zasobniku)", addEnter: "Dodaj i naciśnij Enter", name: "Nazwa",
    start: "Start", weeksShort: "tyg.", add: "Dodaj", noServer: "Brak połączenia z serwerem", nothing: "Nic do zrobienia",
    del: "Usuń", setupHeading: "Adres serwera list",
    setupHelp: "Adres strony listy-web, np. <code>http://mojserwer:8770</code> (przez Tailscale).",
    save: "Zapisz", checking: "Sprawdzam…", edit: "Edytuj", cancel: "Anuluj", title: "Tytuł", noteText: "Treść",
    list: "Lista", dated: "Lista z datami", note: "Notatka", withDates: "Pozycje mają daty", create: "Utwórz",
    really: "Na pewno usunąć?", newHeading: "Nowa",
    conflict: "W międzyczasie zmieniono to gdzie indziej. Zapisz ponownie, by zastąpić tamtą wersję swoją.",
    span: (n, u) => u === "w" ? `${n} tyg.` : `${n} ${n === 1 ? "dzień" : "dni"}`,
  },
};
const LANG = STRINGS[window.LANG] ? window.LANG : "en";
const T = STRINGS[LANG];
document.documentElement.lang = LANG;
for (const el of document.querySelectorAll("[data-t]")) el.textContent = T[el.dataset.t];
for (const el of document.querySelectorAll("[data-t-html]")) el.innerHTML = T[el.dataset.tHtml];
for (const el of document.querySelectorAll("[data-t-title]")) el.title = T[el.dataset.tTitle];
for (const el of document.querySelectorAll("[data-t-placeholder]")) el.placeholder = T[el.dataset.tPlaceholder];

const dmy = iso => iso.split("-").reverse().join(".");
// "start 10.10.2026 · +6 weeks"; servers older than the neutral fields only send Polish text
const startLine = it => it.start ? `${T.start.toLowerCase()} ${dmy(it.start)} · +${T.span(it.spanN, it.spanUnit)}`
  : `start ${it.startText} · +${it.span}`;
const fromText = it => it.start ? `${dmy(it.start)} + ${T.span(it.spanN, it.spanUnit)}` : it.from;
