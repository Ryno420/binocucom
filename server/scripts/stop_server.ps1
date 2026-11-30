# Stops the Binocucom launcher task and the python serve.py it started.
# (Stopping the task alone can leave serve.py running as an orphan.)
$ErrorActionPreference = 'Continue'
Stop-ScheduledTask -TaskName 'Binocucom Server' -ErrorAction SilentlyContinue

# The venv's python.exe is a stub that starts the real interpreter (pythoncore-3.14)
# with the SAME command line, and the real one owns the port. Match on the command
# line, and kill the real interpreter (the child) before the stub.
$venvPy = Join-Path $env:LOCALAPPDATA 'BinocucomBuild\venv\Scripts\python.exe'
$procs = @(Get-CimInstance Win32_Process -Filter "Name = 'python.exe'" |
    Where-Object { $_.CommandLine -and $_.CommandLine.Contains($venvPy) -and $_.CommandLine -match 'serve\.py' })
$ids = $procs.ProcessId
$procs | Sort-Object { if ($ids -contains $_.ParentProcessId) { 0 } else { 1 } } |
    ForEach-Object {
        Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue
        Write-Host "Stopped serve.py (pid $($_.ProcessId))"
    }
