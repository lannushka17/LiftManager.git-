# Збірка LiftManagerFX для jpackage (PowerShell)
# Запуск: .\build-jpackage.ps1

Write-Host "[1/2] Maven: збірка JAR та копіювання залежностей у target\jpackage-input..." -ForegroundColor Cyan
& mvn clean package "-Pjpackage" "-Dmaven.shade.skip=true"
if ($LASTEXITCODE -ne 0) {
    Write-Host "Помилка Maven. Зупинка." -ForegroundColor Red
    exit 1
}

$jpackageInput = "target\jpackage-input"
if (-not (Test-Path "$jpackageInput\LiftManagerFX-1.0.jar")) {
    Write-Host "Помилка: не знайдено $jpackageInput\LiftManagerFX-1.0.jar" -ForegroundColor Red
    exit 1
}

Write-Host "[2/2] jpackage: створення app-image..." -ForegroundColor Cyan
$jpackageArgs = @(
    "--type", "app-image",
    "--input", $jpackageInput,
    "--name", "LiftManagerFX",
    "--main-jar", "LiftManagerFX-1.0.jar",
    "--main-class", "com.liftmanager.Launcher",
    "--java-options", "--add-opens=java.base/java.net=ALL-UNNAMED",
    "--dest", "target\dist"
)
if (Test-Path "src\main\resources\icon.iconset\icon.ico") {
    $jpackageArgs += "--icon", "src\main\resources\icon.iconset\icon.ico"
}

& jpackage @jpackageArgs

if ($LASTEXITCODE -ne 0) {
    Write-Host "Помилка jpackage." -ForegroundColor Red
    exit 1
}
Write-Host "Готово. Програма: target\dist\LiftManagerFX\" -ForegroundColor Green
