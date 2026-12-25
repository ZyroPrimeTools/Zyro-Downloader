@echo off
setlocal
cd /d "%~dp0"
where java >nul 2>nul || (echo BUILD ERROR: Install JDK 17 or newer.& exit /b 2)
for /f "tokens=3" %%v in ('java -version 2^>^&1 ^| findstr /i "version"') do set "JVER=%%~v"
for /f "tokens=1 delims=." %%v in ("%JVER%") do set "JMAJOR=%%v"
if not defined JMAJOR (echo BUILD ERROR: Could not detect Java version.& exit /b 2)
if %JMAJOR% LSS 17 (echo BUILD ERROR: JDK 17 or newer is required.& exit /b 2)
if "%ANDROID_SDK_ROOT%"=="" if "%ANDROID_HOME%"=="" (echo BUILD ERROR: Set ANDROID_SDK_ROOT to your Android SDK folder.& exit /b 2)
if not "%ANDROID_SDK_ROOT%"=="" (set "SDK=%ANDROID_SDK_ROOT%") else (set "SDK=%ANDROID_HOME%")
if not exist "%SDK%\platforms\android-35\android.jar" (echo BUILD ERROR: Install Android SDK Platform 35 in SDK Manager.& exit /b 2)
if not exist "%SDK%\build-tools\35.0.0\zipalign.exe" (echo BUILD ERROR: Install Android Build Tools 35.0.0.& exit /b 2)
if not exist "%SDK%\build-tools\35.0.0\apksigner.bat" if not exist "%SDK%\build-tools\35.0.0\apksigner.exe" (echo BUILD ERROR: apksigner missing from Build Tools 35.0.0.& exit /b 2)
call gradlew.bat --no-daemon clean :app:assembleRelease
if errorlevel 1 exit /b %ERRORLEVEL%
for %%F in ("app\build\outputs\apk\release\*arm64-v8a*.apk") do set "ARM64APK=%%~fF"
for %%F in ("app\build\outputs\apk\release\*x86_64*.apk") do set "X86APK=%%~fF"
if not defined ARM64APK (echo BUILD ERROR: arm64-v8a APK missing.& exit /b 2)
if not defined X86APK (echo BUILD ERROR: x86_64 APK missing.& exit /b 2)
if not exist dist mkdir dist
copy /y "%ARM64APK%" "dist\Zyro-Downloader-v1.6.15-arm64-v8a.apk" >nul
copy /y "%X86APK%" "dist\Zyro-Downloader-v1.6.15-x86_64.apk" >nul
for %%F in (dist\*.apk) do (
  "%SDK%\build-tools\35.0.0\zipalign.exe" -c 4 "%%F" || exit /b 2
  if exist "%SDK%\build-tools\35.0.0\apksigner.bat" (call "%SDK%\build-tools\35.0.0\apksigner.bat" verify --verbose "%%F") else ("%SDK%\build-tools\35.0.0\apksigner.exe" verify --verbose "%%F")
  if errorlevel 1 exit /b 2
)
echo BUILD SUCCESS: ABI-specific APKs are in dist\
endlocal
