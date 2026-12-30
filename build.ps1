param(
    [string] $Sdk = $env:ANDROID_SDK_ROOT,
    [string] $Ndk,
    [string] $Jdk = $env:JAVA_HOME,
    [string] $BuildDir = (Join-Path $PSScriptRoot 'build'),
    [string] $Apk = (Join-Path $PSScriptRoot 'build/TailRemote.apk'),
    [string] $Keystore,
    [string] $KeyAlias = 'tailremote',
    [string] $Cargo = 'cargo',
    [string] $Python = 'python'
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

function Invoke-Tool([string] $Path, [string[]] $Arguments) {
    & $Path @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Path failed with exit code $LASTEXITCODE" }
}

if (-not $Sdk) { $Sdk = $env:ANDROID_HOME }
if (-not $Sdk) { throw 'Set -Sdk or ANDROID_SDK_ROOT to the SDK directory.' }
if (-not $Ndk) { $Ndk = Join-Path $Sdk 'ndk/29.0.14206865' }
if (-not $Jdk) { throw 'Set -Jdk or JAVA_HOME to a JDK (17 or later).' }
if (-not $Keystore -or -not $env:TAILREMOTE_KEYSTORE_PASSWORD) {
    throw 'Set -Keystore and TAILREMOTE_KEYSTORE_PASSWORD before building a signed APK.'
}
$Keystore = (Resolve-Path -LiteralPath $Keystore).Path
$env:JAVA_HOME = (Resolve-Path -LiteralPath $Jdk).Path
$env:PATH = (Join-Path $env:JAVA_HOME 'bin') + [IO.Path]::PathSeparator + $env:PATH
$AndroidJar = Join-Path $Sdk 'platforms/android-36/android.jar'
$Tools = Join-Path $Sdk 'build-tools/36.1.0'
$Clang = Join-Path $Ndk 'toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe'
foreach ($required in @($AndroidJar, $Clang, (Join-Path $Tools 'apksigner.bat'))) {
    if (-not (Test-Path -LiteralPath $required)) { throw "Missing build dependency: $required" }
}
$BuildDir = [IO.Path]::GetFullPath($BuildDir)
$Apk = [IO.Path]::GetFullPath($Apk)
$env:CARGO_TARGET_DIR = Join-Path $BuildDir 'cargo'
$Android = Join-Path $PSScriptRoot 'android'
$Classes = Join-Path $BuildDir 'classes'
$Generated = Join-Path $BuildDir 'generated'
$Dex = Join-Path $BuildDir 'dex'
foreach ($dir in @($BuildDir, $Classes, $Generated, $Dex, (Split-Path $Apk -Parent))) {
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
}

$Targets = [ordered]@{
    'aarch64-linux-android' = 'arm64-v8a'
    'x86_64-linux-android' = 'x86_64'
}
$Libraries = @()
foreach ($target in $Targets.Keys) {
    $variable = 'CARGO_TARGET_' + $target.ToUpperInvariant().Replace('-', '_')
    [Environment]::SetEnvironmentVariable($variable + '_LINKER', $Clang, 'Process')
    [Environment]::SetEnvironmentVariable($variable + '_RUSTFLAGS', "-C link-arg=--target=${target}26 -C link-arg=-Wl,-z,max-page-size=16384", 'Process')
    Invoke-Tool $Cargo @('build', '--locked', '--release', '--manifest-path', (Join-Path $PSScriptRoot 'Cargo.toml'), '--target', $target)
    $Libraries += (Join-Path $env:CARGO_TARGET_DIR "$target/release/libtailremote_android.so")
}

$resZip = Join-Path $BuildDir 'resources.zip'
$baseApk = Join-Path $BuildDir 'resources.apk'
$unsignedApk = Join-Path $BuildDir 'unsigned.apk'
$alignedApk = Join-Path $BuildDir 'aligned.apk'
Invoke-Tool (Join-Path $Tools 'aapt2.exe') @('compile', '--dir', (Join-Path $Android 'res'), '-o', $resZip)
Invoke-Tool (Join-Path $Tools 'aapt2.exe') @('link', '-I', $AndroidJar, '--manifest', (Join-Path $Android 'AndroidManifest.xml'), '-A', (Join-Path $Android 'assets'), '--java', $Generated, '-o', $baseApk, $resZip)
$sources = @(Get-ChildItem (Join-Path $Android 'java'), $Generated -Recurse -Filter '*.java' | ForEach-Object FullName)
Invoke-Tool (Join-Path $env:JAVA_HOME 'bin/javac.exe') (@('-encoding', 'UTF-8', '--release', '17', '-classpath', $AndroidJar, '-d', $Classes) + $sources)
$bytecode = @(Get-ChildItem $Classes -Recurse -Filter '*.class' | ForEach-Object FullName)
Invoke-Tool (Join-Path $Tools 'd8.bat') (@('--release', '--min-api', '26', '--lib', $AndroidJar, '--output', $Dex) + $bytecode)
Invoke-Tool $Python (@((Join-Path $PSScriptRoot 'pack.py'), $baseApk, $unsignedApk, (Join-Path $Dex 'classes.dex')) + $Libraries)
Invoke-Tool (Join-Path $Tools 'zipalign.exe') @('-f', '-P', '16', '4', $unsignedApk, $alignedApk)
$sign = @('sign', '--ks', $Keystore, '--ks-key-alias', $KeyAlias, '--ks-pass', 'env:TAILREMOTE_KEYSTORE_PASSWORD')
if ($env:TAILREMOTE_KEY_PASSWORD) { $sign += @('--key-pass', 'env:TAILREMOTE_KEY_PASSWORD') }
$sign += @('--v4-signing-enabled', 'false', '--out', $Apk, $alignedApk)
Invoke-Tool (Join-Path $Tools 'apksigner.bat') $sign
Invoke-Tool (Join-Path $Tools 'zipalign.exe') @('-c', '-P', '16', '4', $Apk)
Invoke-Tool (Join-Path $Tools 'apksigner.bat') @('verify', '--verbose', '--print-certs', $Apk)
Get-FileHash -LiteralPath $Apk -Algorithm SHA256
