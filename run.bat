@echo off
cd /d "%~dp0"

set "GRADLE_CMD=gradle"
if exist "gradlew.bat" set "GRADLE_CMD=gradlew.bat"

if "%1"=="--build" goto build
if "%1"=="-b" goto build
goto run

:build
echo Building MC-Journal via Gradle...
call "%GRADLE_CMD%" clean build
if %ERRORLEVEL% NEQ 0 (
    echo Build failed!
    pause
    exit /b %ERRORLEVEL%
)

:run
echo Launching MC-Journal via Gradle...
call "%GRADLE_CMD%" run
if %ERRORLEVEL% NEQ 0 (
    echo Launch failed!
    pause
    exit /b %ERRORLEVEL%
)
