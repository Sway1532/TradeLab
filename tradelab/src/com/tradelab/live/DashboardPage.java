package com.tradelab.live;

/** The dashboard: one self-contained page that polls /api/status every few seconds. */
final class DashboardPage {
    private DashboardPage() {}

    static final String HTML = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>TradeLab live</title>
<style>
  :root { --surface:#ffffff; --page:#f6f6f6; --text:#191919; --text2:#666666; --grid:#e7e7e7; --axis:#c2c2c2;
          --series:#257de0; --good:#006c10; --bad:#b3261e; --critical:#dc3c3d; --warn-bg:#fff4d6; --border:#e2e2e2; }
  @media (prefers-color-scheme: dark) {
    :root { --surface:#191919; --page:#101010; --text:#efefef; --text2:#9c9c9c; --grid:#303030; --axis:#474747;
            --series:#338ced; --good:#53c556; --bad:#ff8a80; --critical:#dc3c3d; --warn-bg:#3a3010; --border:#2c2c2c; }
  }
  * { box-sizing: border-box; }
  body { margin:0; background:var(--page); color:var(--text); font:14px/1.45 system-ui, -apple-system, "Segoe UI", sans-serif; }
  main { max-width:1080px; margin:0 auto; padding:20px 16px 48px; }
  header { display:flex; flex-wrap:wrap; align-items:center; gap:12px; margin-bottom:16px; }
  h1 { font-size:20px; margin:0; font-weight:650; }
  h2 { font-size:14px; margin:0 0 10px; font-weight:650; }
  .badge { padding:3px 10px; border-radius:999px; font-size:12px; font-weight:650; border:1px solid var(--border); background:var(--surface); }
  .badge.real { background:var(--critical); color:#ffffff; border-color:var(--critical); }
  .badge.bad { border-color:var(--critical); color:var(--bad); }
  .spacer { flex:1; }
  .muted { color:var(--text2); }
  button { font:inherit; padding:8px 14px; border-radius:8px; border:1px solid var(--border); background:var(--surface); color:var(--text); cursor:pointer; }
  button.danger { background:var(--critical); border-color:var(--critical); color:#ffffff; font-weight:650; }
  button:focus-visible { outline:2px solid var(--series); outline-offset:2px; }
  .tiles { display:grid; grid-template-columns:repeat(auto-fit, minmax(190px, 1fr)); gap:12px; margin-bottom:12px; }
  .card { background:var(--surface); border:1px solid var(--border); border-radius:12px; padding:14px 16px; }
  .tile .label { color:var(--text2); font-size:12px; }
  .tile .value { font-size:26px; font-weight:650; margin-top:2px; }
  .tile .sub { color:var(--text2); font-size:12px; margin-top:2px; }
  .up { color:var(--good); } .down { color:var(--bad); }
  .banner { background:var(--warn-bg); border:1px solid var(--border); border-radius:12px; padding:10px 14px; margin-bottom:12px; display:none; }
  .chartwrap { position:relative; }
  svg { display:block; width:100%; height:240px; }
  .tip { position:absolute; pointer-events:none; background:var(--surface); border:1px solid var(--border); border-radius:8px;
         padding:6px 10px; font-size:12px; box-shadow:0 2px 8px rgba(0,0,0,.15); display:none; white-space:nowrap; }
  .tip b { font-size:14px; }
  table { width:100%; border-collapse:collapse; }
  th { text-align:left; color:var(--text2); font-weight:500; font-size:12px; padding:6px 8px; border-bottom:1px solid var(--axis); }
  td { padding:8px; border-bottom:1px solid var(--grid); vertical-align:top; }
  td.num, th.num { text-align:right; font-variant-numeric:tabular-nums; }
  .events { max-height:320px; overflow:auto; }
  .ev { display:grid; grid-template-columns:150px 60px 1fr; gap:8px; padding:5px 0; border-bottom:1px solid var(--grid); font-size:13px; }
  .ev .lvl { font-weight:650; }
  .ev.ALERT .lvl { color:var(--bad); }
  .stack { display:grid; gap:12px; }
  @media (max-width:640px) { .ev { grid-template-columns:1fr; gap:0; } }
</style>
</head>
<body>
<main>
  <header>
    <h1>TradeLab live</h1>
    <span id="mode" class="badge">connecting</span>
    <span id="status" class="badge">connecting</span>
    <span class="spacer"></span>
    <span id="updated" class="muted"></span>
    <button id="kill" class="danger">Kill switch: close everything</button>
    <button id="resume" style="display:none">Resume trading</button>
  </header>
  <div id="banner" class="banner"></div>
  <section class="tiles">
    <div class="card tile"><div class="label">Account equity</div><div class="value" id="equity">-</div><div class="sub" id="equitySub"></div></div>
    <div class="card tile"><div class="label">Today's profit or loss</div><div class="value" id="pnl">-</div><div class="sub" id="pnlSub"></div></div>
    <div class="card tile"><div class="label">Budget TradeLab may use</div><div class="value" id="budget">-</div><div class="sub" id="budgetSub"></div></div>
    <div class="card tile"><div class="label">Strategy</div><div class="value" id="strategy" style="font-size:18px">-</div><div class="sub" id="strategySub"></div></div>
  </section>
  <div class="stack">
    <section class="card">
      <h2>Account equity over time</h2>
      <div class="chartwrap"><svg id="chart" role="img" aria-label="Line chart of account equity over time"></svg><div id="tip" class="tip"></div></div>
      <div class="muted" id="chartNote" style="font-size:12px"></div>
    </section>
    <section class="card">
      <h2>Symbols</h2>
      <table><thead><tr><th>Symbol</th><th class="num">Last close</th><th>Last bar</th><th class="num">Position</th><th>State</th></tr></thead>
      <tbody id="rows"></tbody></table>
    </section>
    <section class="card">
      <h2>Recent events</h2>
      <div id="events" class="events"></div>
    </section>
  </div>
</main>
<script>
(function () {
  var $ = function (id) { return document.getElementById(id); };
  var money = function (v) { return (v === null || v === undefined || isNaN(v)) ? '-' : v.toLocaleString(undefined, {style:'currency', currency:'USD'}); };
  var when = function (ms) { return ms ? new Date(ms).toLocaleString() : '-'; };
  var NS = 'http://www.w3.org/2000/svg';
  var points = [], geom = null;

  function el(tag, attrs, text) {
    var e = document.createElementNS(NS, tag);
    for (var k in attrs) e.setAttribute(k, attrs[k]);
    if (text !== undefined) e.textContent = text;
    return e;
  }

  function draw() {
    var svg = $('chart');
    while (svg.firstChild) svg.removeChild(svg.firstChild);
    var W = svg.clientWidth || 800, H = 240, L = 72, R = 12, T = 10, B = 26;
    svg.setAttribute('viewBox', '0 0 ' + W + ' ' + H);
    if (points.length < 2) {
      svg.appendChild(el('text', {x: W / 2, y: H / 2, 'text-anchor': 'middle', fill: 'var(--text2)', 'font-size': 13}, 'The line appears after a few minutes of running.'));
      geom = null; $('chartNote').textContent = ''; return;
    }
    var xs = points.map(function (p) { return p[0]; }), ys = points.map(function (p) { return p[1]; });
    var x0 = xs[0], x1 = xs[xs.length - 1], lo = Math.min.apply(null, ys), hi = Math.max.apply(null, ys);
    if (hi - lo < 1) { hi += 1; lo -= 1; }
    var pad = (hi - lo) * 0.08; lo -= pad; hi += pad;
    var X = function (t) { return L + (t - x0) / Math.max(1, x1 - x0) * (W - L - R); };
    var Y = function (v) { return T + (hi - v) / (hi - lo) * (H - T - B); };
    for (var i = 0; i <= 3; i++) {
      var v = lo + (hi - lo) * i / 3, y = Y(v);
      svg.appendChild(el('line', {x1: L, x2: W - R, y1: y, y2: y, stroke: 'var(--grid)', 'stroke-width': 1}));
      svg.appendChild(el('text', {x: L - 8, y: y + 4, 'text-anchor': 'end', fill: 'var(--text2)', 'font-size': 11}, money(v)));
    }
    svg.appendChild(el('line', {x1: L, x2: W - R, y1: H - B, y2: H - B, stroke: 'var(--axis)', 'stroke-width': 1}));
    svg.appendChild(el('text', {x: L, y: H - 8, fill: 'var(--text2)', 'font-size': 11}, when(x0)));
    svg.appendChild(el('text', {x: W - R, y: H - 8, 'text-anchor': 'end', fill: 'var(--text2)', 'font-size': 11}, when(x1)));
    var d = points.map(function (p, i) { return (i ? 'L' : 'M') + X(p[0]).toFixed(1) + ' ' + Y(p[1]).toFixed(1); }).join(' ');
    svg.appendChild(el('path', {d: d, fill: 'none', stroke: 'var(--series)', 'stroke-width': 2, 'stroke-linejoin': 'round', 'stroke-linecap': 'round'}));
    svg.appendChild(el('line', {id: 'cross', x1: 0, x2: 0, y1: T, y2: H - B, stroke: 'var(--axis)', 'stroke-width': 1, visibility: 'hidden'}));
    svg.appendChild(el('circle', {id: 'dot', r: 4, fill: 'var(--series)', stroke: 'var(--surface)', 'stroke-width': 2, visibility: 'hidden'}));
    geom = {X: X, Y: Y, W: W};
    $('chartNote').textContent = 'From ' + money(ys[0]) + ' to ' + money(ys[ys.length - 1]) + ' over ' + points.length + ' readings. Hover for values.';
  }

  function hover(evt) {
    if (!geom) return;
    var rect = $('chart').getBoundingClientRect(), px = (evt.clientX - rect.left) * geom.W / rect.width, best = 0, bd = Infinity;
    for (var i = 0; i < points.length; i++) { var dd = Math.abs(geom.X(points[i][0]) - px); if (dd < bd) { bd = dd; best = i; } }
    var p = points[best], cx = geom.X(p[0]), cy = geom.Y(p[1]);
    var cross = document.getElementById('cross'), dot = document.getElementById('dot'), tip = $('tip');
    cross.setAttribute('x1', cx); cross.setAttribute('x2', cx); cross.setAttribute('visibility', 'visible');
    dot.setAttribute('cx', cx); dot.setAttribute('cy', cy); dot.setAttribute('visibility', 'visible');
    while (tip.firstChild) tip.removeChild(tip.firstChild);
    var b = document.createElement('b'); b.textContent = money(p[1]);
    var t = document.createElement('div'); t.className = 'muted'; t.textContent = when(p[0]);
    tip.appendChild(b); tip.appendChild(t);
    tip.style.display = 'block';
    var left = cx * rect.width / geom.W + 12;
    if (left + 170 > rect.width) left -= 190;
    tip.style.left = left + 'px'; tip.style.top = '8px';
  }
  function leave() {
    $('tip').style.display = 'none';
    var c = document.getElementById('cross'), d = document.getElementById('dot');
    if (c) c.setAttribute('visibility', 'hidden');
    if (d) d.setAttribute('visibility', 'hidden');
  }
  $('chart').addEventListener('pointermove', hover);
  $('chart').addEventListener('pointerleave', leave);
  window.addEventListener('resize', draw);

  function cell(tr, text, cls) { var td = document.createElement('td'); td.textContent = text; if (cls) td.className = cls; tr.appendChild(td); return td; }

  function render(s) {
    var mode = $('mode'); mode.textContent = s.mode; mode.className = 'badge' + (s.mode === 'REAL MONEY' ? ' real' : '');
    var st = $('status'); st.textContent = s.status; st.className = 'badge' + (s.ok ? '' : ' bad');
    $('updated').textContent = 'Updated ' + new Date(s.time).toLocaleTimeString();
    $('kill').style.display = s.killed ? 'none' : ''; $('resume').style.display = s.killed ? '' : 'none';
    var banner = $('banner');
    if (s.lastError) { banner.style.display = 'block'; banner.textContent = 'Last error: ' + s.lastError; } else banner.style.display = 'none';
    $('equity').textContent = money(s.equity);
    $('equitySub').textContent = 'Start of day ' + money(s.dayStartEquity);
    var pnl = s.equity - s.dayStartEquity, p = $('pnl');
    p.textContent = isNaN(pnl) ? '-' : (pnl >= 0 ? '+' : '') + money(pnl);
    p.className = 'value ' + (pnl > 0 ? 'up' : pnl < 0 ? 'down' : '');
    $('pnlSub').textContent = s.maxDailyLoss > 0 ? 'Stops for the day at -' + money(s.maxDailyLoss) : 'No daily loss limit set';
    $('budget').textContent = money(s.budget);
    $('budgetSub').textContent = s.maxOrderValue > 0 ? 'Largest single order ' + money(s.maxOrderValue) : 'No order size cap';
    $('strategy').textContent = s.strategy; $('strategySub').textContent = s.timeframe + ' bars';
    var rows = $('rows'); while (rows.firstChild) rows.removeChild(rows.firstChild);
    (s.symbols || []).forEach(function (r) {
      var tr = document.createElement('tr');
      cell(tr, r.symbol);
      cell(tr, r.close === null ? '-' : r.close.toFixed(2), 'num');
      cell(tr, when(r.lastBar));
      cell(tr, String(r.position), 'num');
      var td = cell(tr, r.state);
      if (r.note) { var n = document.createElement('div'); n.className = r.halted ? 'down' : 'muted'; n.textContent = r.note; td.appendChild(n); }
      rows.appendChild(tr);
    });
    var ev = $('events'); while (ev.firstChild) ev.removeChild(ev.firstChild);
    (s.events || []).forEach(function (e) {
      var d = document.createElement('div'); d.className = 'ev ' + e.level;
      var a = document.createElement('span'); a.className = 'muted'; a.textContent = when(e.time);
      var b = document.createElement('span'); b.className = 'lvl'; b.textContent = e.level === 'ALERT' ? 'Alert' : 'Info';
      var c = document.createElement('span'); c.textContent = e.text;
      d.appendChild(a); d.appendChild(b); d.appendChild(c); ev.appendChild(d);
    });
    points = s.equityHistory || []; draw();
  }

  function refresh() {
    fetch('/api/status', {cache: 'no-store'}).then(function (r) { return r.json(); }).then(render).catch(function () {
      var st = $('status'); st.textContent = 'Runner not responding'; st.className = 'badge bad';
    });
  }
  function post(name) { fetch('/api/' + name, {method: 'POST', headers: {'X-TradeLab': '1'}}).then(refresh); }
  $('kill').addEventListener('click', function () {
    if (confirm('Cancel all TradeLab orders, close all its positions and stop trading?')) post('kill');
  });
  $('resume').addEventListener('click', function () { post('resume'); });
  refresh(); setInterval(refresh, 3000);
})();
</script>
</body>
</html>
""";
}
