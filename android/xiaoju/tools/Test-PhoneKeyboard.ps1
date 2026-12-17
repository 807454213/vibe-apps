param([Parameter(Mandatory=$true)][string]$Serial,[string]$AppPackage='com.tencent.mm',
 [ValidateSet('Inspect','Demo','DemoClosed','First','Second','Keep','Replace','Clear','Keyboard','Upper','UpdateNotice','KeepSuggestions','LayoutDemo','LongLayoutDemo','OversizedLayoutDemo','ThreeFit','Features','EditPrompt','SetPrompt','ApplyPrompt','CancelPrompt','DismissBubble','ResumeAssistant')][string]$Action='Inspect')
$ErrorActionPreference='Stop'
$replyAdb=Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
function Check-Focus {
 $f=(& $replyAdb -s $Serial shell dumpsys activity activities | Select-String 'topResumedActivity').Line
 if($f -notmatch ([regex]::Escape($AppPackage)+'/')) { throw 'Selected test app not focused; no input' }
}
function Probe([string]$mode='') {
 Check-Focus
 $requested=[DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
 $previous=0
 $cached=(& $replyAdb -s $Serial exec-out run-as local.reply.assistant cat cache/bridge-diagnostic.json 2>$null)-join ''
 if($cached) { try { $previous=($cached | ConvertFrom-Json).createdAtMillis } catch {} }
 $argsList=@('-s',$Serial,'shell','am','broadcast','-a','local.reply.assistant.DIAGNOSE','-n','local.reply.assistant/.ProbeReceiver','--es','targetPackage',$AppPackage)
 if($mode) { $argsList+=@('--ez',$mode,'true') }
 if($mode -eq 'layoutDemo' -and $Action -in @('LongLayoutDemo','OversizedLayoutDemo')) { $argsList+=@('--ez','longReplies','true') }
 if($mode -eq 'layoutDemo' -and $Action -eq 'OversizedLayoutDemo') { $argsList+=@('--ez','oversizedReplies','true') }
 & $replyAdb @argsList | Out-Null
 $deadline=[DateTime]::UtcNow.AddSeconds(7)
 do {
  $r=((& $replyAdb -s $Serial exec-out run-as local.reply.assistant cat cache/bridge-diagnostic.json)-join '') | ConvertFrom-Json
  if($r.createdAtMillis -gt $previous) { break }
  Start-Sleep -Milliseconds 150
 } while([DateTime]::UtcNow -lt $deadline)
 if(-not $r.serviceConnected -or $r.probeError -or $r.createdAtMillis -le $previous -or [Math]::Abs($r.createdAtMillis-$requested) -gt 15000) { throw 'Diagnostic missing or stale' }
 return $r
}
function Tap([string]$label) {
 $r=Probe
 $nodes=@($r.overlay | Where-Object { $_.label -eq $label -and $_.clickable -and $_.visible -ne $false })
 if($nodes.Count -ne 1) { throw 'Own overlay target unavailable' }
 $b=$nodes[0].bounds
 if($label -match '^候选[123]$') {
  $view=@($r.overlay | Where-Object class -eq ScrollView)[0].bounds
  $b=@([Math]::Max($b[0],$view[0]),[Math]::Max($b[1],$view[1]),[Math]::Min($b[2],$view[2]),[Math]::Min($b[3],$view[3]))
 }
 if($b[2] -le $b[0] -or $b[3]-$b[1] -lt 24) { throw 'Own target is clipped; no input' }
 Check-Focus
 & $replyAdb -s $Serial shell input tap ([int](($b[0]+$b[2])/2)) ([int](($b[1]+$b[3])/2))
 'Own overlay control activated: '+$label
}
switch($Action) {
 'Demo' { $r=Probe 'inputDemo'; if(-not $r.inputDemo) { throw 'Input demo requires empty editor or known synthetic draft' }; 'PASS: built-in suggestions shown locally, no model request' }
 'DemoClosed' { $r=Probe 'closedInputDemo'; if(-not $r.closedInputDemo) { throw 'Closed-keyboard demo requires an identified WeChat test chat with keyboard hidden' }; 'PASS: built-in suggestions shown without reading or modifying the closed editor; no model request' }
 'LayoutDemo' { $r=Probe 'layoutDemo'; if(-not $r.layoutDemo) { throw 'Layout demo requires identified WeChat test chat' }; 'PASS: three local samples shown; no draft read/write or model request' }
 'LongLayoutDemo' { $r=Probe 'layoutDemo'; if(-not $r.layoutDemo) { throw 'Layout demo unavailable' }; 'PASS: three 60-character samples shown locally' }
 'OversizedLayoutDemo' { $r=Probe 'layoutDemo'; if(-not $r.layoutDemo) { throw 'Layout demo unavailable' }; 'PASS: three oversized 280-character samples shown locally' }
 'First' { Tap '候选1' }
 'Second' { Tap '候选2' }
 'Keep' { Tap '保留草稿' }
 'KeepSuggestions' { Tap '暂时保留' }
 'EditPrompt' { Tap '调整方向' }
 'ApplyPrompt' { Tap '应用调整' }
 'CancelPrompt' { Tap '取消调整' }
 'SetPrompt' { $r=Probe 'setPromptDemo'; if(-not $r.promptDemoSet) { throw 'Own editor unavailable or contains non-test text; unchanged' }; 'PASS: synthetic background entered only in assistant editor' }
 'ResumeAssistant' { $r=Probe 'resumeAssistantDemo'; if(-not $r.assistantResumed) { throw 'Cannot restore prior enabled state' }; 'PASS: prior enabled state restored through the app refresh path' }
 'UpdateNotice' { $r=Probe 'contentChangeDemo'; if(-not $r.contentChangeDemo) { throw 'Update notice demo unavailable' }; 'PASS: local content update notice requested without a model call' }
 'Replace' { Tap '替换草稿' }
 'Clear' { $r=Probe 'clearTestDraft'; if(-not $r.testDraftCleared) { throw 'Test cleanup refused or failed' }; 'PASS: only the known synthetic draft cleared' }
 'Keyboard' {
  $r=Probe
  $ime=@($r.windows | Where-Object type -eq 2)
  if($ime.Count -ne 1) { throw 'Keyboard no longer visible' }
  $top=[int]([regex]::Match($ime[0].bounds,'\[\d+,(\d+)\]').Groups[1].Value)
  $panel=@($r.overlay | Where-Object class -eq LinearLayout | Select-Object -First 1)
  if($panel.Count -ne 1 -or $panel[0].bounds[3] -gt $top) { throw 'Panel overlaps keyboard or no panel visible' }
  [pscustomobject]@{keyboardTop=$top;panelBottom=$panel[0].bounds[3];editorStarted=$r.editor.started} | ConvertTo-Json -Compress
 }
 'Upper' {
  $r=Probe
  $app=@($r.windows | Where-Object { $_.type -eq 1 -and $_.focused -and $_.package -eq $AppPackage })
  if($app.Count -ne 1) { throw 'App window missing' }
  $coords=@([regex]::Matches($app[0].bounds,'\d+') | ForEach-Object { [int]$_.Value })
  $root=@($r.overlay | Where-Object class -eq LinearLayout | Select-Object -First 1)
  if($root.Count -ne 1 -or $root[0].bounds[3] -gt ($coords[1]+$coords[3])/2) { throw 'Panel is not in upper half' }
  [pscustomobject]@{panelTop=$root[0].bounds[1];panelBottom=$root[0].bounds[3];midpoint=($coords[1]+$coords[3])/2;candidates=@($r.overlay | Where-Object { $_.label -match '^候选[123]$' }).Count;notice=@($r.overlay | Where-Object { $_.label -eq '暂时保留' -and $_.visible }).Count -gt 0;transition=$r.transitionState;identityUncertain=$r.identityUncertain} | ConvertTo-Json -Compress
 }
 'ThreeFit' {
  $r=Probe
  $viewport=@($r.overlay | Where-Object class -eq ScrollView | Select-Object -First 1)
  $cards=@($r.overlay | Where-Object { $_.label -match '^候选[123]$' })
  $bodies=@($r.overlay | Where-Object role -eq replyBody)
  if($viewport.Count -ne 1 -or $cards.Count -ne 3 -or $bodies.Count -ne 3) { throw 'Three-card layout missing' }
  $v=$viewport[0].bounds
  foreach($card in $cards) {
   $b=$card.bounds
   if($b[0] -lt $v[0] -or $b[1] -lt $v[1] -or $b[2] -gt $v[2] -or $b[3] -gt $v[3] -or $b[3] -le $b[1]) { throw 'A candidate is clipped by the outer viewport' }
  }
  $scrolling=@($bodies | Where-Object { $_.contentHeight -gt $_.bounds[3]-$_.bounds[1] }).Count
  [pscustomobject]@{cards=3;allCardsVisible=$true;allWordsVisible=($scrolling -eq 0);innerScrollingCards=$scrolling;cardBounds=@($cards | ForEach-Object { ,$_.bounds });viewport=$v} | ConvertTo-Json -Depth 4 -Compress
 }
 'Features' {
  $r=Probe
  [pscustomobject]@{createdAtMillis=$r.createdAtMillis;enabled=$r.assistantEnabled;chatKind=$r.chatKind;editing=$r.promptEditing;matchesSyntheticBackground=$r.promptMatchesDemo;refinementLength=$r.refinementLength;keyboard=@($r.windows | Where-Object type -eq 2).Count -gt 0;labels=@($r.overlay | Where-Object { $_.label -and $_.visible -ne $false } | ForEach-Object label)} | ConvertTo-Json -Depth 4
 }
 'DismissBubble' {
  $r=Probe
  $bubbles=@($r.overlay | Where-Object class -eq BubbleView)
  if(-not $r.assistantEnabled -or $bubbles.Count -ne 1) { throw 'Enabled bubble required; no drag' }
  $b=$bubbles[0].bounds; $x=[int](($b[0]+$b[2])/2); $y=[int](($b[1]+$b[3])/2)
  $pressed=$false
  try {
   Check-Focus
   & $replyAdb -s $Serial shell input motionevent DOWN $x $y
   $pressed=$true
   $x+=if($x -lt 600) { 120 } else { -120 }
   & $replyAdb -s $Serial shell input motionevent MOVE $x $y
   $drag=Probe
   $targets=@($drag.overlay | Where-Object { $_.label -eq '拖到这里关闭悬浮球' -and $_.bounds[2] -gt $_.bounds[0] })
   if($targets.Count -ne 1) { throw 'Visible dismiss target missing; canceling drag' }
   $d=$targets[0].bounds; $x=[int](($d[0]+$d[2])/2); $y=[int](($d[1]+$d[3])/2)
   Check-Focus
   & $replyAdb -s $Serial shell input motionevent MOVE $x $y
   & $replyAdb -s $Serial shell input motionevent UP $x $y
   $pressed=$false
   $after=Probe
   if($after.assistantEnabled -or @($after.overlay).Count -ne 0) { throw 'Drag close did not pause and remove overlays' }
   'PASS: dragged into the observed close area, assistant paused and all overlays removed'
  } finally {
   if($pressed) { & $replyAdb -s $Serial shell input motionevent CANCEL $x $y }
  }
 }
 'Inspect' {
  $r=Probe 'checkInput'
  [pscustomobject]@{createdAtMillis=$r.createdAtMillis;fillStage=$r.fillStage;editor=$r.editor;input=$r.inputState;readState=$r.inputReadState;labels=@($r.overlay | Where-Object { $_.label -and $_.visible -ne $false } | ForEach-Object label);keyboardVisible=@($r.windows | Where-Object type -eq 2).Count -gt 0} | ConvertTo-Json -Depth 4
 }
}
