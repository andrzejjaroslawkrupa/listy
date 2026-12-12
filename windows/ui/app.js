// One list per window. The Rust side polls listy-web and sends "lists" events to every window.
const { invoke } = window.__TAURI__.core;
const { listen } = window.__TAURI__.event;
const ID = window.LIST_ID;
const $ = s => document.querySelector(s);
const ul = $("ul"), form = $("form:not(.editor)"), inp = $(".name"), when = $(".when");
const start = $(".start"), weeks = $(".weeks"), statusEl = $(".status");
const noteEl = $(".note"), editor = $(".editor"), editBtn = $(".editnote"), noteTitle = $(".notetitle"), noteText = $("textarea");
let lastJson = "", online = false, dated = false;
let note = null, rev, editing = false;  // note = last version from the server; rev = the one a save replaces

const today = () => { const d = new Date(); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 10); };
const showError = msg => { statusEl.textContent = msg || ""; };

async function act(action, body) {
  if (!online) return;
  try {
    const r = await invoke("act", { list: ID, action, body: body || {} });
    showError(r.status === 409 ? "" : r.error || "");  // 409: list changed meanwhile, fresh data already shown
  } catch (e) { showError(T.noServer); }
}

function setLocked(locked) {
  document.body.classList.toggle("unlocked", !locked);
  for (const el of document.querySelectorAll("[data-drag]")) {
    if (locked) el.removeAttribute("data-tauri-drag-region");
    else el.setAttribute("data-tauri-drag-region", "");
  }
}

function setOnline(on) {
  online = on;
  $(".offline").hidden = on;
  for (const el of form.querySelectorAll("input, button")) el.disabled = !on;
  for (const b of [editBtn, editor.querySelector("button")]) b.disabled = !on;
  if (on && statusEl.textContent === T.noServer) showError("");
}

function setEditing(on) {
  editing = on;
  editor.hidden = !on;
  noteEl.hidden = on;
  $("header h2").style.visibility = on ? "hidden" : "";
  editBtn.hidden = on;
  if (on) {
    rev = note.rev; noteTitle.value = note.title; noteText.value = note.text;
    noteText.focus();
  } else showError("");
}

// the text being edited is never touched by polling; a save on top of someone else's change is refused once (409)
async function saveNote() {
  if (!online || !noteTitle.value.trim()) return;
  const btn = editor.querySelector("button");
  btn.disabled = true;
  try {
    const r = await invoke("act", { list: ID, action: "save", body: { title: noteTitle.value, text: noteText.value, rev } });
    if (r.status === 200) setEditing(false);
    else if (r.status === 409) { rev = undefined; showError(T.conflict); }
    else showError(r.error);
  } catch (e) { showError(online ? String(e) : T.noServer); }
  btn.disabled = !online;
}

function renderNote(list) {
  note = list;
  document.title = list.title;
  $(".title").textContent = list.title;
  noteEl.textContent = list.text;
  ul.hidden = form.hidden = true;
  noteEl.hidden = editing;
  editBtn.hidden = editing;
}

function render(lists) {
  const list = (lists || []).find(l => l.id === ID);
  if (!list) {  // note deleted on the server
    if (note && !editing && lists) invoke("hide_list", { id: ID });
    return;
  }
  if (list.type === "note") return renderNote(list);
  const json = JSON.stringify(list);
  if (json === lastJson) return;
  lastJson = json;
  document.title = list.title;
  $(".title").textContent = list.title;
  $(".count").textContent = list.items.filter(i => i.kind === "task" && !i.done).length || "";
  $(".clear").hidden = !list.items.some(i => i.done);
  if (list.dated !== dated) {
    dated = list.dated;
    when.hidden = !dated;
    inp.placeholder = dated ? T.name : T.addEnter;
  }
  ul.replaceChildren();
  if (!list.items.length) {
    const li = document.createElement("li"); li.className = "empty"; li.textContent = T.nothing;
    ul.appendChild(li);
  }
  for (const it of list.items) {
    const li = document.createElement("li");
    const span = document.createElement("span"); span.className = "text"; span.textContent = it.text;
    if (it.kind !== "task") {
      li.className = it.kind === "heading" ? "heading" : "note";
      li.append(span); ul.appendChild(li); continue;
    }
    li.className = "task" + (it.done ? " done" : "");
    const cb = document.createElement("input"); cb.type = "checkbox"; cb.checked = it.done;
    const del = document.createElement("button"); del.className = "icon del"; del.title = T.del; del.textContent = "✕";
    const raw = it.raw ?? it.text;
    li.onclick = e => { if (e.target !== del) { e.preventDefault(); act("toggle", { line: it.line, text: raw }); } };
    del.onclick = e => { e.stopPropagation(); act("delete", { line: it.line, text: raw }); };
    li.append(cb, span);
    if (it.start || it.startText) {
      const sub = document.createElement("span"); sub.className = "sub";
      sub.textContent = startLine(it);
      span.append(sub);
    }
    if (it.dueText) {
      const due = document.createElement("span");
      due.className = "due " + (it.status || "");
      due.textContent = it.dueText;
      due.title = fromText(it) ? `${fromText(it)} = ${it.dueText}` : it.dueText;
      li.append(due);
    }
    li.append(del);
    ul.appendChild(li);
  }
}

start.value = today();
inp.addEventListener("focus", () => { if (dated && !inp.value) start.value = today(); });
form.onsubmit = e => {
  e.preventDefault();
  const name = inp.value.trim();
  if (!name || !online) return;
  let text = name;
  if (dated) {
    if (!start.value) return;
    const [y, m, d] = start.value.split("-");
    const w = parseInt(weeks.value, 10) || 0;
    text += ` @${d}.${m}.${y}` + (w > 0 ? `+${w}w` : "");
    start.value = today(); weeks.value = 6;
  }
  act("add", { text });
  inp.value = "";
};
editBtn.onclick = () => { if (online) setEditing(true); };
editor.onsubmit = e => { e.preventDefault(); saveNote(); };
editor.querySelector(".cancel").onclick = () => setEditing(false);
$(".clear").onclick = () => act("clear");
$(".hide").onclick = () => invoke("hide_list", { id: ID });
document.addEventListener("contextmenu", e => { if (!e.target.closest("input, textarea, .note")) e.preventDefault(); });

listen("lists", e => { setOnline(e.payload.online); render(e.payload.lists); });
listen("locked", e => setLocked(e.payload));
invoke("current").then(s => { setLocked(s.locked); setOnline(s.online); render(s.lists); });
