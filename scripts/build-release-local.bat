@echo off
setlocal enabledelayedexpansion

set "ROOT_DIR=%~dp0.."
set "SKIP_TESTS=0"
if /i "%~1"=="--skip-tests" set "SKIP_TESTS=1"

if not exist "%ROOT_DIR%\keystore.properties" (
    echo ERROR: Missing "%ROOT_DIR%\keystore.properties"
    echo Run first: scripts\setup-local-keystore.bat
    exit /b 1
)

if "%SKIP_TESTS%"=="1" (
    call "%ROOT_DIR%\gradlew.bat" -p "%ROOT_DIR%" assembleRelease --stacktrace
) else (
    call "%ROOT_DIR%\gradlew.bat" -p "%ROOT_DIR%" testDebugUnitTest assembleRelease --stacktrace
)

if errorlevel 1 (
    echo ERROR: Local Gradle build failed.
    exit /b 1
)

set "APK_SRC=%ROOT_DIR%\app\build\outputs\apk\release\app-release.apk"
if not exist "%APK_SRC%" (
    echo ERROR: Release APK not found at "%APK_SRC%"
    exit /b 1
)

for /f "usebackq delims=" %%V in (`powershell -NoProfile -Command "(Select-String -Path '%ROOT_DIR%\app\build.gradle.kts' -Pattern 'versionName\s*=\s*\"([^\"]+)\"' | Select-Object -First 1).Matches.Groups[1].Value"`) do set "VERSION_NAME=%%V"
if "%VERSION_NAME%"=="" set "VERSION_NAME=local"

if not exist "%ROOT_DIR%\dist" mkdir "%ROOT_DIR%\dist"
set "APK_OUT=%ROOT_DIR%\dist\tft-ai-voice-coach-v%VERSION_NAME%-arm64.apk"
copy /y "%APK_SRC%" "%APK_OUT%" >nul

echo.
echo Local Release APK ready:
echo   File : %APK_OUT%
echo   ADB  : adb install -r "%APK_OUT%"
endlocal
