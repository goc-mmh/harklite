@echo off
REM ============================================================
REM  HarkLite - Windows Setup (ek baar chalayein)
REM  Node.js, Python, FFmpeg check/install karta hai, app build
REM  karta hai aur Desktop + Start Menu par shortcut banata hai.
REM ============================================================
setlocal enabledelayedexpansion
title HarkLite Setup
cd /d "%~dp0.."
set "ROOT=%CD%"
echo.
echo  HarkLite Setup - folder: %ROOT%
echo  Internet chahiye (pehli baar ~1-2 GB download ho sakta hai).
echo.

where winget >nul 2>nul
if errorlevel 1 (
  echo [x] winget nahi mila. Windows 10/11 par Microsoft Store se "App Installer" update karein, phir dobara chalayein.
  pause & exit /b 1
)

where node >nul 2>nul || (
  echo -^> Node.js LTS install ho raha hai ...
  winget install -e --id OpenJS.NodeJS.LTS --accept-source-agreements --accept-package-agreements --silent
)
where python >nul 2>nul || (
  echo -^> Python 3.12 install ho raha hai ...
  winget install -e --id Python.Python.3.12 --accept-source-agreements --accept-package-agreements --silent
)
where ffmpeg >nul 2>nul || (
  echo -^> FFmpeg install ho raha hai ...
  winget install -e --id Gyan.FFmpeg --accept-source-agreements --accept-package-agreements --silent
)

REM Naye install ke baad PATH refresh
for /f "usebackq delims=" %%P in (`powershell -NoProfile -Command "[Environment]::GetEnvironmentVariable('Path','Machine') + ';' + [Environment]::GetEnvironmentVariable('Path','User')"`) do set "PATH=%%P"

where node >nul 2>nul || (echo [x] Node.js abhi bhi nahi mila. PC restart karke setup dobara chalayein. & pause & exit /b 1)
where python >nul 2>nul || (echo [x] Python abhi bhi nahi mila. PC restart karke setup dobara chalayein. & pause & exit /b 1)

for /f "tokens=1,2 delims=v." %%a in ('node -v') do (set NODEMAJOR=%%a& set NODEMINOR=%%b)
if !NODEMAJOR! LSS 22 (echo [x] Node.js 22.5+ chahiye. Purana Node uninstall karke setup dobara chalayein. & pause & exit /b 1)

where pnpm >nul 2>nul || (
  echo -^> pnpm install ho raha hai ...
  call npm i -g pnpm
  for /f "usebackq delims=" %%P in (`powershell -NoProfile -Command "[Environment]::GetEnvironmentVariable('Path','Machine') + ';' + [Environment]::GetEnvironmentVariable('Path','User')"`) do set "PATH=%%P"
)

echo -^> Python engine (Whisper) set up ho raha hai ...
if not exist "%ROOT%\engine\.venv\Scripts\python.exe" python -m venv "%ROOT%\engine\.venv"
"%ROOT%\engine\.venv\Scripts\python.exe" -m pip install --quiet --upgrade pip
"%ROOT%\engine\.venv\Scripts\python.exe" -m pip install --quiet -r "%ROOT%\engine\requirements.txt" || (echo [x] Python packages install nahi hue. & pause & exit /b 1)

echo -^> Web app install + build ho raha hai (kuch minute lagenge) ...
call pnpm install || (echo [x] pnpm install fail. & pause & exit /b 1)
call pnpm build || (echo [x] Build fail. & pause & exit /b 1)

echo -^> Desktop aur Start Menu shortcut ban rahe hain ...
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$s=New-Object -ComObject WScript.Shell;" ^
  "foreach($d in @([Environment]::GetFolderPath('Desktop'), (Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs'))){" ^
  " $l=$s.CreateShortcut((Join-Path $d 'HarkLite.lnk'));" ^
  " $l.TargetPath='wscript.exe';" ^
  " $l.Arguments='\"%ROOT%\windows\HarkLite.vbs\"';" ^
  " $l.WorkingDirectory='%ROOT%';" ^
  " $l.IconLocation='%ROOT%\windows\harklite.ico';" ^
  " $l.Description='HarkLite - local meeting notes';" ^
  " $l.Save() }"

echo.
echo  [ok] Setup poora hua! Desktop par "HarkLite" icon double-click karein.
echo       (Pehli transcription par Whisper model ek baar download hoga.)
echo.
pause
endlocal
