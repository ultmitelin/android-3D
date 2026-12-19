# Start the AI 3D proxy in the background (hidden window, logs to file).
#
# Why not pythonw.exe: it makes sys.stdout None, and uvicorn's logging setup
# calls sys.stdout.isatty() during init -> AttributeError, server never starts.
# Correct approach is python.exe + hidden window + redirected output.
#
# NOTE: messages are ASCII on purpose. Windows PowerShell 5.1 reads BOM-less
# files as ANSI, so Chinese text here would show up garbled in cmd.

$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$python  = Join-Path $PSScriptRoot '.venv\Scripts\python.exe'
$logOut  = Join-Path $env:TEMP 'proxy8000.out'
$logErr  = Join-Path $env:TEMP 'proxy8000.err'
$pidFile = Join-Path $env:TEMP 'proxy8000.pid'

if (-not (Test-Path $python)) {
    Write-Host "[ERROR] venv not found: $python" -ForegroundColor Red
    Write-Host "        Run these first:" -ForegroundColor Yellow
    Write-Host "            python -m venv .venv"
    Write-Host "            .venv\Scripts\python.exe -m pip install -r requirements.txt"
    exit 1
}

# Already running? do nothing
$listening = @(Get-NetTCPConnection -LocalPort 8000 -State Listen -ErrorAction SilentlyContinue)
if ($listening.Count -gt 0) {
    Write-Host "[INFO] Port 8000 already listening (PID=$($listening[0].OwningProcess))." -ForegroundColor Yellow
    Write-Host "       Service is probably already running. Use stop-server.bat to restart."
    exit 0
}

Write-Host "Starting proxy..."
$proc = Start-Process -FilePath $python `
    -ArgumentList '-m','uvicorn','app.main:app','--host','0.0.0.0','--port','8000' `
    -WorkingDirectory $PSScriptRoot `
    -WindowStyle Hidden `
    -RedirectStandardOutput $logOut `
    -RedirectStandardError $logErr `
    -PassThru

$proc.Id | Out-File $pidFile -Encoding ascii

# Wait for the port, up to 20 seconds
for ($i = 1; $i -le 20; $i++) {
    Start-Sleep -Milliseconds 1000
    $listening = @(Get-NetTCPConnection -LocalPort 8000 -State Listen -ErrorAction SilentlyContinue)
    if ($listening.Count -gt 0) {
        Write-Host "[OK] Proxy is up on 0.0.0.0:8000" -ForegroundColor Green
        Write-Host "     PID: $($listening[0].OwningProcess)"
        Write-Host "     App backend URL: http://127.0.0.1:8000"
        Write-Host "     Log: $logErr"
        exit 0
    }
    if ($proc.HasExited) {
        Write-Host "[ERROR] Process exited right after start. Last log lines:" -ForegroundColor Red
        if (Test-Path $logErr) { Get-Content $logErr -Tail 20 }
        exit 1
    }
}

Write-Host "[ERROR] Port not ready in 20s. Log: $logErr" -ForegroundColor Red
if (Test-Path $logErr) { Get-Content $logErr -Tail 20 }
exit 1
