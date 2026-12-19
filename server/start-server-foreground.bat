@echo off
REM Start the proxy in FOREGROUND with live logs (use this when debugging).
REM Closing this window stops the service.

setlocal
cd /d "%~dp0"

if not exist ".venv\Scripts\python.exe" (
    echo [ERROR] venv not found. Run these first:
    echo         python -m venv .venv
    echo         .venv\Scripts\python.exe -m pip install -r requirements.txt
    pause
    exit /b 1
)

echo ============================================================
echo  AI 3D proxy (foreground, live logs)
echo  URL: http://127.0.0.1:8000
echo  Closing this window stops the service.
echo ============================================================
echo.

.venv\Scripts\python.exe -m uvicorn app.main:app --host 0.0.0.0 --port 8000

echo.
echo Service exited.
pause
