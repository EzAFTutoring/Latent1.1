@echo off
rem One-time update that keeps your Lapse sessions.
rem Put this file next to the new app-debug.apk, plug in your phone, and double-click it.
set PKG=com.pierre.lapse
cd /d "%~dp0"
if not exist app-debug.apk ( echo app-debug.apk is not in this folder. & pause & exit /b 1 )
echo 1/4 Backing up your sessions...
adb exec-out run-as %PKG% tar -cf - files > lapse-backup.tar
for %%A in (lapse-backup.tar) do if %%~zA LSS 1024 ( echo The backup looks empty, so nothing was uninstalled. & pause & exit /b 1 )
for %%A in (lapse-backup.tar) do echo    Backup size: %%~zA bytes
echo 2/4 Removing the old version...
adb uninstall %PKG%
echo 3/4 Installing the new version...
adb install app-debug.apk
if errorlevel 1 ( echo Install failed. Your backup is safe in lapse-backup.tar. & pause & exit /b 1 )
echo 4/4 Restoring your sessions...
adb push lapse-backup.tar /data/local/tmp/lapse-backup.tar
adb shell "cat /data/local/tmp/lapse-backup.tar | run-as %PKG% tar -xf - -C /data/data/%PKG%"
adb shell rm /data/local/tmp/lapse-backup.tar
echo Done. Open Lapse and check the Sessions tab. Keep lapse-backup.tar until you have checked.
pause
