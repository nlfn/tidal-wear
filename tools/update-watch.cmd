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
if exist "%WORK%" rmdir /s /q "%WORK%"
mkdir "%WORK%"
"%GH%" run list -R %REPO% --workflow build.yml --branch main --status success --limit 1 --json databaseId,number,createdAt,displayTitle > "%WORK%\run.json"
if errorlevel 1 (
    echo Could not list builds. Are you signed in? Try: gh auth login
    goto :fail
)
rem Parse the JSON with PowerShell and write the values as SET lines we can CALL.
powershell -NoProfile -Command "$r = (ConvertFrom-Json ([IO.File]::ReadAllText('%WORK%\run.json')))[0]; $c = $r.createdAt; if ($c -is [datetime]) { $d = $c.ToLocalTime() } else { $d = ([DateTimeOffset]::Parse([string]$c)).LocalDateTime }; $t = [string]$r.displayTitle; foreach ($ch in 34,37,33,38,60,62,94,124) { $t = $t.Replace([string][char]$ch, '') }; $lines = @(('set RUN=' + [string]$r.databaseId), ('set RUNNUM=' + [string]$r.number), ('set LOCALTIME=' + $d.ToString('ddd MMM d, yyyy h:mm tt')), ('set TITLE=' + $t)); [IO.File]::WriteAllLines('%WORK%\runinfo.cmd', $lines)"
set "RUN="
set "RUNNUM="
set "LOCALTIME="
set "TITLE="
if exist "%WORK%\runinfo.cmd" call "%WORK%\runinfo.cmd"
if not defined RUN (
    echo No successful build found.
    type "%WORK%\run.json"
    goto :fail
)
echo.
echo   Build:   #%RUNNUM%
echo   Built:   %LOCALTIME%
echo   Change:  !TITLE!
echo.

rem --- Download the APK ---
"%GH%" run download %RUN% -R %REPO% -n %ARTIFACT% -D "%WORK%\apk"
if errorlevel 1 (
    echo Download failed.
    goto :fail
)
set "APK="
for %%f in ("%WORK%\apk\*.apk") do set "APK=%%~f"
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
