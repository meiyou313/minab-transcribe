const api = globalThis.browser ?? globalThis.chrome;

document.getElementById("openTabBtn").onclick = () => {
  api.tabs.create({ url: api.runtime.getURL("src/app.html") });
  window.close();
};

document.getElementById("openPanelBtn").onclick = async () => {
  try {
    if (api.sidePanel?.open) {
      const [tab] = await api.tabs.query({ active: true, currentWindow: true });
      if (tab?.windowId) await api.sidePanel.open({ windowId: tab.windowId });
    } else if (api.sidebarAction?.open) {
      await api.sidebarAction.open();
    } else {
      api.tabs.create({ url: api.runtime.getURL("src/app.html") });
    }
  } catch {
    api.tabs.create({ url: api.runtime.getURL("src/app.html") });
  }
  window.close();
};
