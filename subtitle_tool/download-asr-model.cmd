@echo off
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0download-asr-model.ps1" %*
exit /b %ERRORLEVEL%

