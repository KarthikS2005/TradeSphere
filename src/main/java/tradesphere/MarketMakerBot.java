package tradesphere;

import java.util.Random;

/**
 * Phase 5: Automated Market Maker liquidity simulator.
 * Maintains realistic bid and ask book depth around each stock's live price
 * without distorting the human trader leaderboard.
 */
public final class MarketMakerBot {
    private static final Random RNG = new Random();

    private MarketMakerBot() {}

    public static void refreshLiquidity(Exchange exchange) {
        for (Exchange.Stock s : exchange.getStocksInternal()) {
            s.botBids.clear();
            s.botAsks.clear();
            double step = Math.max(0.25, Math.round(s.price * 0.0012 * 100.0) / 100.0);
            for (int lvl = 1; lvl <= 4; lvl++) {
                double bidPrice = Math.max(1.0, Math.round((s.price - step * lvl) * 100.0) / 100.0);
                double askPrice = Math.round((s.price + step * lvl) * 100.0) / 100.0;
                int bidQty = 35 + lvl * 25 + RNG.nextInt(40);
                int askQty = 35 + lvl * 25 + RNG.nextInt(40);
                int orders = 1 + RNG.nextInt(4);
                s.botBids.add(new Exchange.DepthLevel(bidPrice, bidQty, orders));
                s.botAsks.add(new Exchange.DepthLevel(askPrice, askQty, orders));
            }
        }
    }
}
