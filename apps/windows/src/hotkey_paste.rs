use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::Duration;
use tauri::{AppHandle, Emitter};
use windows_sys::Win32::UI::Input::KeyboardAndMouse::{
    INPUT, INPUT_0, INPUT_KEYBOARD, KEYBDINPUT, KEYEVENTF_KEYUP, MOD_CONTROL, MOD_NOREPEAT,
    MOD_SHIFT, RegisterHotKey, SendInput, UnregisterHotKey, VK_CONTROL, VK_SPACE, VK_V,
};
use windows_sys::Win32::UI::WindowsAndMessaging::{GetMessageW, MSG, WM_HOTKEY};

const HOTKEY_ID: i32 = 1;

pub fn start_global_hotkey_listener(app: AppHandle, enabled: Arc<AtomicBool>) {
    thread::spawn(move || unsafe {
        let mods = MOD_CONTROL | MOD_SHIFT | MOD_NOREPEAT;
        if RegisterHotKey(std::ptr::null_mut(), HOTKEY_ID, mods, VK_SPACE as u32) == 0 {
            let _ = app.emit(
                "hotkey-error",
                "Could not register Ctrl+Shift+Space (may be used by another app)",
            );
            return;
        }

        let mut msg: MSG = std::mem::zeroed();
        while GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) > 0 {
            if msg.message == WM_HOTKEY
                && msg.wParam as i32 == HOTKEY_ID
                && enabled.load(Ordering::Relaxed)
            {
                let _ = app.emit("global-hotkey-triggered", ());
            }
        }

        UnregisterHotKey(std::ptr::null_mut(), HOTKEY_ID);
    });
}

pub fn paste_text_at_cursor(text: &str) -> Result<(), String> {
    if text.trim().is_empty() {
        return Ok(());
    }
    let mut clipboard = arboard::Clipboard::new().map_err(|e| format!("Clipboard error: {e}"))?;
    let previous = clipboard.get_text().ok();
    clipboard
        .set_text(text.to_string())
        .map_err(|e| format!("Clipboard write error: {e}"))?;

    thread::sleep(Duration::from_millis(45));
    send_ctrl_v();
    thread::sleep(Duration::from_millis(120));

    if let Some(prev) = previous {
        let _ = clipboard.set_text(prev);
    }
    Ok(())
}

fn send_ctrl_v() {
    let inputs = [
        key_input(VK_CONTROL, 0),
        key_input(VK_V, 0),
        key_input(VK_V, KEYEVENTF_KEYUP),
        key_input(VK_CONTROL, KEYEVENTF_KEYUP),
    ];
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
