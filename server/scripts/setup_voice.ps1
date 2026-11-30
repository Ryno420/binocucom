# Installs voice transcription into the server venv and downloads the speech model.
# DOWNLOADS about 2.7 GB: NVIDIA CUDA libraries + faster-whisper from PyPI (about 1.2 GB), and the
# large-v3-turbo model from Hugging Face (about 1.5 GB). Everything lands in %LOCALAPPDATA%\BinocucomBuild.
#
# Run from a normal PowerShell window (not inside the Claude app, which redirects new AppData folders):
#   powershell -ExecutionPolicy Bypass -File "G:\My Drive\Binocucom\server\scripts\setup_voice.ps1"
$ErrorActionPreference = 'Stop'

$server    = Split-Path -Parent $PSScriptRoot
$buildRoot = Join-Path $env:LOCALAPPDATA 'BinocucomBuild'
$py        = Join-Path $buildRoot 'venv\Scripts\python.exe'
$models    = Join-Path $buildRoot 'models'
$target    = Join-Path $models 'large-v3-turbo'
$env:PYTHONPYCACHEPREFIX = Join-Path $buildRoot 'pycache'

if (-not (Test-Path -LiteralPath $py)) { throw "No venv at $py. Run setup_venv.ps1 first." }

& $py -m pip install --disable-pip-version-check -r (Join-Path $server 'requirements-voice.txt')
if ($LASTEXITCODE -ne 0) { throw 'pip install failed' }

New-Item -ItemType Directory -Force -Path $models | Out-Null
$shadow = Get-ChildItem -Path "$env:LOCALAPPDATA\Packages\*\LocalCache\Local\BinocucomBuild\models" -ErrorAction SilentlyContinue
if ($shadow) { throw "This shell redirects AppData. Run this script from a normal PowerShell window." }

& $py -c "import sys; from faster_whisper.utils import download_model; download_model('large-v3-turbo', output_dir=sys.argv[1])" $target
if ($LASTEXITCODE -ne 0) { throw 'model download failed' }

Write-Host "Voice transcription installed. Restart the server:"
Write-Host "  powershell -ExecutionPolicy Bypass -File `"$PSScriptRoot\stop_server.ps1`""
Write-Host "  Start-ScheduledTask -TaskName 'Binocucom Server'"
