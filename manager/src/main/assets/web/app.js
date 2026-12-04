(() => {
const A = window.Android;
const $ = (s, e = document) => e.querySelector(s);
if (!A) { document.body.innerHTML = '<p style="padding:24px">Open inside Sabir Bridge.</p>'; return; }
const J = s => { try { return JSON.parse(s); } catch (e) { return null; } };
const esc = s => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const I = {
  home:'<path d="M3 11l9-8 9 8v9a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z"/>',
  setup:'<path d="M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM19 12a7 7 0 0 0-.1-1.2l2-1.5-2-3.4-2.3 1a7 7 0 0 0-2-1.2L14.2 3h-4l-.4 2.7a7 7 0 0 0-2 1.2l-2.3-1-2 3.4 2 1.5A7 7 0 0 0 5 12c0 .4 0 .8.1 1.2l-2 1.5 2 3.4 2.3-1a7 7 0 0 0 2 1.2l.4 2.7h4l.4-2.7a7 7 0 0 0 2-1.2l2.3 1 2-3.4-2-1.5c.1-.4.1-.8.1-1.2z"/>',
  apps:'<rect x="3" y="3" width="7" height="7" rx="2"/><rect x="14" y="3" width="7" height="7" rx="2"/><rect x="3" y="14" width="7" height="7" rx="2"/><rect x="14" y="14" width="7" height="7" rx="2"/>',
  more:'<circle cx="5" cy="12" r="1.6"/><circle cx="12" cy="12" r="1.6"/><circle cx="19" cy="12" r="1.6"/>',
  bridge:'<path d="M3 17h18M7 8v9M17 8v9M3 17Q5 10 7 8Q12 15 17 8Q19 10 21 17"/>',
  orig:'<path d="M12 3l8 3v6c0 4.5-3.2 7.7-8 9-4.8-1.3-8-4.5-8-9V6z"/><path d="M9 12l2 2 4-4"/>'
};
const svg = (n, c = '') => `<svg class="${c}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">${I[n]}</svg>`;
const tabs = [['home', 'Home'], ['setup', 'Setup'], ['apps', 'Apps'], ['orig', 'Original'], ['more', 'More']];
let cur = 'home', st = {}, poll = null, searching = false;
const LITE = !!A.lite();
document.body.classList.toggle('lite', LITE);
const POLL = LITE ? 4000 : 1800;
const v = () => $('#view');
function toast(t) { const e = $('#toast'); e.textContent = t; e.classList.add('show'); clearTimeout(toast.t); toast.t = setTimeout(() => e.classList.remove('show'), 2200); }
function go(n) {
  if (cur === 'setup' && n !== 'setup') { A.pairSearch(false); searching = false; }
  cur = n; render();
}
window.goBack = () => { if (cur !== 'home') { go('home'); return true; } return false; };
function render() {
  clearInterval(poll);
  $('#nav').innerHTML = tabs.map(([k, l]) => `<button data-t="${k}" class="${cur === k ? 'on' : ''}">${svg(k)}<span>${l}</span></button>`).join('');
  const m = v(); m.scrollTop = 0; m.classList.remove('in'); void m.offsetWidth; m.classList.add('in');
  ({home, setup, apps, orig, more})[cur]();
  tick(); poll = setInterval(tick, POLL);
}
$('#nav').onclick = e => { const b = e.target.closest('button'); if (b) go(b.dataset.t); };

function tick() {
  if (document.hidden) return;
  const s = J(A.status()); if (!s) return; st = s;
  const p = $('#pill'); p.textContent = s.running ? 'RUNNING' : 'OFF'; p.className = 'pill ' + (s.running ? 'on' : 'off');
  ({home: updHome, setup: updSetup, apps: () => {}, orig: updOrig, more: () => {}})[cur]();
  if (tick.prev === false && s.running) { const o = J(A.orig()); if (o && o.auto && o.installed) setTimeout(() => A.origStart(), 1500); }
  tick.prev = !!s.running;
}
const set = (id, t) => { const e = $('#' + id); if (e && e.textContent !== String(t)) e.textContent = t; };

// ---------- HOME ----------
function home() {
  v().innerHTML = `<section class="hero"><div class="ring" id="ring"><div class="core">${svg('bridge')}</div></div><h2 id="ht">...</h2><p class="mut" id="hs"></p></section>
  <button class="btn" id="pb">...</button>
  <div class="grid"><div class="card stat"><b id="s_v">-</b><small>Version</small></div><div class="card stat"><b id="s_u">-</b><small>Runs as</small></div><div class="card stat"><b id="s_a">-</b><small>Android API</small></div></div>
  <div class="card"><h3>DEBUGGING SWITCHES</h3>
    <div class="row"><div class="meta"><b>USB debugging</b><small>adb over cable</small></div><label class="sw"><input type="checkbox" id="w_usb"><i></i></label></div>
    <div class="row"><div class="meta"><b>Wireless debugging</b><small>needed to start the bridge</small></div><label class="sw"><input type="checkbox" id="w_wifi"><i></i></label></div>
    <div id="secbox"></div></div>
  <div class="card" id="notebox" style="display:none"><p class="mut small" id="note"></p></div>
  <div class="card"><div class="row"><div class="meta"><b>Support</b><small>@sabir_owner on Telegram</small></div><button class="pill ok" id="hm">Message</button></div></div>`;
  $('#hm').onclick = () => A.openOwner();
  $('#pb').onclick = () => { if (st.running) { A.stop(); toast('Stopping...'); } else { A.start(); toast('Starting...'); } };
  ['usb', 'wifi'].forEach(k => $('#w_' + k).onchange = () => {
    const r = A.setDebugging($('#w_usb').checked, $('#w_wifi').checked);
    if (r === 'NEEDS_SECURE') { toast('Enable the auto switch first'); tick(); } else if (r !== 'OK') toast(r);
  });
}
function updHome() {
  const r = $('#ring'); if (!r) return;
  r.className = 'ring' + (st.running ? ' on' : '');
  set('ht', st.running ? 'Bridge is running' : 'Bridge is stopped');
  set('hs', st.running ? 'Apps you allow can now use privileged access' : 'Complete the Setup tab once, then press Start');
  const b = $('#pb'); b.textContent = st.running ? 'Stop bridge' : 'Start bridge'; b.className = 'btn' + (st.running ? ' red' : '');
  set('s_v', st.running ? (st.version || '-') : '-'); set('s_u', st.running ? (st.uid === 0 ? 'root' : st.uid === 2000 ? 'shell' : st.uid) : '-'); set('s_a', st.sdk || '-');
  const u = $('#w_usb'), w = $('#w_wifi');
  if (document.activeElement !== u) u.checked = !!st.usb; if (document.activeElement !== w) w.checked = !!st.wifi;
  u.disabled = w.disabled = !st.secure;
  $('#secbox').innerHTML = st.secure ? '<span class="tag ok">Auto switch enabled</span>'
    : `<p class="mut small">To turn these on from inside the app, start the bridge once, then enable the auto switch.</p><button class="btn ghost" id="gs">Enable auto switch (needs running bridge)</button>`;
  const g = $('#gs'); if (g) g.onclick = () => { const x = A.grantSecure(); toast(x === 'START_FIRST' ? 'Start the bridge first' : 'Enabling...'); };
  const nb = $('#notebox'); nb.style.display = st.note ? '' : 'none'; set('note', st.note || '');
}

// ---------- SETUP ----------
function stepCard(n, id, title, body) { return `<div class="card step"><div class="num" id="n${n}">${n}</div><div class="body"><b>${title}</b><div id="${id}">${body}</div></div></div>`; }
function setup() {
  v().innerHTML = `<p class="mut small" style="margin:4px 4px 0">Do this once. Only turning on Developer options is manual.</p>
  ${stepCard(1, 'b1', 'Developer options', `<p class="mut small">Settings > About phone > tap <b>Build number</b> 7 times.</p><button class="btn ghost" id="ab">Open About phone</button><button class="btn ghost" id="dv">Open Developer options</button><div id="vt"></div>`)}
  ${stepCard(2, 'b2', 'Wireless debugging', `<p class="mut small" id="t2"></p><button class="btn" id="w2">Turn on</button><button class="btn ghost" id="ow">Open Wireless debugging screen</button>`)}
  ${stepCard(3, 'b3', 'Pair this phone', `<p class="mut small">1. Tap <b>Pair now</b>.<br>2. In Wireless debugging tap <b>Pair device with pairing code</b>.<br>3. Pull down the notification, tap <b>Enter pairing code</b> and type the 6 digit code.</p><button class="btn" id="pn">Pair now</button><p class="small" id="pres"></p>`)}
  ${stepCard(4, 'b4', 'Start the bridge', `<p class="mut small" id="t4"></p><button class="btn" id="st">Start bridge</button>`)}`;
  $('#ab').onclick = () => A.openAbout(); $('#dv').onclick = () => A.openDev(); $('#ow').onclick = () => A.openWireless();
  $('#w2').onclick = () => { const r = A.setDebugging(true, true); if (r === 'OK') toast('Wireless debugging on'); else { toast('Opening settings...'); A.openWireless(); } };
  $('#pn').onclick = () => { A.pairNotify(); toast('Now open Pair device with pairing code, then use the notification'); setTimeout(() => A.openWireless(), 600); };
  $('#st').onclick = () => { A.start(); toast('Starting...'); };
}
function updSetup() {
  if (!$('#n1')) return;
  const done = (n, ok) => { $('#n' + n).className = 'num' + (ok ? ' done' : ''); $('#n' + n).textContent = ok ? '✓' : n; };
  done(1, st.devOptions); done(2, st.wifi); done(3, st.paired || st.running); done(4, st.running);
  $('#vt').innerHTML = st.vendorTip ? `<div class="card" style="margin:8px 0"><b>Needed on your phone</b><p class="mut small" style="margin:4px 0 0">${esc(st.vendorTip)}</p></div>` : '';
  set('t2', st.secure ? 'Auto switch is enabled: one tap turns it on.' : 'Turn it on in the system screen (the auto switch unlocks after the first start).');
  $('#w2').style.display = st.secure ? '' : 'none';
  const res = $('#pres'); res.textContent = (st.paired || st.running) ? 'Already paired. You can skip this step.' : ''; res.style.color = 'var(--ok)';
  set('t4', st.running ? 'The bridge is running.' : 'Wireless debugging must be ON. The app finds the port by itself.');
  $('#st').style.display = st.running ? 'none' : '';
}

// ---------- APPS ----------
function apps() {
  v().innerHTML = '<div class="card"><h3>ADD APP KEY</h3><p class="mut small">In your project tap its copy-key button, then tap Add from clipboard here. Or type the package name and paste the key fingerprint, then tap Add. The app is allowed from then on, no rebuild needed.</p><button class="btn" id="pc">Add from clipboard</button><input class="fld" id="pp" placeholder="Package name, e.g. com.sabir.gfx" autocapitalize="off" autocorrect="off" spellcheck="false"><input class="fld" id="pf" placeholder="Key fingerprint (SHA-256)" autocapitalize="off" autocorrect="off" spellcheck="false"><button class="btn ghost" id="pa">Add</button><div id="pl"></div></div>' +
    '<div class="card"><h3>ALLOWED APPS</h3><p class="mut small">Switch ON = allowed. An allowed app can run commands through Sabir Bridge, and if it uses the Shizuku API it gets access by itself when the bridge starts, with no permission box. Apps signed with the same key as Sabir Bridge, and the pinned owner apps, are always allowed.</p><input class="fld" id="aq" placeholder="Search apps" autocapitalize="off" autocorrect="off" spellcheck="false"><div id="al"><div class="spin"></div></div></div>';
  let all = [];
  const draw = () => {
    const q = ($('#aq').value || '').trim().toLowerCase();
    const l = all.filter(a => !q || a.name.toLowerCase().includes(q) || a.pkg.toLowerCase().includes(q));
    $('#al').innerHTML = l.length ? l.map(a => `<div class="row"><img alt="" loading="lazy" src="https://icon.fw/${encodeURIComponent(a.pkg)}"><div class="meta"><b>${esc(a.name)}</b><small>${esc(a.pkg)}${a.locked ? ' · fixed key, always allowed' : a.api ? ' · Shizuku API' : ''}</small></div><label class="sw"><input type="checkbox" data-p="${esc(a.pkg)}" data-u="${a.uid}" ${a.allowed ? 'checked' : ''}${a.locked ? ' disabled' : ''}><i></i></label></div>`).join('')
      : '<p class="mut">No apps found.</p>';
  };
  const reload = () => { all = J(A.apps()) || []; draw(); };
  const drawPins = () => {
    const l = J(A.pins()) || [];
    $('#pl').innerHTML = l.map(x => `<div class="row"><div class="meta"><b>${esc(x.pkg)}</b><small>${esc(x.fp.slice(0, 16))}...</small></div><button class="btn ghost" data-rm="${esc(x.pkg)}">Remove</button></div>`).join('');
  };
  setTimeout(() => { reload(); drawPins(); }, 40);
  $('#aq').oninput = draw;
  $('#pc').onclick = () => { const r = A.addFromClipboard(); toast(r === 'OK' ? 'Added' : r); drawPins(); reload(); };
  $('#pa').onclick = () => {
    const r = A.addPin($('#pp').value.trim(), $('#pf').value.trim());
    toast(r === 'OK' ? 'Added' : r);
    if (r === 'OK') { $('#pp').value = ''; $('#pf').value = ''; }
    drawPins(); reload();
  };
  $('#pl').onclick = e => { const b = e.target.closest('[data-rm]'); if (b) { A.removePin(b.dataset.rm); toast('Removed'); drawPins(); reload(); } };
  v().onchange = e => {
    const i = e.target;
    if (i.dataset && i.dataset.p) {
      const r = A.setApp(i.dataset.p, +i.dataset.u, i.checked);
      const it = all.find(a => a.pkg === i.dataset.p);
      if (it) it.allowed = i.checked;
      toast(r === 'OK' ? (i.checked ? 'Allowed' : 'Revoked') : r);
    }
  };
}

// ---------- ORIGINAL SHIZUKU ----------
function orig() {
  v().innerHTML = `<div class="card"><h3>ORIGINAL SHIZUKU</h3><p class="mut small">Run the original Shizuku app next to Sabir Bridge so apps like MT Manager keep working. Sabir Bridge starts it for you: no second pairing, no computer. Allow apps inside the original Shizuku app.</p><div id="ostat"></div></div>
  <button class="btn" id="os">Start original Shizuku</button><button class="btn red" id="ox" style="display:none">Stop original Shizuku</button>
  <button class="btn ghost" id="oo">Open original Shizuku app</button>
  <div class="card"><div class="row"><div class="meta"><b>Auto start</b><small>Start original Shizuku whenever Sabir Bridge starts</small></div><label class="sw"><input type="checkbox" id="oa"><i></i></label></div></div>
  <div class="card"><h3>LAST OUTPUT</h3><pre id="oout" class="mut small" style="white-space:pre-wrap;margin:0;font-family:monospace">-</pre></div>
  <div class="card"><h3>HOW TO USE</h3><p class="mut small">1. Install the original Shizuku and open it once.<br>2. Start Sabir Bridge on the Home tab.<br>3. Press Start original Shizuku here.<br>4. In the original Shizuku app allow MT Manager and other apps.</p></div>`;
  $('#os').onclick = () => { const r = A.origStart(); toast(r === 'BLOCKED' ? 'This copy was modified. Get the original from @sabir_owner' : r === 'START_BRIDGE' ? 'Start Sabir Bridge first' : r === 'RESTART_BRIDGE' ? 'Stop and start Sabir Bridge once (new update)' : 'Starting...'); };
  $('#ox').onclick = () => { const r = A.origStop(); toast(r === 'OK' ? 'Stopped' : r === 'START_BRIDGE' ? 'Start Sabir Bridge first' : r === 'RESTART_BRIDGE' ? 'Stop and start Sabir Bridge once (new update)' : r); };
  $('#oo').onclick = () => A.origOpen();
  $('#oa').onchange = e => { A.setAuto(e.target.checked); toast('Saved'); };
}
function updOrig() {
  const o = J(A.orig()); if (!o || !$('#ostat')) return;
  const tag = (ok, t) => `<span class="tag ${ok ? 'ok' : 'bad'}">${t}</span>`;
  $('#ostat').innerHTML = tag(o.installed, o.installed ? 'Installed v' + esc(o.version || '') : 'Not installed')
    + tag(o.bridge, o.bridge ? 'Sabir Bridge running' : 'Sabir Bridge stopped')
    + tag(o.running, o.running ? 'Original Shizuku running' : 'Original Shizuku stopped')
    + (o.bridge && !o.bridgeNamed ? '<span class="tag warn">Stop and start Sabir Bridge once</span>' : '');
  $('#os').style.display = o.running ? 'none' : ''; $('#ox').style.display = o.running ? '' : 'none';
  const oa = $('#oa'); if (document.activeElement !== oa) oa.checked = !!o.auto;
  set('oout', o.out || '-');
}

// ---------- MORE ----------
function more() {
  v().innerHTML = `<div class="card"><h3>CONTACT</h3><button class="btn" id="to">Message @sabir_owner</button><button class="btn ghost" id="tc">Join Telegram channel</button></div>
  <div class="card"><div class="row"><div class="meta"><b>Lite mode</b><small>Smoother on weak phones (no blur or animation)</small></div><label class="sw"><input type="checkbox" id="lt"><i></i></label></div></div>
  <div class="card"><h3>APP COMMANDS</h3>
  <div class="row"><div class="meta"><b>Auto-allow every app (risky)</b><small>OFF: an unknown app shows one Allow box. ON: any app can run commands and use the API without asking. Apps allowed this way appear in the Apps tab, where you can turn them OFF</small></div><label class="sw"><input type="checkbox" id="om"><i></i></label></div>
  <div class="row"><div class="meta"><b>Allow apps to run commands</b><small>Turn OFF to block BRIDGE_RUN for all apps at once</small></div><label class="sw"><input type="checkbox" id="re"><i></i></label></div>
  <button class="btn ghost" id="lg">Show last commands</button>
  <pre id="lgo" class="mut small" style="white-space:pre-wrap;word-break:break-all;margin:6px 0 0;font-family:monospace;display:none"></pre>
  <button class="btn ghost" id="lgc" style="display:none">Clear log</button></div>
  <div class="card"><h3>TOOLS</h3><button class="btn ghost" id="cp">Copy permission name</button></div>
  <div class="card"><h3>ABOUT</h3><p class="mut small">Sabir Bridge is a personal fork of Shizuku by RikkaApps (Apache-2.0 license). The name, icon, app id and permission names are different from the original.</p>
  <p class="mut small">Because of the new permission name, apps made for the original Shizuku do not appear here. Apps must be built with this fork's API.</p></div>`;
  $('#om').checked = !!A.openMode(); $('#om').onchange = e => { A.setOpenMode(e.target.checked); toast(e.target.checked ? 'Auto-allow ON' : 'Auto-allow OFF'); };
  $('#re').checked = !!A.runEnabled(); $('#re').onchange = e => { A.setRunEnabled(e.target.checked); toast('Saved'); };
  $('#lg').onclick = () => { const l = J(A.runLog()) || []; const o = $('#lgo'); o.style.display = ''; $('#lgc').style.display = '';
    o.textContent = l.length ? l.map(x => new Date(x.t).toLocaleTimeString() + '  ' + x.pkg + '\n  $ ' + x.cmd + '\n  -> ' + x.res).join('\n\n') : 'No commands yet.'; };
  $('#lgc').onclick = () => { A.clearRunLog(); $('#lgo').textContent = 'Cleared.'; };
  $('#lt').checked = LITE; $('#lt').onchange = e => { A.setLite(e.target.checked); toast('Saved. Reopen the app to apply'); };
  $('#to').onclick = () => A.openOwner(); $('#tc').onclick = () => A.openChannel(); $('#cp').onclick = () => { A.copy('com.sabir.bridge.permission.API_V23'); toast('Copied'); };
}

render();
})();
