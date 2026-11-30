
@echo off
title Curiosity Studio Launcher
cd /d "%~dp0"

echo PostgreSQL kontrol ediliyor...
sc query postgresql-x64-18 | find "RUNNING" >nul

if errorlevel 1 (
    echo PostgreSQL servisi calismiyor!
    pause
    exit /b 1
)

echo Backend baslatiliyor...
start "Agent Backend" /D "%~dp0agent-backend" cmd /k "mvnw.cmd spring-boot:run"

echo Python Agent baslatiliyor...
start "Python Agent" /D "%~dp0agent-python" cmd /k ".venv\Scripts\python.exe -m uvicorn main:app --host 127.0.0.1 --port 8000"

echo Frontend baslatiliyor...
start "Agent Frontend" /D "%~dp0agent-frontend" cmd /k "npm.cmd start -- --host 127.0.0.1"

echo Servisler kontrol ediliyor...

powershell -NoProfile -Command "$ErrorActionPreference='Stop'; $end=(Get-Date).AddSeconds(120); do { try { foreach ($p in 8000,8080,4200) { if (-not (Test-NetConnection 127.0.0.1 -Port $p -InformationLevel Quiet -WarningAction SilentlyContinue)) { throw 'Bekleniyor' } }; exit 0 } catch { Start-Sleep -Seconds 2 } } while ((Get-Date) -lt $end); exit 1"

if errorlevel 1 (
    echo Servisler hazir degil. Terminal ekranlarini kontrol et.
    pause
    exit /b 1
)

start "" "http://localhost:4200"
exit
