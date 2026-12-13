@echo off
rem Emergency only: puts a lapse-backup-*.tar back onto the phone.
rem Usage: drag a lapse-backup .tar file onto this file.
set PKG=com.pierre.lapse
if "%~1"=="" ( echo Drag a lapse-backup .tar file onto this script. & pause & exit /b 1 )
echo Close Lapse on your phone first. Press a key to restore %~nx1 ...
pause >nul
adb shell am force-stop %PKG%
adb push "%~1" /data/local/tmp/lapse-restore.tar
adb shell "cat /data/local/tmp/lapse-restore.tar | run-as %PKG% tar -xf - -C /data/data/%PKG%"
adb shell rm /data/local/tmp/lapse-restore.tar
echo Restored. Open Lapse and check the Sessions tab.
pause
