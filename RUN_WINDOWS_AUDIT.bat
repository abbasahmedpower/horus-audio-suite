@echo off
setlocal EnableExtensions
chcp 65001 >nul
cd /d "%~dp0"
set "PYTHONPATH=%~dp0src"

set "PY_CMD="
where py >nul 2>nul
if %errorlevel%==0 (
    set "PY_CMD=py -3"
) else (
    where python >nul 2>nul
    if %errorlevel%==0 (
        set "PY_CMD=python"
    )
)

if "%PY_CMD%"=="" (
    echo [ERROR] Python 3 not found in PATH.
    pause
    exit /b 1
)

%PY_CMD% -c "import bleak, rich" >nul 2>nul
if not %errorlevel%==0 (
    echo [INFO] Installing dependencies from requirements.txt...
    %PY_CMD% -m pip install -r requirements.txt
    if not %errorlevel%==0 (
        echo [ERROR] Failed to install dependencies. Check internet/pip and retry.
        pause
        exit /b 1
    )
)

:MENU
cls
echo ============================================================================
echo   HORUS AUDIO (v4.0.0) - Read-Only Diagnostic ^& Safe Lab Launcher
echo   Engineered by Eng. Abbas AboAlatta ^| CyberHorus Tech
echo ============================================================================
echo.
echo   [1] Windows Audio ^& Bluetooth Audit (Read-Only)
echo   [2] Multipoint ^& Multi-Host Status Audit (Read-Only)
echo   [3] Live BLE Capability ^& Battery Monitor (0xFE2C Passive Scan)
echo   [4] Generate DSP Presets (Summed-Peak Preamp, Windows + EasyEffects)
echo   [5] Create Validated Windows Backup (No System Changes)
echo   [6] Validate Existing Windows Backup (SHA-256)
echo   [7] Windows Restore Dry-Run Preview (Read-Only)
echo   [8] Run Automated Test Suite (unittest)
echo   [0] Exit
echo.
set /p "CHOICE=Select an option [0-8]: "

if "%CHOICE%"=="1" goto OPT_AUDIT
if "%CHOICE%"=="2" goto OPT_MULTIPOINT
if "%CHOICE%"=="3" goto OPT_MONITOR
if "%CHOICE%"=="4" goto OPT_DSP
if "%CHOICE%"=="5" goto OPT_BACKUP
if "%CHOICE%"=="6" goto OPT_VALIDATE
if "%CHOICE%"=="7" goto OPT_RESTORE_DRY
if "%CHOICE%"=="8" goto OPT_TEST
if "%CHOICE%"=="0" exit /b 0
goto MENU

:OPT_AUDIT
echo.
%PY_CMD% -m buds_lab.platforms.windows.audio_audit
echo.
pause
goto MENU

:OPT_MULTIPOINT
echo.
%PY_CMD% -m buds_lab.platforms.windows.multipoint_manager
echo.
pause
goto MENU

:OPT_MONITOR
echo.
%PY_CMD% -m buds_lab.monitoring.buds_monitor --all-fe2c
echo.
pause
goto MENU

:OPT_DSP
echo.
%PY_CMD% -m buds_lab.audio.dsp_preset_generator --profile BALANCED
echo.
pause
goto MENU

:OPT_BACKUP
echo.
%PY_CMD% -m buds_lab.platforms.windows.windows_audio backup
echo.
pause
goto MENU

:OPT_VALIDATE
echo.
%PY_CMD% -m buds_lab.platforms.windows.windows_audio validate-backup
echo.
pause
goto MENU

:OPT_RESTORE_DRY
echo.
%PY_CMD% -m buds_lab.platforms.windows.windows_audio restore
echo.
pause
goto MENU

:OPT_TEST
echo.
%PY_CMD% -m unittest discover -s tests -v
echo.
pause
goto MENU
