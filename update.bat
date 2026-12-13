@echo off
rem Updates Lapse without ever uninstalling it, so your sessions are kept.
rem Put this next to the new app-debug.apk, plug in your phone, and double-click.
set PKG=com.pierre.lapse
cd /d "%~dp0"
if not exist app-debug.apk ( echo app-debug.apk is not in this folder. & pause & exit /b 1 )
for /f %%i in ('powershell -NoProfile -Command "Get-Date -Format yyyyMMdd-HHmm"') do set STAMP=%%i
echo 1/2 Backing up your sessions to lapse-backup-%STAMP%.tar ...
adb exec-out run-as %PKG% tar -cf - files > "lapse-backup-%STAMP%.tar"
for %%A in ("lapse-backup-%STAMP%.tar") do echo     Backup size: %%~zA bytes
echo 2/2 Installing the update over the current app...
adb install -r app-debug.apk > install-log.txt 2>&1
type install-log.txt
findstr /c:"Success" install-log.txt >nul
if errorlevel 1 ( echo. & echo Install failed. Nothing was uninstalled and your sessions are untouched. & echo Send the message above to Claude. ) else ( echo. & echo Updated. Your sessions are kept. )
pause
