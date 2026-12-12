// Listy: todo lists on the Windows desktop. One frameless window per list that sits on the desktop
// (behind other windows), like the Plasma widget. All data comes from listy-web over HTTP:
// one background thread polls GET /api/lists every 3 s and pushes the result to every window.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::{
    fs,
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, Ordering},
        Mutex,
    },
    thread,
    time::Duration,
};
use tauri::{
    menu::{CheckMenuItem, Menu, MenuItem, PredefinedMenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    AppHandle, Emitter, Manager, PhysicalPosition, PhysicalSize, WebviewUrl, WebviewWindow,
    WebviewWindowBuilder, WindowEvent, Wry,
};
use tauri_plugin_autostart::{MacosLauncher, ManagerExt};

mod i18n;
use i18n::{tr, tr1};

const POLL: Duration = Duration::from_secs(3);
const ACTIONS: [&str; 8] = ["add", "edit", "toggle", "delete", "clear", "save", "rename", "remove"];

#[derive(Serialize, Deserialize, Clone, Copy, PartialEq)]
struct Place {
    x: i32,
    y: i32,
    w: u32,
    h: u32,
}

#[derive(Serialize, Deserialize, Clone)]
struct ListCfg {
    id: String,
    #[serde(default)]
    title: String,
    #[serde(default)]
    visible: bool,
    #[serde(default)]
    place: Option<Place>,
}

#[derive(Serialize, Deserialize, Clone, Default)]
struct Config {
    /// listy-web address, e.g. http://myserver:8770
    #[serde(default)]
    url: String,
    /// windows can't be moved or resized
    #[serde(default)]
    locked: bool,
    /// lists seen on the server, in server order
    #[serde(default)]
    lists: Vec<ListCfg>,
}

struct AppState {
    dir: PathBuf,
    agent: ureq::Agent,
    cfg: Mutex<Config>,
    dirty: AtomicBool,
    online: AtomicBool,
    snapshot: Mutex<Value>,
    checks: Mutex<Vec<(String, CheckMenuItem<Wry>)>>,
    lock_item: Mutex<Option<CheckMenuItem<Wry>>>,
}

fn st(app: &AppHandle) -> tauri::State<'_, AppState> {
    app.state::<AppState>()
}

fn label(id: &str) -> String {
    let safe: String = id
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '_' { c } else { '-' })
        .collect();
    format!("list-{safe}")
}

fn read_json<T: for<'de> Deserialize<'de>>(path: &PathBuf) -> Option<T> {
    serde_json::from_str(&fs::read_to_string(path).ok()?).ok()
}

fn write_json(path: &PathBuf, v: &impl Serialize) {
    if let Ok(s) = serde_json::to_string_pretty(v) {
        let tmp = path.with_extension("tmp");
        if fs::write(&tmp, s).is_ok() {
            let _ = fs::rename(&tmp, path);
        }
    }
}

fn save_config(app: &AppHandle) {
    let s = st(app);
    if s.dirty.swap(false, Ordering::SeqCst) {
        let cfg = s.cfg.lock().unwrap().clone();
        write_json(&s.dir.join("config.json"), &cfg);
    }
}

// ---------- HTTP ----------

fn request(agent: &ureq::Agent, url: &str, path: &str, body: Option<&Value>) -> Result<(u16, Value), String> {
    let full = format!("{}{}", url.trim_end_matches('/'), path);
    let res = match body {
        None => agent.get(&full).call(),
        Some(b) => agent.post(&full).set("X-Todo", "1").send_json(b.clone()),
    };
    let resp = match res {
        Ok(r) => r,
        Err(ureq::Error::Status(_, r)) => r,
        Err(e) => return Err(e.to_string()),
    };
    let code = resp.status();
    let v: Value = resp.into_json().map_err(|e| format!("HTTP {code}: {e}"))?;
    Ok((code, v))
}

/// New data from the server (or the offline cache): remember it, update the list set, tell the windows.
fn publish(app: &AppHandle, lists: Value, online: bool) {
    let s = st(app);
    let changed = {
        let mut snap = s.snapshot.lock().unwrap();
        if *snap != lists {
            *snap = lists.clone();
            true
        } else {
            false
        }
    };
    let was_online = s.online.swap(online, Ordering::SeqCst);
    if changed {
        write_json(&s.dir.join("cache.json"), &lists);
        sync_lists(app, &lists);
    }
    if changed || was_online != online {
        let _ = app.emit("lists", json!({ "online": online, "lists": lists }));
    }
}

fn go_offline(app: &AppHandle) {
    let s = st(app);
    if s.online.swap(false, Ordering::SeqCst) {
        let lists = s.snapshot.lock().unwrap().clone();
        let _ = app.emit("lists", json!({ "online": false, "lists": lists }));
    }
}

fn refresh(app: &AppHandle) {
    let s = st(app);
    let url = s.cfg.lock().unwrap().url.clone();
    if url.is_empty() {
        return;
    }
    match request(&s.agent, &url, "/api/lists", None) {
        Ok((200, v)) if v.is_array() => publish(app, v, true),
        _ => go_offline(app),
    }
}

/// Add lists that are new on the server (all shown on the very first run, hidden later), keep titles current,
/// forget deleted ones (their window hides itself, unless it is being edited).
fn sync_lists(app: &AppHandle, lists: &Value) {
    let s = st(app);
    let mut menu_changed = false;
    {
        let mut cfg = s.cfg.lock().unwrap();
        let first = cfg.lists.is_empty();
        let before = cfg.lists.len();
        if let Some(on_server) = lists.as_array() {
            cfg.lists.retain(|c| on_server.iter().any(|l| l["id"] == c.id.as_str()));
        }
        menu_changed |= cfg.lists.len() != before;
        for l in lists.as_array().into_iter().flatten() {
            let id = l["id"].as_str().unwrap_or_default().to_string();
            let title = l["title"].as_str().unwrap_or(&id).to_string();
            if id.is_empty() {
                continue;
            }
            match cfg.lists.iter_mut().find(|c| c.id == id) {
                Some(c) if c.title != title => {
                    c.title = title;
                    menu_changed = true;
                }
                Some(_) => {}
                None => {
                    cfg.lists.push(ListCfg { id, title, visible: first, place: None });
                    menu_changed = true;
                }
            }
        }
    }
    if menu_changed {
        s.dirty.store(true, Ordering::SeqCst);
        rebuild_tray(app);
    }
    open_visible(app);
}

// ---------- windows ----------

fn on_screen(w: &WebviewWindow, p: &Place) -> bool {
    w.available_monitors().unwrap_or_default().iter().any(|m| {
        let (mp, ms) = (m.position(), m.size());
        let (x, y) = (p.x + 40, p.y + 20); // a grabbable bit of the header must be visible
        x >= mp.x && y >= mp.y && x < mp.x + ms.width as i32 && y < mp.y + ms.height as i32
    })
}

fn open_visible(app: &AppHandle) {
    let lists = st(app).cfg.lock().unwrap().lists.clone();
    for (n, l) in lists.iter().enumerate() {
        if l.visible {
            show_window(app, l, n);
        }
    }
}

fn show_window(app: &AppHandle, l: &ListCfg, index: usize) {
    if let Some(w) = app.get_webview_window(&label(&l.id)) {
        let _ = w.unminimize();
        let _ = w.show();
        return;
    }
    let locked = st(app).cfg.lock().unwrap().locked;
    let init = format!("window.LIST_ID = {}; window.LANG = \"{}\";", serde_json::to_string(&l.id).unwrap(), i18n::lang().code());
    let built = WebviewWindowBuilder::new(app, label(&l.id), WebviewUrl::App("index.html".into()))
        .title(if l.title.is_empty() { &l.id } else { &l.title })
        .inner_size(340.0, 440.0)
        .min_inner_size(220.0, 140.0)
        .position(40.0 + 360.0 * index as f64, 60.0)
        .decorations(false)
        .transparent(true)
        .shadow(false)
        .skip_taskbar(true)
        .always_on_bottom(true)
        .resizable(!locked)
        .visible(false)
        .initialization_script(&init)
        .build();
    let w = match built {
        Ok(w) => w,
        Err(e) => {
            eprintln!("window {}: {e}", l.id);
            return;
        }
    };
    if let Some(p) = l.place {
        if on_screen(&w, &p) {
            let _ = w.set_size(PhysicalSize::new(p.w, p.h));
            let _ = w.set_position(PhysicalPosition::new(p.x, p.y));
        }
    }
    let (handle, id) = (app.clone(), l.id.clone());
    w.on_window_event(move |ev| match ev {
        // minimised windows report -32000 / 0x0: ignore those
        WindowEvent::Moved(p) if p.x > -30000 && p.y > -30000 => {
            remember(&handle, &id, |pl| {
                pl.x = p.x;
                pl.y = p.y;
            })
        }
        WindowEvent::Resized(sz) if sz.width > 0 && sz.height > 0 => remember(&handle, &id, |pl| {
            pl.w = sz.width;
            pl.h = sz.height;
        }),
        WindowEvent::CloseRequested { api, .. } => {
            api.prevent_close();
            set_visible(&handle, &id, false);
        }
        _ => {}
    });
    let _ = w.show();
}

fn remember(app: &AppHandle, id: &str, f: impl FnOnce(&mut Place)) {
    let s = st(app);
    let mut cfg = s.cfg.lock().unwrap();
    if let Some(l) = cfg.lists.iter_mut().find(|l| l.id == id) {
        let mut p = l.place.unwrap_or(Place { x: 0, y: 0, w: 340, h: 440 });
        f(&mut p);
        if l.place != Some(p) {
            l.place = Some(p);
            s.dirty.store(true, Ordering::SeqCst);
        }
    }
}

fn set_visible(app: &AppHandle, id: &str, visible: bool) {
    let s = st(app);
    let entry = {
        let mut cfg = s.cfg.lock().unwrap();
        let pos = cfg.lists.iter().position(|l| l.id == id);
        pos.map(|n| {
            cfg.lists[n].visible = visible;
            (n, cfg.lists[n].clone())
        })
    };
    let Some((n, l)) = entry else {
        // a deleted list is no longer in the config, but its window may still be open
        if let (false, Some(w)) = (visible, app.get_webview_window(&label(id))) {
            let _ = w.hide();
        }
        return;
    };
    s.dirty.store(true, Ordering::SeqCst);
    let item = s.checks.lock().unwrap().iter().find(|(i, _)| i == id).map(|(_, c)| c.clone());
    if let Some(c) = item {
        let _ = c.set_checked(visible);
    }
    if visible {
        show_window(app, &l, n);
    } else if let Some(w) = app.get_webview_window(&label(id)) {
        let _ = w.hide();
    }
}

fn set_locked(app: &AppHandle, locked: bool) {
    let s = st(app);
    s.cfg.lock().unwrap().locked = locked;
    s.dirty.store(true, Ordering::SeqCst);
    let item = s.lock_item.lock().unwrap().clone();
    if let Some(c) = item {
        let _ = c.set_checked(locked);
    }
    for (label, w) in app.webview_windows() {
        if label.starts_with("list-") {
            let _ = w.set_resizable(!locked);
        }
    }
    let _ = app.emit("locked", locked);
}

fn open_new(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("new") {
        let _ = w.unminimize();
        let _ = w.set_focus();
        return;
    }
    let built = WebviewWindowBuilder::new(app, "new", WebviewUrl::App("new.html".into()))
        .title(tr("new_title"))
        .inner_size(420.0, 400.0)
        .center()
        .initialization_script(format!("window.LANG = \"{}\";", i18n::lang().code()))
        .build();
    if let Err(e) = built {
        eprintln!("new window: {e}");
    }
}

fn open_setup(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("setup") {
        let _ = w.unminimize();
        let _ = w.show();
        let _ = w.set_focus();
        return;
    }
    let _ = WebviewWindowBuilder::new(app, "setup", WebviewUrl::App("setup.html".into()))
        .title(tr("setup_title"))
        .initialization_script(&format!("window.LANG = \"{}\";", i18n::lang().code()))
        .inner_size(440.0, 250.0)
        .resizable(false)
        .center()
        .build();
}

// ---------- tray ----------

fn build_menu(app: &AppHandle) -> tauri::Result<Menu<Wry>> {
    let s = st(app);
    let cfg = s.cfg.lock().unwrap().clone();
    let menu = Menu::new(app)?;
    let mut checks = Vec::new();
    for l in &cfg.lists {
        let text = if l.title.is_empty() { &l.id } else { &l.title };
        let item = CheckMenuItem::with_id(app, format!("list:{}", l.id), text, true, l.visible, None::<&str>)?;
        menu.append(&item)?;
        checks.push((l.id.clone(), item));
    }
    if cfg.lists.is_empty() {
        menu.append(&MenuItem::with_id(app, "none", tr("no_lists"), false, None::<&str>)?)?;
    }
    menu.append(&PredefinedMenuItem::separator(app)?)?;
    menu.append(&MenuItem::with_id(app, "new", tr("new"), true, None::<&str>)?)?;
    menu.append(&MenuItem::with_id(app, "show", tr("show"), true, None::<&str>)?)?;
    let lock = CheckMenuItem::with_id(app, "lock", tr("lock"), true, cfg.locked, None::<&str>)?;
    menu.append(&lock)?;
    let auto = app.autolaunch().is_enabled().unwrap_or(false);
    menu.append(&CheckMenuItem::with_id(app, "autostart", tr("autostart"), true, auto, None::<&str>)?)?;
    menu.append(&MenuItem::with_id(app, "server", tr("server"), true, None::<&str>)?)?;
    menu.append(&PredefinedMenuItem::separator(app)?)?;
    menu.append(&MenuItem::with_id(app, "quit", tr("quit"), true, None::<&str>)?)?;
    *s.checks.lock().unwrap() = checks;
    *s.lock_item.lock().unwrap() = Some(lock);
    Ok(menu)
}

fn rebuild_tray(app: &AppHandle) {
    if let (Some(tray), Ok(menu)) = (app.tray_by_id("main"), build_menu(app)) {
        let _ = tray.set_menu(Some(menu));
    }
}

fn on_menu(app: &AppHandle, id: &str) {
    match id {
        "new" => open_new(app),
        "show" => open_visible(app),
        "lock" => {
            let locked = st(app).cfg.lock().unwrap().locked;
            set_locked(app, !locked);
        }
        "autostart" => {
            let al = app.autolaunch();
            let _ = if al.is_enabled().unwrap_or(false) { al.disable() } else { al.enable() };
            rebuild_tray(app);
        }
        "server" => open_setup(app),
        "quit" => {
            save_config(app);
            app.exit(0);
        }
        _ => {
            if let Some(list) = id.strip_prefix("list:") {
                let visible = st(app).cfg.lock().unwrap().lists.iter().any(|l| l.id == list && l.visible);
                set_visible(app, list, !visible);
            }
        }
    }
}

// ---------- commands for the pages ----------

#[tauri::command]
fn current(app: AppHandle) -> Value {
    let s = st(&app);
    let locked = s.cfg.lock().unwrap().locked;
    let lists = s.snapshot.lock().unwrap().clone();
    json!({ "online": s.online.load(Ordering::SeqCst), "locked": locked, "lists": lists })
}

#[tauri::command]
async fn act(app: AppHandle, list: String, action: String, body: Value) -> Result<Value, String> {
    let known = st(&app).snapshot.lock().unwrap().as_array().into_iter().flatten().any(|l| l["id"] == list.as_str());
    if !known || !ACTIONS.contains(&action.as_str()) {
        return Err(tr("bad_action").into());
    }
    let (agent, url) = {
        let s = st(&app);
        let url = s.cfg.lock().unwrap().url.clone();
        (s.agent.clone(), url)
    };
    let path = format!("/api/{list}/{action}");
    let res = tauri::async_runtime::spawn_blocking(move || request(&agent, &url, &path, Some(&body)))
        .await
        .map_err(|e| e.to_string())?;
    match res {
        Ok((code, v)) => {
            if v["lists"].is_array() {
                publish(&app, v["lists"].clone(), true);
            }
            Ok(json!({ "status": code, "error": v["error"] }))
        }
        Err(e) => {
            go_offline(&app);
            Err(e)
        }
    }
}

/// Create a list or note on the server and show it on this PC.
#[tauri::command]
async fn create(app: AppHandle, kind: String, title: String, text: String) -> Result<(), String> {
    let (agent, url) = {
        let s = st(&app);
        let url = s.cfg.lock().unwrap().url.clone();
        (s.agent.clone(), url)
    };
    let body = json!({ "type": kind, "title": title, "text": text });
    let (code, v) = tauri::async_runtime::spawn_blocking(move || request(&agent, &url, "/api/new", Some(&body)))
        .await
        .map_err(|e| e.to_string())?
        .map_err(|e| tr1("no_connection", e))?;
    if code == 404 {
        return Err(tr("server_old").into());
    }
    let Some(id) = v["id"].as_str().filter(|_| code == 200) else {
        return Err(v["error"].as_str().unwrap_or("?").to_string());
    };
    publish(&app, v["lists"].clone(), true);
    set_visible(&app, id, true);
    if let Some(w) = app.get_webview_window("new") {
        let _ = w.destroy();
    }
    Ok(())
}

#[tauri::command]
fn hide_list(app: AppHandle, id: String) {
    set_visible(&app, &id, false);
}

#[tauri::command]
fn get_server(app: AppHandle) -> String {
    st(&app).cfg.lock().unwrap().url.clone()
}

/// Check the address answers like listy-web, then use it.
#[tauri::command]
async fn set_server(app: AppHandle, url: String) -> Result<(), String> {
    let mut url = url.trim().trim_end_matches('/').to_string();
    if url.is_empty() {
        return Err(tr("enter_url").into());
    }
    if !url.contains("://") {
        url = format!("http://{url}");
    }
    let agent = st(&app).agent.clone();
    let test = url.clone();
    let res = tauri::async_runtime::spawn_blocking(move || request(&agent, &test, "/api/lists", None))
        .await
        .map_err(|e| e.to_string())?;
    let lists = match res {
        Ok((200, v)) if v.is_array() => v,
        Ok((403, _)) => return Err(tr("forbidden").into()),
        Ok((code, _)) => return Err(tr1("not_listy_web", code)),
        Err(e) => return Err(tr1("no_connection", e)),
    };
    let s = st(&app);
    let changed = {
        let mut cfg = s.cfg.lock().unwrap();
        let changed = cfg.url != url;
        cfg.url = url;
        if changed {
            cfg.lists.clear(); // a different server: start over with its lists
        }
        changed
    };
    s.dirty.store(true, Ordering::SeqCst);
    save_config(&app);
    if changed {
        for (label, w) in app.webview_windows() {
            if label.starts_with("list-") {
                let _ = w.destroy();
            }
        }
        *s.snapshot.lock().unwrap() = Value::Null;
    }
    publish(&app, lists, true);
    if let Some(w) = app.get_webview_window("setup") {
        let _ = w.close();
    }
    Ok(())
}

fn main() {
    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| open_visible(app)))
        .plugin(tauri_plugin_autostart::init(MacosLauncher::LaunchAgent, None))
        .invoke_handler(tauri::generate_handler![current, act, create, hide_list, get_server, set_server])
        .setup(|app| {
            let handle = app.handle().clone();
            let dir = app.path().app_config_dir()?;
            fs::create_dir_all(&dir)?;
            let cfg: Config = read_json(&dir.join("config.json")).unwrap_or_default();
            let cache: Value = read_json(&dir.join("cache.json")).unwrap_or(Value::Null);
            let configured = !cfg.url.is_empty();
            app.manage(AppState {
                agent: ureq::AgentBuilder::new().timeout(Duration::from_secs(5)).build(),
                cfg: Mutex::new(cfg),
                dirty: AtomicBool::new(false),
                online: AtomicBool::new(false),
                snapshot: Mutex::new(cache),
                checks: Mutex::new(Vec::new()),
                lock_item: Mutex::new(None),
                dir,
            });

            let menu = build_menu(&handle)?;
            TrayIconBuilder::with_id("main")
                .icon(app.default_window_icon().cloned().expect("app icon"))
                .tooltip("Listy")
                .menu(&menu)
                .show_menu_on_left_click(false)
                .on_menu_event(|app, ev| on_menu(app, ev.id.as_ref()))
                .on_tray_icon_event(|tray, ev| {
                    if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = ev {
                        open_visible(tray.app_handle());
                    }
                })
                .build(app)?;

            if configured {
                open_visible(&handle); // from the cache: shows the last known lists while offline
            } else {
                open_setup(&handle);
            }
            thread::spawn(move || loop {
                refresh(&handle);
                save_config(&handle);
                thread::sleep(POLL);
            });
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("error while building Listy")
        .run(|app, ev| {
            if let tauri::RunEvent::ExitRequested { api, code, .. } = ev {
                // closing the last window must not quit: the app lives in the tray
                if code.is_none() {
                    api.prevent_exit();
                } else {
                    save_config(app);
                }
            }
        });
}
