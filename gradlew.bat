@echo off
setlocal
set "APP_HOME=%~dp0"
set "VERSION=8.9"
if not defined GRADLE_USER_HOME set "GRADLE_USER_HOME=%USERPROFILE%\.gradle"
set "DIST=%GRADLE_USER_HOME%\wrapper\dists\gradle-%VERSION%-bin\zyro-bootstrap"
set "GRADLE=%DIST%\gradle-%VERSION%\bin\gradle.bat"
if not exist "%GRADLE%" (
  if not exist "%DIST%" mkdir "%DIST%"
  echo Downloading official Gradle %VERSION% distribution...
  powershell -NoProfile -ExecutionPolicy Bypass -Command "$ProgressPreference='SilentlyContinue'; Invoke-WebRequest -Uri 'https://services.gradle.org/distributions/gradle-%VERSION%-bin.zip' -OutFile '%DIST%\gradle-%VERSION%-bin.zip'"
  if errorlevel 1 (echo ERROR: Could not download Gradle. Check internet access. & exit /b 2)
  powershell -NoProfile -ExecutionPolicy Bypass -Command "Expand-Archive -LiteralPath '%DIST%\gradle-%VERSION%-bin.zip' -DestinationPath '%DIST%' -Force"
  if errorlevel 1 (echo ERROR: Could not extract Gradle distribution. & exit /b 2)
  del "%DIST%\gradle-%VERSION%-bin.zip"
)
call "%GRADLE%" -p "%APP_HOME%" %*
exit /b %ERRORLEVEL%
