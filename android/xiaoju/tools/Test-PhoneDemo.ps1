param([Parameter(Mandatory=$true)][string]$Serial)
$ErrorActionPreference = 'Stop'
$replyAdb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$replySerial = $Serial
function Assert-DemoForeground {
    $focus = (& $replyAdb -s $replySerial shell dumpsys activity activities | Select-String 'topResumedActivity').Line
    if ($focus -notmatch 'local\.reply\.assistant/\.DemoActivity') { throw '演示页不在前台，停止输入。' }
}
function Get-DemoTree {
    Assert-DemoForeground
    $raw = (& $replyAdb -s $replySerial exec-out uiautomator dump /dev/tty) -join "`n"
    $match = [regex]::Match($raw, '<\?xml[\s\S]*</hierarchy>')
    if (-not $match.Success) { throw '未取得 UI 树。' }
    [xml]$tree = $match.Value
    Assert-DemoForeground
    if (-not @($tree.SelectNodes('//node') | Where-Object { $_.package -eq 'local.reply.assistant' }).Count) { throw 'UI 不属于小句。' }
    return ,$tree
}
function Tap-Demo([string]$label) {
    $tree = Get-DemoTree
    $nodes = @($tree.SelectNodes('//node') | Where-Object {
        $_.package -eq 'local.reply.assistant' -and $_.clickable -eq 'true' -and
        ($_.text -eq $label -or ([string]$_.'content-desc').StartsWith($label + '，'))
    })
    if ($nodes.Count -ne 1) { throw "控件不是唯一可见目标：$label" }
    $bounds = [regex]::Match($nodes[0].bounds, '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$')
    if (-not $bounds.Success) { throw '控件边界无效。' }
    $x = [int](([int]$bounds.Groups[1].Value + [int]$bounds.Groups[3].Value) / 2)
    $y = [int](([int]$bounds.Groups[2].Value + [int]$bounds.Groups[4].Value) / 2)
    Assert-DemoForeground
    & $replyAdb -s $replySerial shell input tap $x $y
    if ($LASTEXITCODE -ne 0) { throw '点击失败。' }
}
function Assert-Draft([string]$expected, [string]$check) {
    $tree = Get-DemoTree
    $inputs = @($tree.SelectNodes('//node') | Where-Object { $_.package -eq 'local.reply.assistant' -and $_.class -eq 'android.widget.EditText' })
    if ($inputs.Count -ne 1 -or $inputs[0].text -ne $expected) { throw "草稿核对失败：$check" }
    Write-Output "PASS: $check"
}
function Assert-Confirmation {
    $tree = Get-DemoTree
    $title = @($tree.SelectNodes('//node') | Where-Object { $_.package -eq 'local.reply.assistant' -and $_.text -eq '替换现有草稿？' })
    if ($title.Count -ne 1) { throw '未显示替换草稿确认。' }
    Write-Output 'PASS: 已有草稿时先确认'
}
Tap-Demo '放慢节奏'
Assert-Draft '那就找个安静的地方散散步，别安排太满。' '放慢节奏填入'
Tap-Demo '聊聊去处'
Assert-Confirmation
Tap-Demo '保留草稿'
Assert-Draft '那就找个安静的地方散散步，别安排太满。' '保留草稿不改写'
Tap-Demo '聊聊去处'
Assert-Confirmation
Tap-Demo '替换草稿'
Assert-Draft '想放空一下的话，公园或者河边都挺合适，你更想去哪种？' '确认后替换为聊聊去处'
Tap-Demo '周末放空'
Assert-Confirmation
Tap-Demo '替换草稿'
Assert-Draft '这周末的任务就定为：给自己充充电，行程别太努力。' '周末放空填入'
