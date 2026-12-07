/**
 * TradeSphere Web Terminal Application Controller
 */
const state = {
  token: localStorage.getItem('ts_token') || '',
  username: localStorage.getItem('ts_user') || '',
  selectedSymbol: 'TCS',
  marketFilter: 'all',
  searchQuery: '',
  orderSide: 'BUY',
  orderType: 'MARKET',
  authMode: 'login',
  stocks: [],
  watchlist: [],
  portfolio: null,
  orders: [],
  alerts: [],
  history: [],
  leaderboard: [],
  notifiedAlerts: new Set(),
};

const $ = (id) => document.getElementById(id);
const fmtINR = (n) => `₹${Number(n || 0).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;

const chart = new window.TradeSpherePriceChart($('price-chart'), $('ohlc-readout'));

function toast(msg, kind = 'ok') {
  const el = document.createElement('div');
  el.className = `toast ${kind}`;
  el.textContent = msg;
  $('toast-stack').prepend(el);
  setTimeout(() => el.remove(), 4200);
}

async function api(path, opts = {}) {
  const headers = { 'Content-Type': 'application/json', ...(opts.headers || {}) };
  if (state.token) headers['X-Auth-Token'] = state.token;
  const res = await fetch(path, { ...opts, headers });
  const data = await res.json();
  if (res.status === 401 && state.token) {
    signOut(false);
  }
  return { status: res.status, data };
}

function updateAuthUI() {
  const loggedIn = Boolean(state.token && state.username);
  $('user-badge').classList.toggle('hidden', !loggedIn);
  $('open-auth-btn').classList.toggle('hidden', loggedIn);
  $('user-name-label').textContent = loggedIn ? `Trader: ${state.username}` : '';
  if (!loggedIn) {
    $('auth-modal').classList.remove('hidden');
  } else {
    $('auth-modal').classList.add('hidden');
  }
}

function signOut(callApi = true) {
  if (callApi && state.token) api('/api/logout', { method: 'POST' }).catch(() => {});
  state.token = '';
  state.username = '';
  state.portfolio = null;
  state.orders = [];
  state.alerts = [];
  state.history = [];
  localStorage.removeItem('ts_token');
  localStorage.removeItem('ts_user');
  updateAuthUI();
  renderPortfolio();
  renderOrders();
  renderAlerts();
  renderHistory();
}

// ============================================================================
// Data Sync & Rendering
// ============================================================================
async function syncPublicData() {
  try {
    const [{ data: health }, { data: mkt }, { data: depth }, { data: candles }, { data: lb }] = await Promise.all([
      api('/api/health'),
      api('/api/market'),
      api(`/api/depth?symbol=${encodeURIComponent(state.selectedSymbol)}`),
      api(`/api/candles?symbol=${encodeURIComponent(state.selectedSymbol)}`),
      api('/api/leaderboard'),
    ]);

    const pill = $('engine-pill');
    if (health?.ok) {
      pill.classList.remove('offline');
      pill.classList.add('online');
      $('engine-text').textContent = health.engine === 'java-tcp-bridge'
        ? 'Java TCP :5050 Connected'
        : health.engine === 'java-exchange'
          ? 'Java Exchange Direct'
          : 'Standalone Node Engine';
    }

    if (mkt?.ok) {
      state.stocks = mkt.stocks || [];
      renderTicker();
      renderStockList();
      renderHero();
      updateAlertSymbolOptions();
      updateTicketEstimate();
    }
    if (depth?.ok) renderDepth(depth);
    if (candles?.ok) chart.setData(candles.candles);
    if (lb?.ok) {
      state.leaderboard = lb.traders || [];
      renderLeaderboard();
    }
  } catch {
    $('engine-pill').classList.remove('online');
    $('engine-pill').classList.add('offline');
    $('engine-text').textContent = 'Server Offline';
  }
}

async function syncPrivateData() {
  if (!state.token) return;
  try {
    const [{ data: pf }, { data: ord }, { data: hist }, { data: wl }, { data: al }] = await Promise.all([
      api('/api/portfolio'),
      api('/api/orders'),
      api('/api/history'),
      api('/api/watchlist'),
      api('/api/alerts'),
    ]);

    if (pf?.ok) {
      state.portfolio = pf;
      renderPortfolio();
      updateTicketEstimate();
    }
    if (ord?.ok) {
      state.orders = ord.orders || [];
      renderOrders();
    }
    if (hist?.ok) {
      state.history = hist.trades || [];
      renderHistory();
    }
    if (wl?.ok) {
      state.watchlist = wl.symbols || [];
      renderStockList();
      renderHero();
    }
    if (al?.ok) {
      state.alerts = al.alerts || [];
      for (const a of state.alerts) {
        if (a.status === 'TRIGGERED' && !state.notifiedAlerts.has(a.id)) {
          state.notifiedAlerts.add(a.id);
          toast(`🔔 Alert Triggered: ${a.symbol} ${a.condition} ${fmtINR(a.targetPrice)}`, 'alert');
        }
      }
      renderAlerts();
    }
  } catch {
    // ignore transient poll errors
  }
}

function renderTicker() {
  $('ticker-track').innerHTML = state.stocks.map((s) => {
    const chg = s.previous ? ((s.price - s.previous) / s.previous) * 100 : 0;
    const cls = chg >= 0 ? 'positive' : 'negative';
    return `<span class="ticker-item" data-sym="${s.symbol}">
      <strong>${s.symbol}</strong>
      <span>${fmtINR(s.price)}</span>
      <span class="${cls}">${chg >= 0 ? '+' : ''}${chg.toFixed(2)}%</span>
    </span>`;
  }).join('');
}

function renderStockList() {
  const q = state.searchQuery.toLowerCase();
  const filtered = state.stocks.filter((s) => {
    if (state.marketFilter === 'watchlist' && !state.watchlist.includes(s.symbol)) return false;
    if (!q) return true;
    return s.symbol.toLowerCase().includes(q) || s.company.toLowerCase().includes(q) || s.sector.toLowerCase().includes(q);
  });

  $('stock-list').innerHTML = filtered.length ? filtered.map((s) => {
    const chg = s.previous ? ((s.price - s.previous) / s.previous) * 100 : 0;
    const cls = chg >= 0 ? 'positive' : 'negative';
    const starred = state.watchlist.includes(s.symbol);
    const active = s.symbol === state.selectedSymbol ? 'active' : '';
    return `<div class="stock-card ${active}" data-sym="${s.symbol}">
      <div class="sc-left">
        <button class="star-btn ${starred ? 'starred' : ''}" data-watch="${s.symbol}" title="Toggle Watchlist">${starred ? '★' : '☆'}</button>
        <div>
          <div class="sc-sym">${s.symbol}</div>
          <div class="sc-name">${s.company}</div>
        </div>
      </div>
      <div class="sc-right">
        <div class="sc-price">${fmtINR(s.price)}</div>
        <div class="sc-chg ${cls}">${chg >= 0 ? '+' : ''}${chg.toFixed(2)}%</div>
      </div>
    </div>`;
  }).join('') : '<div class="muted" style="padding:12px;color:var(--muted)">No matching stocks</div>';
}

function renderHero() {
  const s = state.stocks.find((x) => x.symbol === state.selectedSymbol) || state.stocks[0];
  if (!s) return;
  const diff = s.price - s.open;
  const pct = s.open ? (diff / s.open) * 100 : 0;
  const starred = state.watchlist.includes(s.symbol);

  $('hero-symbol').textContent = s.symbol;
  $('hero-sector').textContent = s.sector;
  $('hero-company').textContent = s.company;
  $('hero-watch-btn').textContent = starred ? '★' : '☆';
  $('hero-watch-btn').classList.toggle('starred', starred);
  $('hero-price').textContent = fmtINR(s.price);

  const chgEl = $('hero-change');
  chgEl.textContent = `${diff >= 0 ? '+' : ''}${diff.toFixed(2)} (${pct >= 0 ? '+' : ''}${pct.toFixed(2)}%) vs Open`;
  chgEl.className = `hero-change ${diff >= 0 ? 'positive' : 'negative'}`;

  $('kpi-open').textContent = fmtINR(s.open);
  $('kpi-high').textContent = fmtINR(s.high);
  $('kpi-low').textContent = fmtINR(s.low);
  $('kpi-vol').textContent = Number(s.volume).toLocaleString('en-IN');
  $('kpi-band').textContent = `₹${(s.open * 0.85).toFixed(0)} – ₹${(s.open * 1.15).toFixed(0)}`;
  $('ticket-symbol-pill').textContent = s.symbol;
}

function renderDepth(depth) {
  $('depth-spread').textContent = `Spread: ${fmtINR(depth.spread)}`;
  $('depth-mid').textContent = `LTP ${fmtINR(depth.price)}`;

  const maxAsk = Math.max(1, ...depth.asks.map((a) => a.quantity));
  const maxBid = Math.max(1, ...depth.bids.map((b) => b.quantity));

  $('depth-asks').innerHTML = [...depth.asks].reverse().map((a) => `
    <div class="depth-row" data-price="${a.price}">
      <div class="depth-bar" style="width:${(a.quantity / maxAsk) * 100}%"></div>
      <span class="depth-price">${a.price.toFixed(2)}</span>
      <span>${a.quantity}</span>
      <span>${a.orders}</span>
    </div>`).join('');

  $('depth-bids').innerHTML = depth.bids.map((b) => `
    <div class="depth-row" data-price="${b.price}">
      <div class="depth-bar" style="width:${(b.quantity / maxBid) * 100}%"></div>
      <span class="depth-price">${b.price.toFixed(2)}</span>
      <span>${b.quantity}</span>
      <span>${b.orders}</span>
    </div>`).join('');
}

function updateTicketEstimate() {
  const s = state.stocks.find((x) => x.symbol === state.selectedSymbol);
  const qty = Math.max(0, Number.parseInt($('order-qty').value || '0', 10));
  const customPrice = Number($('order-limit-price').value || 0);
  const execPrice = state.orderType === 'MARKET' ? (s?.price || 0) : (customPrice > 0 ? customPrice : (s?.price || 0));

  $('est-price').textContent = fmtINR(execPrice);
  $('est-total').textContent = fmtINR(execPrice * qty);

  if (state.portfolio) {
    $('avail-cash').textContent = fmtINR(state.portfolio.cash);
    const h = state.portfolio.holdings.find((x) => x.symbol === state.selectedSymbol);
    $('avail-shares').textContent = `${h ? h.available : 0} sh`;
  } else {
    $('avail-cash').textContent = '—';
    $('avail-shares').textContent = '—';
  }

  const label = state.orderType === 'MARKET'
    ? `Place ${state.orderSide} Market Order`
    : state.orderType === 'LIMIT'
      ? `Place LIMIT ${state.orderSide} Order`
      : 'Arm STOP-LOSS Sell Order';
  const btn = $('submit-order-btn');
  btn.textContent = label;
  btn.className = `btn-submit ${state.orderSide.toLowerCase()}`;
}

function renderPortfolio() {
  const pf = state.portfolio;
  if (!pf) {
    ['pf-cash', 'pf-reserved', 'pf-holdings', 'pf-networth', 'pf-upnl', 'pf-rpnl',
     'mini-networth', 'mini-reserved', 'mini-upnl', 'mini-rpnl'].forEach((id) => { $(id).textContent = '—'; });
    $('holdings-tbody').innerHTML = '<tr><td colspan="9" style="color:var(--muted)">Sign in to view portfolio holdings.</td></tr>';
    $('allocation-bar').innerHTML = '';
    return;
  }

  $('pf-cash').textContent = fmtINR(pf.cash);
  $('pf-reserved').textContent = fmtINR(pf.reservedCash);
  $('pf-holdings').textContent = fmtINR(pf.holdingsValue);
  $('pf-networth').textContent = fmtINR(pf.netWorth);
  $('pf-upnl').textContent = fmtINR(pf.unrealizedPnl);
  $('pf-upnl').className = pf.unrealizedPnl >= 0 ? 'positive' : 'negative';
  $('pf-rpnl').textContent = fmtINR(pf.realizedPnl);
  $('pf-rpnl').className = pf.realizedPnl >= 0 ? 'positive' : 'negative';

  $('mini-networth').textContent = fmtINR(pf.netWorth);
  $('mini-reserved').textContent = fmtINR(pf.reservedCash);
  $('mini-upnl').textContent = fmtINR(pf.unrealizedPnl);
  $('mini-upnl').className = pf.unrealizedPnl >= 0 ? 'positive' : 'negative';
  $('mini-rpnl').textContent = fmtINR(pf.realizedPnl);
  $('mini-rpnl').className = pf.realizedPnl >= 0 ? 'positive' : 'negative';

  // Allocation bar
  const palette = ['#3b82f6', '#10b981', '#f59e0b', '#a855f7', '#06b6d4', '#ec4899'];
  const total = Math.max(1, pf.netWorth);
  const segs = [{ label: 'Cash', val: pf.cash + pf.reservedCash, color: '#475569' }];
  pf.holdings.forEach((h, i) => segs.push({ label: h.symbol, val: h.marketValue, color: palette[i % palette.length] }));
  $('allocation-bar').innerHTML = segs.map((s) =>
    `<div class="alloc-seg" style="width:${(s.val / total) * 100}%;background:${s.color}" title="${s.label}: ${fmtINR(s.val)} (${((s.val / total) * 100).toFixed(1)}%)"></div>`
  ).join('');

  $('holdings-tbody').innerHTML = pf.holdings.length ? pf.holdings.map((h) => {
    const cls = h.unrealizedPnl >= 0 ? 'positive' : 'negative';
    return `<tr>
      <td><strong>${h.symbol}</strong></td>
      <td>${h.quantity}</td>
      <td>${h.available}</td>
      <td>${fmtINR(h.avgCost)}</td>
      <td>${fmtINR(h.lastPrice)}</td>
      <td>${fmtINR(h.marketValue)}</td>
      <td class="${cls}">${h.unrealizedPnl >= 0 ? '+' : ''}${fmtINR(h.unrealizedPnl)}</td>
      <td class="${cls}">${h.pnlPct >= 0 ? '+' : ''}${Number(h.pnlPct).toFixed(2)}%</td>
      <td><button class="btn-ghost btn-sm" data-quick-sell="${h.symbol}" data-qty="${h.available}">Quick Sell</button></td>
    </tr>`;
  }).join('') : '<tr><td colspan="9" style="color:var(--muted)">No holdings yet. Buy a stock from the Order Ticket!</td></tr>';
}

function renderOrders() {
  const activeCount = state.orders.filter((o) => o.status === 'OPEN' || o.status === 'PARTIAL').length;
  $('open-orders-badge').textContent = activeCount;
  $('orders-tbody').innerHTML = state.orders.length ? state.orders.map((o) => {
    const isOpen = o.status === 'OPEN' || o.status === 'PARTIAL';
    const badgeCls = isOpen ? 'open' : o.status === 'FILLED' ? 'buy' : 'muted';
    return `<tr>
      <td>${o.id}</td>
      <td>${o.time}</td>
      <td>${o.type}</td>
      <td><strong>${o.symbol}</strong></td>
      <td>${o.quantity}</td>
      <td>${o.filled}</td>
      <td>${fmtINR(o.limitPrice)}</td>
      <td><span class="pill ${badgeCls}">${o.status}</span></td>
      <td>${isOpen ? `<button class="btn-ghost btn-sm" data-cancel-order="${o.id}">Cancel</button>` : '—'}</td>
    </tr>`;
  }).join('') : '<tr><td colspan="9" style="color:var(--muted)">No limit or stop orders placed yet.</td></tr>';
}

function renderAlerts() {
  $('alerts-badge').textContent = state.alerts.length;
  $('alerts-tbody').innerHTML = state.alerts.length ? state.alerts.map((a) => {
    const cls = a.status === 'TRIGGERED' ? 'warn' : 'open';
    return `<tr>
      <td>${a.id}</td>
      <td><strong>${a.symbol}</strong></td>
      <td>${a.condition}</td>
      <td>${fmtINR(a.targetPrice)}</td>
      <td><span class="pill ${cls}">${a.status}</span></td>
      <td>${a.timestamp}</td>
      <td><button class="btn-ghost btn-sm" data-del-alert="${a.id}">Delete</button></td>
    </tr>`;
  }).join('') : '<tr><td colspan="7" style="color:var(--muted)">No price alerts configured.</td></tr>';
}

function renderHistory() {
  $('history-tbody').innerHTML = state.history.length ? state.history.map((t) => {
    const isBuy = t.side.includes('BUY');
    const pnlCls = t.pnl > 0 ? 'positive' : t.pnl < 0 ? 'negative' : '';
    return `<tr>
      <td>${t.time}</td>
      <td><span class="pill ${isBuy ? 'buy' : 'sell'}">${t.side}</span></td>
      <td><strong>${t.symbol}</strong></td>
      <td>${t.quantity}</td>
      <td>${fmtINR(t.price)}</td>
      <td>${fmtINR(t.total)}</td>
      <td class="${pnlCls}">${t.pnl === 0 ? '—' : fmtINR(t.pnl)}</td>
    </tr>`;
  }).join('') : '<tr><td colspan="7" style="color:var(--muted)">No executed trades yet.</td></tr>';
}

function renderLeaderboard() {
  $('leaderboard-tbody').innerHTML = state.leaderboard.length ? state.leaderboard.map((t) => {
    const cls = t.roiPct >= 0 ? 'positive' : 'negative';
    const me = t.username === state.username ? ' (You)' : '';
    return `<tr>
      <td>#${t.rank}</td>
      <td><strong>${t.username}${me}</strong></td>
      <td>${fmtINR(t.netWorth)}</td>
      <td class="${cls}">${t.roiPct >= 0 ? '+' : ''}${Number(t.roiPct).toFixed(2)}%</td>
      <td class="${t.realizedPnl >= 0 ? 'positive' : 'negative'}">${fmtINR(t.realizedPnl)}</td>
      <td>${t.trades}</td>
    </tr>`;
  }).join('') : '<tr><td colspan="6" style="color:var(--muted)">No registered traders yet.</td></tr>';
}

function updateAlertSymbolOptions() {
  const sel = $('alert-symbol');
  if (sel.options.length === state.stocks.length) return;
  sel.innerHTML = state.stocks.map((s) => `<option value="${s.symbol}">${s.symbol}</option>`).join('');
  sel.value = state.selectedSymbol;
}

function selectSymbol(sym) {
  state.selectedSymbol = sym;
  const s = state.stocks.find((x) => x.symbol === sym);
  if (s && state.orderType !== 'MARKET') {
    $('order-limit-price').value = s.price.toFixed(2);
  }
  syncPublicData();
}

// ============================================================================
// Event Bindings
// ============================================================================
$('open-auth-btn').addEventListener('click', () => $('auth-modal').classList.remove('hidden'));
$('close-auth-btn').addEventListener('click', () => $('auth-modal').classList.add('hidden'));
$('logout-btn').addEventListener('click', () => signOut(true));

$('auth-mode-tabs').addEventListener('click', (e) => {
  const btn = e.target.closest('[data-auth]');
  if (!btn) return;
  state.authMode = btn.dataset.auth;
  [...$('auth-mode-tabs').children].forEach((b) => b.classList.toggle('active', b === btn));
  $('auth-submit-btn').textContent = state.authMode === 'login' ? 'Sign In to Terminal' : 'Create Account (₹100,000 Cash)';
  $('auth-error').classList.add('hidden');
});

$('auth-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  const username = $('auth-username').value.trim();
  const password = $('auth-password').value;
  $('auth-error').classList.add('hidden');

  if (state.authMode === 'register') {
    const { data } = await api('/api/register', { method: 'POST', body: JSON.stringify({ username, password }) });
    if (!data.ok) {
      $('auth-error').textContent = data.error;
      $('auth-error').classList.remove('hidden');
      return;
    }
    toast(data.message || 'Registered! Logging in...');
  }

  const { data } = await api('/api/login', { method: 'POST', body: JSON.stringify({ username, password }) });
  if (!data.ok) {
    $('auth-error').textContent = data.error;
    $('auth-error').classList.remove('hidden');
    return;
  }

  state.token = data.token;
  state.username = data.username;
  localStorage.setItem('ts_token', state.token);
  localStorage.setItem('ts_user', state.username);
  updateAuthUI();
  toast(`Welcome back, ${state.username}!`);
  syncPrivateData();
  syncPublicData();
});

$('demo-account-btn').addEventListener('click', async () => {
  const username = `trader_${Math.floor(100 + Math.random() * 900)}`;
  const password = 'demo1234';
  await api('/api/register', { method: 'POST', body: JSON.stringify({ username, password }) });
  const { data } = await api('/api/login', { method: 'POST', body: JSON.stringify({ username, password }) });
  if (data.ok) {
    state.token = data.token;
    state.username = data.username;
    localStorage.setItem('ts_token', state.token);
    localStorage.setItem('ts_user', state.username);
    updateAuthUI();
    toast(`Demo account ${username} created with ₹100,000 virtual cash!`);
    syncPrivateData();
    syncPublicData();
  }
});

$('watch-filter-tabs').addEventListener('click', (e) => {
  const btn = e.target.closest('[data-filter]');
  if (!btn) return;
  state.marketFilter = btn.dataset.filter;
  [...$('watch-filter-tabs').children].forEach((b) => b.classList.toggle('active', b === btn));
  renderStockList();
});

$('market-search').addEventListener('input', (e) => {
  state.searchQuery = e.target.value;
  renderStockList();
});

$('stock-list').addEventListener('click', async (e) => {
  const star = e.target.closest('[data-watch]');
  if (star) {
    e.stopPropagation();
    if (!state.token) { $('auth-modal').classList.remove('hidden'); return; }
    const sym = star.dataset.watch;
    const action = state.watchlist.includes(sym) ? 'remove' : 'add';
    const { data } = await api('/api/watchlist', { method: 'POST', body: JSON.stringify({ symbol: sym, action }) });
    if (data.ok) {
      state.watchlist = data.symbols;
      renderStockList();
      renderHero();
    }
    return;
  }
  const card = e.target.closest('[data-sym]');
  if (card) selectSymbol(card.dataset.sym);
});

$('ticker-track').addEventListener('click', (e) => {
  const item = e.target.closest('[data-sym]');
  if (item) selectSymbol(item.dataset.sym);
});

$('hero-watch-btn').addEventListener('click', async () => {
  if (!state.token) { $('auth-modal').classList.remove('hidden'); return; }
  const action = state.watchlist.includes(state.selectedSymbol) ? 'remove' : 'add';
  const { data } = await api('/api/watchlist', { method: 'POST', body: JSON.stringify({ symbol: state.selectedSymbol, action }) });
  if (data.ok) {
    state.watchlist = data.symbols;
    renderStockList();
    renderHero();
  }
});

$('chart-mode-tabs').addEventListener('click', (e) => {
  const btn = e.target.closest('[data-mode]');
  if (!btn) return;
  [...$('chart-mode-tabs').children].forEach((b) => b.classList.toggle('active', b === btn));
  chart.setMode(btn.dataset.mode);
});

// Depth click prefills limit price
document.querySelector('.depth-panel').addEventListener('click', (e) => {
  const row = e.target.closest('.depth-row');
  if (!row) return;
  if (state.orderType === 'MARKET') {
    document.querySelector('[data-otype="LIMIT"]').click();
  }
  $('order-limit-price').value = Number(row.dataset.price).toFixed(2);
  updateTicketEstimate();
});

$('side-switch').addEventListener('click', (e) => {
  const btn = e.target.closest('[data-side]');
  if (!btn) return;
  state.orderSide = btn.dataset.side;
  [...$('side-switch').children].forEach((b) => b.classList.toggle('active', b === btn));
  if (state.orderSide === 'BUY' && state.orderType === 'STOP_SELL') {
    document.querySelector('[data-otype="LIMIT"]').click();
  }
  updateTicketEstimate();
});

$('order-type-tabs').addEventListener('click', (e) => {
  const btn = e.target.closest('[data-otype]');
  if (!btn) return;
  state.orderType = btn.dataset.otype;
  [...$('order-type-tabs').children].forEach((b) => b.classList.toggle('active', b === btn));
  if (state.orderType === 'STOP_SELL') {
    document.querySelector('[data-side="SELL"]').click();
  }
  const showLimit = state.orderType !== 'MARKET';
  $('limit-price-group').classList.toggle('hidden', !showLimit);
  $('limit-price-label').textContent = state.orderType === 'STOP_SELL' ? 'Stop Trigger Price (₹)' : 'Limit Price (₹)';
  const s = state.stocks.find((x) => x.symbol === state.selectedSymbol);
  if (showLimit && s && !$('order-limit-price').value) {
    $('order-limit-price').value = s.price.toFixed(2);
  }
  updateTicketEstimate();
});

document.querySelector('.quick-qtys').addEventListener('click', (e) => {
  const btn = e.target.closest('[data-q]');
  if (!btn) return;
  if (btn.dataset.q === 'max') {
    const s = state.stocks.find((x) => x.symbol === state.selectedSymbol);
    if (state.orderSide === 'BUY' && state.portfolio && s?.price) {
      $('order-qty').value = Math.max(1, Math.floor(state.portfolio.cash / s.price));
    } else if (state.orderSide === 'SELL' && state.portfolio) {
      const h = state.portfolio.holdings.find((x) => x.symbol === state.selectedSymbol);
      $('order-qty').value = Math.max(1, h ? h.available : 1);
    }
  } else {
    $('order-qty').value = btn.dataset.q;
  }
  updateTicketEstimate();
});

$('order-qty').addEventListener('input', updateTicketEstimate);
$('order-limit-price').addEventListener('input', updateTicketEstimate);

$('order-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  if (!state.token) { $('auth-modal').classList.remove('hidden'); return; }
  const qty = Number.parseInt($('order-qty').value, 10);
  const lp = Number($('order-limit-price').value);
  let type = state.orderSide;
  if (state.orderType === 'LIMIT') type = state.orderSide === 'BUY' ? 'LIMIT_BUY' : 'LIMIT_SELL';
  if (state.orderType === 'STOP_SELL') type = 'STOP_SELL';

  const { data } = await api('/api/order', {
    method: 'POST',
    body: JSON.stringify({ type, symbol: state.selectedSymbol, quantity: qty, limitPrice: lp, stopPrice: lp }),
  });

  if (!data.ok) {
    toast(data.error || 'Order rejected', 'err');
    return;
  }
  toast(data.message || 'Order submitted!', 'ok');
  await syncPrivateData();
  await syncPublicData();
});

$('dock-tabs').addEventListener('click', (e) => {
  const btn = e.target.closest('[data-tab]');
  if (!btn) return;
  [...$('dock-tabs').children].forEach((b) => b.classList.toggle('active', b === btn));
  document.querySelectorAll('.tab-pane').forEach((p) => p.classList.toggle('active', p.id === `tab-${btn.dataset.tab}`));
});

$('holdings-tbody').addEventListener('click', (e) => {
  const btn = e.target.closest('[data-quick-sell]');
  if (!btn) return;
  selectSymbol(btn.dataset.quickSell);
  document.querySelector('[data-side="SELL"]').click();
  document.querySelector('[data-otype="MARKET"]').click();
  $('order-qty').value = Math.max(1, Number(btn.dataset.qty) || 1);
  updateTicketEstimate();
});

$('orders-tbody').addEventListener('click', async (e) => {
  const btn = e.target.closest('[data-cancel-order]');
  if (!btn) return;
  const { data } = await api('/api/orders/cancel', { method: 'POST', body: JSON.stringify({ orderId: btn.dataset.cancelOrder }) });
  toast(data.ok ? data.message : data.error, data.ok ? 'ok' : 'err');
  syncPrivateData();
});

$('alert-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  if (!state.token) { $('auth-modal').classList.remove('hidden'); return; }
  const { data } = await api('/api/alerts', {
    method: 'POST',
    body: JSON.stringify({
      symbol: $('alert-symbol').value,
      condition: $('alert-cond').value,
      targetPrice: Number($('alert-price').value),
    }),
  });
  toast(data.ok ? 'Price alert created' : data.error, data.ok ? 'ok' : 'err');
  if (data.ok) $('alert-price').value = '';
  syncPrivateData();
});

$('alerts-tbody').addEventListener('click', async (e) => {
  const btn = e.target.closest('[data-del-alert]');
  if (!btn) return;
  const { data } = await api('/api/alerts/delete', { method: 'POST', body: JSON.stringify({ alertId: btn.dataset.delAlert }) });
  if (data.ok) syncPrivateData();
});

// Boot
updateAuthUI();
syncPublicData();
syncPrivateData();
setInterval(() => {
  syncPublicData();
  syncPrivateData();
}, 2000);
