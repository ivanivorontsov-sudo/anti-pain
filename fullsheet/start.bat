@echo off
chcp 65001 >nul
cd /d "%~dp0"
py -3 -c "import sys" >nul 2>&1
if %errorlevel%==0 (
  set "PY=py -3"
) else (
  set "PY=python"
)
echo Ставлю библиотеки, если их ещё нет...
%PY% -m pip install -r "%~dp0requirements.txt"
if errorlevel 1 goto fail
echo.
echo Открываю «Во весь лист». Это окно не закрывайте, пока печатаете.
%PY% -m fullsheet
if errorlevel 1 goto fail
goto eof
:fail
echo.
echo Нужен Python 3.11 или новее. При установке отметьте Add python.exe to PATH.
echo Сайт: https://www.python.org/downloads/windows/
pause
:eof
