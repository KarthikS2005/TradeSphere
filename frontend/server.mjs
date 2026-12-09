import http from 'node:http';
import net from 'node:net';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const DATA_DIR = path.resolve(__dirname, '..', 'data');
const HTTP_PORT = Number(process.env.PORT || 3000);
const JAVA_HOST = process.env.JAVA_HOST || '127.0.0.1';
const JAVA_PORT = Number(process.env.JAVA_PORT || 5050);

const STARTING_CASH = 100000.0;
const CIRCUIT_BREAKER_PCT = 0.15;
const MAX_CANDLES = 60;

const round2 = (v) => Math.round(v * 100) / 100;
const fmt = (v) => Number(v).toFixed(2);
const sha256 = (s) => crypto.createHash('sha256').update(s, 'utf8').digest('hex');

function nowTimestamp() {
  const d = new Date();
  const pad = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`;
}

function candleTimestamp(d = new Date()) {
  const pad = (n) => String(n).padStart(2, '0');
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`;
}

// ============================================================================
// Standalone Node.js Exchange Engine (compatible mirror of Java Exchange.java)
// Used automatically whenever Java TradeSphereServer on TCP :5050 is offline.
// ============================================================================
class StandaloneExchange {
  constructor() {
    this.accounts = new Map();
    this.stocks = new Map();
    this.trades = [];
    this.orders = [];
    this.alerts = [];
    this.nextOrderSeq = 1001;
    this.nextAlertSeq = 101;
    this.accountsFile = path.join(DATA_DIR, 'accounts.csv');
    this.tradesFile = path.join(DATA_DIR, 'trades.csv');
    this.ordersFile = path.join(DATA_DIR, 'orders.csv');

    this.initStock('TCS', 'Tata Consultancy Services', 'IT Services', 3825.50);
    this.initStock('INFY', 'Infosys', 'IT Services', 1588.25);
    this.initStock('RELIANCE', 'Reliance Industries', 'Energy & Telecom', 2940.75);
    this.initStock('HDFCBANK', 'HDFC Bank', 'Banking', 1765.40);
    this.initStock('ITC', 'ITC Limited', 'FMCG', 468.90);
    this.initStock('WIPRO', 'Wipro', 'IT Services', 532.15);
    this.initStock('TATAMOTORS', 'Tata Motors', 'Automotive', 914.60);
    this.initStock('SBIN', 'State Bank of India', 'Banking', 812.35);

    this.loadPersistence();
    this.refreshMarketMaker();
  }

  initStock(symbol, company, sector, basePrice) {
    const candles = [];
    let p = basePrice * (0.985 + Math.random() * 0.03);
    let high = 0;
    let low = Number.MAX_SAFE_INTEGER;
    let volume = 0;
    const now = Date.now();
    for (let i = 0; i < 24; i++) {
      const o = round2(p);
      const delta = (Math.random() - 0.49) * 0.008;
      const c = Math.max(1.0, round2(o * (1 + delta)));
      const hi = round2(Math.max(o, c) * (1 + Math.random() * 0.003));
      const lo = round2(Math.min(o, c) * (1 - Math.random() * 0.003));
      const vol = 120 + Math.floor(Math.random() * 450);
      candles.push({
        time: candleTimestamp(new Date(now - (24 - i) * 2000)),
        open: o,
        high: hi,
        low: lo,
        close: c,
        volume: vol,
      });
      high = Math.max(high, hi);
      low = Math.min(low, lo);
      volume += vol;
      p = c;
    }
    this.stocks.set(symbol, {
      symbol,
      company,
      sector,
      open: candles[0].open,
      price: candles[candles.length - 1].close,
      previous: candles[candles.length - 2].close,
      high,
      low,
      volume,
      candles,
      botBids: [],
      botAsks: [],
    });
  }

  refreshMarketMaker() {
    for (const s of this.stocks.values()) {
      s.botBids = [];
      s.botAsks = [];
      const step = Math.max(0.25, round2(s.price * 0.0012));
      for (let lvl = 1; lvl <= 4; lvl++) {
        s.botBids.push({
          price: Math.max(1.0, round2(s.price - step * lvl)),
          quantity: 35 + lvl * 25 + Math.floor(Math.random() * 40),
          orders: 1 + Math.floor(Math.random() * 4),
        });
        s.botAsks.push({
          price: round2(s.price + step * lvl),
          quantity: 35 + lvl * 25 + Math.floor(Math.random() * 40),
          orders: 1 + Math.floor(Math.random() * 4),
        });
      }
    }
  }

  availableShares(acc, symbol) {
    return Math.max(0, (acc.holdings[symbol] || 0) - (acc.reservedShares[symbol] || 0));
  }

  register(username, password) {
    const user = String(username || '').trim();
    const pass = String(password || '');
    if (!/^[A-Za-z0-9_]{3,20}$/.test(user) || pass.length < 4) {
      return { ok: false, error: 'Use a 3-20 character alphanumeric username and password of at least 4 characters' };
    }
    if (this.accounts.has(user)) {
      return { ok: false, error: 'Username already exists' };
    }
    this.accounts.set(user, {
      username: user,
      passwordHash: sha256(pass),
      cash: STARTING_CASH,
      reservedCash: 0,
      realizedPnl: 0,
      holdings: {},
      reservedShares: {},
      avgCost: {},
      watchlist: new Set(['TCS', 'RELIANCE', 'HDFCBANK']),
    });
    this.savePersistence();
    return { ok: true, message: 'Account created. Starting virtual cash: 100000.00' };
  }

  login(username, password) {
    const user = String(username || '').trim();
    const pass = String(password || '');
    const acc = this.accounts.get(user);
    if (!acc || acc.passwordHash !== sha256(pass)) {
      return { ok: false, error: 'Invalid username or password' };
    }
    return { ok: true, username: acc.username };
  }

  market() {
    const stocks = [...this.stocks.values()].map((s) => ({
      symbol: s.symbol,
      company: s.company,
      sector: s.sector,
      price: s.price,
      previous: s.previous,
      open: s.open,
      high: s.high,
      low: s.low,
      volume: s.volume,
    }));
    return { ok: true, stocks };
  }

  depth(symbol) {
    const s = this.stocks.get(String(symbol || '').toUpperCase());
    if (!s) return { ok: false, error: 'Unknown stock symbol' };
    const bidMap = new Map();
    const askMap = new Map();

    for (const lvl of s.botBids) {
      const cur = bidMap.get(lvl.price) || { price: lvl.price, quantity: 0, orders: 0 };
      cur.quantity += lvl.quantity;
      cur.orders += lvl.orders;
      bidMap.set(lvl.price, cur);
    }
    for (const lvl of s.botAsks) {
      const cur = askMap.get(lvl.price) || { price: lvl.price, quantity: 0, orders: 0 };
      cur.quantity += lvl.quantity;
      cur.orders += lvl.orders;
      askMap.set(lvl.price, cur);
    }
    for (const o of this.orders) {
      if (o.symbol !== s.symbol || (o.status !== 'OPEN' && o.status !== 'PARTIAL')) continue;
      const rem = o.quantity - o.filled;
      if (rem <= 0) continue;
      if (o.type === 'LIMIT_BUY') {
        const cur = bidMap.get(o.limitPrice) || { price: o.limitPrice, quantity: 0, orders: 0 };
        cur.quantity += rem;
        cur.orders += 1;
        bidMap.set(o.limitPrice, cur);
      } else if (o.type === 'LIMIT_SELL') {
        const cur = askMap.get(o.limitPrice) || { price: o.limitPrice, quantity: 0, orders: 0 };
        cur.quantity += rem;
        cur.orders += 1;
        askMap.set(o.limitPrice, cur);
      }
    }

    const bids = [...bidMap.values()].sort((a, b) => b.price - a.price).slice(0, 6);
    const asks = [...askMap.values()].sort((a, b) => a.price - b.price).slice(0, 6);
    const bestBid = bids[0]?.price ?? s.price;
    const bestAsk = asks[0]?.price ?? s.price;
    return { ok: true, symbol: s.symbol, price: s.price, spread: Math.max(0, round2(bestAsk - bestBid)), bids, asks };
  }

  candles(symbol) {
    const s = this.stocks.get(String(symbol || '').toUpperCase());
    if (!s) return { ok: false, error: 'Unknown stock symbol' };
    return { ok: true, symbol: s.symbol, candles: s.candles };
  }

  portfolio(user) {
    const acc = this.accounts.get(user);
    if (!acc) return { ok: false, error: 'Account not found' };
    let holdingsValue = 0;
    let unrealizedPnl = 0;
    const holdings = [];
    for (const [sym, qty] of Object.entries(acc.holdings)) {
      const s = this.stocks.get(sym);
      if (!s || qty <= 0) continue;
      const avg = acc.avgCost[sym] ?? s.price;
      const mv = round2(s.price * qty);
      const uPnl = round2((s.price - avg) * qty);
      const pnlPct = avg > 0 ? round2(((s.price - avg) / avg) * 100) : 0;
      holdingsValue = round2(holdingsValue + mv);
      unrealizedPnl = round2(unrealizedPnl + uPnl);
      holdings.push({
        symbol: sym,
        quantity: qty,
        available: this.availableShares(acc, sym),
        avgCost: avg,
        lastPrice: s.price,
        marketValue: mv,
        unrealizedPnl: uPnl,
        pnlPct,
      });
    }
    return {
      ok: true,
      cash: round2(acc.cash),
      reservedCash: round2(acc.reservedCash),
      holdingsValue,
      netWorth: round2(acc.cash + acc.reservedCash + holdingsValue),
      unrealizedPnl,
      realizedPnl: round2(acc.realizedPnl),
      holdings,
    };
  }

  placeOrder(user, body) {
    const acc = this.accounts.get(user);
    if (!acc) return { ok: false, error: 'Please log in again' };
    const type = String(body.type || body.side || 'BUY').toUpperCase();
    const sym = String(body.symbol || '').trim().toUpperCase();
    const s = this.stocks.get(sym);
    if (!s) return { ok: false, error: 'Unknown stock symbol' };
    const qty = Number.parseInt(body.quantity, 10);
    if (!Number.isInteger(qty) || qty < 1 || qty > 100000) {
      return { ok: false, error: 'Quantity must be between 1 and 100000' };
    }

    if (type === 'BUY' || type === 'SELL') {
      const total = round2(s.price * qty);
      if (type === 'BUY') {
        if (acc.cash + 1e-8 < total) return { ok: false, error: 'Insufficient available virtual cash' };
        acc.cash = round2(acc.cash - total);
        this.applyBuyHolding(acc, s, qty, s.price, 'BUY');
      } else {
        if (this.availableShares(acc, sym) < qty) return { ok: false, error: 'Insufficient available shares (check open sell orders)' };
        this.applySellHolding(acc, s, qty, s.price, 'SELL', false);
      }
      s.volume += qty;
      this.updateLatestCandle(s, s.price, qty);
      this.savePersistence();
      return { ok: true, message: `${type} order executed: ${qty} ${sym} @ ₹${fmt(s.price)}` };
    }

    if (type === 'LIMIT_BUY' || type === 'LIMIT_SELL') {
      const lp = round2(Number(body.limitPrice));
      if (!Number.isFinite(lp) || lp <= 0) return { ok: false, error: 'Limit price must be greater than 0' };
      const minBand = round2(s.open * (1 - CIRCUIT_BREAKER_PCT));
      const maxBand = round2(s.open * (1 + CIRCUIT_BREAKER_PCT));
      if (lp < minBand || lp > maxBand) {
        return { ok: false, error: `Price outside +/-15% circuit band (${fmt(minBand)} - ${fmt(maxBand)})` };
      }

      if (type === 'LIMIT_BUY') {
        const needed = round2(lp * qty);
        if (acc.cash + 1e-8 < needed) return { ok: false, error: 'Insufficient available cash for limit buy escrow' };
        if (lp >= s.price) {
          const cost = round2(s.price * qty);
          acc.cash = round2(acc.cash - cost);
          this.applyBuyHolding(acc, s, qty, s.price, 'LIMIT_BUY');
          const id = `ORD-${this.nextOrderSeq++}`;
          this.orders.unshift({ id, time: nowTimestamp(), user, type, symbol: sym, quantity: qty, filled: qty, limitPrice: lp, status: 'FILLED' });
          s.volume += qty;
          this.updateLatestCandle(s, s.price, qty);
          this.savePersistence();
          return { ok: true, message: `LIMIT_BUY filled immediately @ ₹${fmt(s.price)}` };
        }
        acc.cash = round2(acc.cash - needed);
        acc.reservedCash = round2(acc.reservedCash + needed);
        const id = `ORD-${this.nextOrderSeq++}`;
        this.orders.unshift({ id, time: nowTimestamp(), user, type, symbol: sym, quantity: qty, filled: 0, limitPrice: lp, status: 'OPEN' });
        this.savePersistence();
        return { ok: true, message: `LIMIT_BUY placed (${id}) @ ₹${fmt(lp)}` };
      } else {
        if (this.availableShares(acc, sym) < qty) return { ok: false, error: 'Insufficient available shares for limit sell' };
        if (lp <= s.price) {
          this.applySellHolding(acc, s, qty, s.price, 'LIMIT_SELL', false);
          const id = `ORD-${this.nextOrderSeq++}`;
          this.orders.unshift({ id, time: nowTimestamp(), user, type, symbol: sym, quantity: qty, filled: qty, limitPrice: lp, status: 'FILLED' });
          s.volume += qty;
          this.updateLatestCandle(s, s.price, qty);
          this.savePersistence();
          return { ok: true, message: `LIMIT_SELL filled immediately @ ₹${fmt(s.price)}` };
        }
        acc.reservedShares[sym] = (acc.reservedShares[sym] || 0) + qty;
        const id = `ORD-${this.nextOrderSeq++}`;
        this.orders.unshift({ id, time: nowTimestamp(), user, type, symbol: sym, quantity: qty, filled: 0, limitPrice: lp, status: 'OPEN' });
        this.savePersistence();
        return { ok: true, message: `LIMIT_SELL placed (${id}) @ ₹${fmt(lp)}` };
      }
    }

    if (type === 'STOP_SELL') {
      const sp = round2(Number(body.stopPrice ?? body.limitPrice));
      if (!Number.isFinite(sp) || sp <= 0) return { ok: false, error: 'Stop price must be greater than 0' };
      if (this.availableShares(acc, sym) < qty) return { ok: false, error: 'Insufficient available shares for stop-loss' };
      if (s.price <= sp) {
        this.applySellHolding(acc, s, qty, s.price, 'STOP_SELL', false);
        const id = `ORD-${this.nextOrderSeq++}`;
        this.orders.unshift({ id, time: nowTimestamp(), user, type, symbol: sym, quantity: qty, filled: qty, limitPrice: sp, status: 'FILLED' });
        s.volume += qty;
        this.updateLatestCandle(s, s.price, qty);
        this.savePersistence();
        return { ok: true, message: `STOP_SELL triggered immediately @ ₹${fmt(s.price)}` };
      }
      acc.reservedShares[sym] = (acc.reservedShares[sym] || 0) + qty;
      const id = `ORD-${this.nextOrderSeq++}`;
      this.orders.unshift({ id, time: nowTimestamp(), user, type, symbol: sym, quantity: qty, filled: 0, limitPrice: sp, status: 'OPEN' });
      this.savePersistence();
      return { ok: true, message: `STOP_SELL armed (${id}) @ ₹${fmt(sp)}` };
    }

    return { ok: false, error: 'Unsupported order type' };
  }

  cancelOrder(user, orderId) {
    const acc = this.accounts.get(user);
    if (!acc) return { ok: false, error: 'Please log in again' };
    const o = this.orders.find((x) => x.id === orderId && x.user === user);
    if (!o) return { ok: false, error: 'Order not found' };
    if (o.status !== 'OPEN' && o.status !== 'PARTIAL') return { ok: false, error: `Order is already ${o.status}` };
    const rem = o.quantity - o.filled;
    if (o.type === 'LIMIT_BUY') {
      const refund = round2(rem * o.limitPrice);
      acc.reservedCash = Math.max(0, round2(acc.reservedCash - refund));
      acc.cash = round2(acc.cash + refund);
    } else {
      acc.reservedShares[o.symbol] = Math.max(0, (acc.reservedShares[o.symbol] || 0) - rem);
    }
    o.status = 'CANCELLED';
    this.savePersistence();
    return { ok: true, message: `Order ${orderId} cancelled` };
  }

  applyBuyHolding(acc, s, qty, execPrice, sideLabel) {
    const prevQty = acc.holdings[s.symbol] || 0;
    const prevAvg = acc.avgCost[s.symbol] ?? execPrice;
    const newQty = prevQty + qty;
    acc.holdings[s.symbol] = newQty;
    acc.avgCost[s.symbol] = round2(((prevQty * prevAvg) + (qty * execPrice)) / newQty);
    this.trades.unshift({
      time: nowTimestamp(),
      user: acc.username,
      side: sideLabel,
      symbol: s.symbol,
      quantity: qty,
      price: execPrice,
      total: round2(qty * execPrice),
      pnl: 0,
    });
  }

  applySellHolding(acc, s, qty, execPrice, sideLabel, fromReserved) {
    const prevQty = acc.holdings[s.symbol] || 0;
    const avg = acc.avgCost[s.symbol] ?? execPrice;
    const pnl = round2((execPrice - avg) * qty);
    acc.realizedPnl = round2(acc.realizedPnl + pnl);
    const newQty = Math.max(0, prevQty - qty);
    if (newQty === 0) {
      delete acc.holdings[s.symbol];
      delete acc.avgCost[s.symbol];
    } else {
      acc.holdings[s.symbol] = newQty;
    }
    if (fromReserved) {
      acc.reservedShares[s.symbol] = Math.max(0, (acc.reservedShares[s.symbol] || 0) - qty);
    }
    acc.cash = round2(acc.cash + round2(execPrice * qty));
    this.trades.unshift({
      time: nowTimestamp(),
      user: acc.username,
      side: sideLabel,
      symbol: s.symbol,
      quantity: qty,
      price: execPrice,
      total: round2(qty * execPrice),
      pnl,
    });
  }

  updateLatestCandle(s, execPrice, qty) {
    const c = s.candles[s.candles.length - 1];
    if (!c) return;
    c.close = execPrice;
    c.high = Math.max(c.high, execPrice);
    c.low = Math.min(c.low, execPrice);
    c.volume += qty;
  }

  tick() {
    let anyExec = false;
    const ct = candleTimestamp();
    for (const s of this.stocks.values()) {
      s.previous = s.price;
      const drift = (Math.random() - 0.492) * 0.0065;
      const cand = Math.max(1.0, round2(s.price * (1 + drift)));
      const minBand = round2(s.open * (1 - CIRCUIT_BREAKER_PCT));
      const maxBand = round2(s.open * (1 + CIRCUIT_BREAKER_PCT));
      s.price = Math.max(minBand, Math.min(maxBand, cand));
      s.high = Math.max(s.high, s.price);
      s.low = Math.min(s.low, s.price);
      const tickVol = 15 + Math.floor(Math.random() * 80);
      s.volume += tickVol;
      s.candles.push({
        time: ct,
        open: s.previous,
        high: round2(Math.max(s.previous, s.price) * (1 + Math.random() * 0.001)),
        low: round2(Math.min(s.previous, s.price) * (1 - Math.random() * 0.001)),
        close: s.price,
        volume: tickVol,
      });
      if (s.candles.length > MAX_CANDLES) s.candles.shift();
    }

    for (const o of this.orders) {
      if (o.status !== 'OPEN' && o.status !== 'PARTIAL') continue;
      const s = this.stocks.get(o.symbol);
      const acc = this.accounts.get(o.user);
      if (!s || !acc) continue;
      const rem = o.quantity - o.filled;
      if (rem <= 0) continue;

      if (o.type === 'LIMIT_BUY' && s.price <= o.limitPrice) {
        const reserved = round2(rem * o.limitPrice);
        const actualCost = round2(rem * s.price);
        acc.reservedCash = Math.max(0, round2(acc.reservedCash - reserved));
        acc.cash = round2(acc.cash + (reserved - actualCost));
        this.applyBuyHolding(acc, s, rem, s.price, 'LIMIT_BUY');
        o.filled += rem;
        o.status = 'FILLED';
        s.volume += rem;
        anyExec = true;
      } else if (o.type === 'LIMIT_SELL' && s.price >= o.limitPrice) {
        this.applySellHolding(acc, s, rem, s.price, 'LIMIT_SELL', true);
        o.filled += rem;
        o.status = 'FILLED';
        s.volume += rem;
        anyExec = true;
      } else if (o.type === 'STOP_SELL' && s.price <= o.limitPrice) {
        this.applySellHolding(acc, s, rem, s.price, 'STOP_SELL', true);
        o.filled += rem;
        o.status = 'FILLED';
        s.volume += rem;
        anyExec = true;
      }
    }

    const ts = nowTimestamp();
    for (const al of this.alerts) {
      if (al.status === 'TRIGGERED') continue;
      const s = this.stocks.get(al.symbol);
      if (!s) continue;
      if ((al.condition === 'ABOVE' && s.price >= al.targetPrice) || (al.condition === 'BELOW' && s.price <= al.targetPrice)) {
        al.status = 'TRIGGERED';
        al.timestamp = ts;
      }
    }

    this.refreshMarketMaker();
    if (anyExec) this.savePersistence();
  }

  leaderboard() {
    const list = [...this.accounts.values()].map((acc) => {
      let hv = 0;
      for (const [sym, qty] of Object.entries(acc.holdings)) {
        const s = this.stocks.get(sym);
        if (s && qty > 0) hv += s.price * qty;
      }
      const netWorth = round2(acc.cash + acc.reservedCash + hv);
      const roiPct = round2(((netWorth - STARTING_CASH) / STARTING_CASH) * 100);
      const trades = this.trades.filter((t) => t.user === acc.username).length;
      return { username: acc.username, netWorth, roiPct, realizedPnl: round2(acc.realizedPnl), trades };
    });
    list.sort((a, b) => b.netWorth - a.netWorth);
    return { ok: true, traders: list.map((t, i) => ({ rank: i + 1, ...t })) };
  }

  loadPersistence() {
    try {
      fs.mkdirSync(DATA_DIR, { recursive: true });
      if (fs.existsSync(this.accountsFile)) {
        for (const line of fs.readFileSync(this.accountsFile, 'utf8').split(/\r?\n/)) {
          if (!line.trim()) continue;
          const p = line.split(',');
          if (p.length < 3) continue;
          const acc = {
            username: p[0],
            passwordHash: p[1],
            cash: Number(p[2]) || STARTING_CASH,
            reservedCash: 0,
            realizedPnl: 0,
            holdings: {},
            reservedShares: {},
            avgCost: {},
            watchlist: new Set(['TCS', 'RELIANCE', 'HDFCBANK']),
          };
          let idx = 3;
          if (p[3]?.startsWith('PNL:')) {
            acc.realizedPnl = Number(p[3].slice(4)) || 0;
            idx = 4;
          }
          for (let i = idx; i < p.length; i++) {
            if (p[i].startsWith('WATCH:')) {
              const items = p[i].slice(6).split(';').filter(Boolean);
              if (items.length) acc.watchlist = new Set(items);
            } else {
              const h = p[i].split(':');
              if (h.length >= 2 && Number(h[1]) > 0) {
                acc.holdings[h[0]] = Number(h[1]);
                if (h.length >= 3) acc.avgCost[h[0]] = Number(h[2]);
              }
            }
          }
          this.accounts.set(acc.username, acc);
        }
      }
      if (fs.existsSync(this.tradesFile)) {
        for (const line of fs.readFileSync(this.tradesFile, 'utf8').split(/\r?\n/)) {
          const p = line.split(',');
          if (p.length < 7) continue;
          this.trades.push({
            time: p[0],
            user: p[1],
            side: p[2],
            symbol: p[3],
            quantity: Number(p[4]),
            price: Number(p[5]),
            total: Number(p[6]),
            pnl: Number(p[7] || 0),
          });
        }
      }
      if (fs.existsSync(this.ordersFile)) {
        let maxSeq = 1000;
        for (const line of fs.readFileSync(this.ordersFile, 'utf8').split(/\r?\n/)) {
          const p = line.split(',');
          if (p.length < 8) continue;
          const o = {
            id: p[0],
            time: p[1],
            user: p[2],
            type: p[3],
            symbol: p[4],
            quantity: Number(p[5]),
            filled: Number(p[6]),
            limitPrice: Number(p[7]),
            status: p[8] || 'OPEN',
          };
          this.orders.push(o);
          if (o.id.startsWith('ORD-')) maxSeq = Math.max(maxSeq, Number(o.id.slice(4)) || 1000);
        }
        this.nextOrderSeq = maxSeq + 1;
      }
      for (const o of this.orders) {
        if (o.status !== 'OPEN' && o.status !== 'PARTIAL') continue;
        const acc = this.accounts.get(o.user);
        if (!acc) continue;
        const rem = o.quantity - o.filled;
        if (o.type === 'LIMIT_BUY') acc.reservedCash = round2(acc.reservedCash + rem * o.limitPrice);
        else acc.reservedShares[o.symbol] = (acc.reservedShares[o.symbol] || 0) + rem;
      }
    } catch (e) {
      console.error('Persistence warning:', e.message);
    }
  }

  savePersistence() {
    try {
      fs.mkdirSync(DATA_DIR, { recursive: true });
      const accLines = [...this.accounts.values()].map((a) => {
        const cols = [a.username, a.passwordHash, fmt(a.cash), `PNL:${fmt(a.realizedPnl)}`];
        for (const [sym, qty] of Object.entries(a.holdings)) {
          cols.push(`${sym}:${qty}:${fmt(a.avgCost[sym] ?? 0)}`);
        }
        if (a.watchlist.size) cols.push(`WATCH:${[...a.watchlist].join(';')}`);
        return cols.join(',');
      });
      fs.writeFileSync(this.accountsFile, accLines.join('\n'), 'utf8');

      const tradeLines = this.trades.map((t) =>
        [t.time, t.user, t.side, t.symbol, t.quantity, fmt(t.price), fmt(t.total), fmt(t.pnl)].join(',')
      );
      fs.writeFileSync(this.tradesFile, tradeLines.join('\n'), 'utf8');

      const orderLines = this.orders.map((o) =>
        [o.id, o.time, o.user, o.type, o.symbol, o.quantity, o.filled, fmt(o.limitPrice), o.status].join(',')
      );
      fs.writeFileSync(this.ordersFile, orderLines.join('\n'), 'utf8');
    } catch (e) {
      console.error('Save warning:', e.message);
    }
  }
}

// ============================================================================
// TCP Bridge to Java TradeSphereServer (:5050) + Fallback Standalone Engine
// ============================================================================
const standalone = new StandaloneExchange();
setInterval(() => standalone.tick(), 2000).unref();

// Map web tokens -> { username, password, tcpClient? }
const sessions = new Map();

function tcpQuery(commands) {
  return new Promise((resolve, reject) => {
    const socket = net.createConnection({ host: JAVA_HOST, port: JAVA_PORT });
    socket.setTimeout(2500);
    let buffer = '';
    const responses = [];
    let idx = 0;

    socket.on('connect', () => {
      socket.write(`${commands[idx]}\n`);
    });
    socket.on('data', (chunk) => {
      buffer += chunk.toString('utf8');
      while (buffer.includes('\n')) {
        const nl = buffer.indexOf('\n');
        const line = buffer.slice(0, nl).replace(/\r$/, '');
        buffer = buffer.slice(nl + 1);
        responses.push(line);
        idx += 1;
        if (idx < commands.length) {
          socket.write(`${commands[idx]}\n`);
        } else {
          socket.write('QUIT\n');
          socket.end();
          resolve(responses);
        }
      }
    });
    socket.on('timeout', () => {
      socket.destroy();
      reject(new Error('Java TCP timeout'));
    });
    socket.on('error', (err) => reject(err));
  });
}

async function isJavaOnline() {
  try {
    const [res] = await tcpQuery(['PING']);
    return res === 'OK|PONG';
  } catch {
    return false;
  }
}

async function authedTcpCommand(session, cmd) {
  const res = await tcpQuery([`LOGIN|${session.username}|${session.password}`, cmd]);
  return res[1];
}

function parseProtocolMarket(raw) {
  const p = raw.split('|');
  const stocks = [];
  for (let i = 1; i < p.length; i++) {
    const r = p[i].split(',');
    if (r.length < 9) continue;
    stocks.push({
      symbol: r[0],
      company: r[1],
      price: Number(r[2]),
      previous: Number(r[3]),
      sector: r[4],
      open: Number(r[5]),
      high: Number(r[6]),
      low: Number(r[7]),
      volume: Number(r[8]),
    });
  }
  return { ok: true, stocks };
}

function parseProtocolDepth(raw) {
  const p = raw.split('|');
  if (p[0] !== 'OK') return { ok: false, error: raw.slice(4) };
  const parseLvls = (s) => (s === '-' || !s ? [] : s.split(';').map((x) => {
    const [price, quantity, orders] = x.split(',');
    return { price: Number(price), quantity: Number(quantity), orders: Number(orders) };
  }));
  return { ok: true, symbol: p[1], price: Number(p[2]), spread: Number(p[3]), bids: parseLvls(p[4]), asks: parseLvls(p[5]) };
}

function parseProtocolCandles(raw) {
  const p = raw.split('|');
  if (p[0] !== 'OK') return { ok: false, error: raw.slice(4) };
  const candles = [];
  for (let i = 2; i < p.length; i++) {
    const [time, open, high, low, close, volume] = p[i].split(',');
    candles.push({ time, open: Number(open), high: Number(high), low: Number(low), close: Number(close), volume: Number(volume) });
  }
  return { ok: true, symbol: p[1], candles };
}

function parseProtocolPortfolio(raw) {
  const p = raw.split('|');
  if (p[0] !== 'OK') return { ok: false, error: raw.slice(4) };
  const holdings = p[4] === '-' || !p[4] ? [] : p[4].split(';').map((x) => {
    const [symbol, quantity, lastPrice, marketValue, available, avgCost, unrealizedPnl, pnlPct] = x.split(',');
    return {
      symbol,
      quantity: Number(quantity),
      lastPrice: Number(lastPrice),
      marketValue: Number(marketValue),
      available: Number(available),
      avgCost: Number(avgCost),
      unrealizedPnl: Number(unrealizedPnl),
      pnlPct: Number(pnlPct),
    };
  });
  return {
    ok: true,
    cash: Number(p[1]),
    holdingsValue: Number(p[2]),
    netWorth: Number(p[3]),
    reservedCash: Number(p[5]),
    unrealizedPnl: Number(p[6]),
    realizedPnl: Number(p[7]),
    holdings,
  };
}

function sendJson(res, status, data) {
  const body = JSON.stringify(data);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Headers': 'Content-Type, X-Auth-Token',
    'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
  });
  res.end(body);
}

function readJsonBody(req) {
  return new Promise((resolve) => {
    let raw = '';
    req.on('data', (c) => { raw += c; });
    req.on('end', () => {
      try { resolve(raw ? JSON.parse(raw) : {}); } catch { resolve({}); }
    });
  });
}

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.mjs': 'application/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
};

const server = http.createServer(async (req, res) => {
  if (req.method === 'OPTIONS') {
    res.writeHead(204, {
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Allow-Headers': 'Content-Type, X-Auth-Token',
      'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    });
    res.end();
    return;
  }

  const url = new URL(req.url, `http://localhost:${HTTP_PORT}`);
  const p = url.pathname;
  const token = req.headers['x-auth-token'];
  const session = token ? sessions.get(token) : null;

  if (p.startsWith('/api/')) {
    const javaUp = await isJavaOnline();

    try {
      if (req.method === 'GET' && p === '/api/health') {
        return sendJson(res, 200, { ok: true, engine: javaUp ? 'java-tcp-bridge' : 'standalone-node-engine', tcpPort: JAVA_PORT });
      }
      if (req.method === 'GET' && p === '/api/snapshot') {
        const symbol = url.searchParams.get('symbol') || 'TCS';
        let snapshot;
        if (javaUp) {
          const [marketRaw, depthRaw, candlesRaw, leaderboardRaw] = await tcpQuery([
            'MARKET',
            `DEPTH|${symbol}`,
            `CANDLES|${symbol}`,
            'LEADERBOARD',
          ]);
          const leaderboard = leaderboardRaw.split('|').slice(1).map((row) => {
            const [rank, username, netWorth, roiPct, realizedPnl, trades] = row.split(',');
            return { rank: Number(rank), username, netWorth: Number(netWorth), roiPct: Number(roiPct), realizedPnl: Number(realizedPnl), trades: Number(trades) };
          });
          snapshot = {
            ok: true,
            health: { ok: true, engine: 'java-tcp-bridge', tcpPort: JAVA_PORT },
            market: parseProtocolMarket(marketRaw),
            depth: parseProtocolDepth(depthRaw),
            candles: parseProtocolCandles(candlesRaw),
            leaderboard: { ok: true, traders: leaderboard },
          };
          if (!snapshot.depth.ok) return sendJson(res, 400, snapshot.depth);
          if (session) {
            const [portfolioRaw, ordersRaw, historyRaw, watchlistRaw, alertsRaw] = await Promise.all([
              authedTcpCommand(session, 'PORTFOLIO'),
              authedTcpCommand(session, 'ORDERS'),
              authedTcpCommand(session, 'HISTORY'),
              authedTcpCommand(session, 'WATCHLIST'),
              authedTcpCommand(session, 'ALERTS'),
            ]);
            snapshot.portfolio = parseProtocolPortfolio(portfolioRaw);
            snapshot.orders = {
              ok: true,
              orders: ordersRaw.split('|').slice(1).filter(Boolean).map((row) => {
                const [id, time, type, symbol, quantity, filled, limitPrice, status] = row.split(',');
                return { id, time, type, symbol, quantity: Number(quantity), filled: Number(filled), limitPrice: Number(limitPrice), status };
              }),
            };
            snapshot.history = {
              ok: true,
              trades: historyRaw.split('|').slice(1).filter(Boolean).map((row) => {
                const [time, side, symbol, quantity, price, total, pnl] = row.split(',');
                return { time, side, symbol, quantity: Number(quantity), price: Number(price), total: Number(total), pnl: Number(pnl) };
              }),
            };
            const symbols = watchlistRaw.split('|')[1];
            snapshot.watchlist = { ok: true, symbols: symbols === '-' || !symbols ? [] : symbols.split(',') };
            snapshot.alerts = {
              ok: true,
              alerts: alertsRaw.split('|').slice(1).filter(Boolean).map((row) => {
                const [id, symbol, condition, targetPrice, status, timestamp] = row.split(',');
                return { id, symbol, condition, targetPrice: Number(targetPrice), status, timestamp };
              }),
            };
          }
        } else {
          const depth = standalone.depth(symbol);
          if (!depth.ok) return sendJson(res, 400, depth);
          snapshot = {
            ok: true,
            health: { ok: true, engine: 'standalone-node-engine' },
            market: standalone.market(),
            depth,
            candles: standalone.candles(symbol),
            leaderboard: standalone.leaderboard(),
          };
          if (session) {
            const user = session.username;
            const account = standalone.accounts.get(user);
            snapshot.portfolio = standalone.portfolio(user);
            snapshot.orders = { ok: true, orders: standalone.orders.filter((order) => order.user === user).slice(0, 100) };
            snapshot.history = { ok: true, trades: standalone.trades.filter((trade) => trade.user === user).slice(0, 100) };
            snapshot.watchlist = { ok: true, symbols: account ? [...account.watchlist] : [] };
            snapshot.alerts = { ok: true, alerts: standalone.alerts.filter((alert) => alert.user === user) };
          }
        }
        return sendJson(res, 200, snapshot);
      }
      if (req.method === 'POST' && p === '/api/register') {
        const body = await readJsonBody(req);
        if (javaUp) {
          const [r] = await tcpQuery([`REGISTER|${body.username}|${body.password}`]);
          return sendJson(res, r.startsWith('OK|') ? 200 : 400, r.startsWith('OK|') ? { ok: true, message: r.slice(3) } : { ok: false, error: r.slice(4) });
        }
        const r = standalone.register(body.username, body.password);
        return sendJson(res, r.ok ? 200 : 400, r);
      }
      if (req.method === 'POST' && p === '/api/login') {
        const body = await readJsonBody(req);
        if (javaUp) {
          const [r] = await tcpQuery([`LOGIN|${body.username}|${body.password}`]);
          if (!r.startsWith('OK|')) return sendJson(res, 400, { ok: false, error: r.slice(4) });
          const newTok = crypto.randomUUID();
          sessions.set(newTok, { username: r.slice(3), password: body.password });
          return sendJson(res, 200, { ok: true, token: newTok, username: r.slice(3) });
        }
        const r = standalone.login(body.username, body.password);
        if (!r.ok) return sendJson(res, 400, r);
        const newTok = crypto.randomUUID();
        sessions.set(newTok, { username: r.username, password: body.password });
        return sendJson(res, 200, { ok: true, token: newTok, username: r.username });
      }
      if (req.method === 'POST' && p === '/api/logout') {
        if (token) sessions.delete(token);
        return sendJson(res, 200, { ok: true });
      }
      if (req.method === 'GET' && p === '/api/market') {
        if (javaUp) {
          const [r] = await tcpQuery(['MARKET']);
          return sendJson(res, 200, parseProtocolMarket(r));
        }
        return sendJson(res, 200, standalone.market());
      }
      if (req.method === 'GET' && p === '/api/depth') {
        const sym = url.searchParams.get('symbol') || 'TCS';
        if (javaUp) {
          const [r] = await tcpQuery([`DEPTH|${sym}`]);
          return sendJson(res, r.startsWith('OK|') ? 200 : 400, parseProtocolDepth(r));
        }
        const r = standalone.depth(sym);
        return sendJson(res, r.ok ? 200 : 400, r);
      }
      if (req.method === 'GET' && p === '/api/candles') {
        const sym = url.searchParams.get('symbol') || 'TCS';
        if (javaUp) {
          const [r] = await tcpQuery([`CANDLES|${sym}`]);
          return sendJson(res, r.startsWith('OK|') ? 200 : 400, parseProtocolCandles(r));
        }
        const r = standalone.candles(sym);
        return sendJson(res, r.ok ? 200 : 400, r);
      }
      if (req.method === 'GET' && p === '/api/leaderboard') {
        if (javaUp) {
          const [r] = await tcpQuery(['LEADERBOARD']);
          const parts = r.split('|').slice(1).map((x) => {
            const [rank, username, netWorth, roiPct, realizedPnl, trades] = x.split(',');
            return { rank: Number(rank), username, netWorth: Number(netWorth), roiPct: Number(roiPct), realizedPnl: Number(realizedPnl), trades: Number(trades) };
          });
          return sendJson(res, 200, { ok: true, traders: parts });
        }
        return sendJson(res, 200, standalone.leaderboard());
      }

      if (!session) return sendJson(res, 401, { ok: false, error: 'Authentication required' });
      const user = session.username;

      if (req.method === 'GET' && p === '/api/portfolio') {
        if (javaUp) return sendJson(res, 200, parseProtocolPortfolio(await authedTcpCommand(session, 'PORTFOLIO')));
        return sendJson(res, 200, standalone.portfolio(user));
      }
      if (req.method === 'GET' && p === '/api/orders') {
        if (javaUp) {
          const raw = await authedTcpCommand(session, 'ORDERS');
          const orders = raw.split('|').slice(1).filter(Boolean).map((x) => {
            const [id, time, type, symbol, quantity, filled, limitPrice, status] = x.split(',');
            return { id, time, type, symbol, quantity: Number(quantity), filled: Number(filled), limitPrice: Number(limitPrice), status };
          });
          return sendJson(res, 200, { ok: true, orders });
        }
        return sendJson(res, 200, { ok: true, orders: standalone.orders.filter((o) => o.user === user).slice(0, 100) });
      }
      if (req.method === 'GET' && p === '/api/history') {
        if (javaUp) {
          const raw = await authedTcpCommand(session, 'HISTORY');
          const trades = raw.split('|').slice(1).filter(Boolean).map((x) => {
            const [time, side, symbol, quantity, price, total, pnl] = x.split(',');
            return { time, side, symbol, quantity: Number(quantity), price: Number(price), total: Number(total), pnl: Number(pnl) };
          });
          return sendJson(res, 200, { ok: true, trades });
        }
        return sendJson(res, 200, { ok: true, trades: standalone.trades.filter((t) => t.user === user).slice(0, 100) });
      }
      if (req.method === 'POST' && p === '/api/order') {
        const body = await readJsonBody(req);
        if (javaUp) {
          const type = String(body.type || body.side || 'BUY').toUpperCase();
          let cmd;
          if (type === 'LIMIT_BUY' || type === 'LIMIT_SELL') cmd = `${type}|${body.symbol}|${body.quantity}|${body.limitPrice}`;
          else if (type === 'STOP_SELL') cmd = `STOP_SELL|${body.symbol}|${body.quantity}|${body.stopPrice ?? body.limitPrice}`;
          else cmd = `${type}|${body.symbol}|${body.quantity}`;
          const r = await authedTcpCommand(session, cmd);
          return sendJson(res, r.startsWith('OK|') ? 200 : 400, r.startsWith('OK|') ? { ok: true, message: r.split('|')[1] } : { ok: false, error: r.slice(4) });
        }
        const r = standalone.placeOrder(user, body);
        return sendJson(res, r.ok ? 200 : 400, r);
      }
      if (req.method === 'POST' && p === '/api/orders/cancel') {
        const body = await readJsonBody(req);
        if (javaUp) {
          const r = await authedTcpCommand(session, `CANCEL|${body.orderId}`);
          return sendJson(res, r.startsWith('OK|') ? 200 : 400, r.startsWith('OK|') ? { ok: true, message: r.slice(3) } : { ok: false, error: r.slice(4) });
        }
        const r = standalone.cancelOrder(user, body.orderId);
        return sendJson(res, r.ok ? 200 : 400, r);
      }
      if (req.method === 'GET' && p === '/api/watchlist') {
        if (javaUp) {
          const raw = await authedTcpCommand(session, 'WATCHLIST');
          const syms = raw.split('|')[1];
          return sendJson(res, 200, { ok: true, symbols: syms === '-' || !syms ? [] : syms.split(',') });
        }
        const acc = standalone.accounts.get(user);
        return sendJson(res, 200, { ok: true, symbols: acc ? [...acc.watchlist] : [] });
      }
      if (req.method === 'POST' && p === '/api/watchlist') {
        const body = await readJsonBody(req);
        const sym = String(body.symbol || '').toUpperCase();
        if (javaUp) {
          const cmd = body.action === 'remove' ? `WATCH_REMOVE|${sym}` : `WATCH_ADD|${sym}`;
          const raw = await authedTcpCommand(session, cmd);
          if (!raw.startsWith('OK|')) return sendJson(res, 400, { ok: false, error: raw.slice(4) });
          const syms = raw.split('|')[1];
          return sendJson(res, 200, { ok: true, symbols: syms === '-' || !syms ? [] : syms.split(',') });
        }
        const acc = standalone.accounts.get(user);
        if (!acc || !standalone.stocks.has(sym)) return sendJson(res, 400, { ok: false, error: 'Invalid stock or account' });
        if (body.action === 'remove') acc.watchlist.delete(sym);
        else acc.watchlist.add(sym);
        standalone.savePersistence();
        return sendJson(res, 200, { ok: true, symbols: [...acc.watchlist] });
      }
      if (req.method === 'GET' && p === '/api/alerts') {
        if (javaUp) {
          const raw = await authedTcpCommand(session, 'ALERTS');
          const alerts = raw.split('|').slice(1).filter(Boolean).map((x) => {
            const [id, symbol, condition, targetPrice, status, timestamp] = x.split(',');
            return { id, symbol, condition, targetPrice: Number(targetPrice), status, timestamp };
          });
          return sendJson(res, 200, { ok: true, alerts });
        }
        return sendJson(res, 200, { ok: true, alerts: standalone.alerts.filter((a) => a.user === user) });
      }
      if (req.method === 'POST' && p === '/api/alerts') {
        const body = await readJsonBody(req);
        if (javaUp) {
          const r = await authedTcpCommand(session, `ALERT_ADD|${body.symbol}|${body.condition}|${body.targetPrice}`);
          return sendJson(res, r.startsWith('OK|') ? 200 : 400, r.startsWith('OK|') ? { ok: true, message: r.split('|')[1] } : { ok: false, error: r.slice(4) });
        }
        const sym = String(body.symbol || '').toUpperCase();
        const cond = String(body.condition || 'ABOVE').toUpperCase();
        const tp = round2(Number(body.targetPrice));
        if (!standalone.stocks.has(sym) || (cond !== 'ABOVE' && cond !== 'BELOW') || !Number.isFinite(tp) || tp <= 0) {
          return sendJson(res, 400, { ok: false, error: 'Invalid alert parameters' });
        }
        const al = { id: `ALT-${standalone.nextAlertSeq++}`, user, symbol: sym, condition: cond, targetPrice: tp, status: 'ACTIVE', timestamp: nowTimestamp() };
        standalone.alerts.unshift(al);
        return sendJson(res, 200, { ok: true, message: 'Alert created', alert: al });
      }
      if (req.method === 'POST' && p === '/api/alerts/delete') {
        const body = await readJsonBody(req);
        if (javaUp) {
          const r = await authedTcpCommand(session, `ALERT_DEL|${body.alertId}`);
          return sendJson(res, r.startsWith('OK|') ? 200 : 400, r.startsWith('OK|') ? { ok: true, message: r.slice(3) } : { ok: false, error: r.slice(4) });
        }
        const idx = standalone.alerts.findIndex((a) => a.id === body.alertId && a.user === user);
        if (idx === -1) return sendJson(res, 404, { ok: false, error: 'Alert not found' });
        standalone.alerts.splice(idx, 1);
        return sendJson(res, 200, { ok: true, message: 'Alert deleted' });
      }

      return sendJson(res, 404, { ok: false, error: 'API route not found' });
    } catch (err) {
      return sendJson(res, 500, { ok: false, error: err.message });
    }
  }

  // Static files
  let rel = p === '/' ? 'index.html' : p.slice(1);
  const full = path.resolve(__dirname, rel);
  if (!full.startsWith(__dirname) || !fs.existsSync(full) || fs.statSync(full).isDirectory()) {
    res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('Not found');
    return;
  }
  const ext = path.extname(full);
  res.writeHead(200, { 'Content-Type': MIME[ext] || 'application/octet-stream' });
  fs.createReadStream(full).pipe(res);
});

server.listen(HTTP_PORT, () => {
  console.log(`TradeSphere Web Terminal running at http://localhost:${HTTP_PORT}`);
  console.log(`Auto-bridging to Java TCP ${JAVA_HOST}:${JAVA_PORT} when online (standalone engine active otherwise).`);
});
