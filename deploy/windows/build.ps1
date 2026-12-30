# Builds the Windows server's installer (ADR 0030) into out/windows-server.
# Usage: deploy/windows/build.ps1 -Version 1.2.3 -Ffmpeg FOLDER, where FOLDER is
# what tools/build-ffmpeg-windows.sh made. Needs Go, Python and Inno Setup 6.
param(
    [Parameter(Mandatory)][ValidatePattern('^\d+\.\d+\.\d+(-dev\.\d+)?$')][string]$Version,
    [Parameter(Mandatory)][string]$Ffmpeg
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = Resolve-Path "$PSScriptRoot/../.."
$out = Join-Path $root 'out/windows-server'
$files = Join-Path $out 'files'
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force $files | Out-Null

Push-Location "$root/server"
$env:CGO_ENABLED = '0'
$stamp = "-s -w -X github.com/ensignenterprises/enzign-audio/server/internal/platform/buildinfo.Version=$Version"
go build -trimpath -ldflags $stamp -o "$files/enzign-audio.exe" ./cmd/enzign-audio
go build -trimpath -ldflags "$stamp -H windowsgui" -o "$files/Enzign Archive Server.exe" ./cmd/enzign-tray
Pop-Location

Copy-Item -Recurse $Ffmpeg "$files/ffmpeg"
foreach ($needed in 'ffmpeg.exe', 'ffprobe.exe', 'LICENSE.txt', 'README.txt', '*.tar.xz') {
    if (-not (Test-Path "$files/ffmpeg/$needed")) { throw "FFmpeg's $needed is missing" }
}
Copy-Item "$root/server/cmd/enzign-tray/icon.ico" $files
Copy-Item "$root/LICENSE" "$files/LICENSE.txt"
Copy-Item "$root/NOTICE" "$files/NOTICE.txt"
python "$root/tools/go-licenses.py" --windows-server "$files/go-modules.txt"

& "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe" /Qp "/DVersion=$Version" "/DFiles=$files" "/O$out" "$PSScriptRoot/server.iss"
Get-Item "$out/*.exe" | Format-Table Name, Length
