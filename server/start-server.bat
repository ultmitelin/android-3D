@echo off
REM Start the AI 3D proxy in the background (hidden window, no black console).
REM Double-click this file. Logic lives in start-server.ps1.

powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-server.ps1"

echo.
echo Press any key to close this window (the service keeps running in background).
pause >nul
exit /b 0
