@echo off
title LimeAI PC - keep this window open
cd /d "%~dp0"
if not exist "python\python.exe" (
  echo Run Setup.bat first.
  pause
  exit /b
)
rem YouTube changes often, so the downloader is kept new.
"python\python.exe" -m pip install --quiet --upgrade --no-warn-script-location "yt-dlp[default]" >nul 2>nul
"python\python.exe" lime_pc.py
pause
