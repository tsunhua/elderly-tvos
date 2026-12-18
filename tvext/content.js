(() => {
  if (window.top !== window) return;
  document.documentElement.setAttribute('data-tvext', '1');
  const poll = () => {
    try {
      chrome.runtime.sendMessage({ poll: true, url: location.href }, (r) => {
        if (chrome.runtime.lastError) { document.documentElement.setAttribute('data-tvext-err', String(chrome.runtime.lastError.message)); return; }
        if (!r) return;
        if (r.nav && r.nav !== location.href) location.href = r.nav;
      });
    } catch (e) {}
  };
  // links meant for a new tab/window open in this window instead
  const fix = (e) => { const a = e.target && e.target.closest && e.target.closest("a[target]"); if (a && a.target && a.target !== "_self") a.target = "_self"; };
  document.addEventListener("mousedown", fix, true); document.addEventListener("click", fix, true);
  // disable right-click menu globally; right-click always acts as Back
  window.addEventListener("contextmenu", (e) => {
    e.preventDefault();
    e.stopImmediatePropagation();
    const p = document.getElementById("player");
    if (p && p.classList.contains("on")) { const pb = document.getElementById("pback"); if (pb) { pb.click(); return; } }
    if (document.body && document.body.classList.contains("full")) { const v = document.getElementById("v"); if (v) { v.click(); return; } }
    if (location.hostname === "localhost") {
      if (location.pathname !== "/") {
        const bk = document.getElementById("back");
        if (bk) bk.click(); else location.href = "/";
      }
      return;
    }
    history.back();
  }, true);
  setInterval(poll, 800); poll();
})();
