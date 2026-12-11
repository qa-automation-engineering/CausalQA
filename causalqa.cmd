@echo off
setlocal
set "JAR=%~dp0causalqa.jar"
if not exist "%JAR%" set "JAR=%~dp0build\causalqa.jar"
if not exist "%JAR%" (echo Build first: python scripts\build.py& exit /b 4)
if defined JAVA_HOME ("%JAVA_HOME%\bin\java.exe" -jar "%JAR%" %*) else (java -jar "%JAR%" %*)
exit /b %ERRORLEVEL%
