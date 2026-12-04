@echo off
setlocal
cd /d "%~dp0"

set "STREAMFLIX_JAR=%~dp0build\StreamFlix.jar"
if not exist "%STREAMFLIX_JAR%" set "STREAMFLIX_JAR=%~dp0StreamFlix.jar"
if not exist "%STREAMFLIX_JAR%" (
    echo Falta StreamFlix.jar. Extrae el paquete completo o ejecuta Compilar.ps1.
    pause
    exit /b 1
)

set "STREAMFLIX_JAVA="
if defined JAVA_HOME call :ProbarJava "%JAVA_HOME%\bin\java.exe"
for /d %%D in ("%ProgramFiles%\Java\jdk-*" "%ProgramFiles%\Eclipse Adoptium\jdk-*" "%ProgramFiles%\Microsoft\jdk-*") do (
    if not defined STREAMFLIX_JAVA call :ProbarJava "%%~D\bin\java.exe"
)
for /f "delims=" %%J in ('where.exe java.exe 2^>nul') do (
    if not defined STREAMFLIX_JAVA call :ProbarJava "%%J"
)
if not defined STREAMFLIX_JAVA (
    echo Se necesita Java 17 o posterior. Revisa JAVA_HOME o la configuracion de Java en este equipo.
    pause
    exit /b 1
)

echo Iniciando StreamFlix en http://127.0.0.1:8787
echo Mantener esta ventana abierta mientras usas StreamFlix.
"%STREAMFLIX_JAVA%" --add-modules jdk.httpserver -jar "%STREAMFLIX_JAR%" --port 8787 --open
if errorlevel 1 (
    echo StreamFlix se cerro con un error. Revisa el mensaje anterior.
    pause
    exit /b 1
)
exit /b 0

:ProbarJava
if not exist "%~1" exit /b 1
set "STREAMFLIX_VERSION="
set "STREAMFLIX_CHECK=%TEMP%\streamflix-java-%RANDOM%-%RANDOM%.txt"
"%~1" -version >"%STREAMFLIX_CHECK%" 2>&1
for /f "usebackq tokens=1,2,3" %%A in ("%STREAMFLIX_CHECK%") do (
    if "%%B"=="version" if "%%A"=="java" set "STREAMFLIX_VERSION=%%~C"
    if "%%B"=="version" if "%%A"=="openjdk" set "STREAMFLIX_VERSION=%%~C"
)
del "%STREAMFLIX_CHECK%" 2>nul
for /f "tokens=1 delims=.-+" %%M in ("%STREAMFLIX_VERSION%") do (
    if %%M geq 17 set "STREAMFLIX_JAVA=%~1"
)
exit /b 0
