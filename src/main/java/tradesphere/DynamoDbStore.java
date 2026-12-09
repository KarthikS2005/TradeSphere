package tradesphere;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BatchWriteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.BatchWriteItemResponse;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanResponse;
import software.amazon.awssdk.services.dynamodb.model.WriteRequest;
import software.amazon.awssdk.services.dynamodb.model.PutRequest;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;

final class DynamoDbStore implements AutoCloseable {
    private static final String ACCOUNT = "ACCOUNT";
    private static final String TRADE = "TRADE";
    private static final String ORDER = "ORDER";
    private static final String META = "META";
    private static final String IMPORT_COMPLETE = "LEGACY_IMPORT_COMPLETE";
    private static final int MAX_BATCH_SIZE = 25;

    private final DynamoDbClient client;
    private final String tableName;

    DynamoDbStore(String region, String tableName) {
        if (region == null || region.isBlank()) {
            throw new IllegalArgumentException("AWS_REGION must be set for DynamoDB storage");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("TRADESPHERE_DYNAMODB_TABLE must be set for DynamoDB storage");
        }
        this.tableName = tableName;
        this.client = DynamoDbClient.builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.create())
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    LoadedState loadState() {
        LoadedState state = new LoadedState();
        Map<String, AttributeValue> cursor = null;
        do {
            ScanRequest.Builder request = ScanRequest.builder()
                    .tableName(tableName)
                    .consistentRead(true);
            if (cursor != null && !cursor.isEmpty()) {
                request.exclusiveStartKey(cursor);
            }
            ScanResponse response = client.scan(request.build());
            for (Map<String, AttributeValue> item : response.items()) {
                String type = string(item, "recordType");
                switch (type) {
                    case ACCOUNT -> state.accounts.add(accountFromItem(item));
                    case TRADE -> state.trades.add(tradeFromItem(item));
                    case ORDER -> state.orders.add(orderFromItem(item));
                    case "LOGIN" -> { }
                    case META -> state.legacyImportComplete = true;
                    default -> throw new IllegalStateException("Unknown DynamoDB record type: " + type);
                }
            }
            cursor = response.lastEvaluatedKey();
        } while (cursor != null && !cursor.isEmpty());

        state.trades.sort((left, right) -> right.time.compareTo(left.time));
        state.orders.sort((left, right) -> right.time.compareTo(left.time));
        return state;
    }

    void saveAccounts(Collection<Exchange.Account> accounts) {
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        for (Exchange.Account account : accounts) {
            items.add(accountItem(account));
        }
        batchPut(items);
    }

    void saveTrades(Collection<Exchange.Trade> trades) {
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        for (Exchange.Trade trade : trades) {
            items.add(tradeItem(trade));
        }
        batchPut(items);
    }

    void saveOrders(Collection<Exchange.Order> orders) {
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        for (Exchange.Order order : orders) {
            items.add(orderItem(order));
        }
        batchPut(items);
    }

    void saveLogin(String username) {
        String time = java.time.Instant.now().toString();
        Map<String, AttributeValue> item = baseItem("LOGIN#" + username, time + "#" + UUID.randomUUID(), "LOGIN");
        item.put("username", stringValue(username));
        item.put("time", stringValue(time));
        client.putItem(PutItemRequest.builder().tableName(tableName).item(item).build());
    }

    void markLegacyImportComplete() {
        Map<String, AttributeValue> item = baseItem("META", IMPORT_COMPLETE, META);
        client.putItem(PutItemRequest.builder()
                .tableName(tableName)
                .item(item)
                .build());
    }

    static Map<String, AttributeValue> accountItem(Exchange.Account account) {
        Map<String, AttributeValue> item = baseItem("ACCOUNT#" + account.username, "PROFILE", ACCOUNT);
        item.put("username", stringValue(account.username));
        item.put("passwordHash", stringValue(account.passwordHash));
        item.put("cash", numberValue(account.cash));
        item.put("realizedPnl", numberValue(account.realizedPnl));

        Map<String, AttributeValue> holdings = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> holding : account.holdings.entrySet()) {
            holdings.put(holding.getKey(), numberValue(holding.getValue()));
        }
        item.put("holdings", AttributeValue.builder().m(holdings).build());

        Map<String, AttributeValue> averageCosts = new LinkedHashMap<>();
        for (Map.Entry<String, Double> averageCost : account.avgCost.entrySet()) {
            averageCosts.put(averageCost.getKey(), numberValue(averageCost.getValue()));
        }
        item.put("avgCost", AttributeValue.builder().m(averageCosts).build());

        List<AttributeValue> watchlist = new ArrayList<>();
        for (String symbol : account.watchlist) {
            watchlist.add(stringValue(symbol));
        }
        item.put("watchlist", AttributeValue.builder().l(watchlist).build());
        return item;
    }

    static Exchange.Account accountFromItem(Map<String, AttributeValue> item) {
        Exchange.Account account = new Exchange.Account(
                string(item, "username"),
                string(item, "passwordHash"));
        account.cash = number(item, "cash", Exchange.STARTING_CASH);
        account.realizedPnl = number(item, "realizedPnl", 0.0);

        AttributeValue holdings = item.get("holdings");
        if (holdings != null) {
            for (Map.Entry<String, AttributeValue> entry : holdings.m().entrySet()) {
                account.holdings.put(entry.getKey(), (int) number(entry.getValue(), 0.0));
            }
        }

        AttributeValue averageCosts = item.get("avgCost");
        if (averageCosts != null) {
            for (Map.Entry<String, AttributeValue> entry : averageCosts.m().entrySet()) {
                account.avgCost.put(entry.getKey(), number(entry.getValue(), 0.0));
            }
        }

        AttributeValue watchlist = item.get("watchlist");
        if (watchlist != null) {
            for (AttributeValue symbol : watchlist.l()) {
                account.watchlist.add(symbol.s());
            }
        }
        return account;
    }

    static Map<String, AttributeValue> tradeItem(Exchange.Trade trade) {
        if (trade.id == null || trade.id.isBlank()) {
            trade.id = UUID.randomUUID().toString();
        }
        Map<String, AttributeValue> item = baseItem("TRADE", trade.id, TRADE);
        item.put("id", stringValue(trade.id));
        item.put("time", stringValue(trade.time));
        item.put("user", stringValue(trade.user));
        item.put("side", stringValue(trade.side));
        item.put("symbol", stringValue(trade.symbol));
        item.put("quantity", numberValue(trade.quantity));
        item.put("price", numberValue(trade.price));
        item.put("total", numberValue(trade.total));
        item.put("pnl", numberValue(trade.pnl));
        return item;
    }

    static Exchange.Trade tradeFromItem(Map<String, AttributeValue> item) {
        Exchange.Trade trade = new Exchange.Trade(
                string(item, "user"),
                string(item, "side"),
                string(item, "symbol"),
                (int) number(item, "quantity", 0.0),
                number(item, "price", 0.0),
                number(item, "pnl", 0.0));
        trade.id = string(item, "id");
        trade.time = string(item, "time");
        trade.total = number(item, "total", 0.0);
        return trade;
    }

    static Map<String, AttributeValue> orderItem(Exchange.Order order) {
        Map<String, AttributeValue> item = baseItem("ORDER", order.id, ORDER);
        item.put("id", stringValue(order.id));
        item.put("time", stringValue(order.time));
        item.put("user", stringValue(order.user));
        item.put("type", stringValue(order.type));
        item.put("symbol", stringValue(order.symbol));
        item.put("quantity", numberValue(order.quantity));
        item.put("filledQty", numberValue(order.filledQty));
        item.put("limitPrice", numberValue(order.limitPrice));
        item.put("status", stringValue(order.status));
        return item;
    }

    static Exchange.Order orderFromItem(Map<String, AttributeValue> item) {
        Exchange.Order order = new Exchange.Order(
                string(item, "id"),
                string(item, "user"),
                string(item, "type"),
                string(item, "symbol"),
                (int) number(item, "quantity", 0.0),
                number(item, "limitPrice", 0.0));
        order.time = string(item, "time");
        order.filledQty = (int) number(item, "filledQty", 0.0);
        order.status = string(item, "status");
        return order;
    }

    private void batchPut(List<Map<String, AttributeValue>> items) {
        for (int start = 0; start < items.size(); start += MAX_BATCH_SIZE) {
            int end = Math.min(start + MAX_BATCH_SIZE, items.size());
            List<WriteRequest> writes = new ArrayList<>();
            for (Map<String, AttributeValue> item : items.subList(start, end)) {
                writes.add(WriteRequest.builder()
                        .putRequest(PutRequest.builder().item(item).build())
                        .build());
            }

            List<WriteRequest> pending = writes;
            int attempt = 0;
            while (!pending.isEmpty()) {
                BatchWriteItemResponse response = client.batchWriteItem(
                        BatchWriteItemRequest.builder()
                                .requestItems(Map.of(tableName, pending))
                                .build());
                pending = response.unprocessedItems().getOrDefault(tableName, List.of());
                if (!pending.isEmpty()) {
                    if (attempt >= 5) {
                        throw new IllegalStateException(
                                "DynamoDB left " + pending.size() + " writes unprocessed after retries");
                    }
                    try {
                        Thread.sleep(100L << attempt);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Interrupted while retrying DynamoDB writes", e);
                    }
                    attempt++;
                }
            }
        }
    }

    private static Map<String, AttributeValue> baseItem(String partitionKey, String sortKey, String type) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("pk", stringValue(partitionKey));
        item.put("sk", stringValue(sortKey));
        item.put("recordType", stringValue(type));
        return item;
    }

    private static AttributeValue stringValue(String value) {
        return AttributeValue.builder().s(value == null ? "" : value).build();
    }

    private static AttributeValue numberValue(double value) {
        return AttributeValue.builder().n(Double.toString(value)).build();
    }

    private static String string(Map<String, AttributeValue> item, String key) {
        AttributeValue value = item.get(key);
        return value == null ? "" : value.s();
    }

    private static double number(Map<String, AttributeValue> item, String key, double defaultValue) {
        AttributeValue value = item.get(key);
        return value == null ? defaultValue : number(value, defaultValue);
    }

    private static double number(AttributeValue value, double defaultValue) {
        return value.n() == null ? defaultValue : Double.parseDouble(value.n());
    }

    @Override
    public void close() {
        client.close();
    }

    static final class LoadedState {
        final List<Exchange.Account> accounts = new ArrayList<>();
        final List<Exchange.Trade> trades = new ArrayList<>();
        final List<Exchange.Order> orders = new ArrayList<>();
        boolean legacyImportComplete;
    }
}
