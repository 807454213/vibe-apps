param([switch]$DebugBuild)
$ErrorActionPreference = 'Stop'
if ($env:REPLY_JAVA_HOME) { $env:JAVA_HOME = $env:REPLY_JAVA_HOME }
if (-not $env:JAVA_HOME -or -not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    throw '请先将 JAVA_HOME 或 REPLY_JAVA_HOME 指向 JDK 17 的安装目录。'
}
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (-not (Test-Path -LiteralPath (Join-Path $env:ANDROID_HOME 'platforms\android-36\android.jar'))) {
    throw '请先安装 Android SDK Platform 36 和 Build Tools 35.0.0，并设置 ANDROID_HOME。'
}
if (-not $env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME = Join-Path $env:LOCALAPPDATA 'ReplyAssistantBuild\gradle' }

# Java does not automatically use the shell HTTPS_PROXY setting. No credentials are printed or written.
if ($env:HTTPS_PROXY) {
    $replyProxy = [uri]$env:HTTPS_PROXY
    if ([string]::IsNullOrEmpty($replyProxy.UserInfo)) {
        $env:GRADLE_OPTS = "$env:GRADLE_OPTS -Dhttps.proxyHost=$($replyProxy.Host) -Dhttps.proxyPort=$($replyProxy.Port) -Dhttp.proxyHost=$($replyProxy.Host) -Dhttp.proxyPort=$($replyProxy.Port)"
    }
}
$replySigningDir = Join-Path $env:LOCALAPPDATA 'ReplyAssistantBuild\signing'
New-Item -ItemType Directory -Path $replySigningDir -Force | Out-Null
$replySecretPath = Join-Path $replySigningDir 'credentials.json'
$replyKeystorePath = Join-Path $replySigningDir 'reply-assistant.p12'
if (-not (Test-Path -LiteralPath $replySecretPath)) {
    if (Test-Path -LiteralPath $replyKeystorePath) { throw '签名文件已存在但密码记录缺失，请先恢复原有签名记录。' }
    $replySecretBytes = New-Object byte[] 32
    $replyRng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $replyRng.GetBytes($replySecretBytes) } finally { $replyRng.Dispose() }
    $replyNewPassword = [Convert]::ToBase64String($replySecretBytes)
    [IO.File]::WriteAllText($replySecretPath, (@{password=$replyNewPassword} | ConvertTo-Json -Compress))
}
$replySigning = Get-Content -LiteralPath $replySecretPath -Raw | ConvertFrom-Json
$env:REPLY_KEYSTORE = $replyKeystorePath
$env:REPLY_KEYSTORE_PASSWORD = $replySigning.password
if (-not (Test-Path -LiteralPath $replyKeystorePath)) {
    & (Join-Path $env:JAVA_HOME 'bin\keytool.exe') -genkeypair -keystore $replyKeystorePath -storetype PKCS12 -alias 'reply-assistant' -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=Reply Assistant Local Build' -storepass:env REPLY_KEYSTORE_PASSWORD -keypass:env REPLY_KEYSTORE_PASSWORD
    if ($LASTEXITCODE -ne 0) { throw '创建本机签名失败。' }
}
[IO.File]::WriteAllText((Join-Path $PSScriptRoot 'local.properties'), 'sdk.dir=' + $env:ANDROID_HOME.Replace('\','/').Replace(':','\:') + "`n", [Text.UTF8Encoding]::new($false))
$replyGradle = if ($env:REPLY_GRADLE_EXECUTABLE) { $env:REPLY_GRADLE_EXECUTABLE } else { Join-Path $PSScriptRoot 'gradlew.bat' }
if (-not (Test-Path -LiteralPath $replyGradle)) { throw '缺少 Gradle Wrapper。' }
$replyTask = if ($DebugBuild) { 'assembleDebug' } else { 'assembleRelease' }
& $replyGradle -p $PSScriptRoot testDebugUnitTest lintDebug $replyTask --console=plain
if ($LASTEXITCODE -ne 0) { throw '编译或验证未通过，请查看构建输出。' }
if (-not $DebugBuild) {
    $replyApk = Join-Path $PSScriptRoot 'app\build\outputs\apk\release\app-release.apk'
    $replyDeliverable = Join-Path (Split-Path $PSScriptRoot -Parent) '小句-1.8.0-rc6-release.apk'
    Copy-Item -LiteralPath $replyApk -Destination $replyDeliverable -Force
    Get-FileHash -LiteralPath $replyDeliverable -Algorithm SHA256
}
