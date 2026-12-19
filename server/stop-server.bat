@echo off
REM Stop whatever is listening on port 8000.

setlocal enabledelayedexpansion
set FOUND=0

for /f "tokens=5" %%P in ('netstat -ano ^| findstr ":8000" ^| findstr "LISTENING"') do (
    echo Stopping PID=%%P
    taskkill /F /PID %%P >nul 2>&1
    set FOUND=1
)

if "!FOUND!"=="0" (
    echo [INFO] Nothing listening on port 8000. Service already stopped.
) else (
    echo [OK] Service stopped.
)

echo.
echo Press any key to close...
pause >nul
exit /b 0
