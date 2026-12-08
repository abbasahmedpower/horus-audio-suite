@echo off
setlocal
set "PYTHONPATH=%~dp0src;%PYTHONPATH%"
python -m buds_lab.desktop_gui %*
endlocal
