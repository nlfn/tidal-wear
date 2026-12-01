@echo off
setlocal EnableExtensions EnableDelayedExpansion
title Tidal Wear updater

rem ---------------------------------------------------------------
rem  Downloads the newest successful Tidal Wear build from GitHub
rem  and installs it on the watch over Wi-Fi with adb.
rem  Needs: GitHub CLI (gh, signed in) and adb (Android platform-tools).
rem  Git is NOT needed.
rem ---------------------------------------------------------------

set "REPO=nlfn/tidal-wear"
set "ARTIFACT=tidal-wear-debug-apk"
set "PKG=io.github.nlfn.tidalwear"
set "CFG=%~dp0watch-address.txt"
set "WORK=%TEMP%\tidal-wear-update"

rem --- Find adb ---
set "ADB="
where adb >nul 2>nul && set "ADB=adb"
if not defined ADB if exist "C:\platform-tools\adb.exe" set "ADB=C:\platform-tools\adb.exe"
if not defined ADB if exist "%ProgramFiles%\platform-tools\adb.exe" set "ADB=%ProgramFiles%\platform-tools\adb.exe"
if not defined ADB if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not defined ADB (
    echo Could not find adb. Put platform-tools in C:\platform-tools or C:\Program Files\platform-tools
    echo Download: https://developer.android.com/tools/releases/platform-tools
    goto :fail
)

rem --- Find gh ---
set "GH="
where gh >nul 2>nul && set "GH=gh"
if not defined GH if exist "%ProgramFiles%\GitHub CLI\gh.exe" set "GH=%ProgramFiles%\GitHub CLI\gh.exe"
if not defined GH (
    echo Could not find GitHub CLI. Install it from https://cli.github.com and run: gh auth login
    goto :fail
)

rem --- Find the newest successful build ---
echo Looking for the newest successful build...
set "RUN="
set "RUNNUM="
set "CREATED="
set "TITLE="
set /a N=0
rem One value per line (jq keeps the big run id as a plain integer).
for /f "usebackq delims=" %%a in (`""%GH%" run list -R %REPO% --workflow build.yml --branch main --status success --limit 1 --json databaseId,number,createdAt,displayTitle --jq ".[0].databaseId,.[0].number,.[0].createdAt,.[0].displayTitle""`) do (
    set /a N+=1
    if !N!==1 set "RUN=%%a"
    if !N!==2 set "RUNNUM=%%a"
    if !N!==3 set "CREATED=%%a"
    if !N!==4 set "TITLE=%%a"
)
if not defined RUN (
    echo No successful build found. Are you signed in? Try: gh auth login
    goto :fail
)
set "LOCALTIME=%CREATED%"
for /f "usebackq delims=" %%t in (`powershell -NoProfile -Command "([datetime]'%CREATED%').ToString('ddd MMM d, yyyy h:mm tt')"`) do set "LOCALTIME=%%t"
echo.
echo   Build:   #%RUNNUM%
echo   Built:   %LOCALTIME%
echo   Change:  !TITLE!
echo.

rem --- Download the APK ---
if exist "%WORK%" rmdir /s /q "%WORK%"
"%GH%" run download %RUN% -R %REPO% -n %ARTIFACT% -D "%WORK%"
if errorlevel 1 (
    echo Download failed.
    goto :fail
)
set "APK="
for %%f in ("%WORK%\*.apk") do set "APK=%%~f"
if not defined APK (
    echo No APK found in the download.
    goto :fail
)
echo Downloaded: %APK%

rem --- Watch address (remembered between runs) ---
set "ADDR="
if exist "%CFG%" set /p ADDR=<"%CFG%"
if defined ADDR (
    echo Checking the last watch address !ADDR! ...
    "%ADB%" connect !ADDR! > "%WORK%\connect.txt" 2>&1
    findstr /i /c:"connected to" "%WORK%\connect.txt" >nul
    if not errorlevel 1 (
        echo Still connected to !ADDR!.
        goto :install
    )
    echo Not reachable at !ADDR! any more.
)
echo.
echo On the watch: Settings ^> Developer options ^> Wireless debugging.
echo Use the IP address and port shown there (the port changes now and then).
if defined ADDR (
    set "NEWADDR="
    set /p "NEWADDR=Watch IP:port [!ADDR!] (Enter keeps it): "
    if defined NEWADDR set "ADDR=!NEWADDR!"
) else (
    set /p "ADDR=Watch IP:port, for example 192.168.1.50:37099: "
)
if not defined ADDR goto :fail
> "%CFG%" echo !ADDR!

rem --- Connect ---
:connect
echo Connecting to !ADDR! ...
"%ADB%" connect !ADDR! > "%WORK%\connect.txt" 2>&1
type "%WORK%\connect.txt"
findstr /i /c:"connected to" "%WORK%\connect.txt" >nul
if errorlevel 1 (
    echo.
    echo Could not connect. The watch may need to be paired with this PC first.
    set "PAIR="
    set /p "PAIR=Pair now? (y/n): "
    if /i "!PAIR!"=="y" (
        echo On the watch, tap "Pair new device" and enter the pairing IP:port shown there.
        set "PAIRADDR="
        set /p "PAIRADDR=Pairing IP:port: "
        "%ADB%" pair !PAIRADDR!
        goto :connect
    )
    goto :fail
)
> "%CFG%" echo !ADDR!

:install
rem --- Install ---
echo Installing...
"%ADB%" -s !ADDR! install -r "%APK%" > "%WORK%\install.txt" 2>&1
type "%WORK%\install.txt"
findstr /c:"Success" "%WORK%\install.txt" >nul
if not errorlevel 1 goto :done

findstr /c:"INSTALL_FAILED_UPDATE_INCOMPATIBLE" "%WORK%\install.txt" >nul
if not errorlevel 1 (
    echo.
    echo The installed copy was signed with a different key. This happens once,
    echo when moving to the fixed key. Removing it signs you out of TIDAL on the watch.
    set "UNINST="
    set /p "UNINST=Remove the old copy and install the new one? (y/n): "
    if /i "!UNINST!"=="y" (
        "%ADB%" -s !ADDR! uninstall %PKG%
        "%ADB%" -s !ADDR! install "%APK%"
        if not errorlevel 1 goto :done
    )
)
goto :fail

:done
echo.
echo Done. Tidal Wear build #%RUNNUM% is installed on the watch.
pause
exit /b 0

:fail
echo.
echo Update did not finish.
pause
exit /b 1
