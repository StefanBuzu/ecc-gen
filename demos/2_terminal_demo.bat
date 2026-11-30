@echo off
rem Demo 2: the terminal session. Type: encode text agile hardware design, flip random 2, decode, help
rem Needs sbt and JDK 17. RS(15,11) with the default simulator, no extra tools.
rem Usage: 2_terminal_demo.bat [m,t]   for example 2_terminal_demo.bat 3,1 for RS(7,5)
setlocal
set CODE=%~1
if not "%~2"=="" set CODE=%~1,%~2
if "%CODE%"=="" set CODE=4,2
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run_demo.ps1" -Demo terminal -Code "%CODE%"
pause
