@echo off
setlocal
set "PYTHONPATH=%~dp0src;%PYTHONPATH%"
where python >nul 2>&1
if %ERRORLEVEL%==0 (
    python -m buds_lab.desktop_gui %*
) else (
    if exist "%~dp0horus-ui.exe" (
        "%~dp0horus-ui.exe" %*
    ) else (
        echo Python 3 and horus-ui.exe were not found.
        exit /b 1
    )
)
endlocal
