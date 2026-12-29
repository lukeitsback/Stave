Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$ScriptDir = $PSScriptRoot
$RustDir = (Resolve-Path (Join-Path $ScriptDir '..')).Path
$RepoRoot = (Resolve-Path (Join-Path $RustDir '..')).Path
$ManifestPath = Join-Path $RustDir 'Cargo.toml'
$DebugDll = Join-Path $RustDir 'target\debug\stave_ffi.dll'
$KotlinOutDir = Join-Path $RepoRoot 'app\src\main\java'
$KotlinBinding = Join-Path $KotlinOutDir 'uniffi\stave_ffi\stave_ffi.kt'
$JniLibsDir = Join-Path $RepoRoot 'app\src\main\jniLibs'

function Resolve-AndroidNdkHome {
    if ($env:ANDROID_NDK_HOME -and (Test-Path $env:ANDROID_NDK_HOME)) {
        return $env:ANDROID_NDK_HOME
    }

    $Pinned = Join-Path $env:LOCALAPPDATA 'Android\Sdk\ndk\28.2.13676358'
    if (Test-Path $Pinned) {
        return $Pinned
    }

    $SdkRoots = @()
    if ($env:LOCALAPPDATA) {
        $SdkRoots += (Join-Path $env:LOCALAPPDATA 'Android\Sdk\ndk')
    }
    if ($env:ANDROID_HOME) {
        $SdkRoots += (Join-Path $env:ANDROID_HOME 'ndk')
    }
    if ($env:ANDROID_SDK_ROOT) {
        $SdkRoots += (Join-Path $env:ANDROID_SDK_ROOT 'ndk')
    }

    foreach ($Root in $SdkRoots) {
        if (Test-Path $Root) {
            $Latest = Get-ChildItem -Path $Root -Directory | Sort-Object Name -Descending | Select-Object -First 1
            if ($Latest) {
                return $Latest.FullName
            }
        }
    }

    throw "Android NDK not found. Set ANDROID_NDK_HOME or install NDK under Android SDK."
}

$env:ANDROID_NDK_HOME = Resolve-AndroidNdkHome
Write-Host "Using ANDROID_NDK_HOME=$env:ANDROID_NDK_HOME"

# 1. Build unstripped host debug DLL (also retained on disk for JVM JNA unit tests).
Write-Host "Building unstripped host debug library (stave_ffi.dll)..."
cargo build --manifest-path $ManifestPath -p stave-ffi --lib
if ($LASTEXITCODE -ne 0) {
    throw "Host debug build failed with exit code $LASTEXITCODE"
}
if (-not (Test-Path $DebugDll)) {
    throw "Expected debug DLL missing at $DebugDll"
}

# 2. Generate Kotlin bindings strictly from the unstripped host debug DLL.
# Run inside $RustDir so uniffi-bindgen's `cargo metadata` locates the workspace.
Write-Host "Generating Kotlin bindings via uniffi-bindgen..."
Push-Location $RustDir
try {
    cargo run --manifest-path $ManifestPath -p stave-ffi --bin uniffi-bindgen -- generate --library $DebugDll --language kotlin --out-dir $KotlinOutDir
    if ($LASTEXITCODE -ne 0) {
        throw "uniffi-bindgen failed with exit code $LASTEXITCODE"
    }
}
finally {
    Pop-Location
}
if (-not (Test-Path $KotlinBinding)) {
    throw "Expected Kotlin binding missing at $KotlinBinding"
}

# 3. Cross-compile release Android .so libraries (arm64-v8a & x86_64) via cargo-ndk.
Write-Host "Cross-compiling Android release .so libraries (arm64-v8a, x86_64)..."
New-Item -ItemType Directory -Force -Path $JniLibsDir | Out-Null
Push-Location $RustDir
try {
    cargo ndk -t arm64-v8a -t x86_64 -o $JniLibsDir build -p stave-ffi --release --lib
    if ($LASTEXITCODE -ne 0) {
        throw "cargo-ndk build failed with exit code $LASTEXITCODE"
    }
}
finally {
    Pop-Location
}

Write-Host ""
Write-Host "Build artifacts:"
Write-Host ("  Host debug DLL: {0} ({1} bytes)" -f $DebugDll, (Get-Item $DebugDll).Length)
Write-Host ("  Kotlin binding: {0} ({1} bytes)" -f $KotlinBinding, (Get-Item $KotlinBinding).Length)
foreach ($Abi in @('arm64-v8a', 'x86_64')) {
    $SoPath = Join-Path $JniLibsDir "$Abi\libstave_ffi.so"
    if (-not (Test-Path $SoPath)) {
        throw "Expected Android library missing at $SoPath"
    }
    $Bytes = (Get-Item $SoPath).Length
    $MiB = [Math]::Round($Bytes / 1048576.0, 3)
    Write-Host ("  {0}: {1} ({2} bytes / {3:N3} MiB)" -f $Abi, $SoPath, $Bytes, $MiB)
}
