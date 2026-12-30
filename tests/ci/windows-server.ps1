# Installs the Windows server as a person would, uses it with its own FFmpeg,
# upgrades and removes it, and checks that its data stays. Usage:
#   tests/ci/windows-server.ps1 INSTALLER MUSIC-FOLDER
param([Parameter(Mandatory)][string]$Installer, [Parameter(Mandatory)][string]$Music)
$ErrorActionPreference = 'Stop'
$name = 'Enzign Archive Server'
$programs = Join-Path $env:LOCALAPPDATA "Programs\$name"
$own = Join-Path $env:LOCALAPPDATA $name
$server = Join-Path $programs 'enzign-audio.exe'
$socket = Join-Path $own 'data\admin.sock'

function Assert($what, $ok) { if (-not $ok) { throw "FAILED: $what" }; Write-Output "ok   $what" }
function Wait-For($what, [scriptblock]$check, $seconds = 60) {
    for ($end = (Get-Date).AddSeconds($seconds); (Get-Date) -lt $end; Start-Sleep 1) { if (& $check) { Write-Output "ok   $what"; return } }
    if (Test-Path "$own\logs\server.log") { Get-Content "$own\logs\server.log" -Tail 40 }
    throw "FAILED: timed out waiting for: $what"
}
function Admin($method, $path, $body) {
    $arguments = @('-sS', '--unix-socket', $socket, '-X', $method, '-H', 'Content-Type: application/json')
    if ($body) { $body | Set-Content -NoNewline body.json; $arguments += @('--data', '@body.json') }
    $answer = curl.exe @arguments "http://admin/api/v1$path" 2>$null
    if ($answer) { $answer | ConvertFrom-Json }
}
function Healthy { (Test-Path $socket) -and (Admin GET '/system/health').status -eq 'ok' }
function Setup($file, $what) {
    # Start-Process -Wait would also wait for the server that the installer starts.
    $run = Start-Process $file -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', "/LOG=$PWD\setup.log" -PassThru
    $null = $run.Handle # keeps the exit code readable
    $ended = $run.WaitForExit(180000)
    if (-not $ended -or $run.ExitCode -ne 0) { Get-Content setup.log -Tail 60 -ErrorAction SilentlyContinue }
    Assert $what ($ended -and $run.ExitCode -eq 0)
}
function Running { @(Get-Process | Where-Object { $_.Path -like "$programs\*" }).Count }

Setup $Installer 'installs'
Wait-For 'the server starts by itself' { Healthy }
Assert 'it starts at sign-in' ((Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run').$name -like '*-background')
$ruleName = "$name ($env:USERNAME *)"
$rule = Get-NetFirewallRule -DisplayName $ruleName
Assert 'the firewall rule is for this server only' (($rule | Get-NetFirewallApplicationFilter).Program -eq $server)
Assert 'the firewall rule is for the home network only' ($rule.Profile -eq 'Private' -and ($rule | Get-NetFirewallAddressFilter).RemoteAddress -eq 'LocalSubnet')
$others = (Get-Acl "$own\data").Access | Where-Object { $_.IdentityReference -match 'Users|Everyone|Authenticated' }
Assert 'other people cannot open the data' (-not $others)

$page = & $server setup -data-dir "$own\data" | Select-String 'http://127\.0\.0\.1:\d+/'
Assert 'the setup page opens' ((Invoke-WebRequest $page.Matches[0].Value).StatusCode -eq 200)

# The runner's profile stands in for the person's, so the folder is browsable.
$folder = Join-Path $env:USERPROFILE 'Enzign test music'
New-Item -ItemType Directory $folder | Out-Null
Get-ChildItem -File $Music | Where-Object { $_.Name -match '^(un)?tagged\.' -or $_.Extension -eq '.m4b' } | Copy-Item -Destination $folder
$files = @(Get-ChildItem -Recurse -File $folder).Count
$body = @{ path = (Resolve-Path $folder).Path; kind = 'music' } | ConvertTo-Json
Assert 'a folder can be added' ((Admin POST '/library/roots' $body).available)
Wait-For "its FFprobe reads all $files files" { $s = Admin GET '/system/setup'; -not $s.scanning -and $s.tracks -eq $files }
$songs = (Admin GET '/library/music?limit=100').items
foreach ($song in $songs) {
    curl.exe -sS --fail --unix-socket $socket -o track.mp4 "http://admin/api/v1/media/tracks/$($song.track.id)?formats=mp4:aac"
    Assert "plays $($song.track.title)" ($LASTEXITCODE -eq 0 -and (Get-Item track.mp4).Length -gt 1000)
}

$before = (Admin GET '/profiles').items[0].id
Setup $Installer 'installs over itself'
Wait-For 'the server starts again' { Healthy }
Assert 'the old one finished its work first' (Select-String -Quiet 'shutting down' "$own\logs\server.previous.log")
Assert 'the data is still there' ((Admin GET '/profiles').items[0].id -eq $before -and (Admin GET '/system/setup').tracks -eq $files)

# Ending the tray program ends the server, however that happens.
Get-Process $name | Stop-Process -Force
Wait-For 'nothing is left running' { (Running) -eq 0 } 20
Start-Process "$programs\$name.exe" -ArgumentList '-background'
Wait-For 'it starts after a crash' { Healthy }

# Signing out: the server finishes before Windows ends the program. When the
# sign-out is called off, it comes back.
Add-Type -Namespace Win -Name Api -MemberDefinition @'
[DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern IntPtr FindWindowW(string name, IntPtr title);
[DllImport("user32.dll")] public static extern IntPtr SendMessageTimeoutW(IntPtr window, uint message, UIntPtr w, IntPtr l, uint flags, uint wait, out UIntPtr result);
'@
function Sign-Out {
    $window = [Win.Api]::FindWindowW('SystrayClass', [IntPtr]::Zero)
    if ($window -eq [IntPtr]::Zero) { throw 'FAILED: the icon has no window' }
    $result = [UIntPtr]::Zero
    $null = [Win.Api]::SendMessageTimeoutW($window, 0x16, [UIntPtr]::Zero, [IntPtr]::Zero, 0, 10000, [ref]$result)
    Assert 'signing out waits for the server' (-not (Get-Process enzign-audio -ErrorAction SilentlyContinue))
}
Sign-Out
Wait-For 'it comes back when the sign-out is called off' { Healthy }
Assert 'only one copy runs' (@(Get-Process $name).Count -eq 1)

# Stopping everything just then, with a second copy waiting to open the page.
Wait-For 'the icon is back' { [Win.Api]::FindWindowW('SystrayClass', [IntPtr]::Zero) -ne [IntPtr]::Zero }
Sign-Out
Start-Process "$programs\$name.exe"
Start-Sleep 2
$stop = Start-Process "$programs\$name.exe" -ArgumentList '-quit' -PassThru
$null = $stop.Handle
Assert 'every copy stops when asked' ($stop.WaitForExit(45000) -and $stop.ExitCode -eq 0)
Wait-For 'nothing is left of them' { (Running) -eq 0 } 5
Start-Sleep 25
Assert 'and none comes back' ((Running) -eq 0)

# A second copy waits for the page while the first one's server is down. When
# the first ends, the second runs the server.
$owner = Start-Process "$programs\$name.exe" -ArgumentList '-background' -PassThru
Wait-For 'it runs again' { Healthy }
Wait-For 'its icon is there' { [Win.Api]::FindWindowW('SystrayClass', [IntPtr]::Zero) -ne [IntPtr]::Zero }
Sign-Out
$second = Start-Process "$programs\$name.exe" -PassThru
Start-Sleep 3
Stop-Process -Id $owner.Id -Force
Wait-For 'the second copy takes over' { Healthy } 30
Assert 'by itself' (@(Get-Process $name).Id -eq $second.Id)
$stop = Start-Process "$programs\$name.exe" -ArgumentList '-quit' -PassThru
$null = $stop.Handle
Assert 'it stops too' ($stop.WaitForExit(45000) -and $stop.ExitCode -eq 0)

# An error message that nobody closes doesn't hold up an installer.
$locked = [IO.File]::Open("$own\logs\server.log", 'Open', 'Read', 'None')
$failed = Start-Process "$programs\$name.exe" -ArgumentList '-background' -PassThru
Start-Sleep 3
Assert 'a start that fails shows a message' (-not $failed.HasExited)
$stop = Start-Process "$programs\$name.exe" -ArgumentList '-quit' -PassThru
$null = $stop.Handle
Assert 'and stops when asked' ($stop.WaitForExit(20000) -and $stop.ExitCode -eq 0)
$locked.Close()

# Asked to stop while it starts, from the moment that others can see it.
foreach ($delay in 0, 50, 200, 600) {
    Start-Process "$programs\$name.exe" -ArgumentList '-background'
    $mark = $null
    for ($end = (Get-Date).AddSeconds(20); (Get-Date) -lt $end; ) {
        if ([Threading.Mutex]::TryOpenExisting('Local\EnzignArchiveServerOpen', [ref]$mark)) { $mark.Dispose(); break }
    }
    Start-Sleep -Milliseconds $delay
    $stop = Start-Process "$programs\$name.exe" -ArgumentList '-quit' -PassThru
    $null = $stop.Handle
    Assert "stops $delay ms after starting" ($stop.WaitForExit(45000) -and $stop.ExitCode -eq 0)
}
Wait-For 'nothing is left of those' { (Running) -eq 0 } 10
Start-Process "$programs\$name.exe" -ArgumentList '-background'
Wait-For 'it still starts normally' { Healthy }

# Someone else's rule with a similar name stays.
$null = New-NetFirewallRule -DisplayName $name -Direction Inbound -Action Allow -Protocol TCP -LocalPort 4533
Setup "$programs\unins000.exe" 'uninstalls'
Wait-For 'the programs are gone' { -not (Test-Path $server) -and (Running) -eq 0 } 60
Assert 'it no longer starts at sign-in' (-not (Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run').$name)
Wait-For 'the firewall rule is gone' { -not (Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue) } 30
Assert 'other firewall rules stay' (Get-NetFirewallRule -DisplayName $name)
Assert 'the data stays' (Test-Path "$own\data\enzign-audio.db")
