@echo off
setlocal
title ApexGroww - Stocks, Mutual Funds & Demat Platform
cd /d "%~dp0"

set "JAR_PATH=%~dp0target\stock-market-simulator.jar"

if not exist "%JAR_PATH%" (
    echo [ApexGroww] Packaged JAR not found. Building frontend and Java backend...
    pushd "%~dp0frontend"
    call npm run build
    if errorlevel 1 (
        popd
        echo.
        echo [ERROR] Frontend build failed.
        pause
        exit /b 1
    )
    popd

    where mvn >nul 2>&1
    if %errorlevel%==0 (
        call mvn -q package -DskipTests
    ) else if exist "C:\Program Files\JetBrains\IntelliJ IDEA 2026.2.1\plugins\maven-plugin\lib\maven3\bin\mvn.cmd" (
        call "C:\Program Files\JetBrains\IntelliJ IDEA 2026.2.1\plugins\maven-plugin\lib\maven3\bin\mvn.cmd" -q package -DskipTests
    ) else (
        echo [ERROR] Maven was not found on PATH and %JAR_PATH% does not exist.
        pause
        exit /b 1
    )
    if errorlevel 1 (
        echo.
        echo [ERROR] Maven build failed.
        pause
        exit /b 1
    )
)

where java >nul 2>&1
if errorlevel 1 (
    echo [ERROR] Java runtime was not found on PATH. Please install JDK 21+ and try again.
    pause
    exit /b 1
)

echo Launching ApexGroww in this console window...
echo (Your browser will open automatically once the server starts.)
echo.
java -jar "%JAR_PATH%" --open %*
set "EXIT_CODE=%errorlevel%"

if not "%EXIT_CODE%"=="0" (
    echo.
    echo [ERROR] ApexGroww exited with code %EXIT_CODE%.
    pause
)
exit /b %EXIT_CODE%
