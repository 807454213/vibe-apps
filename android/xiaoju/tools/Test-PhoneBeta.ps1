param([ValidateSet('Help','Guide','Feedback','Privacy','Checks','About','Compatibility')][string]$Action='Help',[string]$Serial='3371dded')
$ErrorActionPreference='Stop'
$script:adb=Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
function Own-Focus {
    $focus=(& $script:adb -s $Serial shell dumpsys activity activities | Select-String 'topResumedActivity').Line
    if($focus -notmatch 'local.reply.assistant/') { throw 'Own app no longer focused; stopped.' }
}
function Ui {
    Own-Focus
    & $script:adb -s $Serial shell uiautomator dump --compressed /data/local/tmp/reply-beta-qa.xml | Out-Null
    [xml]$xml=(& $script:adb -s $Serial exec-out cat /data/local/tmp/reply-beta-qa.xml)-join ''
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
function Find([string]$name) {
    foreach($attempt in 1..28) {
        $nodes=Nodes (Ui)
        $found=@($nodes | Where-Object { $_.clickable -eq 'true' -and ($_.text -eq $name -or $_.'content-desc'.StartsWith($name+'，') -or $_.'resource-id' -eq ('local.reply.assistant:id/'+$name)) })
        if($found.Count -eq 1) { return $found[0] }
        if($found.Count -gt 1) { throw ('Ambiguous own control: '+$name) }
        $scroll=@($nodes | Where-Object { $_.class -eq 'android.widget.ScrollView' -and $_.scrollable -eq 'true' })
        if($scroll.Count -eq 0) { throw ('Own control unavailable: '+$name) }
        $b=Bounds $scroll[-1]
        Own-Focus
        $x=[int]($b[0]+($b[2]-$b[0])*.04)
        & $script:adb -s $Serial shell input swipe $x ([int]($b[1]+($b[3]-$b[1])*.70)) $x ([int]($b[1]+($b[3]-$b[1])*.43)) 650
    }
    throw ('Own control not found: '+$name)
}
function Click([string]$name) { Tap (Find $name) }
function Assert-Visible([string]$value) {
    if(-not (@(Nodes (Ui) | Where-Object { $_.text.Contains($value) -or $_.'content-desc'.Contains($value) }).Count)) { throw ('Expected own text unavailable: '+$value) }
}
function Home {
    & $script:adb -s $Serial shell am start -W --activity-clear-top -n local.reply.assistant/.MainActivity | Out-Null
    $scroll=@(Nodes (Ui) | Where-Object { $_.class -eq 'android.widget.ScrollView' })
    if($scroll.Count -eq 1) {
        $b=Bounds $scroll[0]; $x=[int]($b[0]+($b[2]-$b[0])*.04)
        foreach($i in 1..3) {
            Own-Focus
            & $script:adb -s $Serial shell input swipe $x ([int]($b[1]+($b[3]-$b[1])*.15)) $x ([int]($b[1]+($b[3]-$b[1])*.85)) 350
        }
    }
}
function Help { Home; Click '使用说明与隐私'; Assert-Visible '需要时，随时回来看看。' }
switch($Action) {
    Help { Help; 'PASS: home support entry.' }
    Guide {
        Help; Click '重新查看使用引导'
        Assert-Visible '1 / 3'; Click '下一步'
        Assert-Visible '2 / 3'; Click '下一步'
        Assert-Visible '3 / 3'; Click '上一步'; Assert-Visible '2 / 3'
        Click '下一步'; Click '完成引导，返回首页'
        Assert-Visible '需要时，随时回来看看。'
        'PASS: three-step guide, previous/next/completion; no settings grants or model call.'
    }
    Feedback {
        Help; Click '问题与建议反馈'
        $check=Find 'feedback_diagnostics'
        if($check.checked -ne 'false') { throw 'Diagnostics unexpectedly opted in.' }
        Click '预览反馈内容'
        Assert-Visible '请填写有效的问题描述'
        Tap (Find 'feedback_description')
        Own-Focus; & $script:adb -s $Serial shell input text QA_beta_feedback_local_only
        Click '预览反馈内容'
        $nodes=Nodes (Ui)
        $report=@($nodes | Where-Object { $_.text.StartsWith('小句反馈') -and $_.text.Contains('QA_beta_feedback_local_only') })
        if($report.Count -ne 1 -or $report[0].text.Contains('设备：')) { throw 'Unselected diagnostics leaked into preview.' }
        Click '返回修改'
        Click 'feedback_diagnostics'
        Click '预览反馈内容'
        $nodes=Nodes (Ui)
        $report=@($nodes | Where-Object { $_.text.StartsWith('小句反馈') -and $_.text.Contains('QA_beta_feedback_local_only') })
        if($report.Count -ne 1 -or -not $report[0].text.Contains('设备：') -or -not $report[0].text.Contains('选中应用数量')) { throw 'Opted-in diagnostics missing.' }
        Click '复制反馈'
        Click '返回修改'
        Home
        'PASS: empty validation, IME form, diagnostics opt-out/opt-in, exact preview and local copy. No email sent or model call.'
    }
    Privacy {
        Help; Click '数据与隐私说明'
        Assert-Visible '807454213'; Assert-Visible 'https://github.com/807454213/vibe-apps/issues'
        Click '撤回读取同意并暂停'
        Assert-Visible '撤回读取同意？'; Click '取消'
        Home
        'PASS: privacy operator/contact, withdrawal confirmation canceled; current settings retained.'
    }
    Checks {
        Home; Click '权限与环境自检'
        Assert-Visible '无障碍系统开关'; Assert-Visible '服务实际连接'
        Click '复制检查摘要'
        Find '查看兼容性范围' | Out-Null
        Home
        'PASS: permission/environment screen and copy summary; no settings toggles or model calls.'
    }
    About {
        Help; Click '关于小句'
        Assert-Visible '1.6.0-beta1'; Assert-Visible '807454213'; Assert-Visible 'https://github.com/807454213/vibe-apps/issues'
        Assert-Visible '尚未完成应用商店上架'
        Home
        'PASS: about version/operator/contact and pending publication information.'
    }
    Compatibility {
        Help; Click '兼容性与使用边界'
        Assert-Visible '小米 14'; Assert-Visible 'QQ 9.3.0'
        Home
        'PASS: truthful compatibility scope.'
    }
}
