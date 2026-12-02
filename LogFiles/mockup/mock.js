/* MOCK ONLY: fake data and behaviour. In Mendix each handler below is a widget setting, nanoflow or microflow;
   the name in the comment is the planned Mendix document (see README.md). */
(() => {
  'use strict';
  const $ = (s) => document.querySelector(s);
  const $$ = (s) => Array.from(document.querySelectorAll(s));
  const LEVELS = ['Trace', 'Debug', 'Info', 'Warning', 'Error', 'Critical'];
  const now = new Date();
  const MIN = 60e3, HOUR = 60 * MIN, DAY = 24 * HOUR;
  const fmt = new Intl.NumberFormat('en-GB');
  const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));

  // ---- fake log data (deterministic) ---------------------------------------------------------
  let seed = 20261202;
  const rnd = () => { seed = (seed + 0x6D2B79F5) | 0; let t = Math.imul(seed ^ (seed >>> 15), 1 | seed); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
  const pick = (a) => a[Math.floor(rnd() * a.length)];
  const hex = (n) => Array.from({ length: n }, () => '0123456789abcdef'[Math.floor(rnd() * 16)]).join('');
  const int = (a, b) => a + Math.floor(rnd() * (b - a));
  const users = ['j.doe', 'a.martin', 'k.smith', 'm.rossi', 'l.bauer', 'p.novak', 's.lind'];
  const pods = ['app-uat-0', 'app-uat-1'];

  const STACK_SAML = `com.mendix.saml.SAMLException: Assertion is no longer valid
\tat saml20.implementation.AssertionValidator.checkConditions(AssertionValidator.java:212)
\tat saml20.implementation.AssertionValidator.validate(AssertionValidator.java:88)
\tat saml20.implementation.SAMLRequestHandler.processResponse(SAMLRequestHandler.java:341)
\tat saml20.implementation.SAMLRequestHandler.processRequest(SAMLRequestHandler.java:122)
\tat com.mendix.externalinterface.connector.RequestHandler.processRequest(RequestHandler.java:42)
\tat org.eclipse.jetty.server.handler.HandlerWrapper.handle(HandlerWrapper.java:122)`;
  const STACK_NPE = `com.mendix.modules.microflowengine.MicroflowException: An error has occurred while executing microflow 'Orders.ACT_Order_Submit'
\tat Orders.ACT_Order_Submit (JavaAction : 'Validate address')
Caused by: java.lang.NullPointerException: Cannot invoke "String.trim()" because "value" is null
\tat orders.actions.ValidateAddress.executeAction(ValidateAddress.java:47)
\tat orders.actions.ValidateAddress.executeAction(ValidateAddress.java:1)
\tat com.mendix.systemwideinterfaces.core.UserAction.execute(UserAction.java:46)`;
  const STACK_OOM = `java.lang.OutOfMemoryError: Java heap space
\tat java.base/java.util.Arrays.copyOf(Arrays.java:3541)
\tat com.mendix.datastorage.internal.ResultSetReader.readAll(ResultSetReader.java:96)`;

  const T = [
    [6, 'SAML_SSO', 0, () => `Incoming SAML response for request _${hex(32)} (binding HTTP-POST, ${int(5, 9)}.${int(0, 9)} kB)`],
    [5, 'SAML_SSO', 1, () => `Signature on assertion _${hex(32)} validated with certificate CN=idp.example.org`],
    [3, 'SAML_SSO', 1, () => `Attributes in assertion: email, samaccountname, firstname, lastname, groups`],
    [6, 'SAML_SSO', 2, () => `User ${pick(users)} signed in through identity provider 'corporate-idp'`],
    [0.6, 'SAML_SSO', 4, () => `Assertion rejected for request _${hex(32)}: NotOnOrAfter ${new Date(now - int(1, 600) * MIN).toISOString()} is in the past (allowed clock skew 0 s)`, STACK_SAML],
    [0.8, 'SAML_SSO', 3, () => `No account found for samaccountname '${pick(users)}', a new account will be created`],
    [3, 'UserCommons', 0, () => `Entering ProvisionUser for '${pick(users)}'`],
    [3, 'UserCommons', 1, () => `Claim 'groups' = 'APP_USERS, APP_EDITORS'`],
    [2, 'UserCommons', 1, () => `Mapped 4 of 5 claims for '${pick(users)}'; not mapped: department`],
    [4, 'SSO_Provisioning', 2, () => `Login ${pick(users)}: OK, role ReadWrite, groups APP_USERS`],
    [0.7, 'SSO_Provisioning', 3, () => `Login ${pick(users)}: refused, no matching group in claim 'groups' ('APP_USERS, APP_EDITORS')`],
    [8, 'REST Consume', 2, () => `GET https://api.example.org/v2/documents/${int(1000, 99999)} -> 200 (${int(40, 900)} ms)`],
    [0.8, 'REST Consume', 3, () => `POST https://api.example.org/v2/folders -> 504 Gateway Timeout after 30000 ms`],
    [1, 'ConnectionBus_Queries', 3, () => `Query took ${int(1500, 9000)} ms: SELECT "orders$order"."id", "orders$order"."status" FROM "orders$order" WHERE "orders$order"."status" = 'Open'`],
    [10, 'Jetty', 1, () => `GET /xas/ handled in ${int(3, 180)} ms`],
    [2, 'WebUI', 2, () => `Session of ${pick(users)} expired after 10 minutes without activity`],
    [2, 'Scheduler', 2, () => `Scheduled event 'Orders.SE_SyncStatus' finished in ${int(200, 4000)} ms`],
    [0.5, 'MicroflowEngine', 4, () => `An error has occurred while executing microflow 'Orders.ACT_Order_Submit'`, STACK_NPE],
    [0.04, 'Core', 5, () => `Out of memory: Java heap space`, STACK_OOM],
    [0.04, 'Core', 2, () => `Mendix Runtime successfully started, the application is now available.`],
  ];
  const totalW = T.reduce((s, t) => s + t[0], 0);
  const pickT = () => { let r = rnd() * totalW; for (const t of T) { r -= t[0]; if (r <= 0) return t; } return T[0]; };
  const make = (time, t) => ({ time, node: t[1], sev: t[2], msg: t[3](), stack: t[4] || '', pod: pick(pods) });

  const LINES = [];
  for (let i = 0; i < 40000; i++) LINES.push(make(new Date(now - 14 * DAY * rnd()), pickT()));
  // a burst of SSO errors in the last hour, so the default view has something to find
  for (let i = 0; i < 9; i++) LINES.push(make(new Date(now - int(2, 55) * MIN - int(0, 59000)), T[4]));
  LINES.sort((a, b) => b.time - a.time);
  const NODES = [...new Set(LINES.map((l) => l.node))].sort();
  $('#nodeList').innerHTML = NODES.map((n) => `<option value="${esc(n)}">`).join('');

  // ---- formatting --------------------------------------------------------------------------
  const pad = (n, l = 2) => String(n).padStart(l, '0');
  const sameDay = (a, b) => a.toDateString() === b.toDateString();
  const hms = (d) => `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`;
  const dayShort = (d) => d.toLocaleDateString('en-GB', { day: '2-digit', month: 'short' });
  const dayLong = (d) => d.toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
  const iso = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
  const localInput = (d) => `${iso(d)}T${hms(d)}`;
  const fileLine = (l) => `${iso(l.time)} ${hms(l.time)}.${pad(l.time.getMilliseconds(), 3)} ${LEVELS[l.sev].toUpperCase().padEnd(8)} ${l.node.padEnd(22)} [${l.pod}] ${l.msg}${l.stack ? '\n' + l.stack.split('\n').map((s) => '    ' + s.trim()).join('\n') : ''}`;
  const mb = (bytes) => bytes >= 1e9 ? (bytes / 1e9).toFixed(1) + ' GB' : (bytes / 1e6).toFixed(1) + ' MB';
  const startOfDay = (d) => new Date(d.getFullYear(), d.getMonth(), d.getDate());

  // ---- tabs (Tab container) ----------------------------------------------------------------
  $$('.lf-tabs .nav-tabs a').forEach((a) => a.addEventListener('click', (e) => {
    e.preventDefault();
    $$('.lf-tabs .nav-tabs li').forEach((li) => li.classList.toggle('active', li === a.parentElement));
    $$('.lf-tabs .tab-pane').forEach((p) => p.classList.toggle('active', p.id === 'tab-' + a.dataset.tab));
  }));

  // ---- search (SearchFilter data view + Data grid 2 on LogLine) ----------------------------
  const RANGES = { '15m': 15 * MIN, '1h': HOUR, '24h': DAY, '7d': 7 * DAY, '14d': 14 * DAY };
  const PAGE = 50;
  let shown = PAGE, results = [];

  // NAN_SearchFilter_ApplyRange: Range -> From/To
  function applyRange(key) {
    $('#to').value = localInput(now);
    $('#from').value = localInput(new Date(now - RANGES[key]));
  }
  $$('#range input').forEach((r) => r.addEventListener('change', () => { applyRange(r.value); shown = PAGE; search(); }));
  ['#from', '#to'].forEach((s) => $(s).addEventListener('change', () => { $$('#range input').forEach((r) => (r.checked = false)); shown = PAGE; search(); }));
  $$('#minLevel input').forEach((r) => r.addEventListener('change', () => { shown = PAGE; search(); }));
  let timer;
  ['#qMessage', '#qNode'].forEach((s) => $(s).addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(() => { shown = PAGE; search(); }, 250); }));

  // XPath [Timestamp >= From][Timestamp <= To][Severity >= MinSeverity] + grid text filters (contains)
  function search() {
    const from = new Date($('#from').value), to = new Date($('#to').value);
    const minSev = +document.querySelector('#minLevel input:checked').value;
    const q = $('#qMessage').value.trim().toLowerCase(), n = $('#qNode').value.trim().toLowerCase();
    results = LINES.filter((l) => l.time >= from && l.time <= to && l.sev >= minSev
      && (!q || l.msg.toLowerCase().includes(q) || l.stack.toLowerCase().includes(q))
      && (!n || l.node.toLowerCase().includes(n)));
    render();
  }

  function render() {
    const body = $('#gridBody');
    body.querySelectorAll('.tr.lf-row, .lf-empty').forEach((r) => r.remove());
    const page = results.slice(0, shown);
    if (!page.length) body.insertAdjacentHTML('beforeend', '<div class="lf-empty">No log lines in this time window. Widen the time or lower the level.</div>');
    body.insertAdjacentHTML('beforeend', page.map((l, i) => {
      const lvl = LEVELS[l.sev].toLowerCase();
      const rowCls = l.sev >= 4 ? ' lf-row--error' : l.sev === 3 ? ' lf-row--warning' : '';
      const date = sameDay(l.time, now) ? '' : `<span class="lf-time-date">${dayShort(l.time)}</span>`;
      return `<div class="tr lf-row${rowCls}" role="row" tabindex="0" data-i="${i}">
        <div class="td"><span class="lf-time">${date}${hms(l.time)}.${pad(l.time.getMilliseconds(), 3)}</span></div>
        <div class="td"><span class="lf-level lf-level--${lvl}">${LEVELS[l.sev]}</span></div>
        <div class="td"><span class="lf-node" title="${esc(l.node)}">${esc(l.node)}</span></div>
        <div class="td"><span class="lf-msg">${esc(l.msg)}</span></div></div>`;
    }).join(''));
    const more = results.length > shown;
    $('#loadMore').hidden = !more;
    // Load-more paging: no total count query (a count over millions of rows is the slow part)
    $('#pagingStatus').textContent = page.length ? `Showing ${fmt.format(page.length)} lines, newest first${more ? '' : ' · end of results'}` : '';
  }
  $('#loadMore').addEventListener('click', () => { shown += PAGE; render(); });

  // row click -> pop-up LogLine_Detail
  function openDetail(l) {
    $('#dTime').textContent = `${iso(l.time)} ${hms(l.time)}.${pad(l.time.getMilliseconds(), 3)}`;
    $('#dLevel').innerHTML = `<span class="lf-level lf-level--${LEVELS[l.sev].toLowerCase()}">${LEVELS[l.sev]}</span>`;
    $('#dNode').textContent = l.node;
    $('#dPod').textContent = l.pod;
    $('#dMessage').textContent = l.msg;
    $('#dStack').textContent = l.stack;
    $('#dStackWrap').hidden = !l.stack;
    openModal('#detailBackdrop');
  }
  $('#gridBody').addEventListener('click', (e) => { const r = e.target.closest('.lf-row'); if (r) openDetail(results[+r.dataset.i]); });
  $('#gridBody').addEventListener('keydown', (e) => { const r = e.target.closest('.lf-row'); if (r && e.key === 'Enter') openDetail(results[+r.dataset.i]); });

  // ---- pop-ups ------------------------------------------------------------------------------
  let lastFocus;
  function openModal(sel) { lastFocus = document.activeElement; $(sel).hidden = false; $(sel).querySelector('[data-close], .btn')?.focus(); }
  function closeModals() { $$('.mock-modal-backdrop').forEach((m) => (m.hidden = true)); lastFocus?.focus(); }
  $$('[data-close]').forEach((b) => b.addEventListener('click', closeModals));
  $$('.mock-modal-backdrop').forEach((m) => m.addEventListener('click', (e) => { if (e.target === m) closeModals(); }));
  document.addEventListener('keydown', (e) => { if (e.key === 'Escape') closeModals(); });

  // ---- day files (Data grid 2 on LogDay) ----------------------------------------------------
  const SCALE = 230; // the mock holds a sample; real days have a few hundred times more lines
  const DAYS = [];
  for (let d = 0; d <= 14; d++) {
    const start = startOfDay(new Date(now - d * DAY)), end = new Date(+start + DAY);
    const lines = LINES.filter((l) => l.time >= start && l.time < end);
    const count = lines.length * SCALE + int(0, SCALE);
    DAYS.push({ day: start, lines, count, errors: lines.filter((l) => l.sev >= 4).length * SCALE, warnings: lines.filter((l) => l.sev === 3).length * SCALE, bytes: count * 168, live: d === 0, built: d !== 0 });
  }
  function renderDays() {
    const body = $('#daysBody');
    body.querySelectorAll('.tr.lf-dayrow').forEach((r) => r.remove());
    body.insertAdjacentHTML('beforeend', DAYS.map((d, i) => `<div class="tr lf-dayrow" role="row">
      <div class="td"><span class="lf-day">${dayLong(d.day)}</span>${d.live ? '<span class="lf-day-live">Live</span>' : ''}</div>
      <div class="td lf-num">${fmt.format(d.count)}</div>
      <div class="td lf-num">${fmt.format(d.errors)}</div>
      <div class="td lf-num">${fmt.format(d.warnings)}</div>
      <div class="td lf-num">${d.built ? mb(d.bytes) : '<span class="lf-muted">–</span>'}</div>
      <div class="td">${d.built
        ? `<button class="btn btn-default" type="button" data-dl="${i}">Download</button>`
        : `<button class="btn btn-default" type="button" data-build="${i}">${d.building ? 'Building…' : 'Build file'}</button>`}</div></div>`).join(''));
  }
  $('#daysBody').addEventListener('click', (e) => {
    const dl = e.target.closest('[data-dl]'), bd = e.target.closest('[data-build]');
    if (dl) download(DAYS[+dl.dataset.dl]);
    if (bd) { // ACT_LogDay_BuildNow
      const d = DAYS[+bd.dataset.build]; if (d.building) return;
      d.building = true; renderDays();
      setTimeout(() => { d.building = false; d.built = true; renderDays(); }, 1200);
    }
  });
  // Download button = Mendix "Download file" on the LogDay FileDocument
  function download(d) {
    const text = ['# MOCK SAMPLE: the real file holds every line of the day (' + fmt.format(d.count) + ' lines).', ...[...d.lines].reverse().map(fileLine)].join('\n') + '\n';
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([text], { type: 'text/plain' }));
    a.download = `app-log-${iso(d.day)}.txt`;
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
  }

  // ---- header stats -------------------------------------------------------------------------
  let lastCleanup = { at: new Date(startOfDay(now).getTime() + HOUR + 12e3), lines: 1102334, files: 1 };
  function renderStats() {
    $('#statToday').textContent = fmt.format(DAYS[0].count);
    $('#statErrors').textContent = fmt.format(DAYS[0].errors);
    $('#statStored').textContent = (DAYS.reduce((s, d) => s + d.count, 0) / 1e6).toFixed(1) + ' M lines';
    $('#statCleanup').textContent = `Today ${hms(lastCleanup.at).slice(0, 5)}`;
    $('#cleanupLast').textContent = `Today ${hms(lastCleanup.at).slice(0, 5)} · ${lastCleanup.lines ? `${fmt.format(lastCleanup.lines)} lines and ${lastCleanup.files} day file removed` : 'nothing to remove'}`;
    const cutTomorrow = startOfDay(new Date(now - 13 * DAY));
    $('#cleanupNext').textContent = `Everything before ${dayLong(cutTomorrow)} (tonight 01:00)`;
  }

  // ---- settings -----------------------------------------------------------------------------
  const sw = $('#captureSwitch .widget-switch-btn-wrapper');
  function toggleCapture() {
    const on = !sw.classList.contains('checked');
    sw.classList.toggle('checked', on); sw.setAttribute('aria-checked', on);
  }
  sw.addEventListener('click', toggleCapture);
  sw.addEventListener('keydown', (e) => { if (e.key === ' ' || e.key === 'Enter') { e.preventDefault(); toggleCapture(); } });
  $('#saveCapture').addEventListener('click', () => { // ACT_Settings_Save
    const on = sw.classList.contains('checked');
    const st = $('#captureStatus');
    st.className = 'lf-status' + (on ? ' lf-status--on' : '');
    st.textContent = on ? 'Capturing' : 'Paused';
    const n = parseInt($('#maxLines').value.replace(/\D/g, ''), 10);
    if (n) $('#maxLines').value = fmt.format(n);
    $('#savedNote').classList.add('lf-saved--show');
    setTimeout(() => $('#savedNote').classList.remove('lf-saved--show'), 2500);
  });

  const LEVELS_SET = [
    { node: '*', level: 'Info', until: null, fixed: true },
    { node: 'SAML_SSO', level: 'Trace', until: new Date(+now + 95 * MIN) },
    { node: 'UserCommons', level: 'Debug', until: new Date(+now + 95 * MIN) },
  ];
  const needsUntil = (lvl) => lvl === 'Trace' || lvl === 'Debug';
  const untilText = (u) => {
    if (!u) return '<span class="lf-muted">stays</span>';
    const m = Math.round((u - now) / MIN), soon = m < 30;
    return `<span><span class="${soon ? 'lf-until--soon' : ''}">${hms(u).slice(0, 5)}</span> <span class="lf-muted">(in ${[m >= 60 ? Math.floor(m / 60) + ' h' : '', m % 60 ? (m % 60) + ' min' : ''].filter(Boolean).join(' ')})</span></span>`;
  };
  function renderLevels() {
    const body = $('#levelsBody');
    body.querySelectorAll('.tr.lf-levelrow').forEach((r) => r.remove());
    body.insertAdjacentHTML('beforeend', LEVELS_SET.map((r, i) => `<div class="tr lf-levelrow" role="row">
      <div class="td"><span class="lf-mono">${r.fixed ? '* <span class="lf-muted">(all other nodes)</span>' : esc(r.node)}</span></div>
      <div class="td"><select class="form-control" data-lvl="${i}" aria-label="Level for ${esc(r.node)}">${LEVELS.slice(0, 5).map((l) => `<option${l === r.level ? ' selected' : ''}>${l}</option>`).join('')}</select></div>
      <div class="td">${untilText(r.until)}</div>
      <div class="td">${r.fixed ? '' : `<button class="lf-icon-btn" type="button" data-del="${i}" aria-label="Remove ${esc(r.node)}">×</button>`}</div></div>`).join(''));
  }
  $('#levelsBody').addEventListener('change', (e) => { // OCH_NodeLevel_Level: Debug/Trace always get an end time
    const s = e.target.closest('[data-lvl]'); if (!s) return;
    const r = LEVELS_SET[+s.dataset.lvl]; r.level = s.value;
    r.until = needsUntil(r.level) ? (r.until || new Date(+now + 2 * HOUR)) : null;
    renderLevels();
  });
  $('#levelsBody').addEventListener('click', (e) => { const b = e.target.closest('[data-del]'); if (b) { LEVELS_SET.splice(+b.dataset.del, 1); renderLevels(); } });
  $('#newLevel').addEventListener('change', () => { $('#newFor').disabled = !needsUntil($('#newLevel').value); });
  $('#addLevel').addEventListener('click', () => { // ACT_NodeLevel_Add
    const node = $('#newNode').value.trim();
    if (!node) { $('#newNode').focus(); return; }
    const lvl = $('#newLevel').value;
    const row = { node, level: lvl, until: needsUntil(lvl) ? new Date(+now + +$('#newFor').value * HOUR) : null };
    const at = LEVELS_SET.findIndex((r) => r.node.toLowerCase() === node.toLowerCase());
    if (at >= 0) LEVELS_SET[at] = { ...LEVELS_SET[at], ...row }; else LEVELS_SET.push(row);
    $('#newNode').value = '';
    renderLevels();
  });

  // ACT_Cleanup_RunNow (with Mendix confirmation)
  $('#cleanupNow').addEventListener('click', () => {
    $('#confirmText').textContent = `Deletes all log lines and day files from before ${dayLong(startOfDay(new Date(now - 14 * DAY)))}. This cannot be undone.`;
    openModal('#confirmBackdrop');
  });
  $('#confirmYes').addEventListener('click', () => {
    closeModals();
    lastCleanup = { at: new Date(), lines: 0, files: 0 };
    renderStats();
  });

  // ---- start --------------------------------------------------------------------------------
  applyRange('1h');
  search();
  renderDays();
  renderStats();
  renderLevels();
})();
