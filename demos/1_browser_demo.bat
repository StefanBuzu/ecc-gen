@echo off
rem Demo 1: the generated Reed-Solomon circuits in the browser (DigitalJS).
rem Needs sbt, Python (pip install yowasp-yosys) and Node.js. Opens RS(15,11), the others are on the same server.
rem Usage: 1_browser_demo.bat [m,t]   for example 1_browser_demo.bat 3,1 for RS(7,5)
setlocal
set CODE=%~1
if not "%~2"=="" set CODE=%~1,%~2
if "%CODE%"=="" set CODE=4,2
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run_demo.ps1" -Demo browser -Code "%CODE%"
pause
