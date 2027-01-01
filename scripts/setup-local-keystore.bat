@echo off
setlocal enabledelayedexpansion

set "ROOT_DIR=%~dp0.."
set "KEYSTORE_DIR=%ROOT_DIR%\keystore"
set "KEYSTORE_FILE=%KEYSTORE_DIR%\tft-coach-release.jks"
set "PROPS_FILE=%ROOT_DIR%\keystore.properties"
set "ALIAS=tftcoach_release"

if exist "%KEYSTORE_FILE%" (
    echo Local release keystore already exists: "%KEYSTORE_FILE%"
    echo Refusing to overwrite so your existing signing identity stays intact.
    exit /b 0
)

if exist "%PROPS_FILE%" (
    echo Local keystore.properties already exists: "%PROPS_FILE%"
    echo Refusing to overwrite.
    exit /b 0
)

if not exist "%KEYSTORE_DIR%" mkdir "%KEYSTORE_DIR%"

for /f "usebackq delims=" %%P in (`powershell -NoProfile -Command "$chars='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789'; -join (1..28 | ForEach-Object { $chars[(Get-Random -Minimum 0 -Maximum $chars.Length)] })"`) do set "PASS=%%P"

if "%PASS%"=="" (
    echo ERROR: Failed to generate random keystore password.
    exit /b 1
)

keytool -genkeypair ^
  -storetype PKCS12 ^
  -keystore "%KEYSTORE_FILE%" ^
  -alias "%ALIAS%" ^
  -keyalg RSA ^
  -keysize 4096 ^
  -validity 10000 ^
  -storepass "%PASS%" ^
  -keypass "%PASS%" ^
  -dname "CN=TFT AI Voice Coach, OU=Mobile, O=Hung25, L=Ho Chi Minh, ST=HCM, C=VN"

if errorlevel 1 (
    echo ERROR: keytool failed. Ensure JDK 17+ is installed and keytool is on PATH.
    exit /b 1
)

(
    echo storeFile=keystore/tft-coach-release.jks
    echo storePassword=%PASS%
    echo keyAlias=%ALIAS%
    echo keyPassword=%PASS%
) > "%PROPS_FILE%"

echo.
echo Created local Release Keystore successfully (gitignored):
echo   Keystore : %KEYSTORE_FILE%
echo   Config   : %PROPS_FILE%
echo   Keep a private backup of these 2 files - NEVER commit them to Git!
endlocal
