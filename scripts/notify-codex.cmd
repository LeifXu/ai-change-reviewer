@echo off
REM Forwards one JSON argument to notify-codex.ps1. Prefer the powershell notify line in the README.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0notify-codex.ps1" %*
