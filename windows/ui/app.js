// One list per window. The Rust side polls listy-web and sends "lists" events to every window.
const { invoke } = window.__TAURI__.core;
const { listen } = window.__TAURI__.event;
const ID = window.LIST_ID;
const $ = s => document.querySelector(s);
const ul = $("ul"), form = $("form:not(.editor)"), inp = $(".name"), when = $(".when");
const start = $(".start"), weeks = $(".weeks"), statusEl = $(".status");
const noteEl = $(".note"), editor = $(".editor"), editBtn = $(".editbtn"), noteTitle = $(".notetitle"), noteText = $("textarea");
const datesBox = $(".dates input"), removeBtn = $(".remove");
let lastJson = "", online = false, dated = false;
let item = null, rev, editing = false;  // item = this list or note as last seen; rev = the note version a save replaces
const isNote = () => item.type === "note";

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
  for (const b of [editBtn, editor.querySelector("button"), removeBtn]) b.disabled = !on;
  if (on && statusEl.textContent === T.noServer) showError("");
}

// the form for a note's title and text, or a list's title and whether its items have dates
function setEditing(on) {
  editing = on;
  editor.hidden = !on;
  $("header h2").style.visibility = on ? "hidden" : "";
  removeBtn.textContent = T.del;
  if (on) {
    rev = isNote() ? item.rev : undefined;
    noteTitle.value = item.title; noteText.value = item.text || ""; datesBox.checked = item.dated;
    noteText.hidden = !isNote(); $(".dates").hidden = isNote();
  } else showError("");
  showParts();
  if (on) (isNote() ? noteText : noteTitle).focus();
}

function showParts() {
  editBtn.hidden = editing;
  noteEl.hidden = editing || !isNote();
  ul.hidden = form.hidden = editing || isNote();
  $(".clear").hidden = editing || isNote() || !item.items.some(i => i.done);
}

// what is being typed is never touched by polling; a save on top of someone else's change is refused once (409)
async function change(action, body) {
  if (!online) return;
  const buttons = editor.querySelectorAll("button");
  buttons.forEach(b => { b.disabled = true; });
  try {
    const r = await invoke("act", { list: ID, action, body });
    if (r.status === 200) setEditing(false);
    else if (r.status === 409) { rev = undefined; showError(T.conflict); }
    else showError(r.error);
    if (r.status === 200 && action === "remove") invoke("hide_list", { id: ID });
  } catch (e) { showError(online ? String(e) : T.noServer); }
  buttons.forEach(b => { b.disabled = false; });
  setOnline(online);
}

function render(lists) {
  const list = (lists || []).find(l => l.id === ID);
  if (!list) {  // deleted on the server
    if (item && !editing && lists) invoke("hide_list", { id: ID });
    return;
  }
  const json = JSON.stringify(list);
  if (json === lastJson) return;
  lastJson = json;
  item = list;
  showParts();
  document.title = list.title;
  $(".title").textContent = list.title;
  if (isNote()) { noteEl.textContent = list.text; return; }
  $(".count").textContent = list.items.filter(i => i.kind === "task" && !i.done).length || "";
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
editBtn.onclick = () => { if (online && item) setEditing(true); };
editor.onsubmit = e => {
  e.preventDefault();
  if (!noteTitle.value.trim()) return;
  if (isNote()) change("save", { title: noteTitle.value, text: noteText.value, rev });
  else change("rename", { title: noteTitle.value, dated: datesBox.checked });
};
removeBtn.onclick = () => {  // second click confirms
  if (removeBtn.textContent === T.really) change("remove", { rev });
  else removeBtn.textContent = T.really;
};
editor.querySelector(".cancel").onclick = () => setEditing(false);
$(".clear").onclick = () => act("clear");
$(".hide").onclick = () => invoke("hide_list", { id: ID });
document.addEventListener("contextmenu", e => { if (!e.target.closest("input, textarea, .note")) e.preventDefault(); });

listen("lists", e => { setOnline(e.payload.online); render(e.payload.lists); });
listen("locked", e => setLocked(e.payload));
invoke("current").then(s => { setLocked(s.locked); setOnline(s.online); render(s.lists); });
