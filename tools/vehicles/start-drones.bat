@echo off
rem Starts HARIS and the drone helper in two windows of their own, then opens the Drones page.
rem They keep running until you close those windows, whatever else is going on.
rem HARIS is started with "gradlew run", which builds it if needed and finds the right Java itself.
cd /d "%~dp0..\.."
set PY=python
if exist ".venv\Scripts\python.exe" set PY=.venv\Scripts\python.exe
if not exist "server\gradlew.bat" (
    echo Can't find server\gradlew.bat. Is this file still in tools\vehicles of the HARIS folder?
    pause
    exit /b 1
)
start "HARIS" /d server cmd /k .\gradlew.bat run
echo Waiting for HARIS to start (the first time, it builds, which takes a minute or two)...
set /a TRIES=0
:wait
rem ping is the wait: "timeout" returns at once when there is no console
ping -n 3 127.0.0.1 >nul
set /a TRIES+=1
powershell -NoProfile -Command "try { (Invoke-WebRequest -UseBasicParsing -TimeoutSec 2 http://localhost:44101/fleet.html) | Out-Null; exit 0 } catch { exit 1 }" >nul 2>&1
if errorlevel 1 if %TRIES% lss 90 goto wait
if %TRIES% geq 90 (
    echo HARIS hasn't answered after three minutes. Look at the HARIS window for the reason.
    pause
    exit /b 1
)
start "HARIS drone helper" cmd /k %PY% tools\vehicles\fleet.py
ping -n 4 127.0.0.1 >nul
start "" http://localhost:44101/fleet.html
