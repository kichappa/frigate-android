package app.frigate.shell

/**
 * Script injected into Frigate's pages (only on the configured server's origin). It talks
 * to the app through the FrigateShell web-message object:
 *  - "theme": the page background and whether Frigate's dark class is on, so the status
 *    and navigation bars match whatever theme is picked in Frigate's own settings.
 *  - "download": <a download> clicks, so the file name Frigate chose is kept and the file
 *    is fetched with the login cookie and the trusted certificate.
 * It also adds a "Forgot password?" link under Frigate's login form. Frigate has no
 * password reset; blink-relay on the same host (port 8090) emails a one-time reset link.
 * The link is off-origin, so it opens in the phone's browser like other external links.
 */
object Bridge {
    const val NAME = "FrigateShell"

    val SCRIPT = """
(function () {
  if (window.__frigateShell) return;
  window.__frigateShell = true;
  var shell = window.FrigateShell;
  function post(o) { try { if (shell) shell.postMessage(JSON.stringify(o)); } catch (e) {} }

  var last = '';
  function reportTheme() {
    var el = document.body || document.documentElement;
    if (!el) return;
    var bg = getComputedStyle(el).backgroundColor;
    var dark = document.documentElement.classList.contains('dark');
    var key = bg + '|' + dark;
    if (key === last) return;
    last = key;
    post({ type: 'theme', bg: bg, dark: dark });
  }
  function watchTheme() {
    reportTheme();
    var mo = new MutationObserver(reportTheme);
    mo.observe(document.documentElement, { attributes: true, attributeFilter: ['class', 'style'] });
    if (document.body) mo.observe(document.body, { attributes: true, attributeFilter: ['class', 'style'] });
    window.addEventListener('load', reportTheme);
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', watchTheme);
  else watchTheme();

  function sendBlob(url, name) {
    fetch(url).then(function (r) { return r.blob(); }).then(function (b) {
      var fr = new FileReader();
      fr.onloadend = function () { post({ type: 'download', url: fr.result, name: name, mime: b.type }); };
      fr.readAsDataURL(b);
    });
  }
  window.__frigateShellBlob = sendBlob;

  function addForgotLink() {
    if (document.getElementById('frigate-shell-forgot')) return;
    var pw = document.querySelector('input[type="password"]');
    var form = pw && pw.closest ? pw.closest('form') : null;
    if (!form) return;
    var a = document.createElement('a');
    a.id = 'frigate-shell-forgot';
    a.href = 'http://' + location.hostname + ':8090/forgot';
    a.textContent = 'Forgot password?';
    a.style.cssText = 'display:block;margin-top:16px;text-align:center;font-size:14px;' +
      'color:inherit;opacity:.75;text-decoration:underline;';
    form.appendChild(a);
  }
  // Login is a full page load at /login; React renders the form after the script runs.
  if (/\/login\/?$/.test(location.pathname)) {
    var watchLogin = function () {
      addForgotLink();
      new MutationObserver(addForgotLink).observe(document.documentElement, { childList: true, subtree: true });
    };
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', watchLogin);
    else watchLogin();
  }

  // App entries at the top of Frigate's menu (the gear drawer on phones, the settings dropdown
  // on wide screens), styled like Frigate's own items:
  //  - "Who is this?" labelling game, only once the app has set window.__frigateShellGame
  //    (it does when this server offers a game);
  //  - "Check for app updates", always.
  var menuQueued = false;
  function addMenuEntries() {
    menuQueued = false;
    var box = document.querySelector('[data-vaul-drawer], [role="menu"]');
    if (!box) return;
    var sample = box.querySelector('[role="menuitem"]:not([data-frigate-shell])') ||
      Array.prototype.find.call(box.querySelectorAll('button:not([data-frigate-shell])'),
        function (b) { return (b.innerText || '').trim(); });
    if (!sample) return;
    var row = (sample.closest && sample.closest('a')) || sample;
    function entry(id, text, type) {
      if (box.querySelector('#' + id)) return;
      var item = document.createElement(sample.tagName === 'BUTTON' ? 'button' : 'div');
      item.id = id;
      item.setAttribute('data-frigate-shell', '1');
      item.className = sample.className;
      item.setAttribute('role', sample.getAttribute('role') || 'button');
      item.tabIndex = 0;
      item.textContent = text;
      item.style.cursor = 'pointer';
      item.addEventListener('click', function (ev) {
        ev.preventDefault();
        ev.stopPropagation();
        post({ type: type });
      }, true);
      row.parentNode.insertBefore(item, row);
    }
    var game = window.__frigateShellGame;
    if (game) entry('frigate-shell-game', '\u2753  ' + (game.title || 'Who is this?'), 'game');
    entry('frigate-shell-update', '\uD83D\uDD04  Check for app updates', 'update');
  }
  function watchMenus() {
    new MutationObserver(function () {
      if (!menuQueued) { menuQueued = true; requestAnimationFrame(addMenuEntries); }
    }).observe(document.documentElement, { childList: true, subtree: true });
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', watchMenus);
  else watchMenus();

  // Bubble phase on window: Frigate's own handlers (e.g. a menu closing on select) run
  // first, then the browser's default download is swapped for the app's.
  window.addEventListener('click', function (ev) {
    if (ev.defaultPrevented) return;
    var t = ev.target;
    var a = t && t.closest ? t.closest('a[download]') : null;
    if (!a || !a.href) return;
    ev.preventDefault();
    var name = a.getAttribute('download') || '';
    if (a.href.indexOf('blob:') === 0) sendBlob(a.href, name);
    else post({ type: 'download', url: a.href, name: name });
  }, false);
})();
"""
}
