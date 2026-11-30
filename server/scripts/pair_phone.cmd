@echo off
rem Shows the Binocucom pairing QR in the browser (deleted after 2 minutes).
rem Double-click this, or the "Binocucom - Pair phone" Desktop shortcut (made by make_pair_shortcut.ps1).
set "PY=%LOCALAPPDATA%\BinocucomBuild\venv\Scripts\python.exe"
if not exist "%PY%" (
  echo Server venv not found at %PY%. Run setup_venv.ps1 first.
  pause
  exit /b 1
)
cd /d "%~dp0.."
"%PY%" -m binocucom.token_cli pair
