@echo off
REM HarkLite band karein (port 3000 aur 8178 wale process).
for %%p in (3000 8178) do (
  for /f "tokens=5" %%a in ('netstat -ano ^| findstr /R /C:":%%p .*LISTENING"') do taskkill /PID %%a /F >nul 2>nul
)
echo HarkLite band ho gaya.
timeout /t 2 >nul
