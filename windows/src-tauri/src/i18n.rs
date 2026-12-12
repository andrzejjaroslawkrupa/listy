//! UI language: English, or Polish when the Windows display language is Polish.
//! `LISTY_LANG=pl` (or `en`) in the environment overrides it.
//!
//! To add a language: a variant in `Lang`, its code in `Lang::from_code` / `Lang::code`, a column in `tr`,
//! and a block in `ui/i18n.js`.

use std::sync::OnceLock;

#[derive(Clone, Copy, PartialEq)]
pub enum Lang {
    En,
    Pl,
}

impl Lang {
    fn from_code(code: &str) -> Option<Lang> {
        match code.get(..2)?.to_ascii_lowercase().as_str() {
            "en" => Some(Lang::En),
            "pl" => Some(Lang::Pl),
            _ => None,
        }
    }

    pub fn code(self) -> &'static str {
        match self {
            Lang::En => "en",
            Lang::Pl => "pl",
        }
    }
}

pub fn lang() -> Lang {
    static LANG: OnceLock<Lang> = OnceLock::new();
    *LANG.get_or_init(|| {
        std::env::var("LISTY_LANG")
            .ok()
            .and_then(|l| Lang::from_code(&l))
            .or_else(|| system_languages().iter().find_map(|l| Lang::from_code(l)))
            .unwrap_or(Lang::En)
    })
}

/// The user's display languages in order of preference, e.g. ["pl-PL", "en-US"].
#[cfg(windows)]
fn system_languages() -> Vec<String> {
    #[link(name = "kernel32")]
    extern "system" {
        fn GetUserPreferredUILanguages(flags: u32, num: *mut u32, buf: *mut u16, len: *mut u32) -> i32;
    }
    const MUI_LANGUAGE_NAME: u32 = 0x8;
    let mut num = 0u32;
    let mut buf = [0u16; 512];
    let mut len = buf.len() as u32;
    // SAFETY: buf and len describe a valid writable buffer; the call writes at most `len` UTF-16 units.
    let ok = unsafe { GetUserPreferredUILanguages(MUI_LANGUAGE_NAME, &mut num, buf.as_mut_ptr(), &mut len) };
    if ok == 0 {
        return Vec::new();
    }
    let used = (len as usize).min(buf.len());
    // a double-NUL-terminated list of NUL-separated names
    buf[..used]
        .split(|&c| c == 0)
        .filter(|s| !s.is_empty())
        .map(String::from_utf16_lossy)
        .collect()
}

#[cfg(not(windows))]
fn system_languages() -> Vec<String> {
    ["LC_ALL", "LC_MESSAGES", "LANG"].iter().filter_map(|k| std::env::var(k).ok()).filter(|v| !v.is_empty()).collect()
}

/// Text for the tray menu, window titles and error messages. `{0}` in a text is filled by `tr1`.
pub fn tr(key: &str) -> &'static str {
    let (en, pl) = match key {
        "setup_title" => ("Listy – server", "Listy – serwer"),
        "no_lists" => ("No lists (server unreachable?)", "Brak list (serwer niedostępny?)"),
        "new" => ("New list or note…", "Nowa lista lub notatka…"),
        "new_title" => ("Listy – new", "Listy – nowa"),
        "server_old" => ("The server is too old for this: update Listy there", "Serwer jest na to za stary: zaktualizuj tam Listy"),
        "show" => ("Show lists", "Pokaż listy"),
        "lock" => ("Lock position", "Zablokuj położenie"),
        "autostart" => ("Start with Windows", "Uruchamiaj z Windows"),
        "server" => ("Server address…", "Adres serwera…"),
        "quit" => ("Quit", "Zakończ"),
        "bad_action" => ("unknown list or action", "nieznana lista lub akcja"),
        "enter_url" => ("Enter an address", "Podaj adres"),
        "forbidden" => (
            "The server refused (403): add this name to allowed_hosts in web.json",
            "Serwer odmówił (403): dodaj tę nazwę do allowed_hosts w web.json",
        ),
        "not_listy_web" => ("This doesn't look like listy-web (HTTP {0})", "To nie wygląda na listy-web (HTTP {0})"),
        "no_connection" => ("Can't connect: {0}", "Brak połączenia: {0}"),
        _ => ("?", "?"),
    };
    match lang() {
        Lang::En => en,
        Lang::Pl => pl,
    }
}

pub fn tr1(key: &str, arg: impl std::fmt::Display) -> String {
    tr(key).replace("{0}", &arg.to_string())
}
