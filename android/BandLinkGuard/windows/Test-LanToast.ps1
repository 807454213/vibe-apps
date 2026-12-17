    $SourceAppId = 'BandLinkGuard.UsbTest'
    $registration = "HKCU:\Software\Classes\AppUserModelId\$SourceAppId"
    $null = New-Item -Path $registration -Force
    $null = New-ItemProperty -Path $registration -Name DisplayName -PropertyType String -Value '手环电脑通知测试' -Force
$started=[DateTimeOffset]::Now
    $testTitle = '腕讯无线测试 ' + $started.ToString('HH:mm:ss')
    $doc = [Windows.Data.Xml.Dom.XmlDocument,Windows.Data.Xml.Dom.XmlDocument,ContentType=WindowsRuntime]::new()
    $doc.LoadXml("<toast><visual><binding template='ToastGeneric'><text>$testTitle</text><text>来自电脑，通过 Wi-Fi 送达。</text></binding></visual></toast>")
    $toast = [Windows.UI.Notifications.ToastNotification,Windows.UI.Notifications,ContentType=WindowsRuntime]::new($doc)
    $toast.Tag = [Guid]::NewGuid().ToString('N').Substring(0,16)
    $notifier = [Windows.UI.Notifications.ToastNotificationManager,Windows.UI.Notifications,ContentType=WindowsRuntime]::CreateToastNotifier($SourceAppId)
    $setting = $notifier.Setting
    if ($null -ne $setting -and $setting -ne 'Enabled') { throw "Windows 通知被禁用：$setting" }
    $notifier.Show($toast)
    Write-Host 'Windows test toast posted.'