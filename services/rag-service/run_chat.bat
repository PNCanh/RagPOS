@echo off
cd /d "%~dp0"
chcp 65001 >nul
set "PYTHONPATH=%CD%\src"
set "PYTHONIOENCODING=utf-8"
if not exist ".venv\Scripts\python.exe" (
    echo Chua co moi truong Python. Hay xem README.md de cai dat lan dau.
    exit /b 1
)
".venv\Scripts\python.exe" -m main chat
