@echo off
rem Double-click this file to start the Personal Knowledge Graph on Windows.
rem Keep the window open while you use the app; close it to stop.
setlocal
cd /d "%~dp0"
title Personal Knowledge Graph

set "PY="
where py >nul 2>nul && py -3 -c "import sys" >nul 2>nul && set "PY=py -3"
if not defined PY (python -c "import sys" >nul 2>nul && set "PY=python")
if not defined PY (
  echo.
  echo PROBLEM: Python isn't installed.
  echo Your browser is opening the Python download page. Install it, and on the first
  echo screen of the installer tick "Add python.exe to PATH". Then double-click this file again.
  echo.
  start "" "https://www.python.org/downloads/windows/"
  pause
  exit /b 1
)

%PY% launch.py
if errorlevel 1 pause
