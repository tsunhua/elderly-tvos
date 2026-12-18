chrome.runtime.onMessage.addListener((m, sender, sendResponse) => {
  if (m && m.poll) {
    fetch("http://localhost:8080/poll?u=" + encodeURIComponent(m.url || "")).then((r) => r.json()).then(sendResponse).catch(() => sendResponse({}));
    return true;
  }
  if (m && m.cmd) fetch("http://localhost:8080/c/" + encodeURIComponent(m.cmd)).catch(() => {});
  if (m && m.zoom && sender.tab) {
    chrome.tabs.getZoom(sender.tab.id).then((z) => chrome.tabs.setZoom(sender.tab.id, Math.min(5, Math.max(0.5, z + m.zoom * 0.25)))).catch(() => {});
  }
});
// safety net: a tab/window opened by a page is closed and its address loaded in the opener tab
chrome.tabs.onCreated.addListener((tab) => {
  if (tab.openerTabId == null) return;
  const url = tab.pendingUrl || tab.url;
  if (url && url !== "about:blank" && !url.startsWith("chrome")) chrome.tabs.update(tab.openerTabId, { url }).catch(() => {});
  chrome.tabs.remove(tab.id).catch(() => {});
});
