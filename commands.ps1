# ========== LiftManager — ПОВНА ЗБІРКА (PowerShell) ==========
# Виконуй команди по черзі у PowerShell

# Крок 0: Перейти в папку проєкту
cd C:\LIFT\LiftManager

# Крок 1: Збірка fat JAR (Maven)
mvn clean package

# Крок 2: Підготовка папки для jpackage
if (-not (Test-Path "target\jpackage-input")) { New-Item -ItemType Directory -Force -Path "target\jpackage-input" | Out-Null }
Copy-Item -Force "target\LiftManagerFX-1.0.jar" "target\jpackage-input\"

# Крок 3: Видалити стару збірку (якщо є)
if (Test-Path "target\dist\LiftManagerFX") { Remove-Item -Recurse -Force "target\dist\LiftManagerFX" }

# Крок 4: Створити exe (jpackage)
jpackage --type app-image --input "target\jpackage-input" --name LiftManagerFX --main-jar LiftManagerFX-1.0.jar --main-class com.liftmanager.Launcher --java-options "--add-opens=java.base/java.net=ALL-UNNAMED" --win-console --dest "target\dist"

# Крок 5: Запуск для перевірки
& "C:\Program Files\Java\jdk-25\bin\java.exe" -cp "target\dist\LiftManagerFX\app\*" --add-opens=java.base/java.net=ALL-UNNAMED com.liftmanager.Launcher


# ========== ШВИДКЕ ОНОВЛЕННЯ (без повного jpackage) ==========
# Якщо вже є exe і змінився лише код — виконай тільки:

# mvn clean package
# Copy-Item -Force "target\LiftManagerFX-1.0.jar" "target\dist\LiftManagerFX\app\"
# & "C:\Program Files\Java\jdk-25\bin\java.exe" -cp "target\dist\LiftManagerFX\app\*" --add-opens=java.base/java.net=ALL-UNNAMED com.liftmanager.Launcher
