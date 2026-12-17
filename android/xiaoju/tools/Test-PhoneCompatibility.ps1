param([Parameter(Mandatory=$true)][string]$Serial, [ValidateSet('Inspect','OpenPreview','ConfirmWithoutKey','AdjustCrop','Close','DragBubble','CheckHidden','SyntheticCopies')][string]$Action='Inspect', [string]$AppPackage='com.tencent.mm')
$ErrorActionPreference='Stop'
$replyAdb=Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
function Get-Probe {
    $requestedAt=[DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    & $replyAdb -s $Serial shell am broadcast -a 'local.reply.assistant.DIAGNOSE' -n 'local.reply.assistant/.ProbeReceiver' | Out-Null
    $report=((& $replyAdb -s $Serial exec-out run-as local.reply.assistant cat cache/bridge-diagnostic.json)-join '') | ConvertFrom-Json
    if (-not $report.serviceConnected -or $report.probeError) { throw 'Diagnostic service unavailable' }
    if (-not $report.createdAtMillis -or [Math]::Abs($report.createdAtMillis-$requestedAt) -gt 15000) { throw 'Diagnostic report is stale; check Xiaomi background restrictions' }
    return $report
}
function Assert-WeChat($report) {
    if (-not @($report.windows | Where-Object { $_.type -eq 1 -and $_.focused -and $_.package -eq $AppPackage }).Count) { throw 'Selected chat app is not focused; no input' }
    $focus=(& $replyAdb -s $Serial shell dumpsys activity activities | Select-String 'topResumedActivity').Line
    if ($focus -notmatch ([regex]::Escape($AppPackage) + '/')) { throw 'Foreground changed; no input' }
}
function Tap-Overlay([string]$label) {
    $report=Get-Probe
    $nodes=@($report.overlay | Where-Object { $_.label -eq $label -and $_.clickable })
    if ($nodes.Count -ne 1) { throw 'Overlay target unavailable' }
    $b=$nodes[0].bounds
    if ($label -match '^候选[123]$') {
        $viewport=@($report.overlay | Where-Object { $_.class -eq 'ScrollView' })[0].bounds
        $b=@([Math]::Max($b[0],$viewport[0]),[Math]::Max($b[1],$viewport[1]),[Math]::Min($b[2],$viewport[2]),[Math]::Min($b[3],$viewport[3]))
    }
    if ($b[2] -le $b[0] -or $b[3] -le $b[1]) { throw 'Overlay has not completed layout' }
    Assert-WeChat $report
    & $replyAdb -s $Serial shell input tap ([int](($b[0]+$b[2])/2)) ([int](($b[1]+$b[3])/2))
}
switch ($Action) {
    'SyntheticCopies' {
        foreach ($label in @('候选1','候选2','候选3')) {
            $report=Get-Probe; Assert-WeChat $report
            & $replyAdb -s $Serial shell am broadcast -a 'local.reply.assistant.DIAGNOSE' -n 'local.reply.assistant/.ProbeReceiver' --ez syntheticReplies true | Out-Null
            $created=((& $replyAdb -s $Serial exec-out run-as local.reply.assistant cat cache/bridge-diagnostic.json)-join '') | ConvertFrom-Json
            if (-not $created.syntheticReplies) { throw 'Synthetic test not permitted or unavailable; no model request made' }
            Start-Sleep -Milliseconds 250
            Tap-Overlay $label
            $after=Get-Probe
            if (-not @($after.overlay | Where-Object { $_.class -eq 'BubbleView' }).Count) { throw 'Copy callback did not finish and close the panel' }
            'PASS: '+$label+' 模拟候选完成复制回调并关闭面板（无网络）'
        }
    }
    'OpenPreview' {
        if ((Get-Probe).skipCropConfirmation) { throw 'Crop confirmation is skipped; refusing to invoke the model during a local preview test' }
        Tap-Overlay '小句，点击获取接话建议，拖动可调整位置'
        foreach ($attempt in 1..6) {
            Start-Sleep -Milliseconds 150
            $report=Get-Probe
            $view=@($report.overlay | Where-Object { $_.class -eq 'ScreenshotSelectionView' -and $_.bounds[2] -gt $_.bounds[0] })
            if ($view.Count -eq 1) { 'PASS: 聊天窗口截图进入本机预览'; return }
        }
        throw 'Preview did not complete layout'
    }
    'ConfirmWithoutKey' {
        $report=Get-Probe
        if (-not @($report.overlay | Where-Object { $_.label -eq '模型设置' }).Count) { throw 'Cannot establish missing configuration; do not invoke a model' }
        Tap-Overlay '确认选区并生成'
        $report=Get-Probe
        if (-not @($report.overlay | Where-Object { $_.class -eq 'ScreenshotSelectionView' }).Count) { throw 'Expected local preview to remain' }
        'PASS: 未配置模型时确认仍停留在本机预览'
    }
    'AdjustCrop' {
        foreach ($edge in @(@('选区上边界',.25),@('选区下边界',.75))) {
            $report=Get-Probe
            $node=@($report.overlay | Where-Object { $_.class -eq 'SeekBar' -and $_.label -eq $edge[0] })
            if ($node.Count -ne 1) { throw 'Crop slider unavailable' }
            $b=$node[0].bounds; $before=$node[0].progress
            if ($b[2] -le $b[0]) { throw 'Slider has not completed layout' }
            Assert-WeChat $report
            $x=[int]($b[0]+($b[2]-$b[0])*$edge[1]); $y=[int](($b[1]+$b[3])/2)
            & $replyAdb -s $Serial shell input tap $x $y
            $after=Get-Probe
            $changed=@($after.overlay | Where-Object { $_.class -eq 'SeekBar' -and $_.label -eq $edge[0] })
            if ($changed.Count -ne 1 -or $changed[0].progress -eq $before) { throw 'Selection did not change' }
            'PASS: '+$edge[0]+' 可调整，进度='+$changed[0].progress
        }
        foreach ($attempt in 1..2) {
            $report=Get-Probe
            $node=@($report.overlay | Where-Object { $_.class -eq 'ScreenshotSelectionView' })
            if ($node.Count -ne 1) { throw 'Screenshot preview unavailable' }
            $b=$node[0].bounds; Assert-WeChat $report
            & $replyAdb -s $Serial shell input tap ([int](($b[0]+$b[2])/2)) ([int](($b[1]+$b[3])/2))
        }
        $report=Get-Probe
        if (-not @($report.overlay | Where-Object { $_.class -eq 'ScreenshotSelectionView' }).Count) { throw 'Zooming lost preview' }
        'PASS: 预览放大及还原后页面正常'
    }
    'Close' {
        Tap-Overlay '关闭推荐并取消请求'
        $report=Get-Probe
        if (@($report.overlay | Where-Object { $_.class -eq 'ScreenshotSelectionView' }).Count) { throw 'Preview still visible after close' }
        'PASS: 关闭后释放选区界面'
    }
    'DragBubble' {
        $report=Get-Probe
        $node=@($report.overlay | Where-Object { $_.class -eq 'BubbleView' })
        if ($node.Count -ne 1) { throw 'Bubble unavailable' }
        $b=$node[0].bounds; Assert-WeChat $report
        & $replyAdb -s $Serial shell input swipe ([int](($b[0]+$b[2])/2)) ([int](($b[1]+$b[3])/2)) 110 1100 500
        $after=Get-Probe
        $bubble=@($after.overlay | Where-Object { $_.class -eq 'BubbleView' })
        if ($bubble.Count -ne 1 -or $bubble[0].bounds[0] -gt 100) { throw 'Bubble did not dock to left edge' }
        'PASS: 悬浮按钮拖动后停靠左边缘'
    }
    'CheckHidden' {
        $report=Get-Probe
        if (@($report.overlay).Count) { throw 'Overlay still visible outside WeChat' }
        'PASS: 离开微信后浮层关闭'
    }
    'Inspect' {
        $report=Get-Probe
        $report.overlay | Where-Object { $_.label -or $_.class -eq 'ScreenshotSelectionView' } | ConvertTo-Json -Depth 4
    }
}
