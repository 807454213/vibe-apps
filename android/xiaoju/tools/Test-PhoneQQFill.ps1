param([Parameter(Mandatory=$true)][string]$Serial)
$ErrorActionPreference='Stop'
$replyAdb=Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$replyKeyboard=Join-Path $PSScriptRoot 'Test-PhoneKeyboard.ps1'
function Check-Focus {
    $focus=(& $replyAdb -s $Serial shell dumpsys activity activities | Select-String 'topResumedActivity').Line
    if($focus -notmatch 'com.tencent.mobileqq/') { throw 'QQ no longer focused; stopped without input.' }
}
function Probe([switch]$ReadInput) {
    Check-Focus
    $previous=0
    $cached=(& $replyAdb -s $Serial exec-out run-as local.reply.assistant cat cache/bridge-diagnostic.json 2>$null)-join ''
    if($cached) { $previous=($cached | ConvertFrom-Json).createdAtMillis }
    $argsList=@('-s',$Serial,'shell','am','broadcast','-a','local.reply.assistant.DIAGNOSE','-n','local.reply.assistant/.ProbeReceiver','--es','targetPackage','com.tencent.mobileqq')
    if($ReadInput) { $argsList+=@('--ez','checkInput','true') }
    & $replyAdb @argsList | Out-Null
    $deadline=[DateTime]::UtcNow.AddSeconds(8)
    do {
        $r=((& $replyAdb -s $Serial exec-out run-as local.reply.assistant cat cache/bridge-diagnostic.json 2>$null)-join '') | ConvertFrom-Json
        if($r.createdAtMillis -gt $previous) { break }
        Start-Sleep -Milliseconds 100
    } while([DateTime]::UtcNow -lt $deadline)
    if(-not $r.serviceConnected -or $r.probeError -or $r.createdAtMillis -le $previous) { throw 'Fresh diagnostic unavailable.' }
    return $r
}
$initial=Probe
if(-not $initial.assistantEnabled -or @($initial.windows | Where-Object type -eq 2).Count -gt 0) { throw 'Start in an identified QQ chat with the keyboard hidden.' }
& $replyKeyboard -Serial $Serial -AppPackage com.tencent.mobileqq -Action LayoutDemo
& $replyKeyboard -Serial $Serial -AppPackage com.tencent.mobileqq -Action First
$deadline=[DateTime]::UtcNow.AddSeconds(12)
do {
    $r=Probe
    if(@($r.overlay | Where-Object label -eq '保留草稿').Count -gt 0) {
        & $replyKeyboard -Serial $Serial -AppPackage com.tencent.mobileqq -Action Keep
        throw 'Existing draft was protected; no replacement was approved.'
    }
    if($r.fillStage -eq 'verified') {
        $r=Probe -ReadInput
        if($r.inputState.matchesSample) { break }
    }
    if(@($r.overlay | Where-Object label -eq '复制这条回复').Count -gt 0) { throw ('Fill fell back: '+$r.fillStage+' / '+$r.focusState+' / '+$r.fillReadState) }
} while([DateTime]::UtcNow -lt $deadline)
if($r.fillStage -ne 'verified' -or -not $r.inputState.matchesSample) { throw 'Known sample was not verified; unknown drafts are unchanged.' }
$viaIme=$r.inputState.viaIme
& $replyKeyboard -Serial $Serial -AppPackage com.tencent.mobileqq -Action Clear
$cleared=Probe -ReadInput
if(-not $cleared.inputState.available -or -not $cleared.inputState.empty) { throw 'Known sample cleanup not confirmed.' }
if(@($cleared.windows | Where-Object type -eq 2).Count -gt 0) {
    Check-Focus
    & $replyAdb -s $Serial shell input keyevent KEYCODE_BACK
}
[pscustomobject]@{passed=$true;startedWithKeyboardHidden=$true;focus=$r.focusState;viaIme=$viaIme;knownSampleVerified=$true;knownSampleCleared=$true;modelCalls=0;messagesSent=0} | ConvertTo-Json -Compress
