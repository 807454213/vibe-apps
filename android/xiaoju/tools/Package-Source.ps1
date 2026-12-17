param([Parameter(Mandatory=$true)][string]$ArchivePath)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression
$sourceRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$target = [IO.Path]::GetFullPath($ArchivePath)
if ($target.StartsWith($sourceRoot + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) { throw 'Archive must be outside the source tree' }
$excluded = '(^|/)(build|\.gradle|\.kotlin|\.idea|\.git|__pycache__|\.venv|\.data|secrets|backups)/|(^|/)(local\.properties|[^/]*\.env|credentials\.json|signing\.properties)$|\.(jks|keystore|p12|pfx|pem|key|pyc|db|sqlite|sqlite3|log)(-wal|-shm)?$'
$files = @(Get-ChildItem -LiteralPath $sourceRoot -Recurse -File -Force | Where-Object {
    $relative = $_.FullName.Substring($sourceRoot.Length + 1).Replace('\','/')
    $relative -notmatch $excluded -and ($_.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0
})
$stream = [IO.File]::Open($target, [IO.FileMode]::CreateNew)
try {
    $zip = [IO.Compression.ZipArchive]::new($stream,[IO.Compression.ZipArchiveMode]::Create,$true)
    try {
        foreach ($file in $files) {
            $relative = $file.FullName.Substring($sourceRoot.Length + 1).Replace('\','/')
            $entry = $zip.CreateEntry('ReplyAssistant/' + $relative,[IO.Compression.CompressionLevel]::Optimal)
            $entryStream = $entry.Open()
            $inputStream = [IO.File]::OpenRead($file.FullName)
            try { $inputStream.CopyTo($entryStream) } finally { $inputStream.Dispose(); $entryStream.Dispose() }
        }
    } finally { $zip.Dispose() }
} finally { $stream.Dispose() }
$checkStream = [IO.File]::OpenRead($target)
try {
    $checkZip = [IO.Compression.ZipArchive]::new($checkStream,[IO.Compression.ZipArchiveMode]::Read)
    try {
        $names = @($checkZip.Entries.FullName)
        if ($names -match $excluded) { throw 'Unexpected private/build content in archive' }
        foreach ($required in @('gradle/wrapper/gradle-wrapper.jar','VALIDATION.md','service/prompt-contract.json','service/production.py','service/payments.py','service/refunds.py','service/settlements.py','service/trade_bills.py','service/bill_jobs.py','service/billing_ops.py','deploy/xiaoju-bills.timer','deploy/README.md','deploy/DEVICE-VERIFICATION.md','tools/verify_device_flow.py','app/src/androidTest/java/local/reply/assistant/DeviceVerificationRunner.kt','app/src/deviceQa/res/values/strings.xml')) {
            if ($names -notcontains ('ReplyAssistant/' + $required)) { throw ('Missing ' + $required) }
        }
        Write-Output ('Source archive verified: ' + $names.Count + ' files')
    } finally { $checkZip.Dispose() }
} finally { $checkStream.Dispose() }
Get-FileHash -LiteralPath $target -Algorithm SHA256
