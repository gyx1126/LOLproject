@echo off
setlocal
cd /d "%~dp0" || exit /b 1

if exist ".local-tools\jdk\bin\java.exe" set "JAVA_HOME=%CD%\.local-tools\jdk"
if exist ".local-tools\maven\bin\mvn.cmd" (
    call ".local-tools\maven\bin\mvn.cmd" "-Dmaven.repo.local=%CD%\.local-tools\m2" spring-boot:run
    exit /b
)

where mvn >nul 2>&1
if errorlevel 1 (
    echo Java 21 and Maven 3.9 are required. See README.md.
    pause
    exit /b 1
)
call mvn spring-boot:run
