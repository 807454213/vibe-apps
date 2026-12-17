#requires -Version 5.1
[CmdletBinding(DefaultParameterSetName='Test')]
param(
    [Parameter(Mandatory, ParameterSetName='Test')][switch]$Test,
    [Parameter(Mandatory, ParameterSetName='App')][string]$SourceAppId,
    [Parameter(Mandatory)][string]$AdbPath,
    [ValidateRange(5,3600)][int]$WaitSeconds = 45
)
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSEdition -ne 'Desktop') { throw '请使用 Windows PowerShell 5.1 运行。' }
if ((& $AdbPath -d get-state 2>$null) -ne 'device') { throw '请用 USB 连接一台已授权的 Android 手机。' }
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$listener = [Windows.UI.Notifications.Management.UserNotificationListener,Windows.UI.Notifications,ContentType=WindowsRuntime]::Current
if ($listener.GetAccessStatus() -ne 'Allowed') { throw 'Windows 尚未允许此进程读取通知。' }
$kind = [Windows.UI.Notifications.NotificationKinds,Windows.UI.Notifications,ContentType=WindowsRuntime]::Toast
$itemType = [Windows.UI.Notifications.UserNotification,Windows.UI.Notifications,ContentType=WindowsRuntime]
$listType = [System.Collections.Generic.IReadOnlyList`1].MakeGenericType($itemType)
$asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.IsGenericMethod -and $_.GetGenericArguments().Count -eq 1 -and
    $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
} | Select-Object -First 1
$readTask = $asTask.MakeGenericMethod($listType)
function Get-CurrentNotices {
    $task = $readTask.Invoke($null, @($listener.GetNotificationsAsync($kind)))
    if (-not $task.Wait(5000)) { throw 'Windows 通知读取超时。' }
    foreach ($notice in $task.Result) { $notice }
}
if ($Test) {
    $SourceAppId = 'BandLinkGuard.UsbTest'
    $registration = "HKCU:\Software\Classes\AppUserModelId\$SourceAppId"
    $null = New-Item -Path $registration -Force
    $null = New-ItemProperty -Path $registration -Name DisplayName -PropertyType String -Value '手环电脑通知测试' -Force
}
$seen = [Collections.Generic.HashSet[uint32]]::new()
foreach ($notice in Get-CurrentNotices) { [void]$seen.Add($notice.Id) }
$started = [DateTimeOffset]::Now
if ($Test) {
    $testTitle = '电脑通知测试 ' + $started.ToString('HH:mm:ss')
    $doc = [Windows.Data.Xml.Dom.XmlDocument,Windows.Data.Xml.Dom.XmlDocument,ContentType=WindowsRuntime]::new()
    $doc.LoadXml("<toast><visual><binding template='ToastGeneric'><text>$testTitle</text><text>这条提醒来自 Windows 通知中心。</text></binding></visual></toast>")
    $toast = [Windows.UI.Notifications.ToastNotification,Windows.UI.Notifications,ContentType=WindowsRuntime]::new($doc)
    $toast.Tag = [Guid]::NewGuid().ToString('N').Substring(0,16)
    $notifier = [Windows.UI.Notifications.ToastNotificationManager,Windows.UI.Notifications,ContentType=WindowsRuntime]::CreateToastNotifier($SourceAppId)
    $setting = $notifier.Setting
    if ($null -ne $setting -and $setting -ne 'Enabled') { throw "Windows 通知被禁用：$setting" }
    $notifier.Show($toast)
    Write-Host 'Windows test toast posted.'
}
while ([DateTimeOffset]::Now -lt $started.AddSeconds($WaitSeconds)) {
    foreach ($notice in Get-CurrentNotices) {
        if ($seen.Contains($notice.Id) -or $notice.CreationTime -lt $started.AddSeconds(-1)) { continue }
        if ($notice.AppInfo.AppUserModelId -ne $SourceAppId) { continue }
        $binding = $notice.Notification.Visual.GetBinding('ToastGeneric')
        if (-not $binding) { continue }
        $lines = @($binding.GetTextElements() | ForEach-Object { $_.Text })
        if (-not $lines.Count -or [string]::IsNullOrWhiteSpace($lines[0])) { continue }
        if ($Test -and $lines[0] -cne $testTitle) { continue }
        $title = [string]$lines[0]
        $body = ($lines | Select-Object -Skip 1) -join ' '
        $source = @{appId=$SourceAppId; appName=[string]$notice.AppInfo.DisplayInfo.DisplayName}
        $meta = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(($source | ConvertTo-Json -Compress)))
        $query = "am broadcast --user current -a cn.bandlink.guard.PC_POLICY -n cn.bandlink.guard/.PcNoticeReceiver --es payload $meta"
        $policy = ($query | & $AdbPath -d shell -T sh) -join ' '
        if ($policy -notmatch 'result=-1, data="(full|title|off)"') { throw '无法读取手机的应用规则，请更新腕讯。' }
        if ($Matches[1] -eq 'off') { Write-Host 'Skipped by phone policy.'; return }
        if ($Matches[1] -eq 'title') { $body = '' }
        $message = @{
            appId = $SourceAppId
            appName = [string]$notice.AppInfo.DisplayInfo.DisplayName
            key = [Guid]::NewGuid().ToString('N')
            title = $title.Substring(0, [Math]::Min(160,$title.Length))
            body = $body.Substring(0, [Math]::Min(1000,$body.Length))
        } | ConvertTo-Json -Compress
        $encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($message))
        # Only generated Base64 enters the remote shell command. No notification text in stdout.
        $command = "am broadcast --user current -a cn.bandlink.guard.PC_NOTICE -n cn.bandlink.guard/.PcNoticeReceiver --es payload $encoded"
        $reply = $command | & $AdbPath -d shell -T sh
        if ($LASTEXITCODE -ne 0 -or ($reply -join ' ') -notmatch 'result=-1\b') {
            throw '手机未确认提交通知。请检查 USB、应用版本和电脑通知渠道。'
        }
        Write-Host 'Windows notification observed; Android notification posted.'
        return
    }
    Start-Sleep -Milliseconds 500
}
throw '等待符合条件的新 Windows 通知超时。'
