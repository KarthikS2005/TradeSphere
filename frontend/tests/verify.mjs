import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const TEST_PORT = 3456;
const BASE_URL = `http://localhost:${TEST_PORT}`;

// Clean previous test artifacts if any
const dataDir = path.resolve(__dirname, '..', '..', 'data');
const backupFiles = {};
for (const f of ['accounts.csv', 'trades.csv', 'orders.csv']) {
  const fp = path.join(dataDir, f);
  if (fs.existsSync(fp)) backupFiles[fp] = fs.readFileSync(fp);
}

const serverProc = spawn('node', [path.resolve(__dirname, '..', 'server.mjs')], {
  env: { ...process.env, PORT: String(TEST_PORT), JAVA_PORT: '59999' },
  stdio: ['ignore', 'pipe', 'pipe'],
});

async function waitForServer() {
  for (let i = 0; i < 30; i++) {
    try {
      const res = await fetch(`${BASE_URL}/api/health`);
      if (res.ok) return await res.json();
    } catch {}
    await new Promise((r) => setTimeout(r, 150));
  }
  throw new Error('Server failed to start');
}

async function req(route, opts = {}) {
  const res = await fetch(`${BASE_URL}${route}`, {
    ...opts,
    headers: { 'Content-Type': 'application/json', ...(opts.headers || {}) },
  });
  return { status: res.status, data: await res.json() };
}

try {
  const health = await waitForServer();
  assert.equal(health.ok, true);
  console.log('1. Health check OK:', health.engine);

  const user = `verify_${Date.now().toString().slice(-6)}`;
  const pass = 'secret123';

  // Register & Login
  const reg = await req('/api/register', { method: 'POST', body: JSON.stringify({ username: user, password: pass }) });
  assert.equal(reg.status, 200);
  assert.equal(reg.data.ok, true);

  const login = await req('/api/login', { method: 'POST', body: JSON.stringify({ username: user, password: pass }) });
  assert.equal(login.status, 200);
  const token = login.data.token;
  assert.ok(token);
  const auth = { 'X-Auth-Token': token };
  console.log('2. Auth Register/Login OK for', user);

  // Market, Depth, Candles
  const mkt = await req('/api/market');
  assert.equal(mkt.data.stocks.length, 8);
  const tcs = mkt.data.stocks.find((s) => s.symbol === 'TCS');
  const infy = mkt.data.stocks.find((s) => s.symbol === 'INFY');
  assert.ok(tcs);
  assert.ok(infy);

  const depth = await req('/api/depth?symbol=TCS');
  assert.equal(depth.data.bids.length, 4);
  assert.equal(depth.data.asks.length, 4);

  const candles = await req('/api/candles?symbol=TCS');
  assert.ok(candles.data.candles.length >= 24);
  const publicSnapshot = await req('/api/snapshot?symbol=TCS');
  assert.equal(publicSnapshot.status, 200);
  assert.equal(publicSnapshot.data.market.stocks.length, 8);
  assert.equal(publicSnapshot.data.depth.symbol, 'TCS');
  const privateSnapshot = await req('/api/snapshot?symbol=TCS', { headers: auth });
  assert.equal(privateSnapshot.status, 200);
  assert.equal(privateSnapshot.data.portfolio.ok, true);
  assert.deepEqual(privateSnapshot.data.watchlist.symbols, ['TCS', 'RELIANCE', 'HDFCBANK']);
  console.log('3. Market, Level-2 Depth & OHLCV Candles OK');

  // Market Buy
  const buy = await req('/api/order', {
    method: 'POST',
    headers: auth,
    body: JSON.stringify({ type: 'BUY', symbol: 'TCS', quantity: 5 }),
  });
  assert.equal(buy.status, 200);
  assert.equal(buy.data.ok, true);

  // Limit Buy below market -> Escrow & Cancel
  const lowLimit = Number((infy.price * 0.92).toFixed(2));
  const limBuy = await req('/api/order', {
    method: 'POST',
    headers: auth,
    body: JSON.stringify({ type: 'LIMIT_BUY', symbol: 'INFY', quantity: 4, limitPrice: lowLimit }),
  });
  assert.equal(limBuy.status, 200);

  const pfAfterEscrow = await req('/api/portfolio', { headers: auth });
  assert.ok(pfAfterEscrow.data.reservedCash > 0);
  assert.equal(pfAfterEscrow.data.holdings.length, 1);

  const ords = await req('/api/orders', { headers: auth });
  const openOrd = ords.data.orders.find((o) => o.status === 'OPEN');
  assert.ok(openOrd);

  const cancel = await req('/api/orders/cancel', {
    method: 'POST',
    headers: auth,
    body: JSON.stringify({ orderId: openOrd.id }),
  });
  assert.equal(cancel.status, 200);

  const pfAfterCancel = await req('/api/portfolio', { headers: auth });
  assert.equal(pfAfterCancel.data.reservedCash, 0);
  console.log('4. Market Buy, Limit Order Escrow & Cancel Refund OK');

  // Stop-Loss Sell armed then cancelled
  const stopPrice = Number((tcs.price * 0.90).toFixed(2));
  const stopSell = await req('/api/order', {
    method: 'POST',
    headers: auth,
    body: JSON.stringify({ type: 'STOP_SELL', symbol: 'TCS', quantity: 2, stopPrice }),
  });
  assert.equal(stopSell.status, 200);

  // Market Sell remaining 3 available shares (5 - 2 reserved = 3)
  const sell = await req('/api/order', {
    method: 'POST',
    headers: auth,
    body: JSON.stringify({ type: 'SELL', symbol: 'TCS', quantity: 3 }),
  });
  assert.equal(sell.status, 200);

  // Attempting to sell 3 when only 0 available should fail
  const overSell = await req('/api/order', {
    method: 'POST',
    headers: auth,
    body: JSON.stringify({ type: 'SELL', symbol: 'TCS', quantity: 1 }),
  });
  assert.equal(overSell.status, 400);
  console.log('5. Stop-Loss Share Reservation & Oversell Guard OK');

  // Watchlist, Alerts, History, Leaderboard
  const wl = await req('/api/watchlist', {
    method: 'POST',
    headers: auth,
    body: JSON.stringify({ symbol: 'TATAMOTORS', action: 'add' }),
  });
  assert.ok(wl.data.symbols.includes('TATAMOTORS'));

  const al = await req('/api/alerts', {
    method: 'POST',
    headers: auth,
    body: JSON.stringify({ symbol: 'TCS', condition: 'ABOVE', targetPrice: tcs.price + 500 }),
  });
  assert.equal(al.status, 200);

  const hist = await req('/api/history', { headers: auth });
  assert.equal(hist.data.trades.length, 2);

  const lb = await req('/api/leaderboard');
  assert.ok(lb.data.traders.some((t) => t.username === user));
  console.log('6. Watchlist, Alerts, History & Leaderboard OK');

  // Verify static frontend assets load
  const htmlRes = await fetch(`${BASE_URL}/index.html`);
  assert.equal(htmlRes.status, 200);
  const html = await htmlRes.text();
  assert.ok(html.includes('TradeSphere'));
  console.log('7. Frontend HTML & Static Assets OK');

  console.log('ALL_VERIFICATION_CHECKS_PASSED');
} finally {
  serverProc.kill();
  for (const [fp, content] of Object.entries(backupFiles)) {
    fs.writeFileSync(fp, content);
  }
  for (const f of ['accounts.csv', 'trades.csv', 'orders.csv']) {
    const fp = path.join(dataDir, f);
    if (!backupFiles[fp] && fs.existsSync(fp)) fs.unlinkSync(fp);
  }
}
