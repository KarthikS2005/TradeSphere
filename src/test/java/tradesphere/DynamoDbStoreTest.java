package tradesphere;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DynamoDbStoreTest {
    @Test
    void accountRoundTripPreservesPortfolioAndWatchlist() {
        Exchange.Account account = new Exchange.Account("student1", "password-hash");
        account.cash = 91000.25;
        account.realizedPnl = 125.50;
        account.holdings.put("TCS", 2);
        account.avgCost.put("TCS", 4000.25);
        account.watchlist.add("INFY");

        Exchange.Account restored = DynamoDbStore.accountFromItem(DynamoDbStore.accountItem(account));

        assertEquals(account.username, restored.username);
        assertEquals(account.passwordHash, restored.passwordHash);
        assertEquals(account.cash, restored.cash);
        assertEquals(account.realizedPnl, restored.realizedPnl);
        assertEquals(account.holdings, restored.holdings);
        assertEquals(account.avgCost, restored.avgCost);
        assertEquals(account.watchlist, restored.watchlist);
    }

    @Test
    void tradeRoundTripPreservesStableIdAndValues() {
        Exchange.Trade trade = new Exchange.Trade("student1", "BUY", "TCS", 2, 4000.25, 12.5);
        trade.time = "2026-12-08 10:00:00";

        Exchange.Trade restored = DynamoDbStore.tradeFromItem(DynamoDbStore.tradeItem(trade));

        assertEquals(trade.id, restored.id);
        assertEquals(trade.time, restored.time);
        assertEquals(trade.user, restored.user);
        assertEquals(trade.side, restored.side);
        assertEquals(trade.symbol, restored.symbol);
        assertEquals(trade.quantity, restored.quantity);
        assertEquals(trade.price, restored.price);
        assertEquals(trade.total, restored.total);
        assertEquals(trade.pnl, restored.pnl);
    }

    @Test
    void orderRoundTripPreservesEscrowState() {
        Exchange.Order order = new Exchange.Order("ORD-1001", "student1", "LIMIT_BUY", "TCS", 3, 3900.0);
        order.time = "2026-12-08 10:00:00";
        order.filledQty = 1;
        order.status = "PARTIAL";

        Exchange.Order restored = DynamoDbStore.orderFromItem(DynamoDbStore.orderItem(order));

        assertEquals(order.id, restored.id);
        assertEquals(order.time, restored.time);
        assertEquals(order.user, restored.user);
        assertEquals(order.type, restored.type);
        assertEquals(order.symbol, restored.symbol);
        assertEquals(order.quantity, restored.quantity);
        assertEquals(order.filledQty, restored.filledQty);
        assertEquals(order.limitPrice, restored.limitPrice);
        assertEquals(order.status, restored.status);
    }
}
