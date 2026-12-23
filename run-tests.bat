@echo off
setlocal
cd /d "%~dp0"
where javac >nul 2>nul || (echo TEST ERROR: JDK 17+ is required.& exit /b 2)
if not exist build\test-classes mkdir build\test-classes
javac -d build\test-classes app\src\main\java\com\zyro\downloader\LinkLogic.java app\src\main\java\com\zyro\downloader\Hls.java app\src\main\java\com\zyro\downloader\Dash.java app\src\main\java\com\zyro\downloader\Analyzer.java app\src\main\java\com\zyro\downloader\ProviderResolver.java tests\LinkLogicTest.java
if errorlevel 1 exit /b %ERRORLEVEL%
java -cp build\test-classes LinkLogicTest
endlocal
