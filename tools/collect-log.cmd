@echo off
setlocal EnableExtensions EnableDelayedExpansion
title Tidal Wear log collector

rem ---------------------------------------------------------------
rem  Records the watch's log while you reproduce a problem and saves
rem  it to your Desktop as tidal-wear-log-YYYYMMDD-HHMMSS.txt
rem ---------------------------------------------------------------

set "CFG=%~dp0watch-address.txt"

set "ADB="
where adb >nul 2>nul && set "ADB=adb"
if not defined ADB if exist "C:\platform-tools\adb.exe" set "ADB=C:\platform-tools\adb.exe"
if not defined ADB if exist "%ProgramFiles%\platform-tools\adb.exe" set "ADB=%ProgramFiles%\platform-tools\adb.exe"
if not defined ADB if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not defined ADB (
    echo Could not find adb.
    goto :fail
)

set "ADDR="
if exist "%CFG%" set /p ADDR=<"%CFG%"
if defined ADDR (
    set "NEWADDR="
    set /p "NEWADDR=Watch IP:port [!ADDR!] (Enter keeps it): "
    if defined NEWADDR set "ADDR=!NEWADDR!"
) else (
    set /p "ADDR=Watch IP:port, for example 192.168.1.50:37099: "
)
if not defined ADDR goto :fail
> "%CFG%" echo !ADDR!

"%ADB%" connect !ADDR!
"%ADB%" -s !ADDR! logcat -c

echo.
echo Now, on the watch: open Tidal Wear, pick an album and tap Play.
echo Wait about 20 seconds, then come back here.
pause

for /f %%t in ('powershell -NoProfile -Command "Get-Date -Format yyyyMMdd-HHmmss"') do set "STAMP=%%t"
set "OUT=%USERPROFILE%\Desktop\tidal-wear-log-%STAMP%.txt"
"%ADB%" -s !ADDR! logcat -d -v threadtime > "%OUT%"
echo.
echo Saved: %OUT%
echo Please upload that file in the chat.
pause
exit /b 0

:fail
echo.
echo Log collection did not finish.
pause
exit /b 1
