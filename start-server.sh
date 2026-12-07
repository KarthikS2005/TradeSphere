#!/usr/bin/env bash
set -e
mkdir -p out
javac -encoding UTF-8 -d out src/main/java/tradesphere/*.java
java -cp out tradesphere.TradeSphereServer
