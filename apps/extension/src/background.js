const api = globalThis.browser ?? globalThis.chrome;

api.runtime.onInstalled.addListener(() => {
  api.contextMenus?.create({
    id: "minab-open-studio",
    title: "Minab Transcribe: باز کردن استودیو آفلاین",
    contexts: ["page", "editable"]
  });
  api.contextMenus?.create({
    id: "minab-transcribe-media",
    title: "Minab Transcribe: تبدیل فایل صوتی/ویدیویی",
    contexts: ["audio", "video", "link"]
  });
});

api.contextMenus?.onClicked.addListener((info, tab) => {
  const base = api.runtime.getURL("src/app.html");
  if (info.menuItemId === "minab-transcribe-media" && info.srcUrl) {
    const tabParam = tab?.id ? `&sourceTabId=${tab.id}` : "";
    const url = `${base}?mediaUrl=${encodeURIComponent(info.srcUrl)}${tabParam}`;
    api.tabs.create({ url });
  } else {
    api.tabs.create({ url: base });
  }
});

api.commands?.onCommand.addListener(async (command) => {
  if (command !== "toggle-dictation") return;
  try {
    const [tab] = await api.tabs.query({ active: true, lastFocusedWindow: true });
    if (api.sidePanel?.open && tab?.windowId) {
      await api.sidePanel.open({ windowId: tab.windowId });
    } else if (api.sidebarAction?.open) {
      await api.sidebarAction.open();
    }
    setTimeout(() => {
      api.runtime.sendMessage({ type: "TOGGLE_DICTATION_HOTKEY" }).catch(() => {});
    }, 250);
  } catch {
    api.tabs.create({ url: api.runtime.getURL("src/app.html?autostart=1") });
  }
});

async function insertIntoTab(textToInsert) {
  const tabs = await api.tabs.query({ active: true, lastFocusedWindow: true });
  const target = tabs.find(
    (t) =>
      t.id &&
      t.url &&
      !t.url.startsWith("chrome-extension://") &&
      !t.url.startsWith("moz-extension://")
  );
  if (!target) return { ok: false, error: "No active webpage tab found" };

  const results = await api.scripting.executeScript({
    target: { tabId: target.id },
    func: (txt) => {
      const el = document.activeElement;
      if (!el) return false;
      if (el.tagName === "TEXTAREA" || el.tagName === "INPUT") {
        const start = el.selectionStart ?? el.value.length;
        const end = el.selectionEnd ?? el.value.length;
        el.value = el.value.slice(0, start) + txt + el.value.slice(end);
        el.selectionStart = el.selectionEnd = start + txt.length;
        el.dispatchEvent(new Event("input", { bubbles: true }));
        return true;
      }
      if (el.isContentEditable) {
        document.execCommand("insertText", false, txt);
        return true;
      }
      return false;
    },
    args: [textToInsert]
  });
  const ok = Boolean(results?.[0]?.result);
  return ok ? { ok: true } : { ok: false, error: "Click inside a text box on the webpage first" };
}

api.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  if (msg?.type === "INSERT_TEXT_ACTIVE_TAB") {
    insertIntoTab(msg.text || "")
      .then(sendResponse)
      .catch((err) => sendResponse({ ok: false, error: String(err) }));
    return true;
  }
  if (msg?.type === "FETCH_MEDIA_FROM_TAB" && msg.tabId && msg.mediaUrl) {
    api.scripting
      .executeScript({
        target: { tabId: Number(msg.tabId) },
        func: async (url) => {
          const resp = await fetch(url);
          const buf = await resp.arrayBuffer();
          return Array.from(new Uint8Array(buf));
        },
        args: [msg.mediaUrl]
      })
      .then((res) => sendResponse({ ok: true, bytes: res?.[0]?.result || null }))
      .catch((err) => sendResponse({ ok: false, error: String(err) }));
    return true;
  }
  return false;
});
