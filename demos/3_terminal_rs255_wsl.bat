@echo off
rem Demo 3: the terminal session with RS(255,239), the code of real standards, simulated with Verilator inside WSL.
rem Needs a WSL distribution with sbt, JDK 17 and Verilator 5.48 or older (see the README, "Reed-Solomon with Verilator").
rem The first start compiles the project and builds the simulation of the big design, it takes a while.
rem The distribution is Ubuntu-24.04. Another one: set WSL_DISTRO=Name before running this file.
rem Usage: 3_terminal_rs255_wsl.bat [m,t]   default 8,8 = RS(255,239), 5,3 = RS(31,25)
setlocal
set CODE=%~1
if not "%~2"=="" set CODE=%~1,%~2
if "%CODE%"=="" set CODE=8,8
if "%WSL_DISTRO%"=="" set WSL_DISTRO=Ubuntu-24.04
wsl -d %WSL_DISTRO% --cd "%~dp0.." bash demos/wsl_terminal.sh --code %CODE% --verilator
pause
