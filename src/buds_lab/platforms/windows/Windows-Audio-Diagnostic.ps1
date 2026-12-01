# HORUS Windows 10 diagnostic — READ ONLY
$ErrorActionPreference = "Continue"
Write-Host "`nHORUS — Windows Bluetooth & Audio Diagnostic" -ForegroundColor Cyan
Write-Host "READ-ONLY: no settings will be changed.`n" -ForegroundColor Green
Write-Host "=== Bluetooth devices ===" -ForegroundColor Yellow
Get-PnpDevice -Class Bluetooth -ErrorAction SilentlyContinue |
  Select-Object Status, FriendlyName, InstanceId | Format-Table -AutoSize
Write-Host "`n=== Audio endpoints ===" -ForegroundColor Yellow
Get-PnpDevice -Class AudioEndpoint -ErrorAction SilentlyContinue |
  Select-Object Status, FriendlyName | Format-Table -AutoSize
Write-Host "`n=== Media devices ===" -ForegroundColor Yellow
Get-PnpDevice -Class MEDIA -ErrorAction SilentlyContinue |
  Select-Object Status, FriendlyName | Format-Table -AutoSize
Write-Host "`n=== Bluetooth/audio services ===" -ForegroundColor Yellow
Get-Service bthserv,BthAvctpSvc,AudioEndpointBuilder,Audiosrv -ErrorAction SilentlyContinue |
  Select-Object Name,Status,StartType | Format-Table -AutoSize
Write-Host "`n=== Active power plan ===" -ForegroundColor Yellow
powercfg /getactivescheme
Write-Host "`n=== AVRCP Absolute Volume (current value only) ===" -ForegroundColor Yellow
$p = 'HKLM:\SYSTEM\CurrentControlSet\Control\Bluetooth\Audio\AVRCP\CT'
if (Test-Path $p) { Get-ItemProperty $p | Select-Object DisableAbsoluteVolume | Format-List }
else { Write-Host "Registry key not present." }
Write-Host "`n=== Communications ducking (current value only) ===" -ForegroundColor Yellow
$p = 'HKCU:\Software\Microsoft\Multimedia\Audio'
if (Test-Path $p) { Get-ItemProperty $p | Select-Object UserDuckingPreference | Format-List }
else { Write-Host "Registry key not present." }
Write-Host "`nFinished. No changes were made." -ForegroundColor Green
