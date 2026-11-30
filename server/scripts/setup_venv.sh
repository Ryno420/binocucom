#!/usr/bin/env bash
# Laptop/Linux: venv OFF Drive at ~/BinocucomBuild/venv (for running pytest; the server itself runs on parzival).
# Usage: bash "<drive>/Binocucom/server/scripts/setup_venv.sh"
set -euo pipefail

server="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
build_root="$HOME/BinocucomBuild"
venv="$build_root/venv"
export PYTHONPYCACHEPREFIX="$build_root/pycache"

[ -x "$venv/bin/python" ] || python3 -m venv "$venv"
"$venv/bin/python" -m pip install --disable-pip-version-check --upgrade pip
"$venv/bin/python" -m pip install --disable-pip-version-check -r "$server/requirements.txt"

site="$("$venv/bin/python" -c "import sysconfig; print(sysconfig.get_paths()['purelib'])")"
echo "import os, sys; sys.pycache_prefix = sys.pycache_prefix or os.path.join(os.environ.get('LOCALAPPDATA') or os.path.expanduser('~'), 'BinocucomBuild', 'pycache')" \
  > "$site/binocucom_pycache.pth"

echo "Venv ready: $venv/bin/python   (run tests: cd \"$server\" && \"$venv/bin/python\" -m pytest)"
