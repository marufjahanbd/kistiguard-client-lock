@echo off
set GIT="C:\Users\Maruf\AppData\Local\GitHubDesktop\app-3.6.7\resources\app\git\cmd\git.exe"
set REPO=C:\laragon\www\kistigurd\android-client-lock

cd /d %REPO%
%GIT% config user.email "marufjahanbd@gmail.com"
%GIT% config user.name "Maruf Jahan"
%GIT% add dealer/src/main/java/com/kistiguard/dealer/MainActivity.java
%GIT% status
%GIT% diff --cached --stat
%GIT% commit -m "fix: APK download via DownloadManager + payment popup fullscreen + setSupportMultipleWindows"
%GIT% push origin main
echo.
echo === DONE ===
pause
