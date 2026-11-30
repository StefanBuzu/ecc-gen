@echo off
rem Demo 4: a text goes over a simulated serial line (UART) to the generated codec, is damaged and comes back.
rem Needs sbt and JDK 17. The default text is short, the default simulator needs a while for every word.
rem Your own text: 4_serial_link_demo.bat Hello world      (a longer text takes longer)
setlocal
set TEXT=%*
if "%TEXT%"=="" set TEXT=Hi there
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run_demo.ps1" -Demo uart -Code "4,2" -Rest "%TEXT%"
pause
