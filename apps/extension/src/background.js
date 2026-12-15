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

api.contextMenus?.onClicked.addListener((info) => {
  const base = api.runtime.getURL("src/app.html");
  if (info.menuItemId === "minab-transcribe-media" && info.srcUrl) {
    const url = `${base}?mediaUrl=${encodeURIComponent(info.srcUrl)}`;
    api.tabs.create({ url });
  } else {
    api.tabs.create({ url: base });
  }
});

api.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  if (msg?.type === "INSERT_TEXT_ACTIVE_TAB") {
    (async () => {
      try {
        const tabs = await api.tabs.query({ active: true, lastFocusedWindow: true });
        const target = tabs.find((t) => t.id && t.url && !t.url.startsWith("chrome-extension://") && !t.url.startsWith("moz-extension://"));
        if (!target) {
          sendResponse({ ok: false, error: "No active webpage tab found" });
          return;
        }
        await api.scripting.executeScript({
          target: { tabId: target.id },
          func: (textToInsert) => {
            const el = document.activeElement;
            if (!el) return false;
            if (el.tagName === "TEXTAREA" || el.tagName === "INPUT") {
              const start = el.selectionStart ?? el.value.length;
              const end = el.selectionEnd ?? el.value.length;
              el.value = el.value.slice(0, start) + textToInsert + el.value.slice(end);
              el.selectionStart = el.selectionEnd = start + textToInsert.length;
              el.dispatchEvent(new Event("input", { bubbles: true }));
              return true;
            }
            if (el.isContentEditable) {
              document.execCommand("insertText", false, textToInsert);
              return true;
            }
            return false;
          },
          args: [msg.text || ""]
        });
        sendResponse({ ok: true });
      } catch (err) {
        sendResponse({ ok: false, error: String(err) });
      }
    })();
    return true;
  }
  return false;
});
