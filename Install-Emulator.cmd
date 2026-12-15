@echo off
setlocal EnableExtensions DisableDelayedExpansion
set "SDK=%ANDROID_HOME%"
if not defined SDK set "SDK=%LOCALAPPDATA%\Android\Sdk"
set "APK=%~dp0dist\HomePanel.apk"
if not exist "%SDK%\platform-tools\adb.exe" (
  echo Android SDK Platform-Tools not found. Check ANDROID_HOME.
  goto error
)
if not exist "%APK%" (
  echo A signed APK is required in dist\HomePanel.apk.
  goto error
)
pushd "%SDK%\platform-tools" || goto error
.\adb.exe start-server || goto failed
set "TARGET="
set /a COUNT=0 >nul
for /f "tokens=1,2" %%A in ('.\adb.exe devices ^| %SystemRoot%\System32\findstr.exe /r /b "emulator-[0-9][0-9]*"') do (
  if "%%B"=="device" (
    set "TARGET=%%A"
    set /a COUNT+=1 >nul
  )
)
if not "%COUNT%"=="1" (
  echo Start exactly one Android emulator and wait for its home screen.
  goto failed
)
.\adb.exe -s "%TARGET%" shell getprop ro.kernel.qemu | %SystemRoot%\System32\findstr.exe /b "1" >nul
if errorlevel 1 (
  echo Target could not be verified as an emulator. Installation cancelled.
  goto failed
)
.\adb.exe -s "%TARGET%" shell getprop sys.boot_completed | %SystemRoot%\System32\findstr.exe /b "1" >nul
if errorlevel 1 (
  echo Android is still starting. Try again after boot.
  goto failed
)
echo Target emulator: %TARGET%
if /i "%~1"=="--check" goto success
.\adb.exe -s "%TARGET%" install -r "%APK%" || goto failed
.\adb.exe -s "%TARGET%" shell am start -W -n ru.homepanel.demo/.MainActivity || goto failed
%SystemRoot%\System32\timeout.exe /t 2 /nobreak >nul
.\adb.exe -s "%TARGET%" shell pidof ru.homepanel.demo | %SystemRoot%\System32\findstr.exe /r "[0-9]" >nul
if errorlevel 1 (
  echo Cannot verify the process. Check the emulator display.
  goto failed
)
echo HomePanel is running.
:success
popd
if "%~1"=="" pause
exit /b 0
:failed
popd
:error
if "%~1"=="" pause
exit /b 1
