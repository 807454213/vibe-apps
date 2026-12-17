param([string] $OutputApk = (Join-Path $PSScriptRoot 'build/qingping.apk'))

$ErrorActionPreference = 'Stop'

function Invoke-BuildTool([string] $Tool, [string[]] $ToolArgs) {
    & $Tool @ToolArgs
    if ($LASTEXITCODE -ne 0) { throw "$Tool returned exit code $LASTEXITCODE." }
}

$sdkPath = $env:ANDROID_HOME
if (!$sdkPath) { $sdkPath = $env:ANDROID_SDK_ROOT }
if (!$sdkPath) { $sdkPath = Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
$androidJar = Join-Path $sdkPath 'platforms/android-35/android.jar'
$toolsPath = Join-Path $sdkPath 'build-tools/35.0.0'
if (!(Test-Path -LiteralPath $androidJar) -or !(Test-Path -LiteralPath "$toolsPath/aapt2.exe")) {
    throw 'Install Android SDK Platform 35 and Android SDK Build-Tools 35.0.0 first.'
}

$javacPath = 'javac'
$jarPath = 'jar'
$keytoolPath = 'keytool'
if ($env:JAVA_HOME) {
    $javacPath = Join-Path $env:JAVA_HOME 'bin/javac.exe'
    $jarPath = Join-Path $env:JAVA_HOME 'bin/jar.exe'
    $keytoolPath = Join-Path $env:JAVA_HOME 'bin/keytool.exe'
}

$buildPath = Join-Path $PSScriptRoot 'build'
$stage = Join-Path $buildPath ('apk-' + [guid]::NewGuid().ToString('N'))
$generated = Join-Path $stage 'generated'
$classes = Join-Path $stage 'classes'
$dex = Join-Path $stage 'dex'
foreach ($path in @($generated, $classes, $dex)) {
    [void][System.IO.Directory]::CreateDirectory($path)
}

$app = Join-Path $PSScriptRoot 'app/src/main'
$manifest = Join-Path $stage 'AndroidManifest.xml'
[xml] $sourceManifest = Get-Content -LiteralPath "$app/AndroidManifest.xml" -Raw -Encoding utf8
$sourceManifest.DocumentElement.SetAttribute('package', 'app.qingping.android')
$sourceManifest.Save($manifest)
$compiled = Join-Path $stage 'resources.zip'
$unsigned = Join-Path $stage 'unsigned.apk'
$aligned = Join-Path $stage 'aligned.apk'
$signed = Join-Path $stage 'qingping.apk'

Invoke-BuildTool "$toolsPath/aapt2.exe" @('compile', '--dir', "$app/res", '-o', $compiled)
Invoke-BuildTool "$toolsPath/aapt2.exe" @('link', '-I', $androidJar, '--manifest', $manifest,
    '--min-sdk-version', '26', '--target-sdk-version', '35', '--version-code', '7', '--version-name', '1.5.1',
    '--java', $generated, '-o', $unsigned, $compiled)

$sources = @(Get-ChildItem -LiteralPath "$app/java", $generated -Recurse -Filter '*.java' |
    ForEach-Object { $_.FullName })
Invoke-BuildTool $javacPath (@('-Xlint:-options', '--release', '8', '-encoding', 'UTF-8', '-cp', $androidJar, '-d', $classes) + $sources)
Invoke-BuildTool $jarPath @('--create', '--file', "$stage/classes.jar", '--no-manifest', '-C', $classes, '.')
Invoke-BuildTool "$toolsPath/d8.bat" @('--release', '--min-api', '26', '--lib', $androidJar,
    '--output', $dex, "$stage/classes.jar")
Invoke-BuildTool $jarPath @('--update', '--file', $unsigned, '--no-manifest', '-C', $dex, 'classes.dex')
Invoke-BuildTool "$toolsPath/zipalign.exe" @('-f', '-P', '16', '4', $unsigned, $aligned)

$key = Join-Path $env:USERPROFILE '.android/debug.keystore'
if (!(Test-Path -LiteralPath $key)) {
    $key = Join-Path $buildPath 'debug.keystore'
    if (!(Test-Path -LiteralPath $key)) {
        Invoke-BuildTool $keytoolPath @('-genkeypair', '-keystore', $key, '-alias', 'androiddebugkey',
            '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000', '-storepass', 'android', '-keypass', 'android',
            '-dname', 'CN=Android Debug,O=Android,C=US')
    }
}

$destination = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputApk)
[void][System.IO.Directory]::CreateDirectory([System.IO.Path]::GetDirectoryName($destination))
Invoke-BuildTool "$toolsPath/apksigner.bat" @('sign', '--ks', $key, '--ks-key-alias', 'androiddebugkey',
    '--ks-pass', 'pass:android', '--v4-signing-enabled', 'false', '--out', $signed, $aligned)
Invoke-BuildTool "$toolsPath/apksigner.bat" @('verify', '--verbose', $signed)
Copy-Item -LiteralPath $signed -Destination $destination
Write-Output $destination
