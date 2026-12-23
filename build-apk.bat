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
if not exist "app\build\outputs\apk\release\app-release.apk" (echo BUILD ERROR: APK output missing.& exit /b 2)
if not exist dist mkdir dist
copy /y "app\build\outputs\apk\release\app-release.apk" "dist\Zyro-Downloader-v1.6.2.apk" >nul
"%SDK%\build-tools\35.0.0\zipalign.exe" -c 4 "dist\Zyro-Downloader-v1.6.2.apk" || exit /b 2
if exist "%SDK%\build-tools\35.0.0\apksigner.bat" (call "%SDK%\build-tools\35.0.0\apksigner.bat" verify --verbose "dist\Zyro-Downloader-v1.6.2.apk") else ("%SDK%\build-tools\35.0.0\apksigner.exe" verify --verbose "dist\Zyro-Downloader-v1.6.2.apk")
if errorlevel 1 exit /b %ERRORLEVEL%
echo BUILD SUCCESS: dist\Zyro-Downloader-v1.6.2.apk
endlocal
