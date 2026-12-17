#requires -Version 5.1
param([int]$BridgePid)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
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

function Get-NoticeSource($notice) {
    $appId = [string]$notice.AppInfo.AppUserModelId
    if ([string]::IsNullOrWhiteSpace($appId)) { $appId = 'unknown' }
    if ($appId -like 'Microsoft.YourPhone_*') { return }
    $name = [string]$notice.AppInfo.DisplayInfo.DisplayName
    if ([string]::IsNullOrWhiteSpace($name)) { $name = $appId }
    return @{appId=$appId; appName=$name}
}
$seen = @{}
$announced = @{}
foreach ($n in Get-CurrentNotices) {
    $seen[[string]$n.Id] = $true
    $source = Get-NoticeSource $n
    if ($source -and -not $announced.ContainsKey($source.appId)) {
        $announced[$source.appId] = $true
        [Console]::WriteLine((@{type='source'; appId=$source.appId; appName=$source.appName} | ConvertTo-Json -Compress))
    }
}
[Console]::WriteLine('READY')
while (Get-Process -Id $BridgePid -ErrorAction SilentlyContinue) {
    $current = @{}
    foreach ($n in Get-CurrentNotices) {
        $id = [string]$n.Id
        $current[$id] = $true
        if ($seen.ContainsKey($id)) { continue }
        # Exclude Phone Link mirrors to prevent reflection back to the same phone.
        $source = Get-NoticeSource $n
        if (-not $source) { continue }
        $binding = $n.Notification.Visual.GetBinding('ToastGeneric')
        if (-not $binding) { continue }
        $lines = @($binding.GetTextElements() | ForEach-Object { $_.Text })
        if (-not $lines.Count -or [string]::IsNullOrWhiteSpace($lines[0])) { continue }
        $title = [string]$lines[0]
        $body = ($lines | Select-Object -Skip 1) -join ' '
        $record = @{appId=$source.appId; appName=$source.appName; key=[Guid]::NewGuid().ToString('N'); title=$title.Substring(0,[Math]::Min(160,$title.Length)); body=$body.Substring(0,[Math]::Min(1000,$body.Length))}
        [Console]::WriteLine(($record | ConvertTo-Json -Compress))
    }
    $seen = $current
    Start-Sleep -Milliseconds 700
}
