@echo off
REM Збірка LiftManagerFX для jpackage (app-image).
REM Потрібно: JDK 21+ з jpackage (наприклад JDK 21 або 25) у PATH.

echo [1/2] Maven: збірка JAR та копіювання залежностей у target\jpackage-input...
call mvn clean package "-Pjpackage" "-Dmaven.shade.skip=true"
if errorlevel 1 (
    echo Помилка Maven. Зупинка.
    exit /b 1
)

echo [2/2] jpackage: створення app-image...
set JPACKAGE_INPUT=target\jpackage-input
if not exist "%JPACKAGE_INPUT%\LiftManagerFX-1.0.jar" (
    echo Помилка: не знайдено %JPACKAGE_INPUT%\LiftManagerFX-1.0.jar
    exit /b 1
)

set ICON_OPT=
if exist "src\main\resources\icon.iconset\icon.ico" set ICON_OPT=--icon src\main\resources\icon.iconset\icon.ico

REM Усі JAR на classpath (проєкт без module-info)
jpackage --type app-image ^
  --input "%JPACKAGE_INPUT%" ^
  --name LiftManagerFX ^
  --main-jar LiftManagerFX-1.0.jar ^
  --main-class com.liftmanager.Launcher ^
  --java-options "--add-opens=java.base/java.net=ALL-UNNAMED" ^
  %ICON_OPT% ^
  --dest target\dist

if errorlevel 1 (
    echo Помилка jpackage.
    exit /b 1
)
echo Готово. Програма: target\dist\LiftManagerFX\
