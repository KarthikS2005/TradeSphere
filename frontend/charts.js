/**
 * TradeSphere Interactive Canvas Chart (Candlestick + Area/SMA-5 + Volume + Crosshair)
 */
class PriceChart {
  constructor(canvas, readoutEl) {
    this.canvas = canvas;
    this.ctx = canvas.getContext('2d');
    this.readoutEl = readoutEl;
    this.candles = [];
    this.mode = 'candles'; // 'candles' | 'area'
    this.hoverIdx = -1;

    this.canvas.addEventListener('mousemove', (e) => this.onMove(e));
    this.canvas.addEventListener('mouseleave', () => {
      this.hoverIdx = -1;
      this.draw();
    });
    window.addEventListener('resize', () => this.draw());
  }

  setMode(mode) {
    this.mode = mode;
    this.draw();
  }

  setData(candles) {
    this.candles = Array.isArray(candles) ? candles : [];
    this.draw();
  }

  onMove(e) {
    if (!this.candles.length) return;
    const rect = this.canvas.getBoundingClientRect();
    const padL = 14;
    const padR = 68;
    const w = rect.width - padL - padR;
    const x = e.clientX - rect.left - padL;
    const ratio = Math.max(0, Math.min(0.999, x / Math.max(1, w)));
    this.hoverIdx = Math.floor(ratio * this.candles.length);
    this.draw();
  }

  draw() {
    const parent = this.canvas.parentElement;
    if (!parent) return;
    const dpr = window.devicePixelRatio || 1;
    const width = Math.max(300, parent.clientWidth);
    const height = Math.max(260, parent.clientHeight);

    if (this.canvas.width !== Math.floor(width * dpr) || this.canvas.height !== Math.floor(height * dpr)) {
      this.canvas.width = Math.floor(width * dpr);
      this.canvas.height = Math.floor(height * dpr);
    }

    const ctx = this.ctx;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, height);

    if (!this.candles.length) {
      ctx.fillStyle = '#8b9bb8';
      ctx.font = '12px sans-serif';
      ctx.fillText('Waiting for price ticks...', 20, 40);
      return;
    }

    const padL = 14;
    const padR = 68;
    const padT = 16;
    const padB = 26;
    const volH = 44;
    const plotW = width - padL - padR;
    const priceH = height - padT - padB - volH - 8;

    let minP = Infinity;
    let maxP = -Infinity;
    let maxV = 1;
    for (const c of this.candles) {
      minP = Math.min(minP, c.low);
      maxP = Math.max(maxP, c.high);
      maxV = Math.max(maxV, c.volume || 1);
    }
    const spread = Math.max(0.5, maxP - minP);
    minP -= spread * 0.08;
    maxP += spread * 0.08;

    const yOf = (p) => padT + ((maxP - p) / (maxP - minP)) * priceH;
    const step = plotW / this.candles.length;

    // Horizontal gridlines & right-side price axis
    ctx.strokeStyle = 'rgba(35, 47, 72, 0.7)';
    ctx.lineWidth = 1;
    ctx.font = '11px Consolas, monospace';
    ctx.fillStyle = '#8b9bb8';

    for (let i = 0; i <= 4; i++) {
      const y = padT + (priceH / 4) * i;
      const val = maxP - ((maxP - minP) / 4) * i;
      ctx.beginPath();
      ctx.moveTo(padL, y);
      ctx.lineTo(padL + plotW, y);
      ctx.stroke();
      ctx.fillText(`₹${val.toFixed(2)}`, padL + plotW + 6, y + 4);
    }

    // Volume bars at bottom
    const volBaseY = height - padB;
    this.candles.forEach((c, i) => {
      const x = padL + i * step + step * 0.18;
      const bw = Math.max(2, step * 0.64);
      const bh = ((c.volume || 0) / maxV) * volH;
      const up = c.close >= c.open;
      ctx.fillStyle = up ? 'rgba(16, 185, 129, 0.28)' : 'rgba(244, 63, 94, 0.28)';
      ctx.fillRect(x, volBaseY - bh, bw, bh);
    });

    if (this.mode === 'candles') {
      this.candles.forEach((c, i) => {
        const cx = padL + i * step + step * 0.5;
        const bw = Math.max(3, step * 0.58);
        const up = c.close >= c.open;
        const color = up ? '#10b981' : '#f43f5e';
        ctx.strokeStyle = color;
        ctx.fillStyle = color;

        // Wick
        ctx.beginPath();
        ctx.moveTo(cx, yOf(c.high));
        ctx.lineTo(cx, yOf(c.low));
        ctx.stroke();

        // Body
        const yOpen = yOf(c.open);
        const yClose = yOf(c.close);
        const top = Math.min(yOpen, yClose);
        const bodyH = Math.max(2, Math.abs(yClose - yOpen));
        ctx.fillRect(cx - bw / 2, top, bw, bodyH);
      });
    } else {
      // Area line chart
      const grad = ctx.createLinearGradient(0, padT, 0, padT + priceH);
      grad.addColorStop(0, 'rgba(59, 130, 246, 0.35)');
      grad.addColorStop(1, 'rgba(59, 130, 246, 0.0)');

      ctx.beginPath();
      this.candles.forEach((c, i) => {
        const x = padL + i * step + step * 0.5;
        const y = yOf(c.close);
        if (i === 0) ctx.moveTo(x, y);
        else ctx.lineTo(x, y);
      });
      ctx.strokeStyle = '#3b82f6';
      ctx.lineWidth = 2;
      ctx.stroke();

      ctx.lineTo(padL + (this.candles.length - 0.5) * step, padT + priceH);
      ctx.lineTo(padL + 0.5 * step, padT + priceH);
      ctx.closePath();
      ctx.fillStyle = grad;
      ctx.fill();

      // 5-period SMA overlay
      ctx.beginPath();
      this.candles.forEach((c, i) => {
        const slice = this.candles.slice(Math.max(0, i - 4), i + 1);
        const avg = slice.reduce((acc, item) => acc + item.close, 0) / slice.length;
        const x = padL + i * step + step * 0.5;
        const y = yOf(avg);
        if (i === 0) ctx.moveTo(x, y);
        else ctx.lineTo(x, y);
      });
      ctx.strokeStyle = '#f59e0b';
      ctx.lineWidth = 1.5;
      ctx.stroke();
    }

    // Time labels
    ctx.fillStyle = '#8b9bb8';
    ctx.font = '10px Consolas, monospace';
    const labelIdx = [0, Math.floor(this.candles.length / 2), this.candles.length - 1];
    for (const idx of new Set(labelIdx)) {
      if (!this.candles[idx]) continue;
      const x = padL + idx * step;
      ctx.fillText(this.candles[idx].time, Math.min(x, padL + plotW - 44), height - 6);
    }

    // Latest price marker
    const last = this.candles[this.candles.length - 1];
    const lastY = yOf(last.close);
    ctx.fillStyle = last.close >= last.open ? '#10b981' : '#f43f5e';
    ctx.fillRect(padL + plotW + 2, lastY - 9, 62, 18);
    ctx.fillStyle = '#fff';
    ctx.font = 'bold 10px Consolas, monospace';
    ctx.fillText(last.close.toFixed(2), padL + plotW + 6, lastY + 3);

    // Hover crosshair & readout
    const active = this.hoverIdx >= 0 ? this.candles[this.hoverIdx] : last;
    if (this.hoverIdx >= 0 && active) {
      const hx = padL + this.hoverIdx * step + step * 0.5;
      const hy = yOf(active.close);
      ctx.strokeStyle = 'rgba(230, 237, 247, 0.35)';
      ctx.setLineDash([4, 4]);
      ctx.beginPath();
      ctx.moveTo(hx, padT);
      ctx.lineTo(hx, volBaseY);
      ctx.moveTo(padL, hy);
      ctx.lineTo(padL + plotW, hy);
      ctx.stroke();
      ctx.setLineDash([]);
    }
    if (this.readoutEl && active) {
      this.readoutEl.textContent = `${active.time} | O:${active.open.toFixed(2)} H:${active.high.toFixed(2)} L:${active.low.toFixed(2)} C:${active.close.toFixed(2)} V:${active.volume}`;
    }
  }
}

window.TradeSpherePriceChart = PriceChart;
