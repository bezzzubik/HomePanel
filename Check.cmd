@echo off
setlocal
set "SDK=%ANDROID_HOME%"
if not defined SDK set "SDK=%USERPROFILE%\AppData\Local\Android\Sdk"
echo Android SDK tools
for %%F in ("platforms\android-24\android.jar" "platforms\android-36\android.jar" "build-tools\36.0.0\aapt2.exe" "build-tools\36.0.0\zipalign.exe" "platform-tools\adb.exe" "emulator\emulator.exe") do (
  if exist "%SDK%\%%~F" (echo [OK] %%~F) else (echo [missing] %%~F)
)
echo.
echo Emulator acceleration and available virtual devices
if exist "%SDK%\emulator\emulator.exe" (
  "%SDK%\emulator\emulator.exe" -accel-check
  "%SDK%\emulator\emulator.exe" -list-avds
)
echo.
echo Android devices
if exist "%SDK%\platform-tools\adb.exe" "%SDK%\platform-tools\adb.exe" devices -l
echo.
pause
