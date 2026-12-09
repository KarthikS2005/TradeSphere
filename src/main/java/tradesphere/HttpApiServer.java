package tradesphere;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * Phase 4: Built-in HTTP REST Gateway + Static Web Frontend server.
 * Runs alongside the TCP Socket server inside TradeSphereServer using JDK 17's
 * embedded HttpServer (zero external dependencies).
 */
public class HttpApiServer {
    private final Exchange exchange;
    private final int port;
    private final Path frontendDir;
    private final boolean tickOnRequest = Boolean.parseBoolean(
            System.getenv().getOrDefault("TRADESPHERE_TICK_ON_REQUEST", "false"));
    private final Map<String, String> sessions = new ConcurrentHashMap<>();

    public HttpApiServer(Exchange exchange, int port) {
        this.exchange = exchange;
        this.port = port;
        this.frontendDir = Paths.get("frontend").toAbsolutePath().normalize();
    }

    public HttpServer start() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/api/", he -> {
            try {
                handleApi(he);
            } finally {
                int code = he.getResponseCode();
                if (!"GET".equals(he.getRequestMethod()) || code >= 400) {
                    Exchange.audit("HTTP_REQUEST", "", he.getRequestMethod() + " " + he.getRequestURI().getPath() + " " + code);
                }
            }
        });
        server.createContext("/", this::handleStatic);
        server.start();
        System.out.println("TradeSphere Web & REST API running on http://localhost:" + port);
        return server;
    }

    private void handleApi(HttpExchange he) throws IOException {
        addCors(he.getResponseHeaders());
        if ("OPTIONS".equalsIgnoreCase(he.getRequestMethod())) {
            he.sendResponseHeaders(204, -1);
            return;
        }
        if (tickOnRequest) exchange.tickIfDue();

        String path = he.getRequestURI().getPath();
        String method = he.getRequestMethod().toUpperCase(Locale.ROOT);
        Map<String, String> query = parseQuery(he.getRequestURI().getRawQuery());
        String token = he.getRequestHeaders().getFirst("X-Auth-Token");
        String user = token != null ? sessions.get(token) : null;

        try {
            if ("GET".equals(method) && "/api/health".equals(path)) {
                sendJson(he, 200, healthToJson());
                return;
            }
            if ("GET".equals(method) && "/api/snapshot".equals(path)) {
                String symbol = query.getOrDefault("symbol", "TCS");
                String depth = exchange.depth(symbol);
                if (depth.startsWith("ERR|")) {
                    sendProtocolResult(he, depth);
                    return;
                }
                sendJson(he, 200, snapshotToJson(symbol, user));
                return;
            }
            if ("POST".equals(method) && "/api/register".equals(path)) {
                Map<String, String> body = parseJsonBody(readBody(he));
                String res = exchange.register(body.get("username"), body.get("password"));
                sendProtocolResult(he, res);
                return;
            }
            if ("POST".equals(method) && "/api/login".equals(path)) {
                Map<String, String> body = parseJsonBody(readBody(he));
                String res = exchange.login(body.get("username"), body.get("password"));
                if (res.startsWith("OK|")) {
                    String uname = res.substring(3);
                    String newToken = UUID.randomUUID().toString();
                    sessions.put(newToken, uname);
                    sendJson(he, 200, "{\"ok\":true,\"token\":\"" + esc(newToken) + "\",\"username\":\"" + esc(uname) + "\"}");
                } else {
                    sendProtocolResult(he, res);
                }
                return;
            }
            if ("POST".equals(method) && "/api/logout".equals(path)) {
                if (token != null) sessions.remove(token);
                sendJson(he, 200, "{\"ok\":true}");
                return;
            }
            if ("GET".equals(method) && "/api/market".equals(path)) {
                sendJson(he, 200, marketToJson(exchange.market()));
                return;
            }
            if ("GET".equals(method) && "/api/depth".equals(path)) {
                String sym = query.getOrDefault("symbol", "TCS");
                String res = exchange.depth(sym);
                if (res.startsWith("ERR|")) { sendProtocolResult(he, res); return; }
                sendJson(he, 200, depthToJson(res));
                return;
            }
            if ("GET".equals(method) && "/api/candles".equals(path)) {
                String sym = query.getOrDefault("symbol", "TCS");
                String res = exchange.candles(sym);
                if (res.startsWith("ERR|")) { sendProtocolResult(he, res); return; }
                sendJson(he, 200, candlesToJson(res));
                return;
            }
            if ("GET".equals(method) && "/api/leaderboard".equals(path)) {
                sendJson(he, 200, leaderboardToJson(exchange.leaderboard()));
                return;
            }

            // Authenticated endpoints
            if (user == null) {
                sendJson(he, 401, "{\"ok\":false,\"error\":\"Authentication required\"}");
                return;
            }
            if ("GET".equals(method) && "/api/portfolio".equals(path)) {
                sendJson(he, 200, portfolioToJson(exchange.portfolio(user)));
                return;
            }
            if ("GET".equals(method) && "/api/orders".equals(path)) {
                sendJson(he, 200, ordersToJson(exchange.orders(user)));
                return;
            }
            if ("GET".equals(method) && "/api/history".equals(path)) {
                sendJson(he, 200, historyToJson(exchange.history(user)));
                return;
            }
            if ("POST".equals(method) && "/api/order".equals(path)) {
                Map<String, String> body = parseJsonBody(readBody(he));
                String type = body.getOrDefault("type", body.getOrDefault("side", "BUY")).toUpperCase(Locale.ROOT);
                String symbol = body.getOrDefault("symbol", "");
                int qty = Integer.parseInt(body.getOrDefault("quantity", "0"));
                String res;
                if ("LIMIT_BUY".equals(type) || "LIMIT_SELL".equals(type)) {
                    double lp = Double.parseDouble(body.getOrDefault("limitPrice", "0"));
                    res = exchange.limitOrder(user, type, symbol, qty, lp);
                } else if ("STOP_SELL".equals(type)) {
                    double sp = Double.parseDouble(body.getOrDefault("stopPrice", body.getOrDefault("limitPrice", "0")));
                    res = exchange.stopOrder(user, symbol, qty, sp);
                } else {
                    res = exchange.order(user, type, symbol, qty);
                }
                Exchange.audit(res.startsWith("OK|") ? "ORDER_ACCEPTED" : "ORDER_REJECTED", user, res);
                sendProtocolResult(he, res);
                return;
            }
            if ("POST".equals(method) && "/api/orders/cancel".equals(path)) {
                Map<String, String> body = parseJsonBody(readBody(he));
                String res = exchange.cancelOrder(user, body.getOrDefault("orderId", ""));
                Exchange.audit(res.startsWith("OK|") ? "ORDER_CANCELLED" : "CANCEL_REJECTED", user, res);
                sendProtocolResult(he, res);
                return;
            }
            if ("GET".equals(method) && "/api/watchlist".equals(path)) {
                sendJson(he, 200, watchlistToJson(exchange.watchlist(user)));
                return;
            }
            if ("POST".equals(method) && "/api/watchlist".equals(path)) {
                Map<String, String> body = parseJsonBody(readBody(he));
                String action = body.getOrDefault("action", "add");
                String sym = body.getOrDefault("symbol", "");
                String res = "remove".equalsIgnoreCase(action)
                        ? exchange.watchRemove(user, sym)
                        : exchange.watchAdd(user, sym);
                if (res.startsWith("ERR|")) { sendProtocolResult(he, res); return; }
                sendJson(he, 200, watchlistToJson(res));
                return;
            }
            if ("GET".equals(method) && "/api/alerts".equals(path)) {
                sendJson(he, 200, alertsToJson(exchange.alerts(user)));
                return;
            }
            if ("POST".equals(method) && "/api/alerts".equals(path)) {
                Map<String, String> body = parseJsonBody(readBody(he));
                String res = exchange.addAlert(
                    user,
                    body.getOrDefault("symbol", ""),
                    body.getOrDefault("condition", "ABOVE"),
                    Double.parseDouble(body.getOrDefault("targetPrice", "0"))
                );
                sendProtocolResult(he, res);
                return;
            }
            if ("POST".equals(method) && "/api/alerts/delete".equals(path)) {
                Map<String, String> body = parseJsonBody(readBody(he));
                sendProtocolResult(he, exchange.deleteAlert(user, body.getOrDefault("alertId", "")));
                return;
            }

            sendJson(he, 404, "{\"ok\":false,\"error\":\"Endpoint not found\"}");
        } catch (NumberFormatException nfe) {
            sendJson(he, 400, "{\"ok\":false,\"error\":\"Invalid numeric field\"}");
        } catch (Exception ex) {
            Exchange.audit("HTTP_ERROR", user, method + " " + path + " " + ex);
            sendJson(he, 500, "{\"ok\":false,\"error\":\"Internal server error\"}");
        }
    }

    private void handleStatic(HttpExchange he) throws IOException {
        String rawPath = he.getRequestURI().getPath();
        if ("/".equals(rawPath)) rawPath = "/index.html";
        String relativePath = rawPath.substring(1);
        Path target = frontendDir.resolve(relativePath).normalize();
        if (!target.startsWith(frontendDir)) {
            byte[] notFound = "Frontend file not found. Make sure frontend/ exists.".getBytes(StandardCharsets.UTF_8);
            he.sendResponseHeaders(404, notFound.length);
            try (OutputStream os = he.getResponseBody()) { os.write(notFound); }
            return;
        }
        byte[] bytes;
        if (Files.isRegularFile(target)) {
            bytes = Files.readAllBytes(target);
        } else {
            try (InputStream resource = HttpApiServer.class.getResourceAsStream("/frontend/" + relativePath)) {
                if (resource == null) {
                    byte[] notFound = "Frontend file not found.".getBytes(StandardCharsets.UTF_8);
                    he.sendResponseHeaders(404, notFound.length);
                    try (OutputStream os = he.getResponseBody()) { os.write(notFound); }
                    return;
                }
                bytes = resource.readAllBytes();
            }
        }
        String contentType = guessContentType(target.toString());
        he.getResponseHeaders().set("Content-Type", contentType);
        he.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = he.getResponseBody()) { os.write(bytes); }
    }

    private static String healthToJson() {
        if (Boolean.parseBoolean(System.getenv().getOrDefault("TRADESPHERE_LAMBDA", "false"))) {
            return "{\"ok\":true,\"engine\":\"java-lambda\"}";
        }
        return "{\"ok\":true,\"engine\":\"java-exchange\",\"tcpPort\":" + TradeSphereServer.PORT + "}";
    }

    private String snapshotToJson(String symbol, String user) {
        StringBuilder json = new StringBuilder("{\"ok\":true,\"health\":")
                .append(healthToJson())
                .append(",\"market\":").append(marketToJson(exchange.market()))
                .append(",\"depth\":").append(depthToJson(exchange.depth(symbol)))
                .append(",\"candles\":").append(candlesToJson(exchange.candles(symbol)))
                .append(",\"leaderboard\":").append(leaderboardToJson(exchange.leaderboard()));
        if (user != null) {
            json.append(",\"portfolio\":").append(portfolioToJson(exchange.portfolio(user)))
                    .append(",\"orders\":").append(ordersToJson(exchange.orders(user)))
                    .append(",\"history\":").append(historyToJson(exchange.history(user)))
                    .append(",\"watchlist\":").append(watchlistToJson(exchange.watchlist(user)))
                    .append(",\"alerts\":").append(alertsToJson(exchange.alerts(user)));
        }
        return json.append('}').toString();
    }

    private static String guessContentType(String p) {
        if (p.endsWith(".html")) return "text/html; charset=utf-8";
        if (p.endsWith(".css")) return "text/css; charset=utf-8";
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "application/javascript; charset=utf-8";
        if (p.endsWith(".json")) return "application/json; charset=utf-8";
        if (p.endsWith(".svg")) return "image/svg+xml";
        return "application/octet-stream";
    }

    private static void addCors(Headers h) {
        h.set("Access-Control-Allow-Origin", "*");
        h.set("Access-Control-Allow-Headers", "Content-Type, X-Auth-Token");
        h.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
    }

    private static void sendProtocolResult(HttpExchange he, String res) throws IOException {
        if (res.startsWith("OK|")) {
            String[] parts = res.split("\\|", -1);
            sendJson(he, 200, "{\"ok\":true,\"message\":\"" + esc(parts.length > 1 ? parts[1] : "Success") + "\",\"raw\":\"" + esc(res) + "\"}");
        } else {
            String msg = res.startsWith("ERR|") ? res.substring(4) : res;
            sendJson(he, 400, "{\"ok\":false,\"error\":\"" + esc(msg) + "\"}");
        }
    }

    private static void sendJson(HttpExchange he, int code, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        he.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        he.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = he.getResponseBody()) { os.write(bytes); }
    }

    private static String readBody(HttpExchange he) throws IOException {
        return new String(he.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> map = new HashMap<>();
        if (raw == null || raw.isEmpty()) return map;
        for (String pair : raw.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2) {
                map.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
            }
        }
        return map;
    }

    /** Lightweight flat JSON object parser for simple request bodies. */
    private static Map<String, String> parseJsonBody(String json) {
        Map<String, String> map = new HashMap<>();
        if (json == null) return map;
        String s = json.trim();
        if (s.startsWith("{")) s = s.substring(1);
        if (s.endsWith("}")) s = s.substring(0, s.length() - 1);
        List<String> tokens = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' && (i == 0 || s.charAt(i - 1) != '\\')) inQuotes = !inQuotes;
            if (c == ',' && !inQuotes) {
                tokens.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) tokens.add(cur.toString());
        for (String tok : tokens) {
            int colon = tok.indexOf(':');
            if (colon <= 0) continue;
            String k = unquote(tok.substring(0, colon));
            String v = unquote(tok.substring(colon + 1));
            map.put(k, v);
        }
        return map;
    }

    private static String unquote(String s) {
        s = s.trim();
        if (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2) {
            s = s.substring(1, s.length() - 1);
        }
        return s.replace("\\\"", "\"").replace("\\\\", "\\");
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }

    private static String marketToJson(String raw) {
        String[] p = raw.split("\\|", -1);
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"stocks\":[");
        for (int i = 1; i < p.length; i++) {
            String[] r = p[i].split(",", -1);
            if (r.length < 9) continue;
            if (i > 1) sb.append(",");
            sb.append("{\"symbol\":\"").append(esc(r[0]))
              .append("\",\"company\":\"").append(esc(r[1]))
              .append("\",\"price\":").append(r[2])
              .append(",\"previous\":").append(r[3])
              .append(",\"sector\":\"").append(esc(r[4]))
              .append("\",\"open\":").append(r[5])
              .append(",\"high\":").append(r[6])
              .append(",\"low\":").append(r[7])
              .append(",\"volume\":").append(r[8]).append("}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String depthToJson(String raw) {
        String[] p = raw.split("\\|", -1);
        StringBuilder sb = new StringBuilder("{\"ok\":true");
        sb.append(",\"symbol\":\"").append(esc(p[1])).append("\"");
        sb.append(",\"price\":").append(p[2]);
        sb.append(",\"spread\":").append(p[3]);
        sb.append(",\"bids\":").append(levelsToJson(p[4]));
        sb.append(",\"asks\":").append(levelsToJson(p[5])).append("}");
        return sb.toString();
    }

    private static String levelsToJson(String list) {
        if ("-".equals(list) || list.isEmpty()) return "[]";
        String[] items = list.split(";");
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.length; i++) {
            String[] r = items[i].split(",");
            if (r.length < 3) continue;
            if (i > 0) sb.append(",");
            sb.append("{\"price\":").append(r[0]).append(",\"quantity\":").append(r[1]).append(",\"orders\":").append(r[2]).append("}");
        }
        sb.append("]");
        return sb.toString();
    }

    private static String candlesToJson(String raw) {
        String[] p = raw.split("\\|", -1);
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"symbol\":\"").append(esc(p[1])).append("\",\"candles\":[");
        for (int i = 2; i < p.length; i++) {
            String[] r = p[i].split(",");
            if (r.length < 6) continue;
            if (i > 2) sb.append(",");
            sb.append("{\"time\":\"").append(esc(r[0]))
              .append("\",\"open\":").append(r[1])
              .append(",\"high\":").append(r[2])
              .append(",\"low\":").append(r[3])
              .append(",\"close\":").append(r[4])
              .append(",\"volume\":").append(r[5]).append("}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String portfolioToJson(String raw) {
        String[] p = raw.split("\\|", -1);
        if (!"OK".equals(p[0]) || p.length < 8) return "{\"ok\":false,\"error\":\"Portfolio unavailable\"}";
        StringBuilder sb = new StringBuilder("{\"ok\":true");
        sb.append(",\"cash\":").append(p[1])
          .append(",\"holdingsValue\":").append(p[2])
          .append(",\"netWorth\":").append(p[3])
          .append(",\"reservedCash\":").append(p[5])
          .append(",\"unrealizedPnl\":").append(p[6])
          .append(",\"realizedPnl\":").append(p[7])
          .append(",\"holdings\":[");
        if (!"-".equals(p[4]) && !p[4].isEmpty()) {
            String[] rows = p[4].split(";");
            for (int i = 0; i < rows.length; i++) {
                String[] r = rows[i].split(",");
                if (r.length < 8) continue;
                if (i > 0) sb.append(",");
                sb.append("{\"symbol\":\"").append(esc(r[0]))
                  .append("\",\"quantity\":").append(r[1])
                  .append(",\"lastPrice\":").append(r[2])
                  .append(",\"marketValue\":").append(r[3])
                  .append(",\"available\":").append(r[4])
                  .append(",\"avgCost\":").append(r[5])
                  .append(",\"unrealizedPnl\":").append(r[6])
                  .append(",\"pnlPct\":").append(r[7]).append("}");
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String ordersToJson(String raw) {
        String[] p = raw.split("\\|", -1);
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"orders\":[");
        for (int i = 1; i < p.length; i++) {
            String[] r = p[i].split(",");
            if (r.length < 8) continue;
            if (i > 1) sb.append(",");
            sb.append("{\"id\":\"").append(esc(r[0]))
              .append("\",\"time\":\"").append(esc(r[1]))
              .append("\",\"type\":\"").append(esc(r[2]))
              .append("\",\"symbol\":\"").append(esc(r[3]))
              .append("\",\"quantity\":").append(r[4])
              .append(",\"filled\":").append(r[5])
              .append(",\"limitPrice\":").append(r[6])
              .append(",\"status\":\"").append(esc(r[7])).append("\"}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String historyToJson(String raw) {
        String[] p = raw.split("\\|", -1);
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"trades\":[");
        for (int i = 1; i < p.length; i++) {
            String[] r = p[i].split(",");
            if (r.length < 7) continue;
            if (i > 1) sb.append(",");
            sb.append("{\"time\":\"").append(esc(r[0]))
              .append("\",\"side\":\"").append(esc(r[1]))
              .append("\",\"symbol\":\"").append(esc(r[2]))
              .append("\",\"quantity\":").append(r[3])
              .append(",\"price\":").append(r[4])
              .append(",\"total\":").append(r[5])
              .append(",\"pnl\":").append(r[6]).append("}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String watchlistToJson(String raw) {
        String[] p = raw.split("\\|", -1);
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"symbols\":[");
        if (p.length > 1 && !"-".equals(p[1]) && !p[1].isEmpty()) {
            String[] syms = p[1].split(",");
            for (int i = 0; i < syms.length; i++) {
                if (i > 0) sb.append(",");
                sb.append("\"").append(esc(syms[i])).append("\"");
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String alertsToJson(String raw) {
        String[] p = raw.split("\\|", -1);
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"alerts\":[");
        for (int i = 1; i < p.length; i++) {
            String[] r = p[i].split(",");
            if (r.length < 6) continue;
            if (i > 1) sb.append(",");
            sb.append("{\"id\":\"").append(esc(r[0]))
              .append("\",\"symbol\":\"").append(esc(r[1]))
              .append("\",\"condition\":\"").append(esc(r[2]))
              .append("\",\"targetPrice\":").append(r[3])
              .append(",\"status\":\"").append(esc(r[4]))
              .append("\",\"timestamp\":\"").append(esc(r[5])).append("\"}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String leaderboardToJson(String raw) {
        String[] p = raw.split("\\|", -1);
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"traders\":[");
        for (int i = 1; i < p.length; i++) {
            String[] r = p[i].split(",");
            if (r.length < 6) continue;
            if (i > 1) sb.append(",");
            sb.append("{\"rank\":").append(r[0])
              .append(",\"username\":\"").append(esc(r[1]))
              .append("\",\"netWorth\":").append(r[2])
              .append(",\"roiPct\":").append(r[3])
              .append(",\"realizedPnl\":").append(r[4])
              .append(",\"trades\":").append(r[5]).append("}");
        }
        sb.append("]}");
        return sb.toString();
    }
}
