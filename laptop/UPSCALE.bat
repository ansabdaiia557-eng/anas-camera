@echo off
setlocal enabledelayedexpansion
chcp 65001 >nul
cd /d "%~dp0"

rem ============================================================
rem  Anas upscaler - drop photos in "in", get them back in "out"
rem  GPU: 0 is the first Vulkan device Windows reports. If the
rem  result looks slow, change GPU to 1 and run again.
rem  TILE 128 is safe on 2 GB of video memory.
rem ============================================================
set GPU=0
set TILE=128
set SCALE=4
set MODEL=realesrgan-x4plus

if not exist "in"  mkdir "in"
if not exist "out" mkdir "out"

if not exist "realesrgan-ncnn-vulkan.exe" (
  echo realesrgan-ncnn-vulkan.exe is not in this folder.
  echo Put UPSCALE.bat next to the exe, inside the unzipped folder.
  pause
  exit /b 1
)

set COUNT=0
for %%f in ("in\*.jpg" "in\*.jpeg" "in\*.png" "in\*.webp") do (
  if exist "%%~f" (
    echo.
    echo === %%~nxf
    echo start: !TIME!
    "realesrgan-ncnn-vulkan.exe" -i "%%~f" -o "out\%%~nf.png" -n %MODEL% -s %SCALE% -t %TILE% -g %GPU%
    echo done:  !TIME!
    set /a COUNT+=1
  )
)

echo.
if "%COUNT%"=="0" (
  echo No photos found. Put your photos in the "in" folder and run again.
) else (
  echo Finished %COUNT% photo^(s^). They are in the "out" folder.
)
pause
