# Compiles Kotlin sources under src\main\kotlin strictly as compileOnly against host APIs.
# - UpdateTitlebarHook.kt: compiles against SPW titlebar hook index + host jar
# - ui\compose\*.kt: compiles against Salt Player 1.20.0 host fat jar (compileOnly, never bundled)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$repo = Split-Path -Parent $root
$tools = Join-Path $repo 'build\refs\SPW-Listen-Stats\SPW-Listen-Stats-main\build\tools'
$kotlinHome = Join-Path $tools 'kotlin\kotlinc'
$jdk = (Get-ChildItem (Join-Path $tools 'jdk25') -Directory -ErrorAction SilentlyContinue | Select-Object -First 1).FullName
if (-not $jdk) { throw 'Kotlin toolchain missing; run the Stats prepare_toolchain step.' }
$composePlugin = Join-Path $kotlinHome 'lib\compose-compiler-plugin.jar'
$stdlib = Join-Path $kotlinHome 'lib\kotlin-stdlib.jar'
$saltui = (Get-ChildItem (Join-Path $tools 'saltui') -Filter '*.jar' | ForEach-Object FullName) -join ';'
$index = Join-Path $repo 'build\spw-compose-index.jar'
$hostJar = Join-Path $tools 'spw-host.jar'
$classes = Join-Path $repo 'build\kotlin-classes'
$titlebarSource = Join-Path $repo 'src\main\kotlin\dev\saltupdater\ui\UpdateTitlebarHook.kt'
$navCaptureSource = Join-Path $repo 'src\main\kotlin\dev\saltupdater\ui\HostNavigatorCaptureHook.kt'
if (-not (Test-Path $index)) { throw 'Compose index missing.' }
New-Item -ItemType Directory -Force $classes | Out-Null

# 1. Compile native titlebar & host navigator capture hooks (strictly compileOnly)
$hookSources = @($titlebarSource)
if (Test-Path $navCaptureSource) { $hookSources += $navCaptureSource }
$titlebarCp = "$stdlib;$saltui;$index;$hostJar;$repo\tools\spw-api.jar;$repo\build\classes"
& (Join-Path $jdk 'bin\java.exe') -cp "$kotlinHome\lib\*" `
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -classpath $titlebarCp `
  "-Xplugin=$composePlugin" -jvm-target 25 -d $classes @hookSources
if ($LASTEXITCODE -ne 0) { throw "kotlinc (titlebar/nav-hook) failed with exit code $LASTEXITCODE" }

# 2. Compile Compose UI infrastructure & README reader (strictly compileOnly against host 1.20.0)
$composeDir = Join-Path $repo 'src\main\kotlin\dev\saltupdater\ui\compose'
$composeSources = if (Test-Path $composeDir) {
    Get-ChildItem $composeDir -Recurse -Filter '*.kt' | Select-Object -ExpandProperty FullName
} else {
    @()
}
if ($composeSources.Count -gt 0) {
    $host120Jar = Join-Path $repo 'build\spw-120-host-compileonly.jar'
    if (-not (Test-Path $host120Jar)) {
        $pkg = Get-AppxPackage -Name 'Sakawish.SaltPlayerforWindows' -ErrorAction SilentlyContinue | Select-Object -First 1
        $msixDll = if ($pkg) { Join-Path $pkg.InstallLocation 'app\ffmpeg-x64.dll' } else { $null }
        if (-not $msixDll -or -not (Test-Path $msixDll)) {
            throw 'Salt Player 1.20.0 host fat jar (ffmpeg-x64.dll) not found for compileOnly Compose build.'
        }
        Copy-Item $msixDll $host120Jar -Force
    }
    $composeCp = "$stdlib;$host120Jar;$repo\tools\spw-api.jar;$repo\build\classes;$classes"
    & (Join-Path $jdk 'bin\java.exe') -cp "$kotlinHome\lib\*" `
      org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -classpath $composeCp `
      "-Xplugin=$composePlugin" -jvm-target 21 -d $classes @composeSources
    if ($LASTEXITCODE -ne 0) { throw "kotlinc (compose) failed with exit code $LASTEXITCODE" }
}
