package tradesphere;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Upgraded Swing desktop client for the TradeSphere Exchange Server.
 * Supports Phase 1-3 trading: Market, Limit, Stop-Loss orders, Level-2 Depth,
 * Portfolio Cost-Basis & P&L, Open Orders, Price Alerts, and Leaderboard.
 */
public class TradeSphereClient extends JFrame {
    private Socket socket;
    private BufferedReader in;
    private PrintWriter out;
    private String username;

    private final JLabel status = new JLabel("Not connected");
    private final DefaultTableModel marketModel = model("Symbol", "Company", "Sector", "Price (₹)", "Previous (₹)", "Change", "Volume");
    private final DefaultTableModel depthBidModel = model("Bid Price (₹)", "Bid Qty", "Orders");
    private final DefaultTableModel depthAskModel = model("Ask Price (₹)", "Ask Qty", "Orders");
    private final DefaultTableModel holdingsModel = model("Symbol", "Qty", "Avail", "Avg Cost (₹)", "Last (₹)", "Value (₹)", "Unrealized P&L (₹)", "Return %");
    private final DefaultTableModel ordersModel = model("Order ID", "Time", "Type", "Symbol", "Qty", "Filled", "Target (₹)", "Status");
    private final DefaultTableModel alertsModel = model("Alert ID", "Symbol", "Condition", "Target (₹)", "Status", "Timestamp");
    private final DefaultTableModel historyModel = model("Time", "Side", "Symbol", "Qty", "Price (₹)", "Total (₹)", "Realized P&L (₹)");
    private final DefaultTableModel leaderboardModel = model("Rank", "Trader", "Net Worth (₹)", "ROI %", "Realized P&L (₹)", "Trades");

    private JTable marketTable;
    private JTable ordersTable;
    private JTable alertsTable;
    private final JComboBox<String> orderTypeBox = new JComboBox<>(new String[]{"MARKET", "LIMIT", "STOP_SELL"});
    private final JTextField quantityField = new JTextField("1", 6);
    private final JTextField limitPriceField = new JTextField("", 8);
    private final JLabel depthTitle = new JLabel("Level-2 Order Book (Select a stock)");

    private final JLabel cashLabel = new JLabel("Cash: —");
    private final JLabel reservedLabel = new JLabel("Escrow: —");
    private final JLabel valueLabel = new JLabel("Holdings: —");
    private final JLabel totalLabel = new JLabel("Net Worth: —");
    private final JLabel pnlLabel = new JLabel("Unrealized / Realized P&L: —");

    private final JComboBox<String> alertSymbolBox = new JComboBox<>(new String[]{"TCS", "INFY", "RELIANCE", "HDFCBANK", "ITC", "WIPRO", "TATAMOTORS", "SBIN"});
    private final JComboBox<String> alertCondBox = new JComboBox<>(new String[]{"ABOVE", "BELOW"});
    private final JTextField alertPriceField = new JTextField("", 8);

    private Timer refreshTimer;

    public TradeSphereClient() {
        super("TradeSphere | Distributed Stock Exchange & Trading Terminal");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(1160, 760);
        setLocationRelativeTo(null);

        String host = JOptionPane.showInputDialog(this, "Server host:", "localhost");
        if (host == null) System.exit(0);
        String portText = JOptionPane.showInputDialog(this, "Server port:", "5050");
        try {
            connect(host.trim(), Integer.parseInt(portText == null ? "5050" : portText.trim()));
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "Cannot connect to server: " + e.getMessage(), "Connection error", JOptionPane.ERROR_MESSAGE);
            System.exit(1);
        }
        if (!authenticate()) {
            closeConnection();
            System.exit(0);
        }

        buildUI();
        refreshAll();
        refreshTimer = new Timer(2000, e -> refreshAll());
        refreshTimer.start();
    }

    private static DefaultTableModel model(String... cols) {
        return new DefaultTableModel(cols, 0) {
            public boolean isCellEditable(int r, int c) { return false; }
        };
    }

    private void connect(String host, int port) throws IOException {
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 4000);
        in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
        status.setText("Connected to " + host + ":" + port);
    }

    private synchronized String request(String s) throws IOException {
        out.println(s);
        String r = in.readLine();
        if (r == null) throw new IOException("Server closed connection");
        return r;
    }

    private boolean authenticate() {
        while (true) {
            Object[] choices = {"Login", "Register", "Exit"};
            int choice = JOptionPane.showOptionDialog(this, "Welcome to TradeSphere. Choose an action.",
                    "Authentication", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, choices, choices[0]);
            if (choice == 2 || choice == -1) return false;
            JTextField user = new JTextField();
            JPasswordField pass = new JPasswordField();
            Object[] fields = {"Username:", user, "Password (min 4 chars):", pass};
            if (JOptionPane.showConfirmDialog(this, fields, String.valueOf(choices[choice]), JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) {
                continue;
            }
            try {
                String u = user.getText().trim(), p = new String(pass.getPassword());
                String result = request((choice == 0 ? "LOGIN" : "REGISTER") + "|" + u + "|" + p);
                if (result.startsWith("OK|") && choice == 0) {
                    username = u;
                    return true;
                }
                if (result.startsWith("OK|")) {
                    JOptionPane.showMessageDialog(this, result.substring(3));
                } else {
                    JOptionPane.showMessageDialog(this, result.substring(4), "Authentication failed", JOptionPane.WARNING_MESSAGE);
                }
            } catch (Exception e) {
                JOptionPane.showMessageDialog(this, e.getMessage());
                return false;
            }
        }
    }

    private void buildUI() {
        JPanel root = new JPanel(new BorderLayout(10, 10));
        root.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        root.setBackground(new Color(245, 247, 250));

        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        JLabel brand = new JLabel("TradeSphere Terminal");
        brand.setFont(new Font("SansSerif", Font.BOLD, 24));
        brand.setForeground(new Color(24, 54, 91));
        JLabel welcome = new JLabel("Trader: " + username + "  •  Web Terminal: http://localhost:8080");
        welcome.setForeground(new Color(70, 90, 110));
        header.add(brand, BorderLayout.WEST);
        header.add(welcome, BorderLayout.EAST);
        root.add(header, BorderLayout.NORTH);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Market & Order Book", marketPanel());
        tabs.addTab("Portfolio & P&L", portfolioPanel());
        tabs.addTab("Open Orders & Alerts", ordersAndAlertsPanel());
        tabs.addTab("Trade History", historyPanel());
        tabs.addTab("Leaderboard", leaderboardPanel());
        root.add(tabs, BorderLayout.CENTER);

        status.setBorder(BorderFactory.createEmptyBorder(5, 3, 0, 3));
        root.add(status, BorderLayout.SOUTH);
        setContentPane(root);
    }

    private JPanel marketPanel() {
        JPanel p = new JPanel(new BorderLayout(8, 8));
        p.setBorder(BorderFactory.createEmptyBorder(8, 4, 4, 4));

        marketTable = new JTable(marketModel);
        marketTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        marketTable.setRowHeight(26);
        marketTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) loadDepthForSelection();
        });

        JPanel depthPanel = new JPanel(new BorderLayout(6, 6));
        depthPanel.setPreferredSize(new Dimension(360, 0));
        depthTitle.setFont(new Font("SansSerif", Font.BOLD, 13));
        depthPanel.add(depthTitle, BorderLayout.NORTH);
        JPanel depthSplit = new JPanel(new GridLayout(2, 1, 6, 6));
        JTable askTable = new JTable(depthAskModel);
        askTable.setRowHeight(22);
        JTable bidTable = new JTable(depthBidModel);
        bidTable.setRowHeight(22);
        depthSplit.add(new JScrollPane(askTable));
        depthSplit.add(new JScrollPane(bidTable));
        depthPanel.add(depthSplit, BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(marketTable), depthPanel);
        split.setResizeWeight(0.68);
        p.add(split, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        actions.add(new JLabel("Type:"));
        actions.add(orderTypeBox);
        actions.add(new JLabel("Qty:"));
        actions.add(quantityField);
        actions.add(new JLabel("Limit/Stop ₹:"));
        actions.add(limitPriceField);

        JButton buy = new JButton("Buy / Limit Buy");
        JButton sell = new JButton("Sell / Limit / Stop");
        JButton refresh = new JButton("Refresh");
        buy.addActionListener(e -> placeOrder("BUY"));
        sell.addActionListener(e -> placeOrder("SELL"));
        refresh.addActionListener(e -> refreshAll());
        actions.add(buy);
        actions.add(sell);
        actions.add(refresh);
        p.add(actions, BorderLayout.SOUTH);
        return p;
    }

    private JPanel portfolioPanel() {
        JPanel p = new JPanel(new BorderLayout(8, 8));
        JPanel summary = new JPanel(new FlowLayout(FlowLayout.LEFT, 18, 10));
        summary.add(cashLabel);
        summary.add(reservedLabel);
        summary.add(valueLabel);
        summary.add(totalLabel);
        summary.add(pnlLabel);
        p.add(summary, BorderLayout.NORTH);
        JTable t = new JTable(holdingsModel);
        t.setRowHeight(25);
        p.add(new JScrollPane(t), BorderLayout.CENTER);
        return p;
    }

    private JPanel ordersAndAlertsPanel() {
        JPanel p = new JPanel(new GridLayout(2, 1, 8, 8));
        p.setBorder(BorderFactory.createEmptyBorder(8, 4, 4, 4));

        JPanel ordPanel = new JPanel(new BorderLayout(6, 6));
        ordPanel.setBorder(BorderFactory.createTitledBorder("Limit & Stop-Loss Orders"));
        ordersTable = new JTable(ordersModel);
        ordersTable.setRowHeight(24);
        ordPanel.add(new JScrollPane(ordersTable), BorderLayout.CENTER);
        JButton cancelBtn = new JButton("Cancel Selected Order");
        cancelBtn.addActionListener(e -> cancelSelectedOrder());
        JPanel ordActions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        ordActions.add(cancelBtn);
        ordPanel.add(ordActions, BorderLayout.SOUTH);

        JPanel alPanel = new JPanel(new BorderLayout(6, 6));
        alPanel.setBorder(BorderFactory.createTitledBorder("Price Alerts"));
        alertsTable = new JTable(alertsModel);
        alertsTable.setRowHeight(24);
        alPanel.add(new JScrollPane(alertsTable), BorderLayout.CENTER);
        JPanel alActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        alActions.add(new JLabel("Symbol:"));
        alActions.add(alertSymbolBox);
        alActions.add(alertCondBox);
        alActions.add(new JLabel("Target ₹:"));
        alActions.add(alertPriceField);
        JButton addAl = new JButton("Add Alert");
        JButton delAl = new JButton("Delete Selected");
        addAl.addActionListener(e -> createAlert());
        delAl.addActionListener(e -> deleteSelectedAlert());
        alActions.add(addAl);
        alActions.add(delAl);
        alPanel.add(alActions, BorderLayout.SOUTH);

        p.add(ordPanel);
        p.add(alPanel);
        return p;
    }

    private JPanel historyPanel() {
        JPanel p = new JPanel(new BorderLayout());
        JTable t = new JTable(historyModel);
        t.setRowHeight(24);
        p.add(new JScrollPane(t), BorderLayout.CENTER);
        return p;
    }

    private JPanel leaderboardPanel() {
        JPanel p = new JPanel(new BorderLayout());
        JTable t = new JTable(leaderboardModel);
        t.setRowHeight(26);
        p.add(new JScrollPane(t), BorderLayout.CENTER);
        return p;
    }

    private void placeOrder(String side) {
        int row = marketTable.getSelectedRow();
        if (row < 0) {
            JOptionPane.showMessageDialog(this, "Select a stock first.");
            return;
        }
        String symbol = String.valueOf(marketModel.getValueAt(row, 0));
        String type = String.valueOf(orderTypeBox.getSelectedItem());
        try {
            int qty = Integer.parseInt(quantityField.getText().trim());
            String cmd;
            if ("MARKET".equals(type)) {
                cmd = side + "|" + symbol + "|" + qty;
            } else if ("LIMIT".equals(type)) {
                double lp = Double.parseDouble(limitPriceField.getText().trim());
                cmd = ("BUY".equals(side) ? "LIMIT_BUY" : "LIMIT_SELL") + "|" + symbol + "|" + qty + "|" + lp;
            } else {
                if ("BUY".equals(side)) {
                    JOptionPane.showMessageDialog(this, "STOP_SELL is only for sell protection.");
                    return;
                }
                double sp = Double.parseDouble(limitPriceField.getText().trim());
                cmd = "STOP_SELL|" + symbol + "|" + qty + "|" + sp;
            }
            String r = request(cmd);
            if (r.startsWith("OK|")) {
                JOptionPane.showMessageDialog(this, r.split("\\|", -1)[1]);
            } else {
                JOptionPane.showMessageDialog(this, r.substring(4), "Order rejected", JOptionPane.WARNING_MESSAGE);
            }
            refreshAll();
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "Enter valid numeric quantity and price.");
        } catch (Exception e) {
            showError(e);
        }
    }

    private void cancelSelectedOrder() {
        int row = ordersTable.getSelectedRow();
        if (row < 0) return;
        String orderId = String.valueOf(ordersModel.getValueAt(row, 0));
        try {
            String r = request("CANCEL|" + orderId);
            JOptionPane.showMessageDialog(this, r.startsWith("OK|") ? r.substring(3) : r.substring(4));
            refreshAll();
        } catch (Exception e) { showError(e); }
    }

    private void createAlert() {
        try {
            String sym = String.valueOf(alertSymbolBox.getSelectedItem());
            String cond = String.valueOf(alertCondBox.getSelectedItem());
            double price = Double.parseDouble(alertPriceField.getText().trim());
            String r = request("ALERT_ADD|" + sym + "|" + cond + "|" + price);
            if (!r.startsWith("OK|")) JOptionPane.showMessageDialog(this, r.substring(4));
            refreshAll();
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Enter a valid target price.");
        } catch (Exception ex) { showError(ex); }
    }

    private void deleteSelectedAlert() {
        int row = alertsTable.getSelectedRow();
        if (row < 0) return;
        String alertId = String.valueOf(alertsModel.getValueAt(row, 0));
        try {
            request("ALERT_DEL|" + alertId);
            refreshAll();
        } catch (Exception ex) { showError(ex); }
    }

    private void refreshAll() {
        try {
            loadMarket();
            loadDepthForSelection();
            loadPortfolio();
            loadOrders();
            loadAlerts();
            loadHistory();
            loadLeaderboard();
            status.setText("Connected • Auto-refreshing every 2s • " + java.time.LocalTime.now().withNano(0));
        } catch (Exception e) {
            status.setText("Connection lost: " + e.getMessage());
        }
    }

    private void loadMarket() throws IOException {
        int prevRow = marketTable != null ? marketTable.getSelectedRow() : -1;
        String[] p = request("MARKET").split("\\|", -1);
        if (!"OK".equals(p[0])) return;
        marketModel.setRowCount(0);
        for (int i = 1; i < p.length; i++) {
            String[] r = p[i].split(",", -1);
            if (r.length < 9) continue;
            double price = Double.parseDouble(r[2]), prev = Double.parseDouble(r[3]);
            marketModel.addRow(new Object[]{r[0], r[1], r[4], r[2], r[3], String.format(Locale.US, "%+.2f%%", (price - prev) / prev * 100), r[8]});
        }
        if (prevRow >= 0 && prevRow < marketModel.getRowCount()) {
            marketTable.setRowSelectionInterval(prevRow, prevRow);
        } else if (marketModel.getRowCount() > 0 && prevRow < 0) {
            marketTable.setRowSelectionInterval(0, 0);
        }
    }

    private void loadDepthForSelection() {
        if (marketTable == null || marketTable.getSelectedRow() < 0) return;
        String sym = String.valueOf(marketModel.getValueAt(marketTable.getSelectedRow(), 0));
        try {
            String[] p = request("DEPTH|" + sym).split("\\|", -1);
            if (!"OK".equals(p[0]) || p.length < 6) return;
            depthTitle.setText(sym + " Order Book • Spread ₹" + p[3]);
            depthBidModel.setRowCount(0);
            if (!"-".equals(p[4])) {
                for (String lvl : p[4].split(";")) {
                    String[] r = lvl.split(",");
                    if (r.length == 3) depthBidModel.addRow(r);
                }
            }
            depthAskModel.setRowCount(0);
            if (!"-".equals(p[5])) {
                for (String lvl : p[5].split(";")) {
                    String[] r = lvl.split(",");
                    if (r.length == 3) depthAskModel.addRow(r);
                }
            }
        } catch (Exception ignored) {}
    }

    private void loadPortfolio() throws IOException {
        String[] p = request("PORTFOLIO").split("\\|", -1);
        if (!"OK".equals(p[0]) || p.length < 8) return;
        cashLabel.setText("Available: ₹" + p[1]);
        reservedLabel.setText("Escrow: ₹" + p[5]);
        valueLabel.setText("Holdings: ₹" + p[2]);
        totalLabel.setText("Net Worth: ₹" + p[3]);
        pnlLabel.setText("Unrealized: ₹" + p[6] + " | Realized: ₹" + p[7]);
        holdingsModel.setRowCount(0);
        if (!"-".equals(p[4])) {
            for (String item : p[4].split(";")) {
                String[] r = item.split(",");
                if (r.length == 8) {
                    holdingsModel.addRow(new Object[]{r[0], r[1], r[4], r[5], r[2], r[3], r[6], r[7] + "%"});
                }
            }
        }
    }

    private void loadOrders() throws IOException {
        String[] p = request("ORDERS").split("\\|", -1);
        ordersModel.setRowCount(0);
        for (int i = 1; i < p.length; i++) {
            String[] r = p[i].split(",");
            if (r.length == 8) ordersModel.addRow(r);
        }
    }

    private void loadAlerts() throws IOException {
        String[] p = request("ALERTS").split("\\|", -1);
        alertsModel.setRowCount(0);
        for (int i = 1; i < p.length; i++) {
            String[] r = p[i].split(",");
            if (r.length == 6) alertsModel.addRow(r);
        }
    }

    private void loadHistory() throws IOException {
        String[] p = request("HISTORY").split("\\|", -1);
        historyModel.setRowCount(0);
        for (int i = 1; i < p.length; i++) {
            String[] r = p[i].split(",");
            if (r.length == 7) historyModel.addRow(r);
        }
    }

    private void loadLeaderboard() throws IOException {
        String[] p = request("LEADERBOARD").split("\\|", -1);
        leaderboardModel.setRowCount(0);
        for (int i = 1; i < p.length; i++) {
            String[] r = p[i].split(",");
            if (r.length == 6) leaderboardModel.addRow(new Object[]{r[0], r[1], r[2], r[3] + "%", r[4], r[5]});
        }
    }

    private void showError(Exception e) {
        JOptionPane.showMessageDialog(this, e.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
    }

    private void closeConnection() {
        try {
            if (out != null) request("QUIT");
            if (socket != null) socket.close();
        } catch (Exception ignored) {}
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new TradeSphereClient().setVisible(true));
    }
}
