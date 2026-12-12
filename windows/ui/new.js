const { invoke } = window.__TAURI__.core;
const form = document.querySelector("form"), title = document.querySelector(".title"), text = document.querySelector("textarea");
const btn = document.querySelector("button"), msg = document.getElementById("msg");
form.onchange = () => { text.hidden = form.kind.value !== "note"; };
form.onsubmit = async e => {
  e.preventDefault();
  if (!title.value.trim()) return title.focus();
  btn.disabled = true; msg.textContent = "";
  // the Rust side closes this window when it worked
  try { await invoke("create", { kind: form.kind.value, title: title.value, text: text.value }); }
  catch (err) { msg.textContent = err; }
  btn.disabled = false;
};
