@echo off
REM HarkLite launcher for Windows: starts the local Whisper engine, then the web app.
REM Usage: start.bat        (development)
REM        start.bat prod   (production build + start)
setlocal enabledelayedexpansion
set ROOT=%~dp0
set MODE=%1
if "%MODE%"=="" set MODE=dev
if "%HARKLITE_ENGINE_PORT%"=="" set HARKLITE_ENGINE_PORT=8178
if "%HARKLITE_WEB_PORT%"=="" set HARKLITE_WEB_PORT=3000

where ffmpeg >nul 2>nul || echo [!] ffmpeg not found on PATH - install it so audio can be decoded.
where pnpm >nul 2>nul || (echo [x] pnpm is required: npm i -g pnpm & exit /b 1)

if not exist "%ROOT%engine\.venv\Scripts\python.exe" (
  echo -^> Creating Python virtual environment in engine\.venv ...
  python -m venv "%ROOT%engine\.venv"
  "%ROOT%engine\.venv\Scripts\python.exe" -m pip install --quiet --upgrade pip
  "%ROOT%engine\.venv\Scripts\python.exe" -m pip install --quiet -r "%ROOT%engine\requirements.txt"
)

echo -^> Starting transcription engine on http://127.0.0.1:%HARKLITE_ENGINE_PORT% ...
start "HarkLite Engine" /D "%ROOT%engine" "%ROOT%engine\.venv\Scripts\python.exe" -m uvicorn app:app --host 127.0.0.1 --port %HARKLITE_ENGINE_PORT%

echo -^> Waiting for engine ...
for /l %%i in (1,1,60) do (
  curl -fsS http://127.0.0.1:%HARKLITE_ENGINE_PORT%/health >nul 2>nul && goto ready
  timeout /t 1 /nobreak >nul
)
echo [x] Engine did not become ready in time & exit /b 1
:ready
echo [ok] Engine is ready

cd /d "%ROOT%"
if not exist node_modules (
  echo -^> Installing web dependencies ...
  call pnpm install
)
set HARKLITE_ENGINE_URL=http://127.0.0.1:%HARKLITE_ENGINE_PORT%
if "%MODE%"=="prod" (
  if not exist .next call pnpm build
  echo -^> Starting HarkLite ^(production^) on http://localhost:%HARKLITE_WEB_PORT%
  call pnpm exec next start -p %HARKLITE_WEB_PORT%
) else (
  echo -^> Starting HarkLite ^(dev^) on http://localhost:%HARKLITE_WEB_PORT%
  call pnpm exec next dev -p %HARKLITE_WEB_PORT%
)
endlocal
