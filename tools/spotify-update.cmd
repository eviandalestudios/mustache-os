@echo off
rem MustacheOS helper: sideload/upgrade Spotify on the connected G7.
rem Looks for spotify*.apk in Downloads (newest wins). Handles the preload's
rem signature mismatch by uninstalling the old copy. Setup mode must be ON.
setlocal
set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
set "APK="
for /f "delims=" %%F in ('dir /b /o-d "%USERPROFILE%\Downloads\spotify*.apk" 2^>nul') do if not defined APK set "APK=%USERPROFILE%\Downloads\%%F"
if not defined APK (
    echo No spotify*.apk found in %USERPROFILE%\Downloads
    echo Download the arm64-v8a nodpi APK from https://www.apkmirror.com/apk/spotify-ltd/spotify/ first.
    goto :end
)
echo Using %APK%
echo.
echo == Before:
"%ADB%" shell dumpsys package com.spotify.music | findstr /i "versionName"
echo.
echo == Installing...
"%ADB%" install -r "%APK%" > "%TEMP%\spotify-install.txt" 2>&1
type "%TEMP%\spotify-install.txt"
findstr /i "Success" "%TEMP%\spotify-install.txt" >nul && goto :verify
findstr /i "UPDATE_INCOMPATIBLE INCONSISTENT_CERTIFICATES" "%TEMP%\spotify-install.txt" >nul || goto :fail
echo.
echo == Signature mismatch with the vendor preload. Removing it and retrying...
"%ADB%" shell pm uninstall --user 0 com.spotify.music
"%ADB%" install -r "%APK%"
:verify
echo.
echo == After:
"%ADB%" shell dumpsys package com.spotify.music | findstr /i "versionName"
"%ADB%" shell monkey -p com.spotify.music -c android.intent.category.LAUNCHER 1 >nul 2>&1
echo.
echo Done. Spotify has been launched on the G7; sign in there.
goto :end
:fail
echo.
echo Install failed; see the message above. If it says USER_RESTRICTED, turn Setup mode ON in Maintenance and rerun.
:end
echo.
pause
