const { invoke } = window.__TAURI__.core;
const url = document.getElementById("url"), msg = document.getElementById("msg"), btn = document.querySelector("button");
invoke("get_server").then(u => { if (u) url.value = u; url.select(); });
document.querySelector("form").onsubmit = async e => {
  e.preventDefault();
  btn.disabled = true; msg.className = ""; msg.textContent = T.checking;
  try { await invoke("set_server", { url: url.value }); }
  catch (err) { msg.className = "err"; msg.textContent = err; }
  btn.disabled = false;
};
