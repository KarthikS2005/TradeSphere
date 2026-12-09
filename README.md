# 📈 TradeSphere — Distributed Stock Exchange & Trading Ecosystem

> **An end-to-end distributed client-server stock exchange simulator and interactive trading terminal featuring a multi-threaded Java TCP exchange core, Level-2 order book matching, portfolio P&L analytics, a modern dark-mode Web Trading Terminal, and a Java Swing desktop client.**

⚠️ *Disclaimer: TradeSphere is an educational and simulation trading ecosystem. It uses generated simulated stock prices and virtual cash (`₹100,000.00` starting balance) — it is **not** connected to any real stock exchange (NSE/BSE) and does not handle real-money transactions.*

---

## 🎯 Objective — Why Was This Project Made?

Real-world financial exchanges solve hard systems-engineering problems every millisecond: handling thousands of concurrent client connections, preventing race conditions on shared account balances, managing order-book depth and escrow reservations, computing real-time profit/loss, and streaming market ticks across heterogeneous clients.

**TradeSphere was built to bridge the gap between classroom networking concepts and a realistic trading ecosystem** by demonstrating:
- 🔒 **Thread-Safe Distributed State Management:** Preventing double-spending and overselling when multiple traders act concurrently on the same exchange server.
- ⚡ **Multi-Protocol Architecture:** Supporting both a raw line-oriented **TCP Socket wire protocol** (for ultra-lightweight desktop clients) and an **HTTP/JSON REST API** (for modern browser-based terminals).
- 📊 **Realistic Order Matching & Risk Controls:** Moving beyond naive instant buy/sell into Limit Orders, Stop-Loss triggers, cash/share escrow, ±15% circuit breakers, and Level-2 Bid/Ask depth.
- 🖥️ **Dual-Client Experience:** Giving users both a native **Java Swing Desktop Client** and an institutional-style **Web Trading Terminal** (`frontend/`) backed by persistent CSV ledgers.

---

## 👥 Who Is This Project Made For?

- 🎓 **Computer Science & Engineering Students:** Ideal as a capstone, Distributed Systems, Computer Networks (TCP/IP sockets & concurrency), or Java OOP project.
- 💹 **Aspiring Fintech & Quant Developers:** Great sandbox for learning how order books, bid-ask spreads, OHLCV candlesticks, cost-basis accounting, and stop-loss triggers work under the hood.
- 🏆 **Classroom & Coding Club Trading Competitions:** Thanks to the built-in multi-user **Global Leaderboard** and shared server state, instructors or clubs can host live LAN paper-trading sessions.
- 🧑‍💻 **Full-Stack Learners:** Demonstrates how a classic Java socket backend can cleanly integrate with a modern zero-dependency HTML5 Canvas + JavaScript web frontend (`frontend/`).

---

## 🚀 Implemented Phases (Phases 1 to 5)

### 🧱 Phase 1: Core Distributed TCP Exchange & Desktop Foundation
- 🧵 **Multi-Threaded TCP Socket Server** (`TradeSphereServer` on port `5050`): Spawns an independent worker thread per connected client socket with a 120s socket timeout.
- 🔐 **Account Registration & SHA-256 Auth:** Each newly registered account starts with `₹100,000.00` virtual cash and default watchlist symbols.
- 📈 **8 Listed Simulated Stocks:** `TCS`, `INFY`, `RELIANCE`, `HDFCBANK`, `ITC`, `WIPRO`, `TATAMOTORS`, and `SBIN` across IT, Banking, Energy, FMCG, and Automotive sectors.
- 💾 **Automatic CSV Persistence (`data/`):** Automatically persists and reloads `accounts.csv`, `trades.csv`, and `orders.csv`.
- 🐛 **Protocol Hardening:** Fixed delimiter regex escaping (`split("\\|")`) across both server and Swing client so pipe-delimited messages parse reliably.

### 📘 Phase 2: Order Matching Engine, Escrow & Level-2 Order Book
- 🎯 **Limit Orders (`LIMIT_BUY`, `LIMIT_SELL`):** Buy below market or sell above market; orders execute immediately if marketable or rest in the Order Book until market ticks cross your price.
- 🛡️ **Stop-Loss Protection (`STOP_SELL`):** Arms a trigger price below market to automatically liquidate shares if the stock drops to or below your stop level.
- 🏦 **Escrow & Margin Reservation:** Funds for open `LIMIT_BUY` orders (`reservedCash`) and shares for open `LIMIT_SELL` / `STOP_SELL` orders (`reservedShares`) are locked so traders cannot double-spend or oversell; cancelling an open order immediately refunds the escrow.
- 📚 **Level-2 Order Book Depth (`DEPTH`):** Aggregates top bid and ask levels, order counts, and live bid-ask spread.

### 📊 Phase 3: Portfolio Analytics, OHLCV Candles, Alerts & Leaderboard
- 💰 **Weighted Average Cost Basis & P&L:** Tracks `avgCost` per holding, **Unrealized P&L**, **Unrealized Return %**, and cumulative **Realized P&L** upon selling.
- 🕯️ **Live OHLCV Candlestick Buffer (`CANDLES`):** Maintains rolling Open/High/Low/Close/Volume bars (seeded with 24 initial bars and updated on every 2-second tick and trade).
- ⭐ **Personal Watchlist (`WATCHLIST`):** Star/unstar stocks per user account, persisted in `accounts.csv`.
- 🔔 **Target Price Alerts (`ALERTS`):** Create `ABOVE` or `BELOW` price thresholds that automatically flip to `TRIGGERED` with timestamps and UI toast notifications.
- 🏆 **Global Trader Leaderboard (`LEADERBOARD`):** Ranks all registered accounts by Total Net Worth, ROI %, Realized P&L, and Total Trades.
- 🚦 **±15% Circuit Breaker:** Prevents simulated prices and limit orders from exceeding ±15% of the stock's opening price.

### 🌐 Phase 4: HTTP REST Gateway & Modern Web Frontend (`frontend/`)
- 🔌 **Embedded Java HTTP Gateway (`HttpApiServer` on port `8080`):** Built on JDK 17's `com.sun.net.httpserver.HttpServer` (zero external Maven dependencies!) exposing JSON REST APIs + serving `frontend/`.
- ⚡ **Node.js Web Terminal & Auto-Bridge (`frontend/server.mjs` on port `3000`):**
  - Automatically detects if the Java TCP server (`localhost:5050`) is online and bridges all `/api/*` calls directly to Java over TCP sockets.
  - If Java is not running (e.g., on machines without JDK installed), seamlessly activates a compatible **Standalone Exchange Engine** in Node.js sharing the exact same `data/*.csv` persistence format!
- 🎨 **TradeSphere Web Terminal UI (`frontend/index.html`, `styles.css`, `charts.js`, `app.js`):**
  - 📡 **Live Scrolling Market Ticker Tape** with click-to-focus symbol switching.
  - 🔍 **Market Watch & Screener** with search bar, sector tags, `All` vs `★ Watchlist` filter.
  - 📉 **Interactive HTML5 Canvas Chart** (`charts.js`) supporting **Candlestick (OHLC)** and **Area + 5-Period SMA** modes, volume histogram, and hover crosshair OHLCV readout.
  - 📖 **Interactive Level-2 Order Book** — click any bid/ask price row to prefill your Limit/Stop ticket.
  - 🧾 **Smart Order Ticket** with `BUY`/`SELL` switch, `Market`/`Limit`/`Stop-Loss` tabs, quick quantity buttons (`1`, `5`, `10`, `25`, `Max`), and live cost/escrow preview.
  - 📑 **Multi-Tab Bottom Analytics Dock:** Portfolio & P&L (with allocation bar & quick-sell), Open Orders (1-click cancel), Price Alerts, Trade History, and Leaderboard.
  - ⚡ **1-Click Demo Quick-Start:** Instantly creates and signs in a funded demo trader from the login modal.

### 🤖 Phase 5: Automated Market Maker Bot & Upgraded Swing Client
- 🦾 **Market Maker Liquidity Simulator (`MarketMakerBot.java`):** Continuously quotes 4 bid and 4 ask liquidity levels around every stock's live price so Level-2 Order Books remain realistic and responsive without distorting the human trader leaderboard.
- 🖥️ **Upgraded Java Swing Desktop Client (`TradeSphereClient.java`):** Enhanced with 5 tabs (**Market & Order Book**, **Portfolio & P&L**, **Open Orders & Alerts**, **Trade History**, **Leaderboard**), live Level-2 depth split pane, and Market/Limit/Stop-Loss order controls.
- ☁️ **CloudWatch Trading Activity Alerts:** Emits structured events for new account registrations, successful logins, and completed buy/sell fills; the CloudWatch template creates one-minute alarms for each event.
- ☁️ **Lambda Web Deployment:** Serves the web terminal and REST API through API Gateway and Lambda, with one batched dashboard snapshot and a scheduled idle tick.

---

## ⚙️ Full Working — How Everything Connects

```text
+-------------------------------------------------------------------+
|                     USER CLIENTS (Any Mix)                        |
|                                                                   |
|  1) Java Swing Desktop Client  ---> TCP Socket (localhost:5050)   |
|  2) Browser Web Terminal       ---> Java HTTP Gateway (:8080)     |
|  3) Browser Web Terminal       ---> Node Bridge (:3000 -> :5050)  |
|                                     (or Standalone Node Engine)   |
+-------------------------------------------------------------------+
                                  |
                                  v
+-------------------------------------------------------------------+
|             SYNCHRONIZED EXCHANGE CORE (Exchange.java)            |
|                                                                   |
|  * Accounts, SHA-256 Auth & Escrow (reservedCash / reservedShares)|
|  * 2s Market Ticker Scheduler + +/-15% Circuit Breaker Bands      |
|  * Limit & Stop-Loss Matching + Price Alert Evaluation            |
|  * MarketMakerBot Level-2 Bid/Ask Liquidity Quotes                |
|  * OHLCV Candle Ring Buffer & Leaderboard Ranking                 |
+-------------------------------------------------------------------+
                                  |
                                  v
+-------------------------------------------------------------------+
|               CSV PERSISTENCE LEDGER (data/*.csv)                 |
|     accounts.csv     |     orders.csv     |     trades.csv        |
+-------------------------------------------------------------------+
```

### 🔄 Step-by-Step Lifecycle of a Trade
1. **Authentication:** The trader registers or logs in (`REGISTER` / `LOGIN`). Passwords are hashed with SHA-256; web sessions receive a bearer token (`X-Auth-Token`), while Swing clients keep a stateful TCP session.
2. **Market Tick Loop:** Every **2 seconds**, the exchange updates prices within ±15% circuit bounds, appends OHLCV candles, refreshes `MarketMakerBot` bid/ask depth, checks resting Limit/Stop orders for fills, and triggers Price Alerts.
3. **Order Placement:**
   - **Market Order (`BUY`/`SELL`):** Validates cash or available shares, executes immediately at LTP, updates weighted `avgCost` and `realizedPnl`, logs the trade, and saves CSV files.
   - **Limit Order (`LIMIT_BUY`/`LIMIT_SELL`):** If immediately marketable, fills right away; otherwise locks cash or shares in escrow (`reservedCash`/`reservedShares`) and waits in the book until ticks cross the limit price (or the user clicks **Cancel**).
   - **Stop-Loss (`STOP_SELL`):** Locks shares and stays armed until the stock price drops to or below the stop trigger price.

---

## 📁 Project Structure

```text
TradeSphere/
├── pom.xml                                  # Maven build config (Java 17)
├── README.md                                # Complete project guide & docs
├── cloudwatch-alerts.yaml                   # Log group, event metrics & CloudWatch alarms
├── compose.cloudwatch.yaml                  # AWS CloudWatch Logs driver override
├── template.yaml                            # API Gateway, Lambda, IAM and EventBridge deployment
├── start-server.bat / start-server.sh       # Compile & launch Java TCP (:5050) + HTTP (:8080) server
├── start-client.bat / start-client.sh       # Compile & launch Java Swing Desktop Client
├── start-frontend.bat / start-frontend.sh   # Launch Node.js Web Terminal (:3000)
├── data/                                    # Auto-created CSV persistence (accounts, orders, trades)
├── frontend/                                # Phase 4 Web Trading Terminal
│   ├── package.json                         # npm start / npm test scripts
│   ├── server.mjs                           # Zero-dependency Node HTTP server + TCP bridge + fallback engine
│   ├── index.html                           # Trading terminal layout & modals
│   ├── styles.css                           # Dark fintech institutional theme
│   ├── charts.js                            # HTML5 Canvas Candlestick & Area+SMA chart engine
│   ├── app.js                               # State management, REST polling & order/alert controllers
│   └── tests/
│       └── verify.mjs                       # Automated end-to-end API & trading flow test suite
└── src/main/java/tradesphere/
    ├── Exchange.java                        # Core synchronized exchange, matching, P&L, candles, CSV I/O
    ├── LambdaHandler.java                   # API Gateway / EventBridge Lambda adapter
    ├── MarketMakerBot.java                  # Automated Level-2 bid/ask liquidity generator
    ├── HttpApiServer.java                   # Built-in JDK 17 HTTP REST gateway + static file server
    ├── TradeSphereServer.java               # Multi-threaded TCP socket server (:5050) + HTTP (:8080)
    └── TradeSphereClient.java               # Upgraded 5-tab Java Swing desktop client
```

---

## 🛠️ Requirements & How to Run

### Option A: 🌐 Web Frontend (Fastest — Requires Node.js 18+, Works Standalone OR With Java!)
1. **Windows:** Double-click `start-frontend.bat` (or run `node frontend/server.mjs` in a terminal).
2. **macOS / Linux:**
   ```bash
   chmod +x start-frontend.sh
   ./start-frontend.sh
   ```
3. Open **http://localhost:3000** in your browser!
   - If the Java `TradeSphereServer` is running on port `5050`, the top-right status pill will show **`Java TCP :5050 Connected`**.
   - If Java is not running, it automatically runs in **`Standalone Node Engine`** mode with full CSV persistence!

### Option B: ☕ Full Java Backend + Swing Desktop Client (Requires JDK 17+)
1. **Windows:**
   - Double-click `start-server.bat` (starts TCP on `:5050` **and** embedded Web Terminal on `http://localhost:8080`).
   - Double-click `start-client.bat` to open one or more Swing desktop clients.
2. **macOS / Linux:**
   ```bash
   chmod +x start-server.sh start-client.sh
   ./start-server.sh
   # In another terminal:
   ./start-client.sh
   ```
3. **Maven Build:**
   ```bash
   mvn package
   java -cp target/classes tradesphere.TradeSphereServer
   java -cp target/classes tradesphere.TradeSphereClient
   ```

> 💡 **LAN Multiplayer Mode:** Run the server on one machine and enter its LAN IP address in each Swing client (port `5050`) or point browsers to `http://<SERVER-IP>:8080` / `:3000` to run live multi-trader classroom competitions!

### Option C: AWS EC2 (Private Docker Deployment)

The Docker setup builds the Java 17 exchange and serves the web dashboard/API from the same container. Local runs default to CSV persistence. For AWS, set `TRADESPHERE_STORAGE=dynamodb`, `TRADESPHERE_DYNAMODB_TABLE=TradeSphere`, and `AWS_REGION=ap-south-1`; DynamoDB uses a pay-per-request table with string partition/sort keys (`pk`/`sk`). The first DynamoDB startup imports the EC2 data volume's CSV ledgers once and records a migration marker. It does not upload the developer's local `data/` directory, and it leaves the EC2 CSV files in place as a backup.

Give the EC2 instance an IAM role scoped to the DynamoDB table with only `dynamodb:Scan`, `dynamodb:BatchWriteItem`, and `dynamodb:PutItem`; do not put AWS keys in the image or container environment. Set the instance metadata hop limit to `2` so the container can use the instance role. Add this statement to that role for application log delivery (replace `<ACCOUNT_ID>`):

```json
{
  "Effect": "Allow",
  "Action": ["logs:CreateLogStream", "logs:PutLogEvents"],
  "Resource": "arn:aws:logs:ap-south-1:<ACCOUNT_ID>:log-group:/tradesphere/application:log-stream:*"
}
```

Create CloudWatch alarms for EC2 `CPUUtilization` at or above 80% for 5 minutes and `StatusCheckFailed` at or above 1.

The application writes JSON audit events to standard output for account registration, successful login, and **filled** buy/sell trades (including limit/stop fills). It does not log passwords. Deploy the application log group, metric filters, and four event alarms with CloudFormation:

```powershell
aws cloudformation deploy --template-file cloudwatch-alerts.yaml --stack-name tradesphere-alerts --region ap-south-1
```

By default, alarms are visible in the CloudWatch console. To receive notifications, create an SNS topic, confirm an email subscription to it, and pass its ARN when deploying:

```powershell
aws cloudformation deploy --template-file cloudwatch-alerts.yaml --stack-name tradesphere-alerts --region ap-south-1 --parameter-overrides NotificationTopicArn=<SNS_TOPIC_ARN>
```

After the stack has created the log group, start/redeploy the container with the CloudWatch logging override:

```powershell
docker compose -f compose.yaml -f compose.cloudwatch.yaml up --build -d
```

The alarms trigger on one or more matching events in a 60-second period. Order alerts mean an order was **executed**, not merely submitted or left waiting in the order book. CloudWatch Logs retains application events for 30 days; logs include usernames, symbols, and trade quantities/prices.

1. In AWS region **`ap-south-1` (Mumbai)**, create an EC2 instance and security group that allows SSH (`22/tcp`) only from your current IP. Do not add inbound rules for `5050` or `8080`. Ensure the instance has enough EBS disk space and review current AWS pricing before launching.
2. Create the DynamoDB table with `pk` (partition key) and `sk` (sort key), using on-demand billing. Create and attach the scoped EC2 instance role before starting the application in DynamoDB mode.
3. Install Docker Engine on the instance. If using Docker Compose, install its v2 plugin too; Amazon Linux package installs may not include it.
4. From this project directory in PowerShell, copy the app sources and Docker files (replace the key path and public IP):
   ```powershell
   ssh -i C:\path\to\key.pem ec2-user@<EC2_PUBLIC_IP> "mkdir -p ~/tradesphere"
   scp -i C:\path\to\key.pem -r Dockerfile compose.yaml compose.cloudwatch.yaml .dockerignore src frontend ec2-user@<EC2_PUBLIC_IP>:~/tradesphere/
   ssh -i C:\path\to\key.pem ec2-user@<EC2_PUBLIC_IP> "cd ~/tradesphere && printf 'TRADESPHERE_STORAGE=dynamodb\nTRADESPHERE_DYNAMODB_TABLE=TradeSphere\nAWS_REGION=ap-south-1\n' > .env && docker compose -f compose.yaml -f compose.cloudwatch.yaml up --build -d"
   ```
5. Open an SSH tunnel from your computer:
   ```powershell
   ssh -i C:\path\to\key.pem -N -L 8080:127.0.0.1:8080 -L 5050:127.0.0.1:5050 ec2-user@<EC2_PUBLIC_IP>
   ```
   While it is running, open **http://localhost:8080** for the dashboard. The Swing client can connect to `localhost:5050`.
6. Check status with `docker compose ps` on the instance. The `tradesphere-data` volume survives container replacement; back it up before replacing or terminating the EC2 instance. Do not use `docker compose down --volumes` unless you intend to delete that data. When finished, terminate EC2, delete the DynamoDB table and CloudWatch alarms, remove the EC2 instance profile and role, and delete the SSH key pair and local private key. The EC2 root volume is deleted on termination; DynamoDB, alarms, IAM resources, and the key pair are not.

#### SSH connection timed out

A connection timeout usually means the SSH network path is blocked; a bad key normally produces `Permission denied (publickey)` after connecting. From PowerShell, check that port 22 is reachable:

```powershell
Test-NetConnection <EC2_PUBLIC_IP> -Port 22
```

If it fails, verify the instance is running and has a public IPv4 address, its subnet route table has a route to an Internet Gateway, and its security group allows inbound TCP 22 only from your current public IP with `/32`. Also check network ACL return traffic and whether your local network blocks outbound SSH. Use the correct login name for the AMI (`ec2-user` for Amazon Linux, `ubuntu` for Ubuntu) and the matching key file. Do not open SSH to `0.0.0.0/0` or share the private key. If port 22 is reachable but SSH still fails, capture the final lines of `ssh -vvv -i C:\path\to\key.pem ec2-user@<EC2_PUBLIC_IP>` output, omitting paths or other details you consider private.

The app's current HTTP API is unencrypted by itself and uses educational SHA-256 password hashing. Keep the security group private as above and access it over SSH only. Public/domain-based HTTPS deployment requires additional security work and a separate cost review. DynamoDB on-demand usage, CloudWatch alarms, EC2, EBS, and public IPv4 can incur charges; Free Tier and budget alerts do not guarantee a hard spending cap.

### Option D: AWS Lambda (Web Terminal + REST API)

This deployment is for the browser terminal only. Lambda/API Gateway does not expose the long-lived TCP socket used by the Swing client, so the desktop client is not supported. The Lambda function serializes requests (`ReservedConcurrentExecutions: 1`) and the browser polls a single `/api/snapshot` endpoint. While requests are active, they advance the market at most every 2 seconds; EventBridge advances it once per minute while idle. As with a server restart, a Lambda cold start resets in-memory market prices, price alerts, and login sessions; accounts, orders, and trades remain in DynamoDB.

Use a least-privilege IAM Identity Center profile, not the AWS root user. Create the CloudWatch log group and activity alarms first, then build and deploy from the repository root with AWS SAM CLI and Docker installed:

```powershell
aws cloudformation deploy --template-file cloudwatch-alerts.yaml --stack-name tradesphere-alerts --region ap-south-1 --profile tradesphere
sam build --use-container
sam deploy --guided --region ap-south-1 --profile tradesphere --capabilities CAPABILITY_IAM
```

In the SAM prompts, keep `DynamoDbTableName` set to the existing `TradeSphere` table. The stack creates the HTTPS HTTP API, Lambda execution role/function, and one-minute EventBridge schedule. The function role is scoped to the table and application log group. Lambda request throttling and DynamoDB/CloudWatch/API Gateway usage can incur charges; this single-concurrency setup is intended for a small educational demo, not production trading.

To remove the Lambda stack, use the stack name chosen during `sam deploy --guided`, then remove the separate alarms stack. The DynamoDB table is not owned by either stack; delete it separately only if you intend to permanently erase its account, order, and trade data:

```powershell
sam delete --stack-name <SAM_STACK_NAME> --region ap-south-1 --profile tradesphere
aws cloudformation delete-stack --stack-name tradesphere-alerts --region ap-south-1 --profile tradesphere
```

---

## 🧪 Automated Verification

Run the end-to-end verification suite (tests registration, login, market quotes, Level-2 depth, OHLCV candles, Market Buy, Limit Buy escrow & cancellation refund, Stop-Loss share locking, oversell protection, Watchlist, Price Alerts, History, Leaderboard, and frontend assets):

```bash
node frontend/tests/verify.mjs
```

---

## 📡 Protocol & API Overview

### 🔌 TCP Wire Protocol (Port `5050`, UTF-8 line-delimited, `|` separated)
- **Auth:** `REGISTER|<user>|<pass>`, `LOGIN|<user>|<pass>`, `PING`, `QUIT`
- **Market Data:** `MARKET`, `DEPTH|<symbol>`, `CANDLES|<symbol>`, `LEADERBOARD`
- **Trading:** `BUY|<sym>|<qty>`, `SELL|<sym>|<qty>`, `LIMIT_BUY|<sym>|<qty>|<price>`, `LIMIT_SELL|<sym>|<qty>|<price>`, `STOP_SELL|<sym>|<qty>|<stopPrice>`, `CANCEL|<orderId>`, `ORDERS`
- **Analytics & Tools:** `PORTFOLIO`, `HISTORY`, `WATCHLIST`, `WATCH_ADD|<sym>`, `WATCH_REMOVE|<sym>`, `ALERTS`, `ALERT_ADD|<sym>|<ABOVE|BELOW>|<price>`, `ALERT_DEL|<alertId>`

### 🌐 HTTP REST API (Ports `8080` Java / `3000` Node Bridge)
- `GET /api/health` • `GET /api/snapshot?symbol=TCS` • `GET /api/market` • `GET /api/depth?symbol=TCS` • `GET /api/candles?symbol=TCS` • `GET /api/leaderboard`
- `POST /api/register` • `POST /api/login` • `POST /api/logout`
- `GET /api/portfolio` • `GET /api/orders` • `GET /api/history` • `GET /api/watchlist` • `GET /api/alerts`
- `POST /api/order` • `POST /api/orders/cancel` • `POST /api/watchlist` • `POST /api/alerts` • `POST /api/alerts/delete`

---

## ⚠️ Important Simulation Limitations & Security Notes
- 🎲 **Simulated Data:** Stock prices move via a bounded stochastic tick generator, not live NSE/BSE feeds.
- 🔐 **Educational Password Hashing:** Passwords use SHA-256 for demonstration simplicity; production deployments should use Argon2id/bcrypt with per-user salts and HTTPS/TLS.
- ⚖️ **Matching Simplification:** Limit orders match against market ticks crossing their threshold and `MarketMakerBot` quotes provide synthetic Level-2 liquidity.
