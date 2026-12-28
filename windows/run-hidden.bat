@echo off
REM HarkLite.vbs isko chhupi window mein chalata hai. Seedha chalane ki zaroorat nahi.
cd /d "%~dp0.."
set "ROOT=%CD%"
if not exist "%ROOT%\logs" mkdir "%ROOT%\logs"
for /f "usebackq delims=" %%P in (`powershell -NoProfile -Command "[Environment]::GetEnvironmentVariable('Path','Machine') + ';' + [Environment]::GetEnvironmentVariable('Path','User')"`) do set "PATH=%%P"
set HARKLITE_ENGINE_URL=http://127.0.0.1:8178
start "" /B /D "%ROOT%\engine" "%ROOT%\engine\.venv\Scripts\python.exe" -m uvicorn app:app --host 127.0.0.1 --port 8178 > "%ROOT%\logs\engine.log" 2>&1
call pnpm exec next start -p 3000 > "%ROOT%\logs\web.log" 2>&1
