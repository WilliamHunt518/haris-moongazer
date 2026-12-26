@echo off
rem Double-click to start HARIS, Eardstapa and the browser. What it does is in start-eardstapa.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-eardstapa.ps1" %*
echo.
pause
