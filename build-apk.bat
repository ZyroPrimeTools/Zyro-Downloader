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
set "ARM64APK="
set "X86APK="
for /f "delims=" %%F in ('dir /b /a-d "app\build\outputs\apk\release\*arm64-v8a*.apk" 2^>nul') do if not defined ARM64APK set "ARM64APK=app\build\outputs\apk\release\%%F"
for /f "delims=" %%F in ('dir /b /a-d "app\build\outputs\apk\release\*x86_64*.apk" 2^>nul') do if not defined X86APK set "X86APK=app\build\outputs\apk\release\%%F"
if not defined ARM64APK (echo BUILD ERROR: arm64-v8a APK missing.& exit /b 2)
if not defined X86APK (echo BUILD ERROR: x86_64 APK missing.& exit /b 2)
if not exist "%ARM64APK%" (echo BUILD ERROR: arm64-v8a APK path is invalid.& exit /b 2)
if not exist "%X86APK%" (echo BUILD ERROR: x86_64 APK path is invalid.& exit /b 2)
set "VERSION_NAME="
for /f "tokens=2" %%V in ('findstr /R /C:"^[ ]*versionName " app\build.gradle') do set "VERSION_NAME=%%~V"
if not defined VERSION_NAME (echo BUILD ERROR: Could not read versionName from app\build.gradle.& exit /b 2)
if not exist dist mkdir dist
copy /y "%ARM64APK%" "dist\Zyro-Downloader-v%VERSION_NAME%-arm64-v8a.apk" >nul
copy /y "%X86APK%" "dist\Zyro-Downloader-v%VERSION_NAME%-x86_64.apk" >nul
for %%F in (dist\*.apk) do (
  "%SDK%\build-tools\35.0.0\zipalign.exe" -c 4 "%%F" || exit /b 2
  if exist "%SDK%\build-tools\35.0.0\apksigner.bat" (call "%SDK%\build-tools\35.0.0\apksigner.bat" verify --verbose "%%F") else ("%SDK%\build-tools\35.0.0\apksigner.exe" verify --verbose "%%F")
  if errorlevel 1 exit /b 2
)
echo BUILD SUCCESS: ABI-specific APKs are in dist\
endlocal
