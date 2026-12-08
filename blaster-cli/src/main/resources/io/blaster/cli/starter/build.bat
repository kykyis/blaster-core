@echo off
setlocal
pushd "%~dp0" || exit /b 1
if not exist build\classes mkdir build\classes
set "JAVAC_TOOL=javac"
set "JAVA_TOOL=java"
if defined JAVA_HOME (
    set "JAVAC_TOOL=%JAVA_HOME%\bin\javac"
    set "JAVA_TOOL=%JAVA_HOME%\bin\java"
)
"%JAVAC_TOOL%" --release 25 -cp "lib/*" -d build\classes src\StarterApplication.java src\StarterScenario.java
set "RESULT=%ERRORLEVEL%"
if not "%RESULT%"=="0" goto done
if "%~1"=="" goto done
"%JAVA_TOOL%" -cp "build/classes;lib/*" StarterApplication %*
set "RESULT=%ERRORLEVEL%"
:done
popd
exit /b %RESULT%
