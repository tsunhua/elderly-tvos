// runs in the page's own world: never open new windows, navigate in place instead
(() => {
  if (window.top !== window) return;
  window.open = function (u) {
    try { if (u && u !== "about:blank") location.href = new URL(u, location.href).href; } catch (e) {}
    return null;
  };
})();
