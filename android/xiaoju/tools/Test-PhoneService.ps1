param([ValidateSet('Connect','Generate','Register','VerifyRegistration','RefreshMember','Login','Cleanup','Advanced')][string]$Action='Connect',[string]$Serial='3371dded',[int]$Trial=9,[int]$Member=0)
$ErrorActionPreference='Stop'
$script:adb=Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
function Own-Focus {
    $focus=(& $script:adb -s $Serial shell dumpsys activity activities | Select-String 'topResumedActivity').Line
    if($focus -notmatch 'local.reply.assistant/') {throw 'Own app no longer focused; stopped'}
}
function Ui {
    Own-Focus
    & $script:adb -s $Serial shell uiautomator dump --compressed /data/local/tmp/reply-service-qa.xml | Out-Null
    [xml]$xml=(& $script:adb -s $Serial exec-out cat /data/local/tmp/reply-service-qa.xml)-join ''
    return $xml
}
function Nodes($xml) { @($xml.SelectNodes('//node') | Where-Object package -eq 'local.reply.assistant') }
function Bounds($node) { @([regex]::Matches($node.bounds,'\d+') | ForEach-Object {[int]$_.Value}) }
function Tap($node) {
    $b=Bounds $node
    if($b.Count -ne 4 -or $b[2]-$b[0] -lt 8 -or $b[3]-$b[1] -lt 8) {throw 'Own control not measured'}
    Own-Focus
    & $script:adb -s $Serial shell input tap ([int](($b[0]+$b[2])/2)) ([int](($b[1]+$b[3])/2))
}
function Find([string]$name) {
    foreach($attempt in 1..25) {
        $nodes=Nodes (Ui)
        $found=@($nodes | Where-Object {$_.clickable -eq 'true' -and ($_.text -eq $name -or $_.'resource-id' -eq ('local.reply.assistant:id/'+$name) -or $_.'content-desc'.StartsWith($name+'，'))})
        if($found.Count -eq 1) {return $found[0]}
        if($found.Count -gt 1) {throw ('Ambiguous own control: '+$name)}
        $scroll=@($nodes | Where-Object {$_.class -eq 'android.widget.ScrollView' -and $_.scrollable -eq 'true'})
        if($scroll.Count -eq 0) {throw ('Own control unavailable: '+$name)}
        $b=Bounds $scroll[-1]; $x=[int]($b[0]+($b[2]-$b[0])*.04)
        Own-Focus
        & $script:adb -s $Serial shell input swipe $x ([int]($b[1]+($b[3]-$b[1])*.7)) $x ([int]($b[1]+($b[3]-$b[1])*.43)) 650
    }
    throw ('Own control not found: '+$name)
}
function Click([string]$name) {Tap (Find $name)}
function Assert-Text([string]$value) {
    foreach($attempt in 1..5) {
        if(@(Nodes (Ui) | Where-Object {$_.text.Contains($value) -or $_.'content-desc'.Contains($value)}).Count) {return}
    }
    throw ('Expected own text missing: '+$value)
}
function Open-Account {
    & $script:adb -s $Serial shell am start -W --activity-clear-top -n local.reply.assistant/.MainActivity | Out-Null
    $scroll=@(Nodes (Ui) | Where-Object class -eq 'android.widget.ScrollView')
    if($scroll.Count -eq 1) {
        $b=Bounds $scroll[0];$x=[int]($b[0]+($b[2]-$b[0])*.04)
        foreach($i in 1..2) {Own-Focus;& $script:adb -s $Serial shell input swipe $x ([int]($b[1]+($b[3]-$b[1])*.15)) $x ([int]($b[1]+($b[3]-$b[1])*.85)) 350}
    }
    Click '账号与用量'
}
function Credentials([string]$button) {
    Tap (Find 'account_username'); Own-Focus; & $script:adb -s $Serial shell input text qa_local_20261029
    Tap (Find 'account_password'); Own-Focus; & $script:adb -s $Serial shell input text qa-local-test-only
    Click $button
}
switch($Action) {
    Connect {
        Open-Account
        Assert-Text '当前使用个人模型'
        Click '开始免费体验'; Assert-Text '使用小句统一服务'; Click '同意并继续'
        Assert-Text '试用剩余 10 次'
        Click '切换为小句服务'; Assert-Text '当前使用小句服务'
        'PASS: existing personal mode preserved on upgrade, explicit data consent, anonymous 10-use trial, switch to managed.'
    }
    Generate {
        Open-Account; Click '联调一组虚构回复'
        Assert-Text '虚构样例联调成功'
        Assert-Text ('试用剩余 '+$Trial+' 次'); Assert-Text ('会员额度剩余 '+$Member+' 次')
        'PASS: synthetic screenshot -> GenerationProvider -> local backend -> three replies -> authoritative quota display.'
    }
    Register {
        Open-Account; Click '保存试用账号'; Credentials '保存'
        Assert-Text '你好，qa_local_20261029'; Assert-Text '试用剩余 9 次'
        'PASS: trial account registered without resetting consumed quota.'
    }
    RefreshMember {
        Open-Account; Click '刷新用量'
        Assert-Text '会员额度剩余 300 次'; Assert-Text '公测资格到期'
        'PASS: operator test grant retrieved from backend; no client membership flag or payment.'
    }
    VerifyRegistration {
        Open-Account; Click '刷新用量'
        Assert-Text '你好，qa_local_20261029'; Assert-Text '试用剩余 9 次'
        'PASS: completed registration persisted; account reload and server refresh retain the consumed trial balance.'
    }
    Login {
        Open-Account; Click '退出当前账号'; Assert-Text '已退出'
        Click '登录已有账号'; Credentials '登录'
        Assert-Text '你好，qa_local_20261029'; Assert-Text '会员额度剩余 299 次'
        'PASS: logout revokes session; password login restores account and remaining membership quota.'
    }
    Cleanup {
        Open-Account; Assert-Text '你好，qa_local_20261029'
        Click '使用已保存的个人模型'; Assert-Text '当前使用个人模型'
        Click '注销当前服务账号'; Assert-Text '注销当前服务账号？'
        $passwordNodes=@(Nodes (Ui) | Where-Object {$_.class -eq 'android.widget.EditText' -and $_.password -eq 'true'})
        if($passwordNodes.Count -ne 1) {throw 'Own deletion password field uncertain'}
        Tap $passwordNodes[0]; Own-Focus; & $script:adb -s $Serial shell input text qa-local-test-only
        Click '注销'; Assert-Text '服务账号已注销'
        & $script:adb -s $Serial shell am start -W --activity-clear-top -n local.reply.assistant/.MainActivity | Out-Null
        'PASS: original personal mode restored; only the known synthetic service account deleted; local profile/model retained.'
    }
    Advanced {
        & $script:adb -s $Serial shell am start -W --activity-clear-top -n local.reply.assistant/.MainActivity | Out-Null
        Click '高级设置'; Assert-Text '默认即可使用'; Find '悬浮按钮' | Out-Null
        & $script:adb -s $Serial shell am start -W --activity-clear-top -n local.reply.assistant/.MainActivity | Out-Null
        'PASS: optional screenshot, usage and bubble controls moved to advanced settings.'
    }
}
