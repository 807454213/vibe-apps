param([Parameter(Mandatory=$true)][string]$Serial,[string]$AppPackage='com.tencent.mobileqq',[switch]$ExpectMissing)
$ErrorActionPreference='Stop'
$replyAdb=Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'

function Probe([string]$mode='') {
    $focus=(& $replyAdb -s $Serial shell dumpsys activity activities | Select-String 'topResumedActivity').Line
    if($focus -notmatch ([regex]::Escape($AppPackage)+'/')) { throw 'Selected test app must remain in the foreground; stopped without input.' }
    $requested=[DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    $previous=0
    $cached=(& $replyAdb -s $Serial exec-out run-as local.reply.assistant cat cache/bridge-diagnostic.json 2>$null)-join ''
    if($cached) { $previous=($cached | ConvertFrom-Json).createdAtMillis }
    $argsList=@('-s',$Serial,'shell','am','broadcast','-a','local.reply.assistant.DIAGNOSE','-n','local.reply.assistant/.ProbeReceiver','--es','targetPackage',$AppPackage)
    if($mode) { $argsList+=@('--ez',$mode,'true') }
    & $replyAdb @argsList | Out-Null
    $deadline=[DateTime]::UtcNow.AddSeconds(8)
    do {
        $r=((& $replyAdb -s $Serial exec-out run-as local.reply.assistant cat cache/bridge-diagnostic.json 2>$null)-join '') | ConvertFrom-Json
        if($r.createdAtMillis -gt $previous) { break }
        Start-Sleep -Milliseconds 150
    } while([DateTime]::UtcNow -lt $deadline)
    if(-not $r.serviceConnected -or $r.probeError -or $r.createdAtMillis -le $previous -or [Math]::Abs($r.createdAtMillis-$requested) -gt 15000) { throw 'Fresh diagnostic unavailable.' }
    return $r
}
$initial=Probe 'layoutDemo'
if(-not $initial.layoutDemo) { throw 'Could not show local samples.' }
$failed=Probe 'failureDemo'
if(-not $failed.failureDemo) { throw 'Could not inject local failure.' }
$back=@($failed.overlay | Where-Object { $_.label -eq '保留原候选' -and $_.clickable -and $_.visible })
if($ExpectMissing) {
    if($back.Count -ne 0) { throw 'Expected baseline missing recovery control.' }
    'REPRODUCED: a local network failure removes candidate cards and provides no recovery control.'
    exit 0
}
if($back.Count -ne 1) { throw 'REGRESSION: old candidates cannot be recovered after failure.' }
$fresh=Probe
$back=@($fresh.overlay | Where-Object { $_.label -eq '保留原候选' -and $_.clickable -and $_.visible })
if($back.Count -ne 1) { throw 'Recovery target changed.' }
$b=$back[0].bounds
if($b[2]-$b[0] -lt 24 -or $b[3]-$b[1] -lt 24) { throw 'Recovery target has not completed layout; no input.' }
& $replyAdb -s $Serial shell input tap ([int](($b[0]+$b[2])/2)) ([int](($b[1]+$b[3])/2))
$restored=Probe
$cards=@($restored.overlay | Where-Object { $_.label -match '^候选[123]$' -and $_.visible })
if($cards.Count -ne 3) { throw 'Three candidates were not restored.' }
$settled=Probe
$close=@($settled.overlay | Where-Object { $_.label -eq '关闭推荐并取消请求' -and $_.clickable -and $_.visible })
if($close.Count -ne 1) { throw 'Close target missing.' }
$c=$close[0].bounds
& $replyAdb -s $Serial shell input tap ([int](($c[0]+$c[2])/2)) ([int](($c[1]+$c[3])/2))
$closed=Probe
if(@($closed.overlay | Where-Object { $_.label -match '^候选[123]$' -and $_.visible }).Count -ne 0 -or $closed.refinementLength -ne 0) { throw 'Temporary content not cleared.' }
'PASS: local network failure -> preserve original candidates -> all three restored -> close clears temporary state; no model request or chat input.'
