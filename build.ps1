# Gera o APK do Sem Pilha sem Gradle, usando o Android SDK e o JDK instalados.
# Requer ANDROID_HOME (android-34 e build-tools 36.0.0) e JAVA_HOME (JDK 17).
# Saída: build\sem-pilha.apk
$ErrorActionPreference = 'Stop'

$version     = '2.0'
$versionCode = 3
$sdk   = $env:ANDROID_HOME
$jdk   = $env:JAVA_HOME
$bt    = Join-Path $sdk 'build-tools\36.0.0'
$jar   = Join-Path $sdk 'platforms\android-34\android.jar'
$root  = $PSScriptRoot
$build = Join-Path $root 'build'
$key   = Join-Path $env:USERPROFILE '.sempilha\release.keystore'

if (-not $sdk -or -not (Test-Path $jar)) { throw 'ANDROID_HOME ou a plataforma android-34 não encontrados.' }
if (-not $jdk -or -not (Test-Path "$jdk\bin\javac.exe")) { throw 'JAVA_HOME não encontrado.' }

function Assert-Step($name) { if ($LASTEXITCODE) { throw "Falha: $name" } }

Remove-Item -Recurse -Force $build -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$build\gen", "$build\classes", "$build\dex" | Out-Null
$unsigned = Join-Path $build 'unsigned.apk'
$aligned  = Join-Path $build 'aligned.apk'
$out      = Join-Path $build 'sem-pilha.apk'

Write-Host '1/5 Recursos'
& "$bt\aapt2.exe" compile --dir (Join-Path $root 'res') -o "$build\res.zip"; Assert-Step 'aapt2 compile'
& "$bt\aapt2.exe" link -I $jar --manifest (Join-Path $root 'AndroidManifest.xml') -A (Join-Path $root 'assets') `
    --java "$build\gen" --min-sdk-version 26 --target-sdk-version 34 `
    --version-code $versionCode --version-name $version -o $unsigned "$build\res.zip"; Assert-Step 'aapt2 link'

Write-Host '2/5 Java'
$sources = Get-ChildItem (Join-Path $root 'src'), "$build\gen" -Recurse -Filter *.java | ForEach-Object FullName
& "$jdk\bin\javac.exe" -encoding UTF-8 --release 8 -Xlint:-options -classpath $jar -d "$build\classes" $sources; Assert-Step 'javac'

Write-Host '3/5 DEX'
$classes = Get-ChildItem "$build\classes" -Recurse -Filter *.class | ForEach-Object FullName
& "$bt\d8.bat" --release --min-api 26 --lib $jar --output "$build\dex" $classes; Assert-Step 'd8'
& "$jdk\bin\jar.exe" uf $unsigned -C "$build\dex" classes.dex; Assert-Step 'jar'

Write-Host '4/5 Alinhamento'
& "$bt\zipalign.exe" -p -f 4 $unsigned $aligned; Assert-Step 'zipalign'

Write-Host '5/5 Assinatura'
if (-not (Test-Path $key)) {
    New-Item -ItemType Directory -Force (Split-Path $key) | Out-Null
    & "$jdk\bin\keytool.exe" -genkeypair -keystore $key -storepass android -keypass android `
        -alias sempilha -keyalg RSA -keysize 2048 -validity 36500 -dname 'CN=Sem Pilha' | Out-Null
}
& "$bt\apksigner.bat" sign --ks $key --ks-pass pass:android --key-pass pass:android `
    --ks-key-alias sempilha --out $out $aligned; Assert-Step 'apksigner'

Write-Host "APK pronto: $out"
