# Creates/updates the server venv OFF Drive: %LOCALAPPDATA%\BinocucomBuild\venv
# and makes that venv write all bytecode to %LOCALAPPDATA%\BinocucomBuild\pycache.
# Usage (from anywhere):  powershell -ExecutionPolicy Bypass -File "G:\My Drive\Binocucom\server\scripts\setup_venv.ps1"
$ErrorActionPreference = 'Stop'

$server    = Split-Path -Parent $PSScriptRoot
$buildRoot = Join-Path $env:LOCALAPPDATA 'BinocucomBuild'
$venv      = Join-Path $buildRoot 'venv'
$py        = Join-Path $venv 'Scripts\python.exe'
$env:PYTHONPYCACHEPREFIX = Join-Path $buildRoot 'pycache'

if (-not (Test-Path -LiteralPath $py)) {
    Write-Host "Creating venv at $venv"
    py -3.14 -m venv $venv
    if ($LASTEXITCODE -ne 0) { throw "venv creation failed" }
}

& $py -m pip install --disable-pip-version-check --upgrade pip
& $py -m pip install --disable-pip-version-check -r (Join-Path $server 'requirements.txt')
if ($LASTEXITCODE -ne 0) { throw "pip install failed" }

# A .pth 'import' line runs at every interpreter start in this venv, so pytest,
# uvicorn and ad-hoc runs never drop __pycache__ folders onto Google Drive.
$site = & $py -c "import sysconfig; print(sysconfig.get_paths()['purelib'])"
$pth  = "import os, sys; sys.pycache_prefix = sys.pycache_prefix or os.path.join(os.environ.get('LOCALAPPDATA') or os.path.expanduser('~'), 'BinocucomBuild', 'pycache')"
Set-Content -LiteralPath (Join-Path $site 'binocucom_pycache.pth') -Value $pth -Encoding ascii

Write-Host "Venv ready: $py"
