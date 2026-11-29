param(
    [switch]$ModOnly,
    [switch]$ShaderOnly,
    [switch]$AlsoFabulouslyOptimized,
    [switch]$AlsoVulkan
)

$ErrorActionPreference = "Stop"
$root = "C:\Users\claym\.t3\projects\hdr-minecraft"
$mc = "$env:APPDATA\PrismLauncher\instances\HDR1000-26.3\minecraft"

if (-not $ShaderOnly) {
    $env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-25.0.3.9-hotspot"
    Push-Location "$root\mod"
    .\gradlew.bat build --no-daemon
    $code = $LASTEXITCODE
    Pop-Location
    if ($code -ne 0) { exit $code }
    $modTargets = @($mc)
    if ($AlsoVulkan) { $modTargets += "$env:APPDATA\PrismLauncher\instances\HDR1000-26.3-Vulkan\minecraft" }
    if ($AlsoFabulouslyOptimized) { $modTargets += "$env:APPDATA\PrismLauncher\instances\Fabulously Optimized\minecraft" }
    foreach ($target in $modTargets) {
        # Drop the pre-rename jar so Fabric never loads two copies of the mod
        Remove-Item "$target\mods\truehdr1000-1.0.0.jar" -Force -ErrorAction SilentlyContinue
        Copy-Item "$root\mod\build\libs\truehdr-1.0.0.jar" "$target\mods\truehdr-1.0.0.jar" -Force
    }
}

if (-not $ModOnly) {
    $shadersRoot = "$root\shaderpack\SolsticeHDR1000\shaders"
    $utf8NoBom = [System.Text.UTF8Encoding]::new($false)

    # Sync all shared root passes into world-1 (Nether) and world1 (The End) with BOM-free UTF-8
    $sharedFiles = Get-ChildItem $shadersRoot -File | Where-Object {
        $_.Name -like "gbuffers_*" -or
        $_.Name -like "composite1.*" -or
        $_.Name -like "composite2.*" -or
        $_.Name -like "composite3.*" -or
        $_.Name -like "final.*" -or
        $_.Name -eq "deferred.vsh" -or
        $_.Name -eq "composite.vsh"
    }

    foreach ($dim in @("world-1", "world1")) {
        $dimDir = Join-Path $shadersRoot $dim
        New-Item -ItemType Directory -Path $dimDir -Force | Out-Null
        foreach ($f in $sharedFiles) {
            $text = [System.IO.File]::ReadAllText($f.FullName)
            $rewritten = $text -replace '#include "lib/', '#include "../lib/'
            [System.IO.File]::WriteAllText((Join-Path $dimDir $f.Name), $rewritten, $utf8NoBom)
        }
    }

    # Build POSIX forward-slash SolsticeHDR1000.zip cleanly for Iris
    python -c @"
import os, zipfile
src = r'$root\shaderpack\SolsticeHDR1000'
dst = r'$root\shaderpack\SolsticeHDR1000.zip'
with zipfile.ZipFile(dst, 'w', compression=zipfile.ZIP_DEFLATED) as zf:
    for dirpath, _, filenames in os.walk(src):
        for fn in sorted(filenames):
            full = os.path.join(dirpath, fn)
            rel = os.path.relpath(full, src).replace(os.sep, '/')
            zf.write(full, rel)
print('Wrote POSIX zip:', dst)
"@

    Remove-Item "$mc\shaderpacks\SolsticeHDR1000" -Recurse -Force -ErrorAction SilentlyContinue
    Copy-Item "$root\shaderpack\SolsticeHDR1000" "$mc\shaderpacks\SolsticeHDR1000" -Recurse -Force
    if ($AlsoVulkan) {
        $vkPack = "$env:APPDATA\PrismLauncher\instances\HDR1000-26.3-Vulkan\minecraft\shaderpacks\SolsticeHDR1000"
        Remove-Item $vkPack -Recurse -Force -ErrorAction SilentlyContinue
        Copy-Item "$root\shaderpack\SolsticeHDR1000" $vkPack -Recurse -Force
    }
    if ($AlsoFabulouslyOptimized) {
        $foPack = "$env:APPDATA\PrismLauncher\instances\Fabulously Optimized\minecraft\shaderpacks\SolsticeHDR1000"
        if (Test-Path (Split-Path $foPack -Parent)) {
            Remove-Item $foPack -Recurse -Force -ErrorAction SilentlyContinue
            Copy-Item "$root\shaderpack\SolsticeHDR1000" $foPack -Recurse -Force
        }
    }
}

Write-Output "Deploy finished!"
