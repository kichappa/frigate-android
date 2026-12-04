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
  //  - "Notification sounds" (Android's settings for each alert type), when the app gets alerts;
  //  - "Check for app updates", always.
  var menuQueued = false;
  function addMenuEntries() {
    menuQueued = false;
    // Only Frigate's own settings menu (the one with "System metrics", a link to /system), not
    // the "..." menus on review items, Explore and elsewhere, which use the same components.
    var box = Array.prototype.find.call(document.querySelectorAll('[data-vaul-drawer], [role="menu"]'),
      function (b) { return b.querySelector('a[href*="/system"]'); });
    if (!box) return;
    // A row of Frigate's own to copy: never one of ours (they are copies with our icons).
    var ours = function (el) { return el.closest && el.closest('[data-frigate-shell]'); };
    var sample = Array.prototype.find.call(box.querySelectorAll('[role="menuitem"]'), function (m) { return !ours(m); }) ||
      Array.prototype.find.call(box.querySelectorAll('button'),
        function (b) { return !ours(b) && (b.innerText || '').trim(); });
    if (!sample) return;
    var row = (sample.closest && sample.closest('a')) || sample;
    // Line icons in the same family as Frigate's own menu icons (Lucide, ISC licence).
    var ICONS = {
      // scan-face
      game: '<path d="M3 7V5a2 2 0 0 1 2-2h2"/><path d="M17 3h2a2 2 0 0 1 2 2v2"/>' +
            '<path d="M21 17v2a2 2 0 0 1-2 2h-2"/><path d="M7 21H5a2 2 0 0 1-2-2v-2"/>' +
            '<path d="M8 14s1.5 2 4 2 4-2 4-2"/><path d="M9 9h.01"/><path d="M15 9h.01"/>',
      // refresh-cw
      update: '<path d="M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8"/><path d="M21 3v5h-5"/>' +
              '<path d="M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16"/><path d="M8 16H3v5"/>',
      // bell-ring
      sounds: '<path d="M10.268 21a2 2 0 0 0 3.464 0"/><path d="M22 8c0-2.3-.8-4.3-2-6"/>' +
              '<path d="M3.262 15.326A1 1 0 0 0 4 17h16a1 1 0 0 0 .74-1.673C19.41 13.956 18 12.499 18 8A6 6 0 0 0 6 8c0 4.499-1.411 5.956-2.738 7.326"/>' +
              '<path d="M4 2C2.8 3.7 2 5.7 2 8"/>'
    };
    var SVG = 'http://www.w3.org/2000/svg';
    function icon(kind, like) {
      // Same size, spacing and colour as the sample item's own icon (its classes/attributes),
      // with our shape drawn in Lucide's 24x24 stroke style.
      var svg = document.createElementNS(SVG, 'svg');
      if (like) {
        for (var i = 0; i < like.attributes.length; i++) {
          var a = like.attributes[i];
          if (!/^(d|viewbox|fill|stroke.*|data-.*)$/i.test(a.name)) svg.setAttribute(a.name, a.value);
        }
      } else {
        svg.setAttribute('width', '1em');
        svg.setAttribute('height', '1em');
      }
      svg.setAttribute('viewBox', '0 0 24 24');
      svg.setAttribute('fill', 'none');
      svg.setAttribute('stroke', 'currentColor');
      svg.setAttribute('stroke-width', '2');
      svg.setAttribute('stroke-linecap', 'round');
      svg.setAttribute('stroke-linejoin', 'round');
      svg.innerHTML = ICONS[kind];
      return svg;
    }
    function entry(id, text, type) {
      if (box.querySelector('#' + id)) return;
      // A copy of one of Frigate's own rows (same structure, classes and spacing), with our
      // icon and text, so the entries look like the rest of the menu in every theme.
      var item = row.cloneNode(true);
      item.id = id;
      item.setAttribute('data-frigate-shell', '1');
      [item].concat([].slice.call(item.querySelectorAll('[href],[id],[data-state],[aria-checked]'))).forEach(function (el) {
        if (el !== item) el.removeAttribute('id');
        el.removeAttribute('href');
        el.removeAttribute('data-state');
        el.removeAttribute('aria-checked');
      });
      var old = item.querySelector('svg');
      var svg = icon(type, old);
      if (old) old.parentNode.replaceChild(svg, old);
      var texts = [], walker = document.createTreeWalker(item, NodeFilter.SHOW_TEXT);
      while (walker.nextNode()) if (walker.currentNode.nodeValue.trim()) texts.push(walker.currentNode);
      if (texts.length) {
        texts[0].nodeValue = text;
        for (var k = 1; k < texts.length; k++) texts[k].nodeValue = '';
      } else {
        item.appendChild(document.createTextNode(text));
      }
      if (!old) svg.style.marginRight = '0.5rem', item.insertBefore(svg, item.firstChild);
      item.style.cursor = 'pointer';
      item.addEventListener('click', function (ev) {
        ev.preventDefault();
        ev.stopPropagation();
        post({ type: type });
      }, true);
      row.parentNode.insertBefore(item, row);
    }
    var game = window.__frigateShellGame;
    if (game) entry('frigate-shell-game', game.title || 'Who is this?', 'game');
    var sounds = window.__frigateShellSounds;
    if (sounds) entry('frigate-shell-sounds', sounds.title || 'Notification sounds', 'sounds');
    entry('frigate-shell-update', 'Check for app updates', 'update');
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
