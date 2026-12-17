$ErrorActionPreference='Stop'
$replyRoot=(Resolve-Path -LiteralPath (Split-Path $PSScriptRoot -Parent)).Path
$replyScript=Join-Path $replyRoot 'service\service.py'
$replyProcesses=@(Get-CimInstance Win32_Process -Filter "Name='python.exe'" | Where-Object {
    $_.CommandLine -and $_.CommandLine.Contains($replyScript) -and $_.CommandLine -match '\bserve\b'
})
foreach($replyProcess in $replyProcesses) {
    $replyCurrent=Get-CimInstance Win32_Process -Filter ('ProcessId='+$replyProcess.ProcessId)
    if($replyCurrent.CommandLine -and $replyCurrent.CommandLine.Contains($replyScript) -and $replyCurrent.CommandLine -match '\bserve\b') {
        Stop-Process -Id $replyCurrent.ProcessId
    }
}
Write-Output ('Stopped '+$replyProcesses.Count+' local service process(es) from this source directory.')
