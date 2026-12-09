package tradesphere;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/**
 * Distributed TCP Socket + HTTP REST Exchange Server.
 * Every accepted TCP socket gets an independent worker thread;
 * the embedded HTTP gateway exposes REST endpoints + static web terminal.
 */
public class TradeSphereServer {
    public static final int PORT = 5050;
    public static final int HTTP_PORT = 8080;
    private static final Exchange exchange = new Exchange();

    public static void main(String[] args) {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : PORT;
        int httpPort = args.length > 1 ? Integer.parseInt(args[1]) : HTTP_PORT;

        ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor();
        ticker.scheduleAtFixedRate(exchange::tick, 2, 2, TimeUnit.SECONDS);
        Runtime.getRuntime().addShutdownHook(new Thread(ticker::shutdown));

        try {
            new HttpApiServer(exchange, httpPort).start();
        } catch (IOException e) {
            System.err.println("HTTP gateway warning (TCP server still starting): " + e.getMessage());
        }

        try (ServerSocket server = new ServerSocket(port)) {
            System.out.println("TradeSphere TCP server running on port " + port);
            while (true) {
                Socket socket = server.accept();
                System.out.println("Client connected: " + socket.getRemoteSocketAddress());
                new Thread(() -> handle(socket), "client-" + socket.getPort()).start();
            }
        } catch (IOException e) {
            System.err.println("Server error: " + e.getMessage());
        }
    }

    private static void handle(Socket socket) {
        String loggedIn = null;
        try (socket;
             BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {
            socket.setSoTimeout(120000);
            String line;
            while ((line = in.readLine()) != null) {
                String[] p = line.split("\\|", -1);
                String response;
                try {
                    switch (p[0]) {
                        case "REGISTER":
                            response = p.length == 3 ? exchange.register(p[1], p[2]) : "ERR|Invalid request";
                            break;
                        case "LOGIN":
                            response = p.length == 3 ? exchange.login(p[1], p[2]) : "ERR|Invalid request";
                            if (response.startsWith("OK|")) loggedIn = p[1].trim();
                            break;
                        case "MARKET":
                            response = exchange.market();
                            break;
                        case "DEPTH":
                            response = p.length == 2 ? exchange.depth(p[1]) : "ERR|Usage: DEPTH|SYMBOL";
                            break;
                        case "CANDLES":
                            response = p.length == 2 ? exchange.candles(p[1]) : "ERR|Usage: CANDLES|SYMBOL";
                            break;
                        case "LEADERBOARD":
                            response = exchange.leaderboard();
                            break;
                        case "PORTFOLIO":
                            response = loggedIn == null ? "ERR|Login required" : exchange.portfolio(loggedIn);
                            break;
                        case "BUY":
                        case "SELL":
                            response = loggedIn == null ? "ERR|Login required"
                                    : (p.length == 3 ? exchange.order(loggedIn, p[0], p[1], Integer.parseInt(p[2])) : "ERR|Invalid request");
                            break;
                        case "LIMIT_BUY":
                        case "LIMIT_SELL":
                            response = loggedIn == null ? "ERR|Login required"
                                    : (p.length == 4 ? exchange.limitOrder(loggedIn, p[0], p[1], Integer.parseInt(p[2]), Double.parseDouble(p[3])) : "ERR|Usage: LIMIT_BUY|SYMBOL|QTY|PRICE");
                            break;
                        case "STOP_SELL":
                            response = loggedIn == null ? "ERR|Login required"
                                    : (p.length == 4 ? exchange.stopOrder(loggedIn, p[1], Integer.parseInt(p[2]), Double.parseDouble(p[3])) : "ERR|Usage: STOP_SELL|SYMBOL|QTY|STOP_PRICE");
                            break;
                        case "CANCEL":
                            response = loggedIn == null ? "ERR|Login required"
                                    : (p.length == 2 ? exchange.cancelOrder(loggedIn, p[1]) : "ERR|Usage: CANCEL|ORDER_ID");
                            break;
                        case "ORDERS":
                            response = loggedIn == null ? "ERR|Login required" : exchange.orders(loggedIn);
                            break;
                        case "WATCHLIST":
                            response = loggedIn == null ? "ERR|Login required" : exchange.watchlist(loggedIn);
                            break;
                        case "WATCH_ADD":
                            response = loggedIn == null ? "ERR|Login required"
                                    : (p.length == 2 ? exchange.watchAdd(loggedIn, p[1]) : "ERR|Usage: WATCH_ADD|SYMBOL");
                            break;
                        case "WATCH_REMOVE":
                            response = loggedIn == null ? "ERR|Login required"
                                    : (p.length == 2 ? exchange.watchRemove(loggedIn, p[1]) : "ERR|Usage: WATCH_REMOVE|SYMBOL");
                            break;
                        case "ALERTS":
                            response = loggedIn == null ? "ERR|Login required" : exchange.alerts(loggedIn);
                            break;
                        case "ALERT_ADD":
                            response = loggedIn == null ? "ERR|Login required"
                                    : (p.length == 4 ? exchange.addAlert(loggedIn, p[1], p[2], Double.parseDouble(p[3])) : "ERR|Usage: ALERT_ADD|SYMBOL|ABOVE/BELOW|PRICE");
                            break;
                        case "ALERT_DEL":
                            response = loggedIn == null ? "ERR|Login required"
                                    : (p.length == 2 ? exchange.deleteAlert(loggedIn, p[1]) : "ERR|Usage: ALERT_DEL|ALERT_ID");
                            break;
                        case "HISTORY":
                            response = loggedIn == null ? "ERR|Login required" : exchange.history(loggedIn);
                            break;
                        case "PING":
                            response = "OK|PONG";
                            break;
                        case "QUIT":
                            response = "OK|BYE";
                            out.println(response);
                            return;
                        default:
                            response = "ERR|Unknown command";
                    }
                } catch (NumberFormatException e) {
                    response = "ERR|Invalid numeric parameter";
                } catch (Exception e) {
                    response = "ERR|Request failed: " + e.getMessage();
                }
                if (p[0].matches("BUY|SELL|LIMIT_BUY|LIMIT_SELL|STOP_SELL|CANCEL")) {
                    Exchange.audit(response.startsWith("OK|") ? "ORDER_ACCEPTED" : "ORDER_REJECTED", loggedIn, p[0] + " " + response);
                }
                out.println(response);
            }
        } catch (IOException e) {
            System.out.println("Client disconnected: " + socket.getRemoteSocketAddress());
        }
    }
}
