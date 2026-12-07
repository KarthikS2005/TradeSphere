@echo off
where node >nul 2>&1
if errorlevel 1 (
    echo Node.js is required for start-frontend.bat. Or run start-server.bat and open http://localhost:8080
    pause
    exit /b 1
)
echo Starting TradeSphere Web Terminal on http://localhost:3000 ...
node frontend\server.mjs
pause
