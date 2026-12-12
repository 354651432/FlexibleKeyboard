$ErrorActionPreference = "Continue"
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"

$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$androidJar = "$sdk\platforms\android-37.0\android.jar"
$bt = "$sdk\build-tools\36.0.0"
$out = "$proj\app\build\manual"
$keystore = "$proj\debug.keystore"

Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$out\res_flat", "$out\gen", "$out\classes", "$out\dex" | Out-Null

$manifestText = Get-Content "$proj\app\src\main\AndroidManifest.xml" -Raw
$manifestText = $manifestText -replace '<manifest ', '<manifest package="com.ai.flexibleKeyboard" '
Set-Content -Path "$out\AndroidManifest.xml" -Value $manifestText -Encoding UTF8

& "$bt\aapt2.exe" compile --dir "$proj\app\src\main\res" -o "$out\res_flat\res.zip"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

& "$bt\aapt2.exe" link -I $androidJar --manifest "$out\AndroidManifest.xml" --min-sdk-version 24 --target-sdk-version 35 --version-code 3 --version-name "1.2" --java "$out\gen" -o "$out\app-unaligned.apk" "$out\res_flat\res.zip"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$javaFiles = Get-ChildItem -Path "$proj\app\src\main\java" -Filter "*.java" -Recurse | ForEach-Object { $_.FullName }
javac.exe -encoding UTF-8 -source 1.8 -target 1.8 -Xlint:all -Xlint:-options -classpath $androidJar -d "$out\classes" $javaFiles
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$classFiles = Get-ChildItem -Path "$out\classes" -Filter "*.class" -Recurse | ForEach-Object { $_.FullName }
& "$bt\d8.bat" --min-api 24 --lib $androidJar --output "$out\dex" $classFiles
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Copy-Item "$out\app-unaligned.apk" "$out\app-with-dex.apk" -Force
Push-Location "$out\dex"
jar.exe uf "$out\app-with-dex.apk" classes.dex
Pop-Location
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

& "$bt\zipalign.exe" -f 4 "$out\app-with-dex.apk" "$out\app-aligned.apk"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

if (!(Test-Path $keystore)) {
    keytool.exe -genkeypair -v -keystore $keystore -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -storepass android -keypass android -dname "CN=Android Debug,O=Android,C=US" 2>&1 | Out-Null
}

& "$bt\apksigner.bat" sign --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --ks $keystore --ks-pass pass:android --key-pass pass:android --out "$proj\app\build\app-debug.apk" "$out\app-aligned.apk"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

& "$bt\apksigner.bat" verify --verbose "$proj\app\build\app-debug.apk"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

& "$bt\zipalign.exe" -c -v 4 "$proj\app\build\app-debug.apk"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
Write-Host "Build succeeded: $proj\app\build\app-debug.apk"
