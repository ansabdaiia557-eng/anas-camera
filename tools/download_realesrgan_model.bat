@echo off
setlocal
cd /d "%~dp0.."
python tools\download_realesrgan_model.py
if errorlevel 1 (
  echo.
  echo Model download failed. Check internet access and run this file again.
  pause
  exit /b 1
)
echo.
echo Model is ready in app\src\main\assets\models
pause
