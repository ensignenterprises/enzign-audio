# Installs and removes the Windows package, and checks that what the app saved
# is still there. jpackage's uninstaller, which also runs during an upgrade,
# deletes the whole install folder, so the app's data must live elsewhere.
$ErrorActionPreference = 'Stop'
$msi = (Get-ChildItem apps/desktop/build/packages/*.msi | Select-Object -First 1).FullName
$exe = Join-Path $env:LOCALAPPDATA 'Enzign Archive\Enzign Archive.exe'
$saved = Join-Path $env:LOCALAPPDATA 'Enzign Audio\on-device-library\library\Music\saved.txt'
New-Item -ItemType Directory -Force (Split-Path $saved) | Out-Null
Set-Content $saved 'saved'

function Invoke-Msi($action) {
    $run = Start-Process msiexec -ArgumentList $action, "`"$msi`"", '/qn', '/norestart' -Wait -PassThru
    if ($run.ExitCode -ne 0) { throw "msiexec $action failed with $($run.ExitCode)" }
}

Invoke-Msi '/i'
if (-not (Test-Path $exe)) { throw "The app is not at $exe" }
Invoke-Msi '/x'
if (Test-Path $exe) { throw 'Uninstalling left the app behind' }
if (-not (Test-Path $saved)) { throw "Uninstalling deleted the app's data" }
Write-Output 'Installed, removed, and kept the saved data.'
