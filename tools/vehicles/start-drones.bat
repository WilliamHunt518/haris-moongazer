@echo off
rem Starts HARIS and the drone helper in two windows of their own, then opens the Drones page.
rem They keep running until you close those windows, whatever else is going on. Build HARIS once first (docs/real-vehicles.md).
cd /d "%~dp0..\.."
set PY=python
if exist ".venv\Scripts\python.exe" set PY=.venv\Scripts\python.exe
if not exist "server\build\install\haris-moongazer\bin\haris-moongazer.bat" (
    echo HARIS isn't built yet. In the server folder, run: gradlew installDist
    pause
    exit /b 1
)
start "HARIS" /d server cmd /k build\install\haris-moongazer\bin\haris-moongazer.bat
timeout /t 8 /nobreak >nul
start "HARIS drone helper" cmd /k %PY% tools\vehicles\fleet.py
timeout /t 3 /nobreak >nul
start "" http://localhost:44101/fleet.html
