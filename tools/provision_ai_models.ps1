<#
.SYNOPSIS
    HORUS OMNI Phase 4 — Reproducible, Verified AI Model Provisioning Tool
.DESCRIPTION
    Downloads pinned upstream breizhn/DTLN (MIT, commit 1de1f15a8b5b7e1c44905618ff2ef70ca8277fbc)
    ONNX + LiteRT model files into F:\Temp\horus_models, verifies exact byte size and SHA-256 on host,
    stages onto connected Android device inside app-private files/ai_models_stage via run-as,
    recomputes device-side SHA-256 for every file, and atomically activates into files/ai_models
    only after 100% match (preserving any prior valid model directory on failure).
#>
param(
    [string]$DeviceSerial = "qwwkus4tca9xvwj7",
    [string]$AdbPath = "F:\Android\Sdk\platform-tools\adb.exe",
    [string]$PackageId = "com.horus.audiocompanion",
    [string]$StageDirHost = "F:\Temp\horus_models",
    [string]$LogPath = "D:\projects and VS\projects\buds-ble-lab\docs\evidence\omni\omni_phase4_model_provisioning.txt"
)

$ErrorActionPreference = "Continue"
$commitSha = "1de1f15a8b5b7e1c44905618ff2ef70ca8277fbc"

$manifestFiles = @(
    @{
        FileName = "dtln_model_1.onnx"
        Url      = "https://raw.githubusercontent.com/breizhn/DTLN/$commitSha/pretrained_model/model_1.onnx"
        Bytes    = 1458237
        Sha256   = "22b91cae3855e5a0620e66a917ca6c82c58db0e842c770f58d86751c5e8d4ae3"
    },
    @{
        FileName = "dtln_model_2.onnx"
        Url      = "https://raw.githubusercontent.com/breizhn/DTLN/$commitSha/pretrained_model/model_2.onnx"
        Bytes    = 2510010
        Sha256   = "e20c92f9233fccf29cddf86970d0d0161a03aebccc26d6f4d5639c4d5ec2e639"
    },
    @{
        FileName = "dtln_model_1.tflite"
        Url      = "https://raw.githubusercontent.com/breizhn/DTLN/$commitSha/pretrained_model/model_1.tflite"
        Bytes    = 1459944
        Sha256   = "91281a38e80fe9fd330e28eda7e16fe4e483ee5199a3e687a099939013c25de0"
    },
    @{
        FileName = "dtln_model_2.tflite"
        Url      = "https://raw.githubusercontent.com/breizhn/DTLN/$commitSha/pretrained_model/model_2.tflite"
        Bytes    = 2515804
        Sha256   = "7ae37ec802862d8a65b5cdabfbcbbe22caaf7cd39e79adf574d15837d1520830"
    }
)

$log = New-Object System.Collections.Generic.List[string]
function LogLine([string]$msg) {
    $ts = (Get-Date).ToString("yyyy-MM-dd HH:mm:ss")
    $line = "[$ts] $msg"
    Write-Output $line
    $log.Add($line)
}

New-Item -ItemType Directory -Force -Path $StageDirHost | Out-Null
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $LogPath) | Out-Null

LogLine "HORUS Phase 4 Model Provisioning START (repo=breizhn/DTLN commit=$commitSha license=MIT pkg=$PackageId dev=$DeviceSerial)"

# 1. Host download & strict size + SHA-256 verification
foreach ($item in $manifestFiles) {
    $hostFile = Join-Path $StageDirHost $item.FileName
    $needDownload = $true
    if (Test-Path $hostFile) {
        $existingLen = (Get-Item $hostFile).Length
        $existingSha = (Get-FileHash -Algorithm SHA256 $hostFile).Hash.ToLower()
        if ($existingLen -eq $item.Bytes -and $existingSha -eq $item.Sha256) {
            LogLine "HOST_CACHE_HIT $($item.FileName) bytes=$existingLen sha256=$existingSha"
            $needDownload = $false
        }
    }
    if ($needDownload) {
        LogLine "DOWNLOADING $($item.FileName) from $($item.Url)"
        Invoke-WebRequest -Uri $item.Url -OutFile $hostFile -TimeoutSec 60
        $actualLen = (Get-Item $hostFile).Length
        $actualSha = (Get-FileHash -Algorithm SHA256 $hostFile).Hash.ToLower()
        if ($actualLen -ne $item.Bytes) {
            throw "HOST_SIZE_MISMATCH for $($item.FileName): expected=$($item.Bytes) actual=$actualLen"
        }
        if ($actualSha -ne $item.Sha256) {
            throw "HOST_SHA256_MISMATCH for $($item.FileName): expected=$($item.Sha256) actual=$actualSha"
        }
        LogLine "HOST_VERIFIED $($item.FileName) bytes=$actualLen sha256=$actualSha"
    }
}

# 2. Write canonical manifest JSON
$manifestJsonPath = Join-Path $StageDirHost "dtln_manifest_v1.json"
$manifestObj = @{
    manifestVersion = 1
    modelId         = "breizhn_dtln_v1"
    displayName     = "DTLN Dual-Signal Transformation LSTM Network (16 kHz)"
    sourceRepo      = "https://github.com/breizhn/DTLN"
    commitSha       = $commitSha
    license         = "MIT"
    sampleRateHz    = 16000
    blockLen        = 512
    blockShift      = 128
    provisionedAt   = (Get-Date).ToString("o")
    files           = $manifestFiles
}
($manifestObj | ConvertTo-Json -Depth 5) | Out-File -FilePath $manifestJsonPath -Encoding utf8
$manifestSha = (Get-FileHash -Algorithm SHA256 $manifestJsonPath).Hash.ToLower()
LogLine "MANIFEST_WRITTEN dtln_manifest_v1.json sha256=$manifestSha"

# 3. Verify device & debuggable run-as access
$runAsCheck = & $AdbPath -s $DeviceSerial shell "run-as $PackageId id" 2>&1
if ($LASTEXITCODE -ne 0) {
    throw "RUN_AS_FAILED for $PackageId on ${DeviceSerial}: $runAsCheck"
}
LogLine "DEVICE_RUN_AS_OK $runAsCheck"

# 4. Stage files on device in temporary app-private staging directory (atomic swap only after device SHA-256 match)
& $AdbPath -s $DeviceSerial shell "mkdir -p /data/local/tmp/horus_ai_stage" | Out-Null
& $AdbPath -s $DeviceSerial shell "run-as $PackageId rm -rf files/ai_models_stage" | Out-Null
& $AdbPath -s $DeviceSerial shell "run-as $PackageId mkdir -p files/ai_models_stage" | Out-Null

foreach ($item in $manifestFiles) {
    $hostFile = Join-Path $StageDirHost $item.FileName
    $tmpRemote = "/data/local/tmp/horus_ai_stage/$($item.FileName)"
    & $AdbPath -s $DeviceSerial push $hostFile $tmpRemote 2>&1 | Out-Null
    & $AdbPath -s $DeviceSerial shell "run-as $PackageId cp $tmpRemote files/ai_models_stage/$($item.FileName)" 2>&1 | Out-Null
    $devShaRaw = (& $AdbPath -s $DeviceSerial shell "run-as $PackageId sha256sum files/ai_models_stage/$($item.FileName)" 2>&1).ToString().Trim()
    $devSha = ($devShaRaw -split "\s+")[0].ToLower()
    if ($devSha -ne $item.Sha256) {
        & $AdbPath -s $DeviceSerial shell "run-as $PackageId rm -rf files/ai_models_stage" | Out-Null
        & $AdbPath -s $DeviceSerial shell "rm -rf /data/local/tmp/horus_ai_stage" | Out-Null
        throw "DEVICE_SHA256_MISMATCH for $($item.FileName): expected=$($item.Sha256) actual=$devSha"
    }
    LogLine "DEVICE_STAGE_VERIFIED $($item.FileName) sha256=$devSha"
}

& $AdbPath -s $DeviceSerial push $manifestJsonPath "/data/local/tmp/horus_ai_stage/dtln_manifest_v1.json" 2>&1 | Out-Null
& $AdbPath -s $DeviceSerial shell "run-as $PackageId cp /data/local/tmp/horus_ai_stage/dtln_manifest_v1.json files/ai_models_stage/dtln_manifest_v1.json" 2>&1 | Out-Null

# 5. Atomic swap preserving prior valid directory until new stage is active
& $AdbPath -s $DeviceSerial shell "run-as $PackageId sh -c 'rm -rf files/ai_models_prev && if [ -d files/ai_models ]; then mv files/ai_models files/ai_models_prev; fi && mv files/ai_models_stage files/ai_models && rm -rf files/ai_models_prev'" 2>&1 | Out-Null
& $AdbPath -s $DeviceSerial shell "rm -rf /data/local/tmp/horus_ai_stage" | Out-Null

$finalLs = & $AdbPath -s $DeviceSerial shell "run-as $PackageId ls -la files/ai_models" 2>&1
LogLine "ATOMIC_ACTIVATION_COMPLETE:"
foreach ($l in $finalLs) { LogLine "  $l" }

$log | Out-File -FilePath $LogPath -Encoding utf8
Write-Output "PROVISIONING_STATUS=SUCCESS"
