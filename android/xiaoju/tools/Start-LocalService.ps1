param([string]$Python='', [switch]$PhoneBridge, [string]$Serial='')
$ErrorActionPreference='Stop'
$replyRoot=Split-Path $PSScriptRoot -Parent
if(-not $Python) {
    $replyBundled=Join-Path $env:USERPROFILE '.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe'
    $Python=if(Test-Path -LiteralPath $replyBundled) {$replyBundled} else {'python'}
}
& $Python -c "import sys; assert sys.version_info >= (3,11), 'Python 3.11+ required'"
if($LASTEXITCODE -ne 0) {throw 'Python 3.11 or newer is required.'}
if($PhoneBridge) {
    $replyAdb=Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
    if(-not (Test-Path -LiteralPath $replyAdb)) {$replyAdb='adb'}
    if(-not $Serial) {
        $replyDevices=@(& $replyAdb devices | Select-String '^([^\s]+)\s+device$' | ForEach-Object {$_.Matches[0].Groups[1].Value})
        if($replyDevices.Count -ne 1) {throw 'Connect one authorized device or pass -Serial.'}
        $Serial=$replyDevices[0]
    }
    & $replyAdb -s $Serial reverse tcp:8765 tcp:8765
    if($LASTEXITCODE -ne 0) {throw 'Phone bridge could not be created.'}
}
if(-not $env:REPLY_MODEL_MODE) {$env:REPLY_MODEL_MODE='mock'}
$replyHealth=$null
try {
    $replyHealth=Invoke-RestMethod -Uri 'http://127.0.0.1:8765/health' -TimeoutSec 2
} catch { }
if($replyHealth) {
    if($replyHealth.version -eq '1.8.0-rc5') {
        Write-Output ('Local service is already running; mode='+$replyHealth.mode+'. Use tools/Stop-LocalService.ps1 to stop it.')
        return
    }
    throw 'Port 8765 has a different service version. Stop the old Xiaoju service with tools/Stop-LocalService.ps1, then start this version again.'
}
Write-Output 'Local integration only. Default mock responses; no payments. Ctrl+C stops the service.'
& $Python (Join-Path $replyRoot 'service\service.py') serve
if($LASTEXITCODE -ne 0) {throw 'Local service stopped with an error.'}
