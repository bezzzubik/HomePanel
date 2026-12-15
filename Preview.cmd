@echo off
setlocal
set "IDE=%ProgramFiles%\Android\Android Studio"
if not exist "%~dp0build\desktop.jar" (
  echo Run Build.ps1 first
  pause
  exit /b 1
)
if not exist "%IDE%\jbr\bin\javaw.exe" (
  echo Check the Android Studio path in Preview.cmd
  pause
  exit /b 1
)
set "CP=%~dp0build\desktop.jar;%~dp0build\core.jar;%~dp0libs\gson.jar;%IDE%\plugins\Kotlin\kotlinc\lib\kotlin-stdlib.jar"
if /i "%~1"=="--test" goto test
pushd "%~dp0" || exit /b 1
start "" "%IDE%\jbr\bin\javaw.exe" -cp "%CP%" ru.homepanel.demo.DesktopKt
popd
exit /b 0
:test
set "OUT=%TEMP%\HomePanelCheck-%RANDOM%-%RANDOM%"
mkdir "%OUT%" || exit /b 1
echo Test output in %OUT%
"%IDE%\jbr\bin\java.exe" -Djava.awt.headless=true -cp "%CP%" ru.homepanel.demo.TestsKt "%OUT%"
exit /b %errorlevel%
