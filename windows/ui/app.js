// One list per window. The Rust side polls listy-web and sends "lists" events to every window.
const { invoke } = window.__TAURI__.core;
const { listen } = window.__TAURI__.event;
const ID = window.LIST_ID;
const $ = s => document.querySelector(s);
const ul = $("ul"), form = $("form"), inp = $(".name"), when = $(".when");
const start = $(".start"), weeks = $(".weeks"), statusEl = $(".status");
let lastJson = "", online = false, dated = false;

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
  if (on && statusEl.textContent === T.noServer) showError("");
}

function render(lists) {
  const list = (lists || []).find(l => l.id === ID);
  if (!list) return;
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
$(".clear").onclick = () => act("clear");
$(".hide").onclick = () => invoke("hide_list", { id: ID });
document.addEventListener("contextmenu", e => { if (!e.target.closest("input")) e.preventDefault(); });

listen("lists", e => { setOnline(e.payload.online); render(e.payload.lists); });
listen("locked", e => setLocked(e.payload));
invoke("current").then(s => { setLocked(s.locked); setOnline(s.online); render(s.lists); });
