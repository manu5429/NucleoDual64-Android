@echo off
chcp 65001 >nul
where node >nul 2>nul || (echo Instala Node.js desde https://nodejs.org y vuelve a intentarlo. & pause & exit /b 1)
if "%~1"=="" (echo Arrastra tu APK de DraStic encima de este archivo. & pause & exit /b 1)
node "%~dp0parchear.mjs" "%~1"
pause
