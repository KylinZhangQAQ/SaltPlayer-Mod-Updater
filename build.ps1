param([switch]$Test)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

$versionFile = Join-Path $root 'VERSION'
if (-not (Test-Path $versionFile)) {
    throw "VERSION file not found: $versionFile"
}
$version = (Get-Content $versionFile -Raw).Trim()
if ($version -notmatch '^\d+\.\d+\.\d+$') {
    throw "Invalid VERSION value: $version"
}
$bundledJdk = (Get-ChildItem (Join-Path $root 'build\refs\SPW-Listen-Stats\SPW-Listen-Stats-main\build\tools\jdk25') -Directory -ErrorAction SilentlyContinue | Select-Object -First 1).FullName
$jdk = if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\javac.exe') -ErrorAction SilentlyContinue)) {
    $env:JAVA_HOME
} elseif ($bundledJdk -and (Test-Path (Join-Path $bundledJdk 'bin\javac.exe') -ErrorAction SilentlyContinue)) {
    $bundledJdk
} elseif (Test-Path 'D:\JDK26\bin\javac.exe' -ErrorAction SilentlyContinue) {
    'D:\JDK26'
} else {
    ''
}
if (-not $jdk) { throw 'JDK 25+ not found. Set JAVA_HOME.' }
$javac = Join-Path $jdk 'bin\javac.exe'
$java = Join-Path $jdk 'bin\java.exe'

$cp = "tools\spw-api.jar;tools\pf4j-3.12.0.jar;tools\kotlin-stdlib-2.4.20.jar"
$classes = "build\classes"
$libs = "build\libs"
$artifactVersion = if ($Test) { "$version-test." + (Get-Date -Format 'yyyyMMddHHmm') } else { $version }
$output = Join-Path $libs "plugin-dev.saltupdater-$artifactVersion.spmod"

Write-Host "== clean =="
Remove-Item $classes -Recurse -Force -ErrorAction SilentlyContinue
Remove-Item "build\kotlin-classes" -Recurse -Force -ErrorAction SilentlyContinue
Remove-Item $libs -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force $classes, $libs | Out-Null

Write-Host "== compile java =="
$sources = Get-ChildItem "src\main\java" -Recurse -Filter *.java | Select-Object -ExpandProperty FullName
& $javac --release 25 -encoding UTF-8 -nowarn -proc:none -classpath $cp -d $classes $sources
if ($LASTEXITCODE -ne 0) { throw "javac failed with exit code $LASTEXITCODE" }

Write-Host "== compile kotlin titlebar =="
$previousPreference = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $root 'tools\build-kotlin.ps1')
$kotlinExit = $LASTEXITCODE
$ErrorActionPreference = $previousPreference
if ($kotlinExit -ne 0) { throw "kotlinc failed with exit code $kotlinExit" }
Copy-Item "build\kotlin-classes\*" $classes -Recurse -Force
# DevMain runs directly against build/classes, so mirror resources there too.
Copy-Item "src\main\resources\*" $classes -Recurse -Force

Write-Host "== package =="
& $java tools\Build.java $classes "src\main\resources" "$output" $version
if ($LASTEXITCODE -ne 0) { throw "packaging failed with exit code $LASTEXITCODE" }

Write-Host "== done =="
Get-Item "$output" | Select-Object FullName, Length

