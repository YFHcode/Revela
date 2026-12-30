@echo off
cd /d "%~dp0"
if not exist "%~dp0update.ps1" (
  echo Please extract the zip first: right-click it, choose "Extract all", then open this file again.
  pause
  exit /b 1
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0update.ps1"
pause
