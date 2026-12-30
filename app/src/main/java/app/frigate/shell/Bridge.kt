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

  // Floodlight button on a single camera's live view (Frigate's URL is /#<camera>). Shows only
  // the action that makes sense: "Turn light on" while the lamp is off, "Turn light off" while it is on
  // (both if the state is unknown). The app asks the companion service; nothing shows when the
  // server has no lights for that camera.
  var lightCam = null, lightState = null, lightBusy = false;
  function liveCamera() {
    var p = location.pathname.replace(/\/+$/, '');
    var h = decodeURIComponent((location.hash || '').slice(1));
    return (p === '' && /^[a-z0-9_]+$/.test(h)) ? h : null;
  }
  // Frigate's PTZ bar (zoom in/out + presets) exists for these cameras only because the
  // companion service poses as an ONVIF camera whose "zoom" and presets switch the light. When
  // that bar is there, its buttons are hidden and ours goes in its place, in Frigate's own style.
  function ptzBar() {
    var p = document.querySelector('button[aria-label="PTZ camera presets"]');
    return p ? p.parentElement : null;
  }
  function lightBar() {
    var bar = document.getElementById('frigate-shell-lights');
    var ptz = ptzBar();
    if (bar && ptz && bar.parentElement !== ptz) { bar.remove(); bar = null; }
    if (bar) return bar;
    bar = document.createElement('div');
    bar.id = 'frigate-shell-lights';
    bar.setAttribute('data-frigate-shell', '1');
    if (ptz) {
      bar.style.cssText = 'display:none;gap:4px;';
      ptz.appendChild(bar);
    } else {
      bar.style.cssText = 'position:fixed;z-index:60;right:16px;bottom:calc(env(safe-area-inset-bottom,0px) + 96px);' +
        'display:none;gap:8px;flex-direction:column;align-items:flex-end;';
      document.body.appendChild(bar);
    }
    return bar;
  }
  function hidePtzButtons(hide) {
    var ptz = ptzBar();
    if (!ptz) return;
    Array.prototype.forEach.call(ptz.children, function (el) {
      if (el.id !== 'frigate-shell-lights') el.style.display = hide ? 'none' : '';
    });
  }
  var BULB = '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" ' +
    'stroke-linecap="round" stroke-linejoin="round" style="margin-right:8px"><path d="M15 14c.2-1 .7-1.7 1.5-2.5 ' +
    '1-.9 1.5-2.2 1.5-3.5A6 6 0 0 0 6 8c0 1 .2 2.2 1.5 3.5.7.7 1.3 1.5 1.5 2.5"/><path d="M9 18h6"/><path d="M10 22h4"/></svg>';
  function lightButton(on, label, inBar) {
    var b = document.createElement('button');
    b.type = 'button';
    b.innerHTML = BULB + '<span>' + label + '</span>';
    var like = document.querySelector('button[aria-label="PTZ camera presets"]');
    if (inBar && like) {
      b.className = like.className;   // Frigate's own button look, in every theme
      if (on) b.querySelector('svg').style.color = '#facc15';
    } else {
      var dark = document.documentElement.classList.contains('dark');
      b.style.cssText = 'display:flex;align-items:center;padding:10px 16px;border-radius:9999px;border:0;' +
        'font:500 14px/1 system-ui,sans-serif;box-shadow:0 2px 8px rgba(0,0,0,.35);' +
        (on ? 'background:#facc15;color:#1c1917;' : (dark ? 'background:#262626;color:#fafafa;' : 'background:#fff;color:#171717;'));
    }
    b.setAttribute('aria-label', label);
    b.disabled = lightBusy;
    b.addEventListener('click', function (ev) {
      ev.preventDefault(); ev.stopPropagation();
      if (lightBusy || !lightCam) return;
      lightBusy = true; renderLights();
      post({ type: 'light-set', camera: lightCam, on: on });
    }, true);
    return b;
  }
  var lightDrawn = '';
  function renderLights(force) {
    if (!document.body) return;
    var show = !!lightCam && lightState !== null && lightState !== 'none';
    var ptz = ptzBar();
    var key = [lightCam, lightState, lightBusy, !!ptz].join('|');
    var bar = document.getElementById('frigate-shell-lights');
    // React re-renders Frigate's bar now and then: redraw only when something changed or ours is gone.
    if (!force && key === lightDrawn && (!show || (bar && (!ptz || bar.parentElement === ptz)))) {
      if (show) hidePtzButtons(true);   // Frigate may have re-created its buttons
      return;
    }
    lightDrawn = key;
    bar = lightBar();
    bar.innerHTML = '';
    hidePtzButtons(show);
    if (!show) { bar.style.display = 'none'; return; }
    bar.style.display = 'flex';
    var inBar = bar.parentElement === ptz;
    if (lightBusy) { bar.appendChild(lightButton(lightState !== 'on', lightState === 'on' ? 'Turning light off…' : 'Turning light on…', inBar)); return; }
    if (lightState !== 'on') bar.appendChild(lightButton(true, 'Turn light on', inBar));
    if (lightState !== 'off') bar.appendChild(lightButton(false, 'Turn light off', inBar));
  }
  // Called by the app: state is 'on' | 'off' | 'unknown' | 'none' (no light / not offered).
  // Watching: the app holds one request open per camera ("tell me when the lamp is no longer
  // <state>", up to 25 s) so a switch made anywhere shows within about a second. A server
  // that answers at once with no change doesn't support that: fall back to every 15 s.
  var watchSeq = 0, watchTimer = null, watchSent = 0;
  function watch(delay) {
    if (watchTimer) clearTimeout(watchTimer);
    var seq = ++watchSeq;
    watchTimer = setTimeout(function () {
      watchTimer = null;
      if (seq !== watchSeq || !lightCam || lightState === null || lightState === 'none') return;
      if (document.hidden || lightBusy) { watch(5000); return; }
      watchSent = Date.now();
      post({ type: 'light-watch', camera: lightCam, since: lightState, seq: seq });
    }, delay);
  }
  window.__frigateShellLight = function (camera, state, done, seq) {
    if (camera !== lightCam) return;
    if (done) lightBusy = false;
    var prev = lightState;
    lightState = state;
    renderLights();
    if (state === 'none') return;
    if (!seq) { watch(0); return; }        // first read or a switch: (re)start watching
    if (seq !== watchSeq) return;          // an older watch; the newer one carries on
    watch(Date.now() - watchSent < 3000 && state === prev ? 15000 : 250);
  };
  function checkLiveCamera() {
    var cam = liveCamera();
    if (cam === lightCam) return;
    lightCam = cam; lightState = null; lightBusy = false;
    renderLights();
    watchSeq++;
    if (watchTimer) { clearTimeout(watchTimer); watchTimer = null; }
    if (!cam) return;
    post({ type: 'light-state', camera: cam });
  }
  window.addEventListener('hashchange', checkLiveCamera);
  window.addEventListener('popstate', checkLiveCamera);
  setInterval(function () { checkLiveCamera(); renderLights(); }, 1000);   // URL changes via replaceState; React re-renders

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
