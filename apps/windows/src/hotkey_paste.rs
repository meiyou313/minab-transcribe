use std::ffi::c_void;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock, mpsc};
use std::thread;
use std::time::{Duration, Instant};
use tauri::{AppHandle, Emitter};
use windows::Win32::Media::Audio::Endpoints::IAudioEndpointVolume;
use windows::Win32::Media::Audio::{IMMDeviceEnumerator, MMDeviceEnumerator, eConsole, eRender};
use windows::Win32::System::Com::{
    CLSCTX_ALL, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx, CoUninitialize,
};
use windows_sys::Win32::Foundation::{HWND, LPARAM, LRESULT, RECT, WPARAM};
use windows_sys::Win32::System::Registry::{
    HKEY, HKEY_CURRENT_USER, KEY_SET_VALUE, REG_SZ, RegCloseKey, RegDeleteValueW, RegOpenKeyExW,
    RegSetValueExW,
};
use windows_sys::Win32::UI::Input::KeyboardAndMouse::{
    GetAsyncKeyState, INPUT, INPUT_0, INPUT_KEYBOARD, KEYBDINPUT, KEYEVENTF_KEYUP,
    KEYEVENTF_UNICODE, SendInput, VK_BACK, VK_CONTROL, VK_DELETE, VK_END, VK_ESCAPE, VK_F1,
    VK_HOME, VK_INSERT, VK_LCONTROL, VK_LMENU, VK_LSHIFT, VK_LWIN, VK_MENU, VK_NEXT, VK_PRIOR,
    VK_RCONTROL, VK_RETURN, VK_RMENU, VK_RSHIFT, VK_RWIN, VK_SHIFT, VK_SPACE, VK_TAB, VK_V,
};
use windows_sys::Win32::UI::WindowsAndMessaging::{
    CallNextHookEx, DispatchMessageW, GetMessageW, HHOOK, HWND_TOPMOST, KBDLLHOOKSTRUCT, MSG,
    SPI_GETWORKAREA, SWP_NOACTIVATE, SWP_NOSIZE, SWP_SHOWWINDOW, SetWindowPos, SetWindowsHookExW,
    SystemParametersInfoW, TranslateMessage, UnhookWindowsHookEx, WH_KEYBOARD_LL, WM_KEYDOWN,
    WM_KEYUP, WM_SYSKEYDOWN, WM_SYSKEYUP,
};

const MOD_CTRL_FLAG: u8 = 1 << 0;
const MOD_SHIFT_FLAG: u8 = 1 << 1;
const MOD_ALT_FLAG: u8 = 1 << 2;
const MOD_WIN_FLAG: u8 = 1 << 3;
const LLKHF_INJECTED_BIT: u32 = 0x10;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ActivationMode {
    Hybrid,
    Hold,
    Toggle,
}

impl ActivationMode {
    pub fn parse(s: &str) -> Self {
        match s.trim().to_ascii_lowercase().as_str() {
            "hold" => Self::Hold,
            "toggle" => Self::Toggle,
            _ => Self::Hybrid,
        }
    }
}

#[derive(Debug, Clone)]
pub struct HotkeyConfig {
    pub enabled: bool,
    pub mods: u8,
    pub vk: u16,
    pub mode: ActivationMode,
}

impl HotkeyConfig {
    pub fn from_settings(enabled: bool, shortcut: &str, mode: &str) -> Self {
        let (mods, vk) = parse_shortcut(shortcut).unwrap_or((MOD_CTRL_FLAG | MOD_SHIFT_FLAG, VK_SPACE));
        Self {
            enabled,
            mods,
            vk,
            mode: ActivationMode::parse(mode),
        }
    }
}

pub fn parse_shortcut(spec: &str) -> Option<(u8, u16)> {
    let mut mods: u8 = 0;
    let mut trigger_vk: Option<u16> = None;

    for raw_part in spec.split('+') {
        let part = raw_part.trim().to_ascii_uppercase();
        if part.is_empty() {
            continue;
        }
        match part.as_str() {
            "CTRL" | "CONTROL" => mods |= MOD_CTRL_FLAG,
            "SHIFT" => mods |= MOD_SHIFT_FLAG,
            "ALT" | "OPTION" => mods |= MOD_ALT_FLAG,
            "WIN" | "SUPER" | "META" | "CMD" => mods |= MOD_WIN_FLAG,
            "SPACE" | "SPACEBAR" => trigger_vk = Some(VK_SPACE),
            "TAB" => trigger_vk = Some(VK_TAB),
            "ENTER" | "RETURN" => trigger_vk = Some(VK_RETURN),
            "BACKSPACE" => trigger_vk = Some(VK_BACK),
            "INSERT" => trigger_vk = Some(VK_INSERT),
            "DELETE" | "DEL" => trigger_vk = Some(VK_DELETE),
            "HOME" => trigger_vk = Some(VK_HOME),
            "END" => trigger_vk = Some(VK_END),
            "PAGEUP" | "PGUP" => trigger_vk = Some(VK_PRIOR),
            "PAGEDOWN" | "PGDN" => trigger_vk = Some(VK_NEXT),
            s if s.starts_with('F') => {
                if let Ok(n) = s[1..].parse::<u16>()
                    && (1..=12).contains(&n)
                {
                    trigger_vk = Some(VK_F1 + (n - 1));
                }
            }
            s if s.len() == 1 => {
                let ch = s.as_bytes()[0];
                if ch.is_ascii_alphanumeric() {
                    trigger_vk = Some(ch as u16);
                }
            }
            _ => {}
        }
    }

    trigger_vk.map(|vk| (mods, vk))
}

#[derive(Debug, Clone, Copy)]
enum HookAction {
    Start,
    Stop,
    Cancel,
}

struct HookInner {
    config: HotkeyConfig,
    pressed: bool,
    press_started_at: Option<Instant>,
    hybrid_held_long: bool,
}

struct HookRuntime {
    inner: Mutex<HookInner>,
    dictation_active: Arc<AtomicBool>,
    tx: mpsc::Sender<HookAction>,
}

static HOOK_RUNTIME: OnceLock<HookRuntime> = OnceLock::new();

pub fn update_hotkey_config(config: HotkeyConfig) {
    if let Some(rt) = HOOK_RUNTIME.get()
        && let Ok(mut guard) = rt.inner.lock()
    {
        guard.config = config;
        guard.pressed = false;
        guard.press_started_at = None;
        guard.hybrid_held_long = false;
    }
}

pub fn set_dictation_active_flag(active: bool) {
    if let Some(rt) = HOOK_RUNTIME.get() {
        rt.dictation_active.store(active, Ordering::SeqCst);
    }
}

fn is_vk_down(vk: u16) -> bool {
    unsafe { (GetAsyncKeyState(vk as i32) as u16 & 0x8000) != 0 }
}

fn current_mods_mask() -> u8 {
    let mut m = 0u8;
    if is_vk_down(VK_CONTROL) || is_vk_down(VK_LCONTROL) || is_vk_down(VK_RCONTROL) {
        m |= MOD_CTRL_FLAG;
    }
    if is_vk_down(VK_SHIFT) || is_vk_down(VK_LSHIFT) || is_vk_down(VK_RSHIFT) {
        m |= MOD_SHIFT_FLAG;
    }
    if is_vk_down(VK_MENU) || is_vk_down(VK_LMENU) || is_vk_down(VK_RMENU) {
        m |= MOD_ALT_FLAG;
    }
    if is_vk_down(VK_LWIN) || is_vk_down(VK_RWIN) {
        m |= MOD_WIN_FLAG;
    }
    m
}

unsafe extern "system" fn keyboard_hook_proc(code: i32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    if code >= 0
        && let Some(rt) = HOOK_RUNTIME.get()
    {
        let kb = unsafe { &*(lparam as *const KBDLLHOOKSTRUCT) };
        if (kb.flags & LLKHF_INJECTED_BIT) == 0 {
            let vk = kb.vkCode as u16;
            let msg = wparam as u32;
            let is_down = msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN;
            let is_up = msg == WM_KEYUP || msg == WM_SYSKEYUP;

            if is_down && vk == VK_ESCAPE && rt.dictation_active.load(Ordering::SeqCst) {
                rt.dictation_active.store(false, Ordering::SeqCst);
                let _ = rt.tx.send(HookAction::Cancel);
                return 1;
            }

            if let Ok(mut guard) = rt.inner.lock()
                && guard.config.enabled
            {
                let target_vk = guard.config.vk;
                let required_mods = guard.config.mods;
                let mode = guard.config.mode;

                if is_down && vk == target_vk {
                    let cur_mods = current_mods_mask();
                    if (cur_mods & required_mods) == required_mods && !guard.pressed {
                        guard.pressed = true;
                        let active = rt.dictation_active.load(Ordering::SeqCst);
                        match mode {
                            ActivationMode::Toggle => {
                                if active {
                                    rt.dictation_active.store(false, Ordering::SeqCst);
                                    let _ = rt.tx.send(HookAction::Stop);
                                } else {
                                    rt.dictation_active.store(true, Ordering::SeqCst);
                                    let _ = rt.tx.send(HookAction::Start);
                                }
                            }
                            ActivationMode::Hold => {
                                if !active {
                                    rt.dictation_active.store(true, Ordering::SeqCst);
                                    let _ = rt.tx.send(HookAction::Start);
                                }
                            }
                            ActivationMode::Hybrid => {
                                if active {
                                    rt.dictation_active.store(false, Ordering::SeqCst);
                                    guard.press_started_at = None;
                                    guard.hybrid_held_long = false;
                                    let _ = rt.tx.send(HookAction::Stop);
                                } else {
                                    rt.dictation_active.store(true, Ordering::SeqCst);
                                    guard.press_started_at = Some(Instant::now());
                                    guard.hybrid_held_long = false;
                                    let _ = rt.tx.send(HookAction::Start);
                                }
                            }
                        }
                    }
                } else if is_up && guard.pressed {
                    let is_modifier_for_hotkey = ((required_mods & MOD_CTRL_FLAG) != 0
                        && matches!(vk, VK_CONTROL | VK_LCONTROL | VK_RCONTROL))
                        || ((required_mods & MOD_SHIFT_FLAG) != 0
                            && matches!(vk, VK_SHIFT | VK_LSHIFT | VK_RSHIFT))
                        || ((required_mods & MOD_ALT_FLAG) != 0
                            && matches!(vk, VK_MENU | VK_LMENU | VK_RMENU))
                        || ((required_mods & MOD_WIN_FLAG) != 0
                            && matches!(vk, VK_LWIN | VK_RWIN));

                    if vk == target_vk || is_modifier_for_hotkey {
                        guard.pressed = false;
                        match mode {
                            ActivationMode::Hold => {
                                if rt.dictation_active.swap(false, Ordering::SeqCst) {
                                    let _ = rt.tx.send(HookAction::Stop);
                                }
                            }
                            ActivationMode::Hybrid => {
                                if let Some(started) = guard.press_started_at.take()
                                    && started.elapsed() >= Duration::from_millis(350)
                                    && rt.dictation_active.swap(false, Ordering::SeqCst)
                                {
                                    let _ = rt.tx.send(HookAction::Stop);
                                }
                            }
                            ActivationMode::Toggle => {}
                        }
                    }
                }
            }
        }
    }
    unsafe { CallNextHookEx(std::ptr::null_mut() as HHOOK, code, wparam, lparam) }
}

pub fn start_global_hotkey_listener(
    app: AppHandle,
    initial_config: HotkeyConfig,
    dictation_active: Arc<AtomicBool>,
) {
    let (tx, rx) = mpsc::channel::<HookAction>();
    let _ = HOOK_RUNTIME.set(HookRuntime {
        inner: Mutex::new(HookInner {
            config: initial_config,
            pressed: false,
            press_started_at: None,
            hybrid_held_long: false,
        }),
        dictation_active,
        tx,
    });

    let app_events = app.clone();
    thread::spawn(move || {
        while let Ok(action) = rx.recv() {
            let ev = match action {
                HookAction::Start => "dictation-start",
                HookAction::Stop => "dictation-stop",
                HookAction::Cancel => "dictation-cancel",
            };
            let _ = app_events.emit(ev, ());
        }
    });

    thread::spawn(move || unsafe {
        let hook = SetWindowsHookExW(WH_KEYBOARD_LL, Some(keyboard_hook_proc), std::ptr::null_mut(), 0);
        if hook.is_null() {
            let _ = app.emit(
                "hotkey-error",
                "Could not install low-level keyboard hook for global dictation",
            );
            return;
        }
        let mut msg: MSG = std::mem::zeroed();
        while GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) > 0 {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        UnhookWindowsHookEx(hook);
    });
}

pub fn paste_text_configured(
    text: &str,
    method: &str,
    append_trailing_space: bool,
    auto_submit: bool,
    clipboard_restore: bool,
) -> Result<(), String> {
    if text.trim().is_empty() {
        return Ok(());
    }
    let mut final_text = text.to_string();
    if append_trailing_space && !final_text.ends_with(char::is_whitespace) {
        final_text.push(' ');
    }

    match method {
        "direct" => {
            send_unicode_string(&final_text);
        }
        "ctrl_shift_v" => {
            paste_via_clipboard(&final_text, true, clipboard_restore)?;
        }
        _ => {
            paste_via_clipboard(&final_text, false, clipboard_restore)?;
        }
    }

    if auto_submit {
        thread::sleep(Duration::from_millis(35));
        send_enter();
    }
    Ok(())
}

fn paste_via_clipboard(text: &str, with_shift: bool, restore_previous: bool) -> Result<(), String> {
    let mut clipboard = arboard::Clipboard::new().map_err(|e| format!("Clipboard error: {e}"))?;
    let previous = if restore_previous {
        clipboard.get_text().ok()
    } else {
        None
    };

    clipboard
        .set_text(text.to_string())
        .map_err(|e| format!("Clipboard write error: {e}"))?;

    thread::sleep(Duration::from_millis(45));
    if with_shift {
        send_ctrl_shift_v();
    } else {
        send_ctrl_v();
    }
    thread::sleep(Duration::from_millis(120));

    if let Some(prev) = previous {
        let _ = clipboard.set_text(prev);
    }
    Ok(())
}

fn send_unicode_string(text: &str) {
    let units: Vec<u16> = text.encode_utf16().collect();
    if units.is_empty() {
        return;
    }
    let mut inputs = Vec::with_capacity(units.len() * 2);
    for code in units {
        inputs.push(INPUT {
            r#type: INPUT_KEYBOARD,
            Anonymous: INPUT_0 {
                ki: KEYBDINPUT {
                    wVk: 0,
                    wScan: code,
                    dwFlags: KEYEVENTF_UNICODE,
                    time: 0,
                    dwExtraInfo: 0,
                },
            },
        });
        inputs.push(INPUT {
            r#type: INPUT_KEYBOARD,
            Anonymous: INPUT_0 {
                ki: KEYBDINPUT {
                    wVk: 0,
                    wScan: code,
                    dwFlags: KEYEVENTF_UNICODE | KEYEVENTF_KEYUP,
                    time: 0,
                    dwExtraInfo: 0,
                },
            },
        });
    }
    unsafe {
        SendInput(
            inputs.len() as u32,
            inputs.as_ptr(),
            std::mem::size_of::<INPUT>() as i32,
        );
    }
}

fn send_ctrl_v() {
    let inputs = [
        key_input(VK_CONTROL, 0),
        key_input(VK_V, 0),
        key_input(VK_V, KEYEVENTF_KEYUP),
        key_input(VK_CONTROL, KEYEVENTF_KEYUP),
    ];
    send_inputs(&inputs);
}

fn send_ctrl_shift_v() {
    let inputs = [
        key_input(VK_CONTROL, 0),
        key_input(VK_SHIFT, 0),
        key_input(VK_V, 0),
        key_input(VK_V, KEYEVENTF_KEYUP),
        key_input(VK_SHIFT, KEYEVENTF_KEYUP),
        key_input(VK_CONTROL, KEYEVENTF_KEYUP),
    ];
    send_inputs(&inputs);
}

fn send_enter() {
    let inputs = [key_input(VK_RETURN, 0), key_input(VK_RETURN, KEYEVENTF_KEYUP)];
    send_inputs(&inputs);
}

fn send_inputs(inputs: &[INPUT]) {
    unsafe {
        SendInput(
            inputs.len() as u32,
            inputs.as_ptr(),
            std::mem::size_of::<INPUT>() as i32,
        );
    }
}

fn key_input(vk: u16, flags: u32) -> INPUT {
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: vk,
                wScan: 0,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

fn wide_null(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

pub fn set_windows_autostart(enabled: bool) -> Result<(), String> {
    let subkey = wide_null("Software\\Microsoft\\Windows\\CurrentVersion\\Run");
    let value_name = wide_null("MinabTranscribe");
    unsafe {
        let mut hkey: HKEY = std::ptr::null_mut();
        let status = RegOpenKeyExW(HKEY_CURRENT_USER, subkey.as_ptr(), 0, KEY_SET_VALUE, &mut hkey);
        if status != 0 {
            return Err(format!("Registry open failed (code {status})"));
        }
        let res = if enabled {
            let exe = std::env::current_exe().map_err(|e| e.to_string())?;
            let cmd = format!("\"{}\" --start-hidden", exe.display());
            let wide = wide_null(&cmd);
            let byte_len = (wide.len() * 2) as u32;
            let s = RegSetValueExW(
                hkey,
                value_name.as_ptr(),
                0,
                REG_SZ,
                wide.as_ptr() as *const u8,
                byte_len,
            );
            if s == 0 {
                Ok(())
            } else {
                Err(format!("Registry write failed (code {s})"))
            }
        } else {
            let _ = RegDeleteValueW(hkey, value_name.as_ptr());
            Ok(())
        };
        RegCloseKey(hkey);
        res
    }
}

pub struct SystemAudioMuter {
    did_mute: bool,
}

impl SystemAudioMuter {
    pub fn engage() -> Self {
        let did_mute = thread::spawn(|| -> bool {
            unsafe {
                let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
                let muted_now = (|| -> windows::core::Result<bool> {
                    let enumerator: IMMDeviceEnumerator =
                        CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)?;
                    let device = enumerator.GetDefaultAudioEndpoint(eRender, eConsole)?;
                    let vol: IAudioEndpointVolume = device.Activate(CLSCTX_ALL, None)?;
                    let already_muted = vol.GetMute()?.as_bool();
                    if !already_muted {
                        vol.SetMute(true, std::ptr::null())?;
                        Ok(true)
                    } else {
                        Ok(false)
                    }
                })()
                .unwrap_or(false);
                CoUninitialize();
                muted_now
            }
        })
        .join()
        .unwrap_or(false);

        Self { did_mute }
    }

    pub fn restore(&mut self) {
        if !self.did_mute {
            return;
        }
        self.did_mute = false;
        let _ = thread::spawn(|| unsafe {
            let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
            let _ = (|| -> windows::core::Result<()> {
                let enumerator: IMMDeviceEnumerator =
                    CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)?;
                let device = enumerator.GetDefaultAudioEndpoint(eRender, eConsole)?;
                let vol: IAudioEndpointVolume = device.Activate(CLSCTX_ALL, None)?;
                vol.SetMute(false, std::ptr::null())?;
                Ok(())
            })();
            CoUninitialize();
        })
        .join();
    }
}

pub fn position_and_show_overlay(hwnd_ptr: *mut c_void, position: &str, pill_w: i32, pill_h: i32) {
    if hwnd_ptr.is_null() {
        return;
    }
    let hwnd = hwnd_ptr as HWND;
    unsafe {
        let mut work = RECT {
            left: 0,
            top: 0,
            right: 1920,
            bottom: 1080,
        };
        let _ = SystemParametersInfoW(SPI_GETWORKAREA, 0, &mut work as *mut RECT as *mut c_void, 0);
        let work_w = (work.right - work.left).max(pill_w);
        let x = work.left + (work_w - pill_w) / 2;
        let y = if position == "top" {
            work.top + 18
        } else {
            (work.bottom - pill_h - 20).max(work.top + 18)
        };
        SetWindowPos(
            hwnd,
            HWND_TOPMOST,
            x,
            y,
            pill_w,
            pill_h,
            SWP_NOACTIVATE | SWP_NOSIZE | SWP_SHOWWINDOW,
        );
    }
}
