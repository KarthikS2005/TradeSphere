package tradesphere;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Central synchronized exchange state shared by all TCP clients, HTTP gateway,
 * and market-maker liquidity simulation.
 *
 * Phases implemented:
 *  - Phase 1: Core accounts, SHA-256 auth, live market ticks, market orders, CSV persistence.
 *  - Phase 2: Price-time priority Limit Orders, Stop-Loss triggers, escrow reservations, Level-2 depth.
 *  - Phase 3: Cost-basis & Realized/Unrealized P&L, OHLCV candles, Watchlist, Price Alerts, Leaderboard, Circuit Breakers.
 *  - Phase 5: Automated Market Maker liquidity levels & audit logging.
 */
public class Exchange {
    public static final double STARTING_CASH = 100000.0;
    public static final double CIRCUIT_BREAKER_PCT = 0.15; // +/- 15% daily band
    private static final int MAX_CANDLES = 60;
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter CANDLE_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final Map<String, Account> accounts = new LinkedHashMap<>();
    private final Map<String, Stock> stocks = new LinkedHashMap<>();
    private final List<Trade> trades = new ArrayList<>();
    private final List<Order> orders = new ArrayList<>();
    private final List<PriceAlert> alerts = new ArrayList<>();
    private final Path dataDir = Paths.get(System.getenv().getOrDefault("TRADESPHERE_DATA_DIR", "data"));
    private final Path accountsFile = dataDir.resolve("accounts.csv");
    private final Path tradesFile = dataDir.resolve("trades.csv");
    private final Path ordersFile = dataDir.resolve("orders.csv");
    private final Random random = new Random();
    private DynamoDbStore dynamoDbStore;
    private long nextOrderSeq = 1001;
    private long nextAlertSeq = 101;
    private long lastTickMillis = System.currentTimeMillis();

    static class Account {
        String username, passwordHash;
        double cash = STARTING_CASH;
        double reservedCash = 0.0;
        double realizedPnl = 0.0;
        Map<String, Integer> holdings = new HashMap<>();
        Map<String, Integer> reservedShares = new HashMap<>();
        Map<String, Double> avgCost = new HashMap<>();
        Set<String> watchlist = new LinkedHashSet<>();

        Account(String u, String p) {
            username = u;
            passwordHash = p;
        }

        int availableShares(String symbol) {
            return Math.max(0, holdings.getOrDefault(symbol, 0) - reservedShares.getOrDefault(symbol, 0));
        }
    }

    static class Candle {
        String time;
        double open, high, low, close;
        long volume;

        Candle(String time, double open, double high, double low, double close, long volume) {
            this.time = time;
            this.open = open;
            this.high = high;
            this.low = low;
            this.close = close;
            this.volume = volume;
        }
    }

    static class DepthLevel {
        double price;
        int quantity;
        int orderCount;

        DepthLevel(double price, int quantity, int orderCount) {
            this.price = price;
            this.quantity = quantity;
            this.orderCount = orderCount;
        }
    }

    static class Stock {
        String symbol, company, sector;
        double openPrice, price, previous, high, low;
        long volume;
        final List<Candle> candles = new ArrayList<>();
        final List<DepthLevel> botBids = new ArrayList<>();
        final List<DepthLevel> botAsks = new ArrayList<>();

        Stock(String s, String c, String sector, double p) {
            this.symbol = s;
            this.company = c;
            this.sector = sector;
            this.openPrice = p;
            this.price = p;
            this.previous = p;
            this.high = p;
            this.low = p;
            this.volume = 0;
        }
    }

    static class Order {
        String id, time, user, type, symbol, status;
        int quantity, filledQty;
        double limitPrice;

        Order(String id, String user, String type, String symbol, int quantity, double limitPrice) {
            this.id = id;
            this.time = LocalDateTime.now().format(TS_FMT);
            this.user = user;
            this.type = type;
            this.symbol = symbol;
            this.quantity = quantity;
            this.filledQty = 0;
            this.limitPrice = limitPrice;
            this.status = "OPEN";
        }

        int remaining() {
            return Math.max(0, quantity - filledQty);
        }
    }

    static class PriceAlert {
        String id, user, symbol, condition, createdAt, triggeredAt;
        double targetPrice;
        boolean triggered;

        PriceAlert(String id, String user, String symbol, String condition, double targetPrice) {
            this.id = id;
            this.user = user;
            this.symbol = symbol;
            this.condition = condition;
            this.targetPrice = targetPrice;
            this.createdAt = LocalDateTime.now().format(TS_FMT);
            this.triggeredAt = "";
            this.triggered = false;
        }
    }

    static class Trade {
        String id, time, user, side, symbol;
        int quantity;
        double price, total, pnl;

        Trade(String u, String side, String sym, int q, double p, double pnl) {
            this.id = UUID.randomUUID().toString();
            this.time = LocalDateTime.now().format(TS_FMT);
            this.user = u;
            this.side = side;
            this.symbol = sym;
            this.quantity = q;
            this.price = p;
            this.total = round2(q * p);
            this.pnl = round2(pnl);
        }
    }

    public Exchange() {
        initStock("TCS", "Tata Consultancy Services", "IT Services", 3825.50);
        initStock("INFY", "Infosys", "IT Services", 1588.25);
        initStock("RELIANCE", "Reliance Industries", "Energy & Telecom", 2940.75);
        initStock("HDFCBANK", "HDFC Bank", "Banking", 1765.40);
        initStock("ITC", "ITC Limited", "FMCG", 468.90);
        initStock("WIPRO", "Wipro", "IT Services", 532.15);
        initStock("TATAMOTORS", "Tata Motors", "Automotive", 914.60);
        initStock("SBIN", "State Bank of India", "Banking", 812.35);

        String storageMode = System.getenv().getOrDefault("TRADESPHERE_STORAGE", "csv").trim();
        if ("dynamodb".equalsIgnoreCase(storageMode)) {
            String region = System.getenv().getOrDefault("AWS_REGION", "ap-south-1");
            String tableName = System.getenv().getOrDefault("TRADESPHERE_DYNAMODB_TABLE", "TradeSphere");
            dynamoDbStore = new DynamoDbStore(region, tableName);
            try {
                Files.createDirectories(dataDir);
                DynamoDbStore.LoadedState state = dynamoDbStore.loadState();
                for (Account account : state.accounts) {
                    accounts.put(account.username, account);
                }
                trades.addAll(state.trades);
                orders.addAll(state.orders);
                if (!state.legacyImportComplete) {
                    loadAccounts(true);
                    loadTrades(true);
                    loadOrders(true);
                    sortPersistedState();
                    reconcileEscrow();
                    saveAccounts();
                    saveTrades();
                    saveOrders();
                    dynamoDbStore.markLegacyImportComplete();
                } else {
                    sortPersistedState();
                    reconcileEscrow();
                }
                Runtime.getRuntime().addShutdownHook(new Thread(dynamoDbStore::close, "dynamodb-client-shutdown"));
            } catch (IOException | RuntimeException e) {
                dynamoDbStore.close();
                throw new IllegalStateException("Could not initialize DynamoDB persistence: " + e.getMessage(), e);
            }
        } else if ("csv".equalsIgnoreCase(storageMode)) {
            try {
                Files.createDirectories(dataDir);
                loadAccounts();
                loadTrades();
                loadOrders();
                reconcileEscrow();
            } catch (IOException e) {
                throw new IllegalStateException("Could not load CSV persistence: " + e.getMessage(), e);
            }
        } else {
            throw new IllegalArgumentException("TRADESPHERE_STORAGE must be either csv or dynamodb");
        }
        MarketMakerBot.refreshLiquidity(this);
    }

    private void initStock(String sym, String company, String sector, double basePrice) {
        Stock s = new Stock(sym, company, sector, basePrice);
        // Seed 24 historical intraday candles for rich initial charts
        double p = basePrice * (0.985 + random.nextDouble() * 0.03);
        LocalDateTime t = LocalDateTime.now().minusSeconds(24L * 2L);
        for (int i = 0; i < 24; i++) {
            double o = round2(p);
            double delta = (random.nextDouble() - 0.49) * 0.008;
            double c = Math.max(1.0, round2(o * (1.0 + delta)));
            double hi = round2(Math.max(o, c) * (1.0 + random.nextDouble() * 0.003));
            double lo = round2(Math.min(o, c) * (1.0 - random.nextDouble() * 0.003));
            long vol = 120 + random.nextInt(450);
            s.candles.add(new Candle(t.plusSeconds(i * 2L).format(CANDLE_FMT), o, hi, lo, c, vol));
            s.high = Math.max(s.high, hi);
            s.low = Math.min(s.low, lo);
            s.volume += vol;
            p = c;
        }
        s.previous = s.candles.get(s.candles.size() - 2).close;
        s.price = s.candles.get(s.candles.size() - 1).close;
        s.openPrice = s.candles.get(0).open;
        stocks.put(sym, s);
    }

    Collection<Stock> getStocksInternal() {
        return stocks.values();
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String hash(String s) {
        try {
            byte[] b = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(b);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void logAuditEvent(String eventType, String user, String side, String symbol, int quantity, double price) {
        StringBuilder event = new StringBuilder("{\"eventType\":\"")
                .append(jsonEscape(eventType))
                .append("\",\"timestamp\":\"")
                .append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                .append("\",\"username\":\"")
                .append(jsonEscape(user))
                .append('"');
        if (side != null) {
            event.append(",\"side\":\"").append(jsonEscape(side))
                    .append("\",\"symbol\":\"").append(jsonEscape(symbol))
                    .append("\",\"quantity\":").append(quantity)
                    .append(",\"price\":").append(String.format(Locale.ROOT, "%.2f", price));
        }
        System.out.println(event.append('}'));
    }

    private static String jsonEscape(String value) {
        return value == null ? "" : value.replaceAll("\\p{Cntrl}", " ").replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public synchronized String register(String user, String pass) {
        String res = doRegister(user, pass);
        if (res.startsWith("ERR|")) audit("REGISTER_FAILED", user, res);
        return res;
    }

    private String doRegister(String user, String pass) {
        if (user == null || pass == null) return "ERR|Invalid registration input";
        user = user.trim();
        if (!user.matches("[A-Za-z0-9_]{3,20}") || pass.length() < 4) {
            return "ERR|Use a 3-20 character alphanumeric username and password of at least 4 characters";
        }
        if (accounts.containsKey(user)) return "ERR|Username already exists";
        Account a = new Account(user, hash(pass));
        a.watchlist.add("TCS");
        a.watchlist.add("RELIANCE");
        a.watchlist.add("HDFCBANK");
        accounts.put(user, a);
        saveAccounts();
        logAuditEvent("USER_REGISTERED", user, null, null, 0, 0.0);
        return "OK|Account created. Starting virtual cash: 100000.00";
    }

    public synchronized String login(String user, String pass) {
        String res = doLogin(user, pass);
        if (res.startsWith("ERR|")) audit("LOGIN_FAILED", user, res);
        return res;
    }

    static void audit(String type, String user, String detail) {
        System.out.println("{\"eventType\":\"" + type + "\",\"timestamp\":\"" + LocalDateTime.now()
                + "\",\"username\":\"" + jsonEscape(user) + "\",\"detail\":\"" + jsonEscape(detail) + "\"}");
    }

    private String doLogin(String user, String pass) {
        if (user == null || pass == null) return "ERR|Invalid credentials";
        Account a = accounts.get(user.trim());
        if (a == null || !a.passwordHash.equals(hash(pass))) {
            return "ERR|Invalid username or password";
        }
        if (dynamoDbStore != null) dynamoDbStore.saveLogin(a.username);
        logAuditEvent("LOGIN_SUCCESS", a.username, null, null, 0, 0.0);
        return "OK|" + a.username;
    }

    public synchronized String market() {
        StringBuilder b = new StringBuilder("OK");
        for (Stock s : stocks.values()) {
            b.append("|")
             .append(s.symbol).append(",")
             .append(s.company.replace(",", " ")).append(",")
             .append(fmt(s.price)).append(",")
             .append(fmt(s.previous)).append(",")
             .append(s.sector.replace(",", " ")).append(",")
             .append(fmt(s.openPrice)).append(",")
             .append(fmt(s.high)).append(",")
             .append(fmt(s.low)).append(",")
             .append(s.volume);
        }
        return b.toString();
    }

    public synchronized String portfolio(String user) {
        Account a = accounts.get(user);
        if (a == null) return "ERR|Account not found";
        double holdingsValue = 0.0;
        double unrealizedPnl = 0.0;
        StringBuilder rows = new StringBuilder();
        for (Map.Entry<String, Integer> h : a.holdings.entrySet()) {
            int totalQty = h.getValue();
            Stock s = stocks.get(h.getKey());
            if (s != null && totalQty > 0) {
                int avail = a.availableShares(s.symbol);
                double avg = a.avgCost.getOrDefault(s.symbol, s.price);
                double mv = round2(s.price * totalQty);
                double uPnl = round2((s.price - avg) * totalQty);
                double pnlPct = avg > 0 ? ((s.price - avg) / avg) * 100.0 : 0.0;
                holdingsValue += mv;
                unrealizedPnl += uPnl;
                if (rows.length() > 0) rows.append(";");
                rows.append(s.symbol).append(",")
                    .append(totalQty).append(",")
                    .append(fmt(s.price)).append(",")
                    .append(fmt(mv)).append(",")
                    .append(avail).append(",")
                    .append(fmt(avg)).append(",")
                    .append(fmt(uPnl)).append(",")
                    .append(fmt(pnlPct));
            }
        }
        double netWorth = round2(a.cash + a.reservedCash + holdingsValue);
        return "OK|" + fmt(a.cash) + "|" + fmt(holdingsValue) + "|" + fmt(netWorth) + "|"
             + (rows.length() == 0 ? "-" : rows) + "|"
             + fmt(a.reservedCash) + "|" + fmt(unrealizedPnl) + "|" + fmt(a.realizedPnl);
    }

    /** Phase 1/2 Market Order execution (BUY or SELL). */
    public synchronized String order(String user, String side, String symbol, int qty) {
        Account a = accounts.get(user);
        Stock s = stocks.get(symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT));
        if (a == null) return "ERR|Please log in again";
        if (s == null) return "ERR|Unknown stock symbol";
        if (qty < 1 || qty > 100000) return "ERR|Quantity must be between 1 and 100000";
        if (!"BUY".equals(side) && !"SELL".equals(side)) return "ERR|Unsupported market order side";

        double execPrice = s.price;
        double total = round2(execPrice * qty);
        double pnl = 0.0;

        if ("BUY".equals(side)) {
            if (a.cash + 1e-8 < total) return "ERR|Insufficient available virtual cash";
            applyBuyFill(a, s, qty, execPrice, "BUY");
        } else {
            int avail = a.availableShares(s.symbol);
            if (avail < qty) return "ERR|Insufficient available shares (check open sell orders)";
            pnl = applySellFill(a, s, qty, execPrice, "SELL", false);
        }

        s.volume += qty;
        updateLatestCandle(s, execPrice, qty);
        saveAccounts();
        saveTrades();
        return "OK|" + side + " order executed|" + qty + "|" + s.symbol + "|" + fmt(execPrice) + "|" + fmt(total) + "|" + fmt(pnl);
    }

    /** Phase 2 Limit Order placement (LIMIT_BUY or LIMIT_SELL). */
    public synchronized String limitOrder(String user, String side, String symbol, int qty, double limitPrice) {
        Account a = accounts.get(user);
        Stock s = stocks.get(symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT));
        if (a == null) return "ERR|Please log in again";
        if (s == null) return "ERR|Unknown stock symbol";
        if (qty < 1 || qty > 100000) return "ERR|Quantity must be between 1 and 100000";
        limitPrice = round2(limitPrice);
        if (limitPrice <= 0) return "ERR|Limit price must be greater than 0";
        if (!"LIMIT_BUY".equals(side) && !"LIMIT_SELL".equals(side)) return "ERR|Use LIMIT_BUY or LIMIT_SELL";

        // Circuit breaker check
        double minBand = round2(s.openPrice * (1.0 - CIRCUIT_BREAKER_PCT));
        double maxBand = round2(s.openPrice * (1.0 + CIRCUIT_BREAKER_PCT));
        if (limitPrice < minBand || limitPrice > maxBand) {
            return "ERR|Price outside +/-15% circuit band (" + fmt(minBand) + " - " + fmt(maxBand) + ")";
        }

        if ("LIMIT_BUY".equals(side)) {
            double needed = round2(limitPrice * qty);
            if (a.cash + 1e-8 < needed) return "ERR|Insufficient available cash for limit buy escrow";

            // Immediately marketable if limitPrice >= current market price
            if (limitPrice >= s.price) {
                double execPrice = s.price;
                applyBuyFill(a, s, qty, execPrice, "LIMIT_BUY");
                Order filled = new Order("ORD-" + (nextOrderSeq++), user, side, s.symbol, qty, limitPrice);
                filled.filledQty = qty;
                filled.status = "FILLED";
                orders.add(0, filled);
                s.volume += qty;
                updateLatestCandle(s, execPrice, qty);
                saveAccounts();
                saveTrades();
                saveOrders();
                return "OK|LIMIT_BUY filled immediately at market|" + filled.id + "|" + qty + "|" + s.symbol + "|" + fmt(execPrice);
            }

            // Otherwise lock cash in escrow and rest in order book
            a.cash = round2(a.cash - needed);
            a.reservedCash = round2(a.reservedCash + needed);
            Order o = new Order("ORD-" + (nextOrderSeq++), user, side, s.symbol, qty, limitPrice);
            orders.add(0, o);
            saveAccounts();
            saveOrders();
            return "OK|LIMIT_BUY placed in order book|" + o.id + "|" + qty + "|" + s.symbol + "|" + fmt(limitPrice);
        } else {
            int avail = a.availableShares(s.symbol);
            if (avail < qty) return "ERR|Insufficient available shares to place limit sell";

            if (limitPrice <= s.price) {
                double execPrice = s.price;
                applySellFill(a, s, qty, execPrice, "LIMIT_SELL", false);
                Order filled = new Order("ORD-" + (nextOrderSeq++), user, side, s.symbol, qty, limitPrice);
                filled.filledQty = qty;
                filled.status = "FILLED";
                orders.add(0, filled);
                s.volume += qty;
                updateLatestCandle(s, execPrice, qty);
                saveAccounts();
                saveTrades();
                saveOrders();
                return "OK|LIMIT_SELL filled immediately at market|" + filled.id + "|" + qty + "|" + s.symbol + "|" + fmt(execPrice);
            }

            a.reservedShares.put(s.symbol, a.reservedShares.getOrDefault(s.symbol, 0) + qty);
            Order o = new Order("ORD-" + (nextOrderSeq++), user, side, s.symbol, qty, limitPrice);
            orders.add(0, o);
            saveAccounts();
            saveOrders();
            return "OK|LIMIT_SELL placed in order book|" + o.id + "|" + qty + "|" + s.symbol + "|" + fmt(limitPrice);
        }
    }

    /** Phase 2 Stop-Loss Sell Order placement (STOP_SELL). */
    public synchronized String stopOrder(String user, String symbol, int qty, double stopPrice) {
        Account a = accounts.get(user);
        Stock s = stocks.get(symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT));
        if (a == null) return "ERR|Please log in again";
        if (s == null) return "ERR|Unknown stock symbol";
        if (qty < 1 || qty > 100000) return "ERR|Quantity must be between 1 and 100000";
        stopPrice = round2(stopPrice);
        if (stopPrice <= 0) return "ERR|Stop price must be greater than 0";
        if (a.availableShares(s.symbol) < qty) return "ERR|Insufficient available shares for stop-loss";

        if (s.price <= stopPrice) {
            double execPrice = s.price;
            applySellFill(a, s, qty, execPrice, "STOP_SELL", false);
            Order filled = new Order("ORD-" + (nextOrderSeq++), user, "STOP_SELL", s.symbol, qty, stopPrice);
            filled.filledQty = qty;
            filled.status = "FILLED";
            orders.add(0, filled);
            s.volume += qty;
            updateLatestCandle(s, execPrice, qty);
            saveAccounts();
            saveTrades();
            saveOrders();
            return "OK|STOP_SELL triggered immediately|" + filled.id + "|" + qty + "|" + s.symbol + "|" + fmt(execPrice);
        }

        a.reservedShares.put(s.symbol, a.reservedShares.getOrDefault(s.symbol, 0) + qty);
        Order o = new Order("ORD-" + (nextOrderSeq++), user, "STOP_SELL", s.symbol, qty, stopPrice);
        orders.add(0, o);
        saveAccounts();
        saveOrders();
        return "OK|STOP_SELL armed|" + o.id + "|" + qty + "|" + s.symbol + "|" + fmt(stopPrice);
    }

    public synchronized String cancelOrder(String user, String orderId) {
        Account a = accounts.get(user);
        if (a == null) return "ERR|Please log in again";
        for (Order o : orders) {
            if (o.id.equals(orderId) && o.user.equals(user)) {
                if (!"OPEN".equals(o.status) && !"PARTIAL".equals(o.status)) {
                    return "ERR|Order is already " + o.status;
                }
                int rem = o.remaining();
                if ("LIMIT_BUY".equals(o.type)) {
                    double refund = round2(rem * o.limitPrice);
                    a.reservedCash = Math.max(0.0, round2(a.reservedCash - refund));
                    a.cash = round2(a.cash + refund);
                } else {
                    int res = a.reservedShares.getOrDefault(o.symbol, 0);
                    a.reservedShares.put(o.symbol, Math.max(0, res - rem));
                }
                o.status = "CANCELLED";
                saveAccounts();
                saveOrders();
                return "OK|Order " + orderId + " cancelled";
            }
        }
        return "ERR|Order not found";
    }

    public synchronized String orders(String user) {
        StringBuilder b = new StringBuilder("OK");
        int count = 0;
        for (Order o : orders) {
            if (o.user.equals(user) && count++ < 100) {
                b.append("|")
                 .append(o.id).append(",")
                 .append(o.time).append(",")
                 .append(o.type).append(",")
                 .append(o.symbol).append(",")
                 .append(o.quantity).append(",")
                 .append(o.filledQty).append(",")
                 .append(fmt(o.limitPrice)).append(",")
                 .append(o.status);
            }
        }
        return b.toString();
    }

    /** Phase 2 Level-2 Order Book Depth combining user resting orders + MarketMakerBot quotes. */
    public synchronized String depth(String symbol) {
        Stock s = stocks.get(symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT));
        if (s == null) return "ERR|Unknown stock symbol";

        TreeMap<Double, int[]> bidMap = new TreeMap<>(Collections.reverseOrder());
        TreeMap<Double, int[]> askMap = new TreeMap<>();

        for (DepthLevel lvl : s.botBids) {
            bidMap.computeIfAbsent(lvl.price, k -> new int[2]);
            bidMap.get(lvl.price)[0] += lvl.quantity;
            bidMap.get(lvl.price)[1] += lvl.orderCount;
        }
        for (DepthLevel lvl : s.botAsks) {
            askMap.computeIfAbsent(lvl.price, k -> new int[2]);
            askMap.get(lvl.price)[0] += lvl.quantity;
            askMap.get(lvl.price)[1] += lvl.orderCount;
        }

        for (Order o : orders) {
            if (!o.symbol.equals(s.symbol)) continue;
            if (!"OPEN".equals(o.status) && !"PARTIAL".equals(o.status)) continue;
            int rem = o.remaining();
            if ("LIMIT_BUY".equals(o.type)) {
                bidMap.computeIfAbsent(o.limitPrice, k -> new int[2]);
                bidMap.get(o.limitPrice)[0] += rem;
                bidMap.get(o.limitPrice)[1] += 1;
            } else if ("LIMIT_SELL".equals(o.type)) {
                askMap.computeIfAbsent(o.limitPrice, k -> new int[2]);
                askMap.get(o.limitPrice)[0] += rem;
                askMap.get(o.limitPrice)[1] += 1;
            }
        }

        StringBuilder bids = new StringBuilder();
        int bCount = 0;
        for (var e : bidMap.entrySet()) {
            if (bCount++ >= 6) break;
            if (bids.length() > 0) bids.append(";");
            bids.append(fmt(e.getKey())).append(",").append(e.getValue()[0]).append(",").append(e.getValue()[1]);
        }

        StringBuilder asks = new StringBuilder();
        int aCount = 0;
        for (var e : askMap.entrySet()) {
            if (aCount++ >= 6) break;
            if (asks.length() > 0) asks.append(";");
            asks.append(fmt(e.getKey())).append(",").append(e.getValue()[0]).append(",").append(e.getValue()[1]);
        }

        double bestBid = bidMap.isEmpty() ? s.price : bidMap.firstKey();
        double bestAsk = askMap.isEmpty() ? s.price : askMap.firstKey();
        double spread = Math.max(0.0, round2(bestAsk - bestBid));

        return "OK|" + s.symbol + "|" + fmt(s.price) + "|" + fmt(spread) + "|"
             + (bids.length() == 0 ? "-" : bids) + "|"
             + (asks.length() == 0 ? "-" : asks);
    }

    /** Phase 3 OHLCV Candles for chart visualization. */
    public synchronized String candles(String symbol) {
        Stock s = stocks.get(symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT));
        if (s == null) return "ERR|Unknown stock symbol";
        StringBuilder b = new StringBuilder("OK|").append(s.symbol);
        for (Candle c : s.candles) {
            b.append("|")
             .append(c.time).append(",")
             .append(fmt(c.open)).append(",")
             .append(fmt(c.high)).append(",")
             .append(fmt(c.low)).append(",")
             .append(fmt(c.close)).append(",")
             .append(c.volume);
        }
        return b.toString();
    }

    public synchronized String watchlist(String user) {
        Account a = accounts.get(user);
        if (a == null) return "ERR|Account not found";
        return "OK|" + (a.watchlist.isEmpty() ? "-" : String.join(",", a.watchlist));
    }

    public synchronized String watchAdd(String user, String symbol) {
        Account a = accounts.get(user);
        String sym = symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        if (a == null) return "ERR|Account not found";
        if (!stocks.containsKey(sym)) return "ERR|Unknown stock symbol";
        a.watchlist.add(sym);
        saveAccounts();
        return watchlist(user);
    }

    public synchronized String watchRemove(String user, String symbol) {
        Account a = accounts.get(user);
        String sym = symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        if (a == null) return "ERR|Account not found";
        a.watchlist.remove(sym);
        saveAccounts();
        return watchlist(user);
    }

    public synchronized String alerts(String user) {
        StringBuilder b = new StringBuilder("OK");
        for (PriceAlert al : alerts) {
            if (al.user.equals(user)) {
                b.append("|")
                 .append(al.id).append(",")
                 .append(al.symbol).append(",")
                 .append(al.condition).append(",")
                 .append(fmt(al.targetPrice)).append(",")
                 .append(al.triggered ? "TRIGGERED" : "ACTIVE").append(",")
                 .append(al.triggered ? al.triggeredAt : al.createdAt);
            }
        }
        return b.toString();
    }

    public synchronized String addAlert(String user, String symbol, String condition, double targetPrice) {
        Account a = accounts.get(user);
        String sym = symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        String cond = condition == null ? "" : condition.trim().toUpperCase(Locale.ROOT);
        if (a == null) return "ERR|Please log in again";
        if (!stocks.containsKey(sym)) return "ERR|Unknown stock symbol";
        if (!"ABOVE".equals(cond) && !"BELOW".equals(cond)) return "ERR|Condition must be ABOVE or BELOW";
        if (targetPrice <= 0) return "ERR|Target price must be positive";

        PriceAlert al = new PriceAlert("ALT-" + (nextAlertSeq++), user, sym, cond, round2(targetPrice));
        alerts.add(0, al);
        return "OK|Alert created|" + al.id;
    }

    public synchronized String deleteAlert(String user, String alertId) {
        Iterator<PriceAlert> it = alerts.iterator();
        while (it.hasNext()) {
            PriceAlert al = it.next();
            if (al.user.equals(user) && al.id.equals(alertId)) {
                it.remove();
                return "OK|Alert removed";
            }
        }
        return "ERR|Alert not found";
    }

    /** Phase 3 Global Trader Leaderboard. */
    public synchronized String leaderboard() {
        List<String[]> rows = new ArrayList<>();
        for (Account a : accounts.values()) {
            double holdingsVal = 0.0;
            for (var h : a.holdings.entrySet()) {
                Stock s = stocks.get(h.getKey());
                if (s != null && h.getValue() > 0) holdingsVal += s.price * h.getValue();
            }
            double netWorth = round2(a.cash + a.reservedCash + holdingsVal);
            double roiPct = ((netWorth - STARTING_CASH) / STARTING_CASH) * 100.0;
            long tradeCount = trades.stream().filter(t -> t.user.equals(a.username)).count();
            rows.add(new String[]{
                a.username,
                String.valueOf(netWorth),
                fmt(netWorth),
                fmt(roiPct),
                fmt(a.realizedPnl),
                String.valueOf(tradeCount)
            });
        }
        rows.sort((r1, r2) -> Double.compare(Double.parseDouble(r2[1]), Double.parseDouble(r1[1])));

        StringBuilder b = new StringBuilder("OK");
        int rank = 1;
        for (String[] r : rows) {
            b.append("|")
             .append(rank++).append(",")
             .append(r[0]).append(",")
             .append(r[2]).append(",")
             .append(r[3]).append(",")
             .append(r[4]).append(",")
             .append(r[5]);
        }
        return b.toString();
    }

    public synchronized String history(String user) {
        StringBuilder b = new StringBuilder("OK");
        int count = 0;
        for (Trade t : trades) {
            if (t.user.equals(user) && count++ < 100) {
                b.append("|")
                 .append(t.time.replace("|", " ")).append(",")
                 .append(t.side).append(",")
                 .append(t.symbol).append(",")
                 .append(t.quantity).append(",")
                 .append(fmt(t.price)).append(",")
                 .append(fmt(t.total)).append(",")
                 .append(fmt(t.pnl));
            }
        }
        return b.toString();
    }

    /** Market tick: random walk within circuit bands, OHLCV update, order matching, alerts & MM refresh. */
    public synchronized boolean tickIfDue() {
        if (System.currentTimeMillis() - lastTickMillis < 2000) return false;
        tick();
        return true;
    }

    public synchronized void tick() {
        lastTickMillis = System.currentTimeMillis();
        boolean anyExec = false;
        String candleTime = LocalDateTime.now().format(CANDLE_FMT);

        for (Stock s : stocks.values()) {
            s.previous = s.price;
            double drift = (random.nextDouble() - 0.492) * 0.0065;
            double candidate = Math.max(1.0, round2(s.price * (1.0 + drift)));
            double minBand = round2(s.openPrice * (1.0 - CIRCUIT_BREAKER_PCT));
            double maxBand = round2(s.openPrice * (1.0 + CIRCUIT_BREAKER_PCT));
            s.price = Math.max(minBand, Math.min(maxBand, candidate));
            s.high = Math.max(s.high, s.price);
            s.low = Math.min(s.low, s.price);
            long tickVol = 15 + random.nextInt(80);
            s.volume += tickVol;

            double cOpen = s.previous;
            double cHigh = round2(Math.max(cOpen, s.price) * (1.0 + random.nextDouble() * 0.001));
            double cLow = round2(Math.min(cOpen, s.price) * (1.0 - random.nextDouble() * 0.001));
            s.candles.add(new Candle(candleTime, cOpen, cHigh, cLow, s.price, tickVol));
            if (s.candles.size() > MAX_CANDLES) {
                s.candles.remove(0);
            }
        }

        // Match resting Limit & Stop-Loss orders against updated prices
        for (Order o : orders) {
            if (!"OPEN".equals(o.status) && !"PARTIAL".equals(o.status)) continue;
            Stock s = stocks.get(o.symbol);
            Account a = accounts.get(o.user);
            if (s == null || a == null) continue;
            int rem = o.remaining();
            if (rem <= 0) continue;

            if ("LIMIT_BUY".equals(o.type) && s.price <= o.limitPrice) {
                double execPrice = s.price;
                double reserved = round2(rem * o.limitPrice);
                double actualCost = round2(rem * execPrice);
                a.reservedCash = Math.max(0.0, round2(a.reservedCash - reserved));
                a.cash = round2(a.cash + (reserved - actualCost));
                applyBuyFillNoCashDeduct(a, s, rem, execPrice, "LIMIT_BUY");
                o.filledQty += rem;
                o.status = "FILLED";
                s.volume += rem;
                anyExec = true;
            } else if ("LIMIT_SELL".equals(o.type) && s.price >= o.limitPrice) {
                double execPrice = s.price;
                applySellFill(a, s, rem, execPrice, "LIMIT_SELL", true);
                o.filledQty += rem;
                o.status = "FILLED";
                s.volume += rem;
                anyExec = true;
            } else if ("STOP_SELL".equals(o.type) && s.price <= o.limitPrice) {
                double execPrice = s.price;
                applySellFill(a, s, rem, execPrice, "STOP_SELL", true);
                o.filledQty += rem;
                o.status = "FILLED";
                s.volume += rem;
                anyExec = true;
            }
        }

        // Evaluate Price Alerts
        String nowTs = LocalDateTime.now().format(TS_FMT);
        for (PriceAlert al : alerts) {
            if (al.triggered) continue;
            Stock s = stocks.get(al.symbol);
            if (s == null) continue;
            if (("ABOVE".equals(al.condition) && s.price >= al.targetPrice)
             || ("BELOW".equals(al.condition) && s.price <= al.targetPrice)) {
                al.triggered = true;
                al.triggeredAt = nowTs;
            }
        }

        MarketMakerBot.refreshLiquidity(this);
        if (anyExec) {
            saveAccounts();
            saveTrades();
            saveOrders();
        }
    }

    private void applyBuyFill(Account a, Stock s, int qty, double execPrice, String sideLabel) {
        double cost = round2(execPrice * qty);
        a.cash = round2(a.cash - cost);
        applyBuyFillNoCashDeduct(a, s, qty, execPrice, sideLabel);
    }

    private void applyBuyFillNoCashDeduct(Account a, Stock s, int qty, double execPrice, String sideLabel) {
        int prevQty = a.holdings.getOrDefault(s.symbol, 0);
        double prevAvg = a.avgCost.getOrDefault(s.symbol, execPrice);
        int newQty = prevQty + qty;
        double newAvg = newQty > 0 ? ((prevQty * prevAvg) + (qty * execPrice)) / newQty : execPrice;
        a.holdings.put(s.symbol, newQty);
        a.avgCost.put(s.symbol, round2(newAvg));
        trades.add(0, new Trade(a.username, sideLabel, s.symbol, qty, execPrice, 0.0));
        logAuditEvent("ORDER_BUY_FILLED", a.username, sideLabel, s.symbol, qty, execPrice);
    }

    private double applySellFill(Account a, Stock s, int qty, double execPrice, String sideLabel, boolean fromReserved) {
        int prevQty = a.holdings.getOrDefault(s.symbol, 0);
        double avg = a.avgCost.getOrDefault(s.symbol, execPrice);
        double pnl = round2((execPrice - avg) * qty);
        a.realizedPnl = round2(a.realizedPnl + pnl);
        int newQty = Math.max(0, prevQty - qty);
        if (newQty == 0) {
            a.holdings.remove(s.symbol);
            a.avgCost.remove(s.symbol);
        } else {
            a.holdings.put(s.symbol, newQty);
        }
        if (fromReserved) {
            int res = a.reservedShares.getOrDefault(s.symbol, 0);
            a.reservedShares.put(s.symbol, Math.max(0, res - qty));
        }
        a.cash = round2(a.cash + round2(execPrice * qty));
        trades.add(0, new Trade(a.username, sideLabel, s.symbol, qty, execPrice, pnl));
        logAuditEvent("ORDER_SELL_FILLED", a.username, sideLabel, s.symbol, qty, execPrice);
        return pnl;
    }

    private void updateLatestCandle(Stock s, double execPrice, int qty) {
        if (s.candles.isEmpty()) return;
        Candle c = s.candles.get(s.candles.size() - 1);
        c.close = execPrice;
        c.high = Math.max(c.high, execPrice);
        c.low = Math.min(c.low, execPrice);
        c.volume += qty;
    }

    private void reconcileEscrow() {
        for (Account a : accounts.values()) {
            a.reservedCash = 0.0;
            a.reservedShares.clear();
        }
        for (Order o : orders) {
            if (!"OPEN".equals(o.status) && !"PARTIAL".equals(o.status)) continue;
            Account a = accounts.get(o.user);
            if (a == null) continue;
            int rem = o.remaining();
            if ("LIMIT_BUY".equals(o.type)) {
                a.reservedCash = round2(a.reservedCash + rem * o.limitPrice);
            } else {
                a.reservedShares.put(o.symbol, a.reservedShares.getOrDefault(o.symbol, 0) + rem);
            }
        }
    }

    private static String fmt(double d) {
        return String.format(Locale.US, "%.2f", d);
    }

    private void loadAccounts() throws IOException {
        loadAccounts(false);
    }

    private void loadAccounts(boolean strict) throws IOException {
        if (!Files.exists(accountsFile)) return;
        List<String> lines = Files.readAllLines(accountsFile, StandardCharsets.UTF_8);
        for (int lineIndex = 0; lineIndex < lines.size(); lineIndex++) {
            String line = lines.get(lineIndex);
            if (line.isBlank()) continue;
            String[] p = line.split(",", -1);
            if (p.length < 3) {
                if (strict) throw new IOException("Malformed accounts.csv row " + (lineIndex + 1));
                continue;
            }
            try {
                Account a = new Account(p[0], p[1]);
                a.cash = Double.parseDouble(p[2]);
                int idx = 3;
                if (p.length > 3 && p[3].startsWith("PNL:")) {
                    a.realizedPnl = Double.parseDouble(p[3].substring(4));
                    idx = 4;
                }
                for (int i = idx; i < p.length; i++) {
                    if (p[i].startsWith("WATCH:")) {
                        String w = p[i].substring(6);
                        if (!w.isEmpty()) a.watchlist.addAll(Arrays.asList(w.split(";")));
                        continue;
                    }
                    String[] h = p[i].split(":");
                    if (h.length >= 2) {
                        int q = Integer.parseInt(h[1]);
                        a.holdings.put(h[0], q);
                        if (h.length >= 3) a.avgCost.put(h[0], Double.parseDouble(h[2]));
                    }
                }
                accounts.put(a.username, a);
            } catch (Exception e) {
                if (strict) throw new IOException("Malformed accounts.csv row " + (lineIndex + 1), e);
            }
        }
    }

    private void loadTrades() throws IOException {
        loadTrades(false);
    }

    private void loadTrades(boolean strict) throws IOException {
        if (!Files.exists(tradesFile)) return;
        List<String> lines = Files.readAllLines(tradesFile, StandardCharsets.UTF_8);
        for (int lineIndex = 0; lineIndex < lines.size(); lineIndex++) {
            String line = lines.get(lineIndex);
            if (line.isBlank()) continue;
            String[] p = line.split(",", -1);
            if (p.length < 7) {
                if (strict) throw new IOException("Malformed trades.csv row " + (lineIndex + 1));
                continue;
            }
            try {
                double pnl = p.length >= 8 ? Double.parseDouble(p[7]) : 0.0;
                Trade t = new Trade(p[1], p[2], p[3], Integer.parseInt(p[4]), Double.parseDouble(p[5]), pnl);
                t.id = UUID.nameUUIDFromBytes((lineIndex + "|" + line).getBytes(StandardCharsets.UTF_8)).toString();
                t.time = p[0];
                t.total = Double.parseDouble(p[6]);
                trades.removeIf(existing -> existing.id.equals(t.id));
                trades.add(t);
            } catch (Exception e) {
                if (strict) throw new IOException("Malformed trades.csv row " + (lineIndex + 1), e);
            }
        }
    }

    private void loadOrders() throws IOException {
        loadOrders(false);
    }

    private void loadOrders(boolean strict) throws IOException {
        if (!Files.exists(ordersFile)) return;
        long maxSeq = 1000;
        List<String> lines = Files.readAllLines(ordersFile, StandardCharsets.UTF_8);
        for (int lineIndex = 0; lineIndex < lines.size(); lineIndex++) {
            String line = lines.get(lineIndex);
            if (line.isBlank()) continue;
            String[] p = line.split(",", -1);
            if (p.length < 8) {
                if (strict) throw new IOException("Malformed orders.csv row " + (lineIndex + 1));
                continue;
            }
            try {
                Order o = new Order(p[0], p[2], p[3], p[4], Integer.parseInt(p[5]), Double.parseDouble(p[7]));
                o.time = p[1];
                o.filledQty = Integer.parseInt(p[6]);
                o.status = p.length >= 9 ? p[8] : "OPEN";
                orders.removeIf(existing -> existing.id.equals(o.id));
                orders.add(o);
                if (o.id.startsWith("ORD-")) {
                    maxSeq = Math.max(maxSeq, Long.parseLong(o.id.substring(4)));
                }
            } catch (Exception e) {
                if (strict) throw new IOException("Malformed orders.csv row " + (lineIndex + 1), e);
            }
        }
        nextOrderSeq = maxSeq + 1;
    }

    private void sortPersistedState() {
        trades.sort(Comparator.comparing((Trade trade) -> trade.time).reversed());
        orders.sort(Comparator.comparing((Order order) -> order.time).reversed());
        long maxSeq = 1000;
        for (Order order : orders) {
            if (order.id.startsWith("ORD-")) {
                try {
                    maxSeq = Math.max(maxSeq, Long.parseLong(order.id.substring(4)));
                } catch (NumberFormatException ignored) {}
            }
        }
        nextOrderSeq = maxSeq + 1;
    }

    private void saveAccounts() {
        if (dynamoDbStore != null) {
            dynamoDbStore.saveAccounts(accounts.values());
            return;
        }
        try {
            List<String> lines = new ArrayList<>();
            for (Account a : accounts.values()) {
                StringBuilder b = new StringBuilder(a.username + "," + a.passwordHash + "," + fmt(a.cash) + ",PNL:" + fmt(a.realizedPnl));
                for (var h : a.holdings.entrySet()) {
                    double avg = a.avgCost.getOrDefault(h.getKey(), 0.0);
                    b.append(",").append(h.getKey()).append(":").append(h.getValue()).append(":").append(fmt(avg));
                }
                if (!a.watchlist.isEmpty()) {
                    b.append(",WATCH:").append(String.join(";", a.watchlist));
                }
                lines.add(b.toString());
            }
            Files.write(accountsFile, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not save accounts", e);
        }
    }

    private void saveTrades() {
        if (dynamoDbStore != null) {
            dynamoDbStore.saveTrades(trades);
            return;
        }
        try {
            List<String> lines = new ArrayList<>();
            for (Trade t : trades) {
                lines.add(String.join(",", t.time, t.user, t.side, t.symbol,
                    String.valueOf(t.quantity), fmt(t.price), fmt(t.total), fmt(t.pnl)));
            }
            Files.write(tradesFile, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not save trades", e);
        }
    }

    private void saveOrders() {
        if (dynamoDbStore != null) {
            dynamoDbStore.saveOrders(orders);
            return;
        }
        try {
            List<String> lines = new ArrayList<>();
            for (Order o : orders) {
                lines.add(String.join(",", o.id, o.time, o.user, o.type, o.symbol,
                    String.valueOf(o.quantity), String.valueOf(o.filledQty), fmt(o.limitPrice), o.status));
            }
            Files.write(ordersFile, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not save orders", e);
        }
    }
}
