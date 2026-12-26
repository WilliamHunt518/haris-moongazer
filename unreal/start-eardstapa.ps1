<#
Starts everything needed to fly with Eardstapa: HARIS from this folder on port 44120 (or the one already there), Eardstapa,
and the browser. It makes the place and builds Eardstapa first where that is needed.

  .\start-eardstapa.ps1
  .\start-eardstapa.ps1 -Haris http://localhost:8000     use this HARIS, and start none
  .\start-eardstapa.ps1 -Follow UAV-1                    look at that drone from behind

It never stops a HARIS or changes one that is running.
#>
param(
    [string]$Haris,                                # another HARIS; without it, our own on port 44120
    [string]$Follow,
    [switch]$Thermal,                              # white-hot pictures, as from a thermal camera
    [string]$Unreal,                               # the folder of Unreal Engine 5.9, if it isn't found
    [int]$Width = 1600,
    [int]$Height = 900,
    [int]$MaxFps = 30,                             # frames a second, 0 for no cap
    [int]$BackFps = 0,                             # another number while another program is in front, 0 for the same
    [switch]$Minimised,                            # start with the window minimised: for flying in the browser
    [switch]$NoView,                               # no 3D picture in the window, only the cameras: the least work
    [switch]$NoBrowser
)
$ErrorActionPreference = 'Stop'
$Port = 44120
$Repo = Split-Path -Parent $PSScriptRoot
$Project = Join-Path $PSScriptRoot 'Eardstapa\Eardstapa.uproject'
$Log = Join-Path $Repo 'local-data\eardstapa.log'

function Write-Step([string]$Text) { Write-Host "[$(Get-Date -Format HH:mm:ss)] $Text" }
function Stop-Here([string]$Text) { Write-Host ''; Write-Host "STOPPED: $Text" -ForegroundColor Red; exit 1 }

# What a HARIS says about companions: its answer, 'none' when it knows nothing of them, or nothing when there is no answer
function Get-Companion([string]$Address) {
    try { $r = Invoke-WebRequest -Uri "$Address/companion" -UseBasicParsing -TimeoutSec 5 }
    catch {
        if ($_.Exception.Response) { return 'none' }
        return $null
    }
    try { $said = $r.Content | ConvertFrom-Json } catch { return 'none' }
    if ($said.protocol) { return $said }
    return 'none'
}

function Get-Eardstapa { Get-CimInstance Win32_Process -Filter "Name like 'UnrealEditor%'" | Where-Object { $_.CommandLine -like '*Eardstapa.uproject*' } }

# ----- What is on this computer -----
if (-not $Unreal) {
    $told = (Get-ItemProperty 'HKLM:\SOFTWARE\EpicGames\Unreal Engine\5.9' -ErrorAction SilentlyContinue).InstalledDirectory
    $Unreal = @($told, 'C:\Local\Unreal\UE_5.9', 'C:\Program Files\Epic Games\UE_5.9') | Where-Object { $_ -and (Test-Path "$_\Engine\Binaries\Win64\UnrealEditor.exe") } | Select-Object -First 1
}
if (-not $Unreal -or -not (Test-Path "$Unreal\Engine\Binaries\Win64\UnrealEditor.exe")) {
    Stop-Here 'Unreal Engine 5.9 was not found. Say where it is with -Unreal "<its folder, UE_5.9>".'
}
Write-Step "Unreal Engine: $Unreal"

# ----- A HARIS given by the user is asked first, before anything slow -----
$own = -not $Haris
if ($own) { $Haris = "http://localhost:$Port" }
$Haris = $Haris.TrimEnd('/')
if ($Haris -notmatch '^https?://') { $Haris = "http://$Haris" }
$companion = Get-Companion $Haris
$instead = "Run start-eardstapa without -Haris: it starts one that can, from $Repo on port $Port."
if (-not $own -and -not $companion) { Stop-Here "No HARIS answers at $Haris. $instead" }
if ($companion -is [string]) {
    if ($own) { Stop-Here "Something else answers on port $Port, and it has no companion support. Close it, or give another HARIS with -Haris." }
    Stop-Here "The HARIS at $Haris has no companion support (it is from another branch), so Eardstapa can't connect to it. $instead"
}
$running = @(Get-Eardstapa)
if ($companion -and $companion.connected -and -not $running) {
    Stop-Here "Another companion ('$($companion.name)') is connected to the HARIS at $Haris, and it takes one at a time. Close that one first."
}

# ----- The places -----
# The two in the repository, and those built from a point on the map (docs\places.md)
$terrains = @('Common', 'Windermere' | ForEach-Object { Join-Path $Repo "server\web\terrain\$_.geojson" })
$terrains += @(Get-ChildItem (Join-Path $Repo 'server\web\terrain\places\*.geojson') -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
foreach ($terrain in $terrains) {
$name = [IO.Path]::GetFileNameWithoutExtension($terrain)
$place = Join-Path $Repo 'local-data\world' | Join-Path -ChildPath "$name\place.bin"
$maker = Join-Path $Repo 'tools\world\make_world.py'
$old = (Test-Path $place) -and ((Get-Item $place).LastWriteTime -lt (Get-Item $maker).LastWriteTime -or (Get-Item $place).LastWriteTime -lt (Get-Item $terrain).LastWriteTime)
if ((Test-Path $place) -and -not $old) { Write-Step "The place ($name) is there." }
else {
    $python = @((Join-Path $Repo 'local-data\venv\Scripts\python.exe'), (Get-Command python -ErrorAction SilentlyContinue).Source) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
    if (-not $python) { Stop-Here 'Making the place needs Python 3, which was not found.' }
    Write-Step "Making the place ($name) from its map. This takes a minute, and the first time downloads about 3 MB..."
    $ErrorActionPreference = 'Continue'
    & $python $maker $terrain --no-sketch       # the browser's own copy is in the repository
    $code = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if ($code -ne 0) {
        Stop-Here "make_world.py failed (its message is above). If a module is missing: `"$python`" -m pip install -r `"$(Join-Path $Repo 'tools\world\requirements.txt')`""
    }
}
}

# ----- Eardstapa's program -----
$dll = Join-Path $PSScriptRoot 'Eardstapa\Binaries\Win64\UnrealEditor-Eardstapa.dll'
$source = Get-ChildItem (Join-Path $PSScriptRoot 'Eardstapa\Source') -Recurse -File | Sort-Object LastWriteTime | Select-Object -Last 1
if ($running) { Write-Step 'Eardstapa is running already, so it is left as it is.' }
elseif ((Test-Path $dll) -and (Get-Item $dll).LastWriteTime -ge $source.LastWriteTime) { Write-Step 'Eardstapa is built.' }
else {
    Write-Step 'Building Eardstapa. This takes a minute or two...'
    $ErrorActionPreference = 'Continue'
    $said = & "$Unreal\Engine\Build\BatchFiles\Build.bat" EardstapaEditor Win64 Development "-Project=$Project" -WaitMutex -MaxParallelActions=8
    $code = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if ($code -ne 0) {
        $wrong = @($said | Where-Object { $_ -match 'error|not found|missing' } | Select-Object -First 15)
        if (-not $wrong) { $wrong = @($said | Select-Object -Last 15) }
        $wrong | ForEach-Object { Write-Host "  $_" }
        Stop-Here 'Eardstapa did not build. The reason is above; what it needs is in unreal\README.md, under "The first day".'
    }
    (Get-Item $dll).LastWriteTime = Get-Date       # or a file that changed without changing the program would build it every time
}

# ----- HARIS -----
if ($companion) { Write-Step "HARIS answers at $Haris." }
else {
    if (Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue) { Stop-Here "Something is using port $Port but doesn't answer. Close it and try again." }
    # As HARIS is always started here: the key is in the user's environment, and goes from there to HARIS and nowhere else
    foreach ($name in 'HARIS_MAPS_KEY', 'JAVA_HOME') {
        if (-not [Environment]::GetEnvironmentVariable($name)) {
            $value = [Environment]::GetEnvironmentVariable($name, 'User')
            if (-not $value) { $value = [Environment]::GetEnvironmentVariable($name, 'Machine') }
            if ($value) { [Environment]::SetEnvironmentVariable($name, $value) }
        }
    }
    # With what building a place from the map needs (docs\places.md)
    $python = Join-Path $Repo 'local-data\venv\Scripts\python.exe'
    if (-not $env:HARIS_PYTHON -and (Test-Path $python)) { $env:HARIS_PYTHON = $python }
    if (-not $env:HARIS_MAPS_KEY) { Write-Step 'HARIS_MAPS_KEY is not set, so the browser will have no map (docs\getting-started.md).' }
    if (-not $env:JAVA_HOME -and -not (Get-Command java -ErrorAction SilentlyContinue)) { Stop-Here 'HARIS needs Java 17 or newer to start, and none was found (docs\getting-started.md).' }
    Write-Step "Building and starting HARIS on port $Port, in a window of its own..."
    $failed = Join-Path $Repo 'local-data\haris-failed.txt'
    Remove-Item $failed -ErrorAction SilentlyContinue
    $window = Start-Process cmd.exe -ArgumentList '/c', "title HARIS on port $Port (close this window to stop it) & .\gradlew.bat --no-daemon run --args=$Port || (echo failed> `"$failed`" & pause)" -WorkingDirectory (Join-Path $Repo 'server') -WindowStyle Minimized -PassThru
    $until = (Get-Date).AddMinutes(5)
    while (-not ($companion = Get-Companion $Haris)) {
        if ($window.HasExited) { Stop-Here 'The HARIS window was closed before HARIS answered.' }
        if (Test-Path $failed) { Stop-Here 'HARIS did not start. Its own window (in the taskbar) says why.' }
        if ((Get-Date) -gt $until) { Stop-Here 'HARIS did not answer within 5 minutes. Its own window (in the taskbar) says why.' }
        Start-Sleep -Milliseconds 700
    }
    Write-Step "HARIS answers at $Haris."
}

# ----- Eardstapa -----
if (-not $running) {
    Write-Step 'Starting Eardstapa. The first time after a change it prepares its materials, which can take a few minutes...'
    New-Item -ItemType Directory -Force (Split-Path $Log) | Out-Null
    $with = @("`"$Project`"", '-game', '-windowed', "-ResX=$Width", "-ResY=$Height", '-ForceRes', "-Haris=$Haris", "-abslog=`"$Log`"")
    if ($Follow) { $with += "-Follow=$Follow" }
    if ($Thermal) { $with += '-Thermal' }
    $with += "-MaxFps=$MaxFps", "-BackFps=$BackFps"
    if ($Minimised) { $with += '-Minimised' }
    if ($NoView) { $with += '-NoView' }
    $game = Start-Process "$Unreal\Engine\Binaries\Win64\UnrealEditor.exe" -ArgumentList $with -PassThru
}
$until = (Get-Date).AddMinutes(6)
while ($true) {
    $companion = Get-Companion $Haris
    if ($companion -and $companion -isnot [string] -and $companion.connected) { break }
    if ($running) { Stop-Here "Eardstapa is running but not connected to $Haris. Close its window and try again." }
    if ($game.HasExited) {
        Get-Content $Log -Tail 400 -ErrorAction SilentlyContinue | Where-Object { $_ -match 'Error|Fatal|LogHaris' } | Select-Object -Last 8 | ForEach-Object { Write-Host "  $_" }
        Stop-Here "Eardstapa closed again before it connected. Its log is $Log"
    }
    if ((Get-Date) -gt $until) { Stop-Here "Eardstapa did not connect within 6 minutes. Its log is $Log" }
    Start-Sleep -Milliseconds 700
}
Write-Step 'Eardstapa is connected.'
if (-not $NoBrowser) { Start-Process $Haris; Write-Step "Opened $Haris in the browser." }

Write-Host ''
Write-Host 'Try these scenarios in the browser:' -ForegroundColor Green
Write-Host '  SwarmPilot_Demo.json          fly a drone by hand, through its live camera (P for other cameras, I for thermal and night)'
Write-Host '  SwarmPilot_Helicopter.json    the same from a helicopter, with drones as wingmen'
Write-Host '  SwarmPilot_Boat.json          drive a boat (BOAT-10) or a truck (UGV-11), with drones overhead'
Write-Host '  SwarmPilot_FogAtDusk.json     the same in fog and rain at dusk'
Write-Host '  Eardstapa_Test.json           scans on a clear day'
Write-Host '  Eardstapa_FogAtDusk.json      scans in fog and rain at dusk'
Write-Host '  SeaAirLand/Windermere.json    boats, trucks and drones at a lake'
Get-ChildItem (Join-Path $Repo 'server\web\scenarios\Place_*.json') -ErrorAction SilentlyContinue | ForEach-Object { Write-Host ('  {0,-29} a place built from the map' -f $_.Name) }
Write-Host 'In the Eardstapa window, press H for its keys: look around, or click a vehicle to follow it.'
if ($own) { Write-Host 'To stop: close the Eardstapa window, and the HARIS window in the taskbar.' }
