param([Parameter(Mandatory=$true)][string]$Serial)
$ErrorActionPreference='Stop'
$script:adb=Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
function Own-Focus {
    $focus=(& $script:adb -s $Serial shell dumpsys activity activities | Select-String 'topResumedActivity').Line
    if($focus -notmatch 'local.reply.assistant/') { throw 'Own app no longer focused; stopped.' }
}
function Ui {
    Own-Focus
    & $script:adb -s $Serial shell uiautomator dump --compressed /data/local/tmp/reply-profile-qa.xml | Out-Null
    $raw=(& $script:adb -s $Serial exec-out cat /data/local/tmp/reply-profile-qa.xml)-join ''
    [xml]$xml=$raw
    return $xml
}
function Nodes($xml) { @($xml.SelectNodes('//node') | Where-Object { $_.package -eq 'local.reply.assistant' }) }
function Bounds($node) { @([regex]::Matches($node.bounds,'\d+') | ForEach-Object { [int]$_.Value }) }
function Tap($node) {
    $b=Bounds $node
    if($b.Count -ne 4 -or $b[2]-$b[0] -lt 8 -or $b[3]-$b[1] -lt 8) { throw 'Unmeasured own control; stopped.' }
    Own-Focus
    & $script:adb -s $Serial shell input tap ([int](($b[0]+$b[2])/2)) ([int](($b[1]+$b[3])/2))
}
function Reveal([string]$id) {
    foreach($attempt in 1..22) {
        $nodes=Nodes (Ui)
        $found=@($nodes | Where-Object { $_.'resource-id' -eq ('local.reply.assistant:id/'+$id) })
        if($found.Count -eq 1) { return $found[0] }
        $scroll=@($nodes | Where-Object { $_.class -eq 'android.widget.ScrollView' -and $_.scrollable -eq 'true' })
        if($scroll.Count -ne 1) { throw 'Own form scroll unavailable.' }
        $b=Bounds $scroll[0]
        Own-Focus
        $x=[int]($b[0]+($b[2]-$b[0])*.04)
        & $script:adb -s $Serial shell input swipe $x ([int]($b[1]+($b[3]-$b[1])*.70)) $x ([int]($b[1]+($b[3]-$b[1])*.43)) 650
    }
    throw ('Own field not found: '+$id)
}
function Label([string]$text) {
    $nodes=Nodes (Ui)
    $found=@($nodes | Where-Object { $_.text -eq $text -and $_.clickable -eq 'true' })
    if($found.Count -ne 1) { throw ('Own button not found: '+$text) }
    Tap $found[0]
}
function Profile {
    $old=0
    $cached=(& $script:adb -s $Serial exec-out run-as local.reply.assistant cat cache/bridge-diagnostic.json 2>$null)-join ''
    if($cached) { try { $old=($cached | ConvertFrom-Json).createdAtMillis } catch { $old=0 } }
    & $script:adb -s $Serial shell am broadcast -a local.reply.assistant.DIAGNOSE -n local.reply.assistant/.ProbeReceiver --ez profileInfo true | Out-Null
    $end=[DateTime]::UtcNow.AddSeconds(6)
    do {
        $r=((& $script:adb -s $Serial exec-out run-as local.reply.assistant cat cache/bridge-diagnostic.json)-join '') | ConvertFrom-Json
        if($r.createdAtMillis -gt $old) { break }
        Start-Sleep -Milliseconds 100
    } while([DateTime]::UtcNow -lt $end)
    if($r.createdAtMillis -le $old -or $r.personalProfile.readFailed) { throw 'Profile diagnostic unavailable.' }
    return $r.personalProfile
}
function Open-Profile {
    $nodes=Nodes (Ui)
    $target=@($nodes | Where-Object { $_.'content-desc' -like '个人资料，*' -and $_.clickable -eq 'true' })
    if($target.Count -ne 1) { throw 'Own profile entry unavailable.' }
    Tap $target[0]
}
$initial=Profile
if($initial.saved) { throw 'Existing personal profile detected; no test values entered.' }
Open-Profile
$values=[ordered]@{profile_nickname='QA_Profile_Name';profile_background='QA_Profile_Background';profile_personality='QA_Profile_Quiet';profile_style='QA_Profile_Short';profile_boundaries='QA_Profile_NoPromises'}
foreach($entry in $values.GetEnumerator()) {
    Tap (Reveal $entry.Key)
    Own-Focus
    & $script:adb -s $Serial shell input text $entry.Value
}
Label '保存个人资料'
$saved=Profile
if(-not $saved.saved -or -not $saved.matchesSynthetic -or -not $saved.enabled -or -not $saved.effective -or -not $saved.encryptedStored) { throw 'Profile save/enable/encryption regression.' }
Open-Profile
Tap (Reveal 'profile_enabled')
Label '保存个人资料'
$disabled=Profile
if(-not $disabled.saved -or -not $disabled.matchesSynthetic -or $disabled.enabled -or $disabled.effective) { throw 'Disabled profile was not retained or excluded.' }
Open-Profile
Reveal 'profile_enabled' | Out-Null
if(-not (Profile).matchesSynthetic) { throw 'Profile changed; test cleanup refused.' }
Label '清空个人资料'
Label '清空'
$cleared=Profile
if($cleared.saved -or $cleared.enabled -or $cleared.effective) { throw 'Profile cleanup regression.' }
& $script:adb -s $Serial shell rm /data/local/tmp/reply-profile-qa.xml
'PASS: own profile UI -> encrypted save -> generation enabled -> disable retains data and excludes context -> clear; no model call.'
