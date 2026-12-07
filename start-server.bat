@echo off
if not exist out mkdir out
javac -encoding UTF-8 -d out src\main\java\tradesphere\*.java
if errorlevel 1 pause & exit /b 1
java -cp out tradesphere.TradeSphereServer
pause
