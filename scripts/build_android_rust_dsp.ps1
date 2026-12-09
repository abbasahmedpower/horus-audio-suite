# Reproducible offline-capable cross-build script for horus-dsp Android .so libraries
# Uses Android NDK clang.exe directly (avoids Windows .cmd wrapper quoting bug and cargo-ndk crates.io dependency).
param(
    [string]$RustupHome = "F:\rustup",
    [string]$CargoHome = "F:\cargo",
    [string]$NdkRoot = "F:\Android\Sdk\ndk\25.1.8937393",
    [string]$TargetDir = "F:\Temp\horus-rust-android",
    [int]$ApiLevel = 26
)

$ErrorActionPreference = "Stop"
$env:RUSTUP_HOME = $RustupHome
$env:CARGO_HOME = $CargoHome
$env:PATH = "$CargoHome\bin;$env:PATH"
$env:TEMP = "F:\Temp"
$env:TMP = "F:\Temp"
$env:CARGO_TARGET_DIR = $TargetDir

$toolchain = Join-Path $NdkRoot "toolchains\llvm\prebuilt\windows-x86_64"
$clangExe = Join-Path $toolchain "bin\clang.exe"
$sysroot = Join-Path $toolchain "sysroot"

$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = $clangExe
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS = "-C link-arg=--target=aarch64-linux-android$ApiLevel -C link-arg=--sysroot=$sysroot"
$env:CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER = $clangExe
$env:CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_RUSTFLAGS = "-C link-arg=--target=armv7a-linux-androideabi$ApiLevel -C link-arg=--sysroot=$sysroot"

Push-Location "desktop\horus-desktop"
try {
    cargo build --release --offline -p horus-dsp --target aarch64-linux-android
    cargo build --release --offline -p horus-dsp --target armv7-linux-androideabi
} finally {
    Pop-Location
}

$jniArm64 = "android\HorusAudioCompanion\app\src\main\jniLibs\arm64-v8a"
$jniArmv7 = "android\HorusAudioCompanion\app\src\main\jniLibs\armeabi-v7a"
New-Item -ItemType Directory -Force -Path $jniArm64, $jniArmv7 | Out-Null

Copy-Item "$TargetDir\aarch64-linux-android\release\libhorus_dsp.so" "$jniArm64\libhorus_dsp.so" -Force
Copy-Item "$TargetDir\armv7-linux-androideabi\release\libhorus_dsp.so" "$jniArmv7\libhorus_dsp.so" -Force

Get-ChildItem "$jniArm64\libhorus_dsp.so", "$jniArmv7\libhorus_dsp.so" | ForEach-Object {
    $sha = (Get-FileHash $_.FullName -Algorithm SHA256).Hash
    Write-Output "$($_.FullName) | $($_.Length) bytes | SHA256=$sha"
}
