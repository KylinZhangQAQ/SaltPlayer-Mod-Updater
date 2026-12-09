# Compiles the small Compose entry point against the exact SPW 1.19.3 host jar.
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
$source = Join-Path $repo 'src\main\kotlin\dev\saltupdater\ui\UpdateTitlebarHook.kt'
if (-not (Test-Path $index)) { throw 'Compose index missing.' }
New-Item -ItemType Directory -Force $classes | Out-Null
$classpath = "$stdlib;$saltui;$index;$hostJar;$repo\tools\spw-api.jar;$repo\build\classes"
& (Join-Path $jdk 'bin\java.exe') -cp "$kotlinHome\lib\*" `
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -classpath $classpath `
  "-Xplugin=$composePlugin" -jvm-target 25 -d $classes $source
if ($LASTEXITCODE -ne 0) { throw "kotlinc failed with exit code $LASTEXITCODE" }
