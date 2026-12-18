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
  setInterval(poll, 800); poll();
})();
