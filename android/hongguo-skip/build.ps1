param(
    [string] $OutputApk = (Join-Path $PSScriptRoot 'build/hongguo-skip.apk'),
    [string] $StagingRoot = (Join-Path $PSScriptRoot 'build')
)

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
    throw 'Android SDK Platform 35 and Android SDK Build-Tools 35.0.0 are required.'
}

$javacPath = 'javac'
$jarPath = 'jar'
$keytoolPath = 'keytool'
if ($env:JAVA_HOME) {
    $javacPath = Join-Path $env:JAVA_HOME 'bin/javac.exe'
    $jarPath = Join-Path $env:JAVA_HOME 'bin/jar.exe'
    $keytoolPath = Join-Path $env:JAVA_HOME 'bin/keytool.exe'
}

$app = Join-Path $PSScriptRoot 'app/src/main'
$manifest = Join-Path $app 'AndroidManifest.xml'
$minSdk = '24'
$targetSdk = '34'
$versionCode = '4'
$versionName = '1.2.1'
$destination = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputApk)
$buildPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($StagingRoot)
$stage = Join-Path $buildPath ('hongguo-skip-apk-' + [guid]::NewGuid().ToString('N'))
$generated = Join-Path $stage 'generated'
$classes = Join-Path $stage 'classes'
$dex = Join-Path $stage 'dex'
$compiled = Join-Path $stage 'resources.zip'
$classesJar = Join-Path $stage 'classes.jar'
$unsigned = Join-Path $stage 'unsigned.apk'
$aligned = Join-Path $stage 'aligned.apk'
$signed = Join-Path $stage 'signed.apk'

try {
    foreach ($path in @($generated, $classes, $dex)) {
        [void][System.IO.Directory]::CreateDirectory($path)
    }

    Invoke-BuildTool "$toolsPath/aapt2.exe" @('compile', '--dir', "$app/res", '-o', $compiled)
    Invoke-BuildTool "$toolsPath/aapt2.exe" @('link', '-I', $androidJar, '--manifest', $manifest,
        '--min-sdk-version', $minSdk, '--target-sdk-version', $targetSdk,
        '--version-code', $versionCode, '--version-name', $versionName,
        '--java', $generated, '-o', $unsigned, $compiled)

    $sources = @(Get-ChildItem -LiteralPath "$app/java", $generated -Recurse -Filter '*.java' -File |
        ForEach-Object { $_.FullName })
    Invoke-BuildTool $javacPath (@('-Xlint:-options', '--release', '8', '-encoding', 'UTF-8',
        '-cp', $androidJar, '-d', $classes) + $sources)
    Invoke-BuildTool $jarPath @('--create', '--file', $classesJar, '--no-manifest', '-C', $classes, '.')
    Invoke-BuildTool "$toolsPath/d8.bat" @('--release', '--min-api', $minSdk, '--lib', $androidJar,
        '--output', $dex, $classesJar)
    Invoke-BuildTool $jarPath @('--update', '--file', $unsigned, '--no-manifest', '-C', $dex, 'classes.dex')
    Invoke-BuildTool "$toolsPath/zipalign.exe" @('-f', '-P', '16', '4', $unsigned, $aligned)

    $keystore = Join-Path $env:USERPROFILE '.android/debug.keystore'
    if (!(Test-Path -LiteralPath $keystore)) {
        [void][System.IO.Directory]::CreateDirectory([System.IO.Path]::GetDirectoryName($keystore))
        Invoke-BuildTool $keytoolPath @('-genkeypair', '-keystore', $keystore, '-alias', 'androiddebugkey',
            '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000', '-storepass', 'android',
            '-keypass', 'android', '-dname', 'CN=Android Debug,O=Android,C=US')
    }

    Invoke-BuildTool "$toolsPath/apksigner.bat" @('sign', '--ks', $keystore, '--ks-key-alias', 'androiddebugkey',
        '--ks-pass', 'pass:android', '--v4-signing-enabled', 'false', '--out', $signed, $aligned)
    Invoke-BuildTool "$toolsPath/apksigner.bat" @('verify', '--verbose', $signed)

    [void][System.IO.Directory]::CreateDirectory([System.IO.Path]::GetDirectoryName($destination))
    Copy-Item -LiteralPath $signed -Destination $destination
    Write-Output $destination
} finally {
    if (Test-Path -LiteralPath $stage -PathType Container) {
        $resolvedStage = (Resolve-Path -LiteralPath $stage).ProviderPath
        $resolvedBuildPath = (Resolve-Path -LiteralPath $buildPath).ProviderPath
        if ([System.IO.Path]::GetDirectoryName($resolvedStage) -eq $resolvedBuildPath) {
            Remove-Item -LiteralPath $resolvedStage -Recurse -Force
        }
    }
}
