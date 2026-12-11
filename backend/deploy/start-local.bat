@echo off
set JAVA_HOME=$JAVA_HOME
cd /d "%~dp0.."
start "ai-service" /B "%JAVA_HOME%\bin\java.exe" -jar ai-service\target\ai-service.jar --server.port=8086 > "%TEMP%\ai.log" 2>&1
start "realtime-service" /B "%JAVA_HOME%\bin\java.exe" -jar realtime-service\target\realtime-service.jar --server.port=8085 --spring.profiles.active=dev > "%TEMP%\rt.log" 2>&1
