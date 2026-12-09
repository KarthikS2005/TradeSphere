# TradeSphere: AWS readiness checklist

Reviewed 8 Dec 2026. `[x]` = present in the code. `[ ]` = missing, partial or not yet done.
**Nothing here has been checked against a real AWS account.** `[x]` does not mean "deployed".

## Summary

| Requirement | Status |
|---|---|
| 1. Host in your AWS account (EC2 + Lambda) | Partial. Each has its own path, but they cannot safely run together |
| 2. DynamoDB for users and buy/sell | Mostly done. Login events are not stored |
| 3. All logs monitored in CloudWatch | Partial. Only 4 business events have metrics and alarms |

## Implementation phases

- [x] Phase 1: login records in DynamoDB
- [x] Phase 2: failed login, order, request and error logs
- [x] Phase 3: template for table, EC2, alarms and notification Lambda (written, YAML parses)
- [x] Phase 4: `.gitignore` and untrack data
- [ ] Phase 5: deploy to your AWS account and test (steps at the end)

## Decide this first: EC2 and Lambda together

Both load all data into memory at startup and write whole records back. If both use the same
table, one can overwrite the other's balances and holdings. Chosen: **A**.

- **A (recommended):** EC2 runs the app. Lambda does a side job that never writes trading data (for example, sending alarm or trade notifications). That Lambda is now in `aws-ec2.yaml`.
- **B:** Lambda runs the web app (already written). No EC2. The desktop (Swing) client will not work.

## Requirement 1: hosting

### EC2
- [x] `Dockerfile` (Java 17, non-root user)
- [x] `compose.yaml` (health check, restart, hardened container)
- [x] Written setup steps in `README.md` (Option C)
- [x] EC2 instance, security group and IAM role in `aws-ec2.yaml` (not deployed yet)
- [x] Instance metadata hop limit set to 2 (in template)
- [ ] Public access. The documented setup is private, reached only through an SSH tunnel
- [ ] HTTPS and a domain, if other people need to use it

### Lambda
- [x] `LambdaHandler.java` (web page and API)
- [x] `template.yaml` (API Gateway, Lambda, IAM policy, 1-minute schedule)
- [ ] Deployed with `sam build` and `sam deploy`
- [ ] Check your Lambda concurrency quota. `ReservedConcurrentExecutions: 1` fails to deploy on accounts limited to 10, which some new accounts are. Request an increase first; removing the line would allow multiple copies that overwrite each other
- [ ] Logins survive restarts. Sessions, price alerts and market prices are lost on a cold start
- [ ] Cost check. Each open browser tab calls the API every 2 seconds (about 43,000 requests a day)

## Requirement 2: DynamoDB

- [x] `DynamoDbStore.java` saves accounts, orders and trades
- [x] Registration stores the user (username, password hash, cash, holdings, watchlist)
- [x] Login checks the password against stored accounts
- [x] **Each login is recorded in DynamoDB** (today it is only printed to the log)
- [x] Buy and Sell options in the web page and desktop client
- [x] Filled buys and sells saved as trades, including limit and stop orders
- [x] One-time import of old CSV data
- [x] Table created by a template (today you create `TradeSphere` by hand: keys `pk` and `sk`, both strings, on-demand)
- [ ] Price alerts saved
- [ ] Write only what changed. Every trade currently rewrites all trades, so it gets slower and costlier over time
- [ ] Save balance and trade together (a failure midway can leave them out of step)

## Requirement 3: CloudWatch

- [x] Log group `/tradesphere/application`, 30-day retention
- [x] JSON log lines for register, successful login, buy filled, sell filled
- [x] 4 metric filters and 4 alarms (`cloudwatch-alerts.yaml`)
- [x] Log shipping from the EC2 container (`compose.cloudwatch.yaml`)
- [x] Lambda logs directed to the same group
- [x] Log failed logins and failed registrations
- [x] Log order placed, cancelled and rejected
- [x] Log API requests (all writes and all failures; successful reads are skipped to limit cost)
- [x] **Log server errors.** HTTP 500 errors are returned to the browser and never logged
- [x] Alarms for server errors and notification Lambda errors (DynamoDB throttle alarm not added)
- [x] EC2 CPU and status-check alarms (README mentions them; no template)
- [ ] EC2 operating system logs (needs the CloudWatch agent)
- [ ] Dashboard
- [x] Email notifications (the template accepts an SNS topic; you must create it)

## Security, before going public

- [ ] Salted, slow password hashing (today: plain SHA-256, 4-character minimum)
- [ ] Login rate limiting and session expiry
- [ ] Restrict CORS (today: any website)
- [x] `data/*.csv` untracked in Git (**old commits on GitHub still contain it**)
- [x] Add `.gitignore` for `data/`, `target/`, `out/`
- [ ] Commit the AWS files. `template.yaml`, `cloudwatch-alerts.yaml`, `compose.cloudwatch.yaml` and the Lambda code are not committed

## App features already built

- [x] Register, login, logout
- [x] Market, limit and stop-loss orders; cancel order
- [x] 8 simulated stocks, charts, order book
- [x] Portfolio, profit/loss, history, watchlist, price alerts, leaderboard
- [x] Web page, Java desktop client, local Node server (local use only)

## What was tested

- [x] `node frontend/tests/verify.mjs` passed. It tests the Node server only, not Java
- [x] Java server: register, wrong password, 3 buys and 1 sell, with a fake stand-in for DynamoDB
- [ ] Java unit tests (`mvn test`): not run, no Maven or network here
- [ ] Real DynamoDB, CloudWatch, Lambda, EC2, Docker and SAM build: not run

## Phase 5: deploy steps (run from the project folder)

Needs AWS CLI signed in, an EC2 key pair in `ap-south-1`, and no existing `TradeSphere` table or `tradesphere-alerts` stack.

```bash
aws cloudformation deploy --region ap-south-1 --stack-name tradesphere-alerts --template-file cloudwatch-alerts.yaml
aws cloudformation deploy --region ap-south-1 --stack-name tradesphere --template-file aws-ec2.yaml --capabilities CAPABILITY_IAM --parameter-overrides KeyName=YOUR_KEY SshCidr=YOUR_IP/32 AlertEmail=YOU@EXAMPLE.COM
aws cloudformation describe-stacks --region ap-south-1 --stack-name tradesphere --query "Stacks[0].Outputs"
```

Confirm the SNS email, wait a few minutes, then:

```bash
scp -i YOUR_KEY.pem -r Dockerfile pom.xml src frontend .dockerignore ec2-user@EC2_IP:~/
ssh -i YOUR_KEY.pem ec2-user@EC2_IP
docker build -t tradesphere .
docker run -d --restart unless-stopped -p 127.0.0.1:8080:8080 -p 127.0.0.1:5050:5050 -e TRADESPHERE_STORAGE=dynamodb -e AWS_REGION=ap-south-1 --log-driver awslogs --log-opt awslogs-region=ap-south-1 --log-opt awslogs-group=/tradesphere/application tradesphere
```

From your computer: `ssh -i YOUR_KEY.pem -N -L 8080:127.0.0.1:8080 ec2-user@EC2_IP`, open http://localhost:8080, register, log in, buy and sell.

- [ ] Rows appear in the `TradeSphere` table (including `LOGIN#...`)
- [ ] Log lines appear in `/tradesphere/application`
- [ ] Trade email arrives

Do not also deploy `template.yaml`: it would be a second writer to the same table.
