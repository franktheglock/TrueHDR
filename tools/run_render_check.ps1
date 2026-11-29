param(
    [string]$World = "New_World_Test",
    [switch]$ShowcaseSweep,
    [switch]$CaveNetherSweep,
    [switch]$EndSweep,
    [switch]$HeldFireSweep,
    [int]$TimeoutSec = 110
)

$root = "C:\Users\claym\.t3\projects\hdr-minecraft"
$mc = "$env:APPDATA\PrismLauncher\instances\HDR1000-26.3\minecraft"
$capDir = "$root\captures"
New-Item -ItemType Directory -Force -Path $capDir | Out-Null

# Ensure clean unattended options.txt (skip onboarding, never pause on lost focus, windowed 1920x1080)
$optsPath = "$mc\options.txt"
@"
onboardAccessibility:false
pauseOnLostFocus:false
fullscreen:false
renderDistance:12
simulationDistance:8
fov:0.25
soundCategory_master:0.0
tutorialStep:none
"@ | Set-Content $optsPath -Encoding ASCII

# Ensure instance.cfg points captureDir to workspace captures folder
$instCfg = "$env:APPDATA\PrismLauncher\instances\HDR1000-26.3\instance.cfg"
$sweepFlag = ""
if ($ShowcaseSweep) { $sweepFlag += " -Dtruehdr.showcaseSweep=true" }
if ($CaveNetherSweep) { $sweepFlag += " -Dtruehdr.caveNetherSweep=true" }
if ($HeldFireSweep) { $sweepFlag += " -Dtruehdr.heldFireSweep=true" }
if ($EndSweep) { $sweepFlag += " -Dtruehdr.endSweep=true" }
@"
[General]
ConfigVersion=1.2
InstanceType=OneSix
name=HDR1000 26.3 (Rec.2020)
iconKey=flame
AutomaticJava=false
OverrideJavaLocation=true
JavaPath=C:/Program Files/Microsoft/jdk-25.0.3.9-hotspot/bin/javaw.exe
OverrideMemory=true
MinMemAlloc=1024
MaxMemAlloc=6144
OverrideWindow=true
MinecraftWinWidth=1920
MinecraftWinHeight=1080
OverrideJavaArgs=true
JvmArgs=-Dtruehdr.autoJoinWorld=$World $sweepFlag -Dtruehdr.autoCaptureTicks=120 -Dtruehdr.autoExit=true -Dtruehdr.captureDir=C:/Users/claym/.t3/projects/hdr-minecraft/captures
"@ | Set-Content $instCfg -Encoding UTF8

Stop-Process -Name "javaw", "prismlauncher" -Force -ErrorAction SilentlyContinue
Start-Sleep -Milliseconds 800

Start-Process -FilePath "D:\PrismLauncher\prismlauncher.exe" -ArgumentList @("-d", "$env:APPDATA\PrismLauncher", "-l", "HDR1000-26.3")

$sw = [System.Diagnostics.Stopwatch]::StartNew()
$mcProc = $null
while ($sw.Elapsed.TotalSeconds -lt 35) {
    $mcProc = Get-Process -Name "javaw" -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($mcProc) { break }
    Start-Sleep -Milliseconds 500
}

if (-not $mcProc) {
    Write-Output "ERROR: Minecraft (javaw) did not start within 35s."
    exit 1
}

Write-Output ("Minecraft started (PID={0}) after {1:N1}s. Waiting for render & auto-capture..." -f $mcProc.Id, $sw.Elapsed.TotalSeconds)

while (-not $mcProc.HasExited -and $sw.Elapsed.TotalSeconds -lt $TimeoutSec) {
    Start-Sleep -Seconds 1
    $mcProc.Refresh()
}

if (-not $mcProc.HasExited) {
    Write-Output "TIMEOUT: Minecraft did not exit within ${TimeoutSec}s; stopping..."
    Stop-Process -Id $mcProc.Id -Force -ErrorAction SilentlyContinue
}

Start-Sleep -Milliseconds 600
Stop-Process -Name "prismlauncher" -Force -ErrorAction SilentlyContinue

Write-Output ("=== Minecraft exited (code={0}) at {1:N1}s ===" -f $mcProc.ExitCode, $sw.Elapsed.TotalSeconds)

$log = "$mc\logs\latest.log"
if (Test-Path $log) {
    Copy-Item $log "$capDir\latest.log" -Force
    Write-Output "=== Last 40 lines of latest.log ==="
    Get-Content "$capDir\latest.log" -Tail 40
}

$caps = @(Get-ChildItem $capDir -Filter "*_stats.json" -ErrorAction SilentlyContinue | Sort-Object LastWriteTime)
if ($caps.Count -gt 0) {
    python "$root\tools\inspect_capture.py" $capDir
} else {
    Write-Output "NO CAPTURE PRODUCED."
}
