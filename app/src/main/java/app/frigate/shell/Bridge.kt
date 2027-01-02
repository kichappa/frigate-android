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
              '<path d="M4 2C2.8 3.7 2 5.7 2 8"/>',
      // disc (Frigate's Export tab uses a disc icon)
      exports: '<circle cx="12" cy="12" r="10"/><circle cx="12" cy="12" r="2"/>',
      // eye / eye-off
      show: '<path d="M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0"/>' +
            '<circle cx="12" cy="12" r="3"/>',
      hide: '<path d="M10.733 5.076a10.744 10.744 0 0 1 11.205 6.575 1 1 0 0 1 0 .696 10.747 10.747 0 0 1-1.444 2.49"/>' +
            '<path d="M14.084 14.158a3 3 0 0 1-4.242-4.242"/>' +
            '<path d="M17.479 17.499a10.75 10.75 0 0 1-15.417-5.151 1 1 0 0 1 0-.696 10.75 10.75 0 0 1 4.446-5.143"/>' +
            '<path d="m2 2 20 20"/>',
      // arrow-up-down
      reorder: '<path d="m21 16-4 4-4-4"/><path d="M17 20V4"/><path d="m3 8 4-4 4 4"/><path d="M7 4v16"/>'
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
    function entry(id, text, type, onClick) {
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
        if (onClick) onClick(); else post({ type: type });
      }, true);
      row.parentNode.insertBefore(item, row);
    }
    function closeMenu() {
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    }
    // "Exports": Frigate's own (hidden) Export tab link, so React Router navigates as usual.
    entry('frigate-shell-exports', 'Exports', 'exports', function () {
      closeMenu();
      var link = document.querySelector('[data-fs-bar] a[href$="/export"]') ||
                 document.querySelector('a[href$="/export"]');
      if (link) link.click();
      else location.href = '/export';
    });
    // Show/hide the Export tab in the bottom bar. Only one of the two is in the menu at a time.
    var shown = showExportTab();
    var stale = box.querySelector(shown ? '#frigate-shell-tab-show' : '#frigate-shell-tab-hide');
    if (stale) stale.remove();
    entry(shown ? 'frigate-shell-tab-hide' : 'frigate-shell-tab-show',
          shown ? 'Hide Export tab' : 'Show Export tab', shown ? 'hide' : 'show', function () {
      try { localStorage.setItem('frigateShellShowExport', shown ? '0' : '1'); } catch (e) {}
      applyExportTab();
      closeMenu();
    });
    entry('frigate-shell-reorder', 'Reorder cameras', 'reorder', function () {
      closeMenu();
      openReorder();
    });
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

  // ---- Camera order on the live dashboard, kept on this phone ----
  // Frigate orders the phone's live grid by each camera's ui.order in the server config (same for
  // everyone, admin only, restart needed). Here each phone keeps its own order: a list of camera
  // names in localStorage, applied with CSS `order` on the grid's tiles, so Frigate's own layout
  // and players are untouched. Cameras not in the list (new ones) go last; Birdseye stays first.
  var ORDER_KEY = 'frigateShellCamOrder';
  function camOrder() {
    try { var v = JSON.parse(localStorage.getItem(ORDER_KEY) || '[]'); return Array.isArray(v) ? v : []; }
    catch (e) { return []; }
  }
  function saveCamOrder(list) {
    try {
      if (list && list.length) localStorage.setItem(ORDER_KEY, JSON.stringify(list));
      else localStorage.removeItem(ORDER_KEY);
    } catch (e) {}
    applyCamOrder();
  }
  function tileCamera(el) {
    var key = Object.keys(el).find(function (k) { return k.indexOf('__reactFiber$') === 0; });
    for (var f = key && el[key], n = 0; f && n < 4; f = f.return, n++) {
      var p = f.memoizedProps;
      if (p && typeof p.camera === 'string' && 'cameraGroup' in p) return p.camera;
    }
    return null;
  }
  function applyCamOrder() {
    var order = camOrder();
    Array.prototype.forEach.call(document.querySelectorAll('#pageRoot .grid > *'), function (tile) {
      var cam = tile.getAttribute('data-fs-cam');
      if (cam === null) {
        cam = tileCamera(tile) || '';
        tile.setAttribute('data-fs-cam', cam);
      }
      if (!cam) return;
      var i = order.indexOf(cam);
      var want = order.length ? String(i < 0 ? 1000 : i + 1) : '';
      if (tile.style.order !== want) tile.style.order = want;
    });
  }
  var orderQueued = false;
  new MutationObserver(function () {
    if (orderQueued) return;
    orderQueued = true;
    requestAnimationFrame(function () { orderQueued = false; applyCamOrder(); });
  }).observe(document.documentElement, { childList: true, subtree: true });

  function camTitle(name, conf) {
    var f = conf && (conf.friendly_name || (conf.ui && conf.ui.friendly_name));
    if (f) return f;
    return name.replace(/_/g, ' ').replace(/\b\w/g, function (c) { return c.toUpperCase(); });
  }
  // The sheet: one row per camera with up/down buttons. Every move is saved and applied at once.
  function openReorder() {
    if (document.getElementById('fs-reorder')) return;
    fetch('/api/config', { credentials: 'include' }).then(function (r) { return r.json(); }).then(function (cfg) {
      var cams = cfg && cfg.cameras || {};
      var names = Object.keys(cams).filter(function (n) {
        var c = cams[n];
        return c.enabled_in_config !== false && !(c.ui && c.ui.dashboard === false);
      });
      var byServer = names.slice().sort(function (a, b) {
        return ((cams[a].ui && cams[a].ui.order) || 0) - ((cams[b].ui && cams[b].ui.order) || 0);
      });
      var saved = camOrder().filter(function (n) { return names.indexOf(n) >= 0; });
      var list = saved.concat(byServer.filter(function (n) { return saved.indexOf(n) < 0; }));

      var wrap = document.createElement('div');
      wrap.id = 'fs-reorder';
      wrap.innerHTML =
        '<div class="fs-ro-back"></div>' +
        '<div class="fs-ro-sheet" role="dialog" data-state="open" aria-label="Reorder cameras">' +
          '<div class="fs-ro-title">Reorder cameras</div>' +
          '<div class="fs-ro-hint">Order of the cameras on this phone\'s live screen.</div>' +
          '<div class="fs-ro-list"></div>' +
          '<div class="fs-ro-foot"><button class="fs-ro-reset">Reset</button><button class="fs-ro-done">Done</button></div>' +
        '</div>';
      var box = wrap.querySelector('.fs-ro-list');
      function render() {
        box.innerHTML = '';
        list.forEach(function (n, i) {
          var row = document.createElement('div');
          row.className = 'fs-ro-row';
          var label = document.createElement('span');
          label.textContent = camTitle(n, cams[n]);
          var up = document.createElement('button');
          up.textContent = '\u25B2';
          up.setAttribute('aria-label', 'Move up');
          up.disabled = i === 0;
          var down = document.createElement('button');
          down.textContent = '\u25BC';
          down.setAttribute('aria-label', 'Move down');
          down.disabled = i === list.length - 1;
          up.onclick = function () { move(i, -1); };
          down.onclick = function () { move(i, 1); };
          row.appendChild(label); row.appendChild(up); row.appendChild(down);
          box.appendChild(row);
        });
      }
      function move(i, d) {
        var j = i + d;
        if (j < 0 || j >= list.length) return;
        var t = list[i]; list[i] = list[j]; list[j] = t;
        saveCamOrder(list.slice());
        render();
      }
      function close() {
        document.removeEventListener('keydown', onKey, true);
        wrap.remove();
      }
      function onKey(ev) { if (ev.key === 'Escape') close(); }   // Android Back sends Escape
      wrap.querySelector('.fs-ro-back').onclick = close;
      wrap.querySelector('.fs-ro-done').onclick = close;
      wrap.querySelector('.fs-ro-reset').onclick = function () {
        list = byServer.slice();
        saveCamOrder([]);
        render();
      };
      document.addEventListener('keydown', onKey, true);
      render();
      document.body.appendChild(wrap);
    }).catch(function () {});
  }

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

  // ---- Phone layout tweaks (CSS) ----
  //  - History view: hide the camera button next to Back ("Go to the main camera live view");
  //    the Live tab in the bottom bar does the same.
  //  - Bottom bar: Frigate's tablet size (64 px bar, 52 px targets, 26 px icons) instead of the
  //    48 px bar whose icons shrink to 20 px when six items don't fit, e.g. on a Galaxy S23.
  function addStyles() {
    if (document.getElementById('frigate-shell-style')) return;
    var st = document.createElement('style');
    st.id = 'frigate-shell-style';
    st.textContent =
      'button[aria-label="Go to the main camera live view"]{display:none!important}' +
      '[data-fs-bar]{height:64px!important;padding-bottom:4px}' +
      // Export tab hidden for now (exports are still made and kept; this only hides the tab)
      'html:not(.fs-show-export) [data-fs-bar] a[href$="/export"]{display:none!important}' +
      '[data-fs-bar]>*{min-width:52px;min-height:52px}' +
      '[data-fs-bar] svg{width:26px!important;height:26px!important}' +
      '#pageRoot[data-fs-root]{bottom:64px!important}' +
      '[data-fs-timeline]{touch-action:none}' +
      '[data-fs-timeline]>[role="scrollbar"]:not(.export-start):not(.export-end){pointer-events:none}' +
      '.fs-ruler-over{position:absolute;z-index:25;overflow:hidden;pointer-events:none}' +
      '.fs-ruler-date,.fs-midnight span{position:absolute;left:50%;transform:translateX(-50%);' +
        'white-space:nowrap;font-size:10px;line-height:14px;padding:0 6px;border-radius:7px;' +
        'color:hsl(var(--muted-foreground));background:hsl(var(--background)/.8)}' +
      '.fs-ruler-date{bottom:6px}.fs-ruler-date:empty{display:none}' +
      '.fs-midnight{position:absolute;left:0;right:0;height:0;' +
        'border-top:1px dashed hsl(var(--muted-foreground)/.6)}' +
      // old day sits below Frigate's own "12:00 AM" label, which is drawn just under the line
      '.fs-midnight .fs-day-new{bottom:3px}.fs-midnight .fs-day-old{top:13px}' +
      // Reorder cameras sheet, in Frigate's theme colours
      '#fs-reorder{position:fixed;inset:0;z-index:2147483000}' +
      '.fs-ro-back{position:absolute;inset:0;background:rgba(0,0,0,.5)}' +
      '.fs-ro-sheet{position:absolute;left:0;right:0;bottom:0;max-height:80vh;display:flex;flex-direction:column;' +
        'background:hsl(var(--background));color:hsl(var(--primary));border-radius:16px 16px 0 0;' +
        'padding:16px 16px calc(12px + env(safe-area-inset-bottom));font-size:15px}' +
      '.fs-ro-title{font-weight:600;font-size:17px}' +
      '.fs-ro-hint{color:hsl(var(--muted-foreground));font-size:12px;margin:2px 0 10px}' +
      '.fs-ro-list{overflow-y:auto}' +
      '.fs-ro-row{display:flex;align-items:center;gap:8px;padding:6px 0;border-bottom:1px solid hsl(var(--border))}' +
      '.fs-ro-row span{flex:1}' +
      '.fs-ro-row button{width:48px;height:44px;border-radius:8px;border:0;font-size:16px;' +
        'background:hsl(var(--secondary));color:hsl(var(--primary))}' +
      '.fs-ro-row button:disabled{opacity:.3}' +
      '.fs-ro-foot{display:flex;gap:10px;margin-top:12px}' +
      '.fs-ro-foot button{flex:1;height:46px;border-radius:10px;border:0;font-size:15px;font-weight:500}' +
      '.fs-ro-reset{background:hsl(var(--secondary));color:hsl(var(--primary))}' +
      '.fs-ro-done{background:hsl(var(--selected));color:#fff}';
    (document.head || document.documentElement).appendChild(st);
  }
  addStyles();
  // Export tab: hidden unless turned on from the settings menu (remembered on this phone).
  function showExportTab() {
    try { return localStorage.getItem('frigateShellShowExport') === '1'; } catch (e) { return false; }
  }
  function applyExportTab() { document.documentElement.classList.toggle('fs-show-export', showExportTab()); }
  applyExportTab();
  function markBottomBar() {
    var root = document.getElementById('pageRoot');
    if (!root || !root.parentElement || root.hasAttribute('data-fs-root')) return;
    if (parseFloat(getComputedStyle(root).left) !== 0) return;   // desktop layout: sidebar instead
    var bar = Array.prototype.find.call(root.parentElement.children, function (el) {
      return el !== root && el.querySelector('a[href$="/review"]');
    });
    if (!bar) return;
    bar.setAttribute('data-fs-bar', '1');
    root.setAttribute('data-fs-root', '1');
  }

  // ---- Review / history timelines: fixed centre line, the timeline moves under it ----
  // Frigate's timeline is a scrolling column with a red handle you drag. Here the handle stays
  // at the middle of the timeline and a drag anywhere on the timeline (with a fling) moves the
  // time under it. Near the newest/oldest end the column can't scroll further, so the handle
  // moves toward that edge. The time is set through Frigate's own setHandlebarTime (read from
  // the React props of its ReviewTimeline), so the video follows exactly as with its handle.
  // Export handles keep Frigate's own dragging.
  var SEG = 8;   // Frigate's segment height in px
  function timelineProps(tl) {
    var key = Object.keys(tl).find(function (k) { return k.indexOf('__reactFiber$') === 0; });
    for (var f = key && tl[key]; f; f = f.return) {
      var p = f.memoizedProps;
      if (p && typeof p.setHandlebarTime === 'function' && Array.isArray(p.segments) &&
          typeof p.segmentDuration === 'number' && p.showHandlebar) return p;
    }
    return null;
  }
  function handleOf(tl) {
    return Array.prototype.find.call(tl.children, function (c) {
      return c.getAttribute('role') === 'scrollbar' && !/export-(start|end)/.test(c.className);
    });
  }
  // Rows from the top (newest) as a fraction; the same mapping Frigate's drag code uses.
  function rowOf(p, t) {
    var s = p.segments, d = p.segmentDuration;
    for (var i = 0; i < s.length; i++) if (s[i] <= t) return i - (t - s[i]) / d;
    return s.length - 1;
  }
  function timeOf(p, r) {
    var s = p.segments, d = p.segmentDuration;
    var i = Math.max(0, Math.min(s.length - 1, Math.floor(r) + 1));
    return s[i] + d * (i - r);
  }
  function clampRow(p, r) {
    var newest = rowOf(p, Math.min(Date.now() / 1000, p.segments[0] + p.segmentDuration));
    return Math.max(newest, Math.min(p.segments.length - 1, r));
  }
  // Scroll so the line sits at the middle of the ruler. The browser clamps scrollTop, so near
  // the newest/oldest end the line slides toward that edge instead: min/max, no other cases.
  function centre(tl, row) {
    var h = handleOf(tl);
    var line = h ? h.getBoundingClientRect().height / 2 : 10;
    tl.scrollTop = row * SEG - 2 + line - tl.clientHeight / 2;
  }
  // The line's row, read from where the line actually is (not from React state, which can lag).
  function handleRow(tl) {
    var h = handleOf(tl), top = h ? parseFloat(h.style.top) : NaN;
    return isNaN(top) ? null : (top + 2) / SEG;
  }
  // While a drag or fling runs, `scrub` holds the timeline and the row the line must show.
  // Frigate is told it is being scrubbed (as its own handle does), so the player stops writing
  // its playback time back into the timeline, and any re-render that moves the line back to an
  // older committed time is undone before it paints (see the observer in scanTimelines).
  var tlDrag = null, tlFling = null, tlCommit = 0, scrub = null;
  function scrubStart(tl) {
    if (scrub) return;
    scrub = { tl: tl, r: null };
    var p = timelineProps(tl);
    if (p && typeof p.onHandlebarDraggingChange === 'function') p.onHandlebarDraggingChange(true);
  }
  function scrubEnd() {
    var s = scrub;
    if (!s) return;
    if (s.r !== null) setRow(s.tl, s.r, true);
    scrub = null;
    var p = timelineProps(s.tl);
    if (p && typeof p.onHandlebarDraggingChange === 'function') p.onHandlebarDraggingChange(false);
  }
  function setRow(tl, r, final) {
    var p = timelineProps(tl);
    if (!p) return r;
    r = clampRow(p, r);
    if (scrub && scrub.tl === tl) scrub.r = r;
    var h = handleOf(tl);
    if (h) h.style.top = (r * SEG - 2) + 'px';
    centre(tl, r);
    var now = performance.now();
    if (final || now - tlCommit > 100) { tlCommit = now; p.setHandlebarTime(timeOf(p, r)); }
    return r;
  }
  function stopFling() { if (tlFling) { cancelAnimationFrame(tlFling); tlFling = null; } }
  function tlStart(ev) {
    var tl = ev.currentTarget, p = timelineProps(tl);
    stopFling();   // a fling caught by a new touch stays scrubbing until that touch ends
    if (!p || ev.touches.length !== 1 || tl.querySelector('.export-start')) { tlDrag = null; scrubEnd(); return; }
    var y = ev.touches[0].clientY;
    var r0 = scrub && scrub.tl === tl && scrub.r !== null ? scrub.r : handleRow(tl);
    if (r0 === null) r0 = rowOf(p, p.handlebarTime || p.segments[0]);
    tlDrag = { tl: tl, y0: y, r0: r0, r: null, moved: false, samples: [[performance.now(), y]] };
  }
  function tlMove(ev) {
    if (!tlDrag || ev.currentTarget !== tlDrag.tl || ev.touches.length !== 1) return;
    var y = ev.touches[0].clientY, dy = y - tlDrag.y0;
    if (!tlDrag.moved && Math.abs(dy) < 6) return;   // still a tap: leave it to Frigate
    if (!tlDrag.moved) scrubStart(tlDrag.tl);
    tlDrag.moved = true;
    ev.preventDefault();
    ev.stopPropagation();
    tlDrag.samples.push([performance.now(), y]);
    if (tlDrag.samples.length > 6) tlDrag.samples.shift();
    tlDrag.r = setRow(tlDrag.tl, tlDrag.r0 - dy / SEG);   // content follows the finger
  }
  function tlEnd() {
    var d = tlDrag;
    tlDrag = null;
    if (!d || !d.moved || d.r === null) { scrubEnd(); return; }
    var a = d.samples[0], b = d.samples[d.samples.length - 1];
    var v = b[0] - a[0] > 0 ? (b[1] - a[1]) / (b[0] - a[0]) : 0;   // px per ms
    if (performance.now() - b[0] > 80 || Math.abs(v) < 0.3) { scrubEnd(); return; }   // held still, then lifted
    var r = d.r, last = performance.now();
    (function step() {
      var now = performance.now(), dt = now - last;
      last = now;
      var next = r - v * dt / SEG;
      v *= Math.pow(0.995, dt);
      var got = setRow(d.tl, next, false);
      if (Math.abs(v) < 0.02 || got !== next) { tlFling = null; scrubEnd(); return; }   // stopped or hit an end
      r = got;
      tlFling = requestAnimationFrame(step);
    })();
  }
  // Keep the handle centred while the video plays or Frigate moves it (when nobody is touching).
  function follow(tl) {
    if (scrub && scrub.tl === tl) {   // Frigate re-rendered the line at an older time: put it back
      var h = handleOf(tl), want = scrub.r === null ? null : (scrub.r * SEG - 2) + 'px';
      if (h && want && h.style.top !== want) { h.style.top = want; centre(tl, scrub.r); }
      return;
    }
    if (tlDrag || tlFling || tl.querySelector('.export-start')) return;
    var r = handleRow(tl);   // video playing, or Frigate moved the line (e.g. a seek landed elsewhere)
    if (r !== null) centre(tl, r);
  }
  function scanTimelines() {
    markBottomBar();
    Array.prototype.forEach.call(document.querySelectorAll('[role="scrollbar"]'), function (h) {
      var tl = h.parentElement;
      if (!tl || tl.hasAttribute('data-fs-timeline') || /export-(start|end)/.test(h.className)) return;
      if (!timelineProps(tl)) return;
      tl.setAttribute('data-fs-timeline', '1');
      tl.addEventListener('touchstart', tlStart, { passive: true });
      tl.addEventListener('touchmove', tlMove, { passive: false });
      tl.addEventListener('touchend', tlEnd, { passive: true });
      tl.addEventListener('touchcancel', tlEnd, { passive: true });
      new MutationObserver(function () { follow(tl); })
        .observe(h, { attributes: true, attributeFilter: ['style'] });
      setTimeout(function () { follow(tl); }, 300);
    });
    // Safety net: anything that scrolls the ruler without moving the line (Frigate's own
    // scrollToSegment, a resize, a zoom) is undone here.
    Array.prototype.forEach.call(document.querySelectorAll('[data-fs-timeline]'), follow);
  }
  setInterval(scanTimelines, 500);

  // ---- Dates on every ruler ----
  // Frigate's ruler shows only times. An overlay the size of the ruler (it does not scroll)
  // holds a small fixed label at the bottom with the date at the red line (or at the middle of
  // the ruler where there is no line, e.g. the alerts list). When a midnight is in view it gets a
  // dashed line with the new day's date just above it and the old day's just below, moving with
  // the ruler; the fixed label hides meanwhile so the same date is not shown twice. All in
  // Frigate's configured timezone.
  var uiZone = null, dayFmt = null, keyFmt = null;
  fetch('/api/config', { credentials: 'include' }).then(function (r) { return r.ok ? r.json() : null; })
    .then(function (c) { uiZone = c && c.ui && c.ui.timezone || null; dayFmt = keyFmt = null; })
    .catch(function () {});
  function fmt(o) {
    try { if (uiZone) o.timeZone = uiZone; return new Intl.DateTimeFormat(undefined, o); }
    catch (e) { delete o.timeZone; return new Intl.DateTimeFormat(undefined, o); }
  }
  function dayText(t) {
    if (!dayFmt) dayFmt = fmt({ weekday: 'short', month: 'short', day: 'numeric' });
    return dayFmt.format(new Date(t * 1000));
  }
  function dayKey(t) {
    if (!keyFmt) keyFmt = fmt({ year: 'numeric', month: 'numeric', day: 'numeric' });
    return keyFmt.format(new Date(t * 1000));
  }
  // Midnights (first second of a day) between times a < b, newest first.
  var mnCache = {};
  function midnights(a, b) {
    var out = [], lo = Math.floor(a), hi = Math.ceil(b);
    for (var guard = 0; guard < 8 && dayKey(lo) !== dayKey(hi); guard++) {
      var k = dayKey(lo), l = lo, h = hi;   // dayKey(l) === k, dayKey(h) !== k
      var ck = k + '|' + (uiZone || '');
      if (mnCache[ck] && mnCache[ck] > lo && mnCache[ck] <= hi) l = mnCache[ck] - 1, h = mnCache[ck];
      while (h - l > 1) { var m = Math.floor((l + h) / 2); if (dayKey(m) === k) l = m; else h = m; }
      mnCache[ck] = h;
      out.unshift(h);
      lo = h;
    }
    return out;
  }
  function rulerProps(tl) {
    var key = Object.keys(tl).find(function (k) { return k.indexOf('__reactFiber$') === 0; });
    // Only the ruler's own component (a step or two up), so other scroll areas on the page that
    // merely sit inside a view with these props are not mistaken for a ruler.
    for (var f = key && tl[key], n = 0; f && n < 3; f = f.return, n++) {
      var p = f.memoizedProps;
      if (p && Array.isArray(p.segments) && p.segments.length && typeof p.segmentDuration === 'number' &&
          'timelineStartAligned' in p) return p;
    }
    return null;
  }
  function setText(el, txt) { if (el.textContent !== txt) el.textContent = txt; }
  function updateDate(tl) {
    var ov = tl.__fsOver, p = rulerProps(tl);
    if (!ov || !p) return;
    // The overlay covers exactly the ruler (its parent can be wider, e.g. the history view).
    var s = ov.style, px = function (v) { return v + 'px'; };
    if (s.left !== px(tl.offsetLeft)) s.left = px(tl.offsetLeft);
    if (s.top !== px(tl.offsetTop)) s.top = px(tl.offsetTop);
    if (s.width !== px(tl.offsetWidth)) s.width = px(tl.offsetWidth);
    if (s.height !== px(tl.offsetHeight)) s.height = px(tl.offsetHeight);

    var H = tl.clientHeight, top = tl.scrollTop;
    var mids = midnights(timeOf(p, (top + H) / SEG), timeOf(p, top / SEG));
    var marks = ov.__marks;
    while (marks.length < mids.length) {
      var m = document.createElement('div');
      m.className = 'fs-midnight';
      m.innerHTML = '<span class="fs-day-new"></span><span class="fs-day-old"></span>';
      ov.appendChild(m);
      marks.push(m);
    }
    marks.forEach(function (m, i) {
      if (i >= mids.length) { m.style.display = 'none'; return; }
      m.style.display = '';
      m.style.top = px(rowOf(p, mids[i]) * SEG - top);
      setText(m.firstChild, dayText(mids[i]));
      setText(m.lastChild, dayText(mids[i] - 1));
    });

    var chip = ov.__chip;
    chip.style.display = mids.length ? 'none' : '';
    var r = handleOf(tl) ? handleRow(tl) : null;
    if (r === null) r = (top + H / 2) / SEG;
    setText(chip, dayText(timeOf(p, r)));
  }
  function scanRulers() {
    Array.prototype.forEach.call(document.querySelectorAll('div.no-scrollbar.overflow-y-auto'), function (tl) {
      if (tl.__fsOver && tl.__fsOver.isConnected) { updateDate(tl); return; }
      if (!rulerProps(tl)) return;
      var host = tl.parentElement;
      if (!host) return;
      if (getComputedStyle(host).position === 'static') host.style.position = 'relative';
      var ov = document.createElement('div');
      ov.className = 'fs-ruler-over';
      ov.__marks = [];
      ov.__chip = document.createElement('div');
      ov.__chip.className = 'fs-ruler-date';
      ov.appendChild(ov.__chip);
      host.appendChild(ov);
      tl.__fsOver = ov;
      tl.addEventListener('scroll', function () { updateDate(tl); }, { passive: true });
      updateDate(tl);
    });
  }
  setInterval(scanRulers, 300);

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
