@echo off
setlocal
set "JAR=%~dp0causalqa.jar"
if not exist "%JAR%" set "JAR=%~dp0build\causalqa.jar"
if not exist "%JAR%" (echo Build first: python scripts\build.py& exit /b 4)
rem Java 21 can lose non-ANSI characters in absolute command-line paths on Windows.
rem From the documented application folder, keep the JAR argument relative.
if /i "%CD%\"=="%~dp0" (
  if exist "causalqa.jar" (set "JAR=causalqa.jar") else (set "JAR=build\causalqa.jar")
)
if defined JAVA_HOME ("%JAVA_HOME%\bin\java.exe" -jar "%JAR%" %*) else (java -jar "%JAR%" %*)
exit /b %ERRORLEVEL%
