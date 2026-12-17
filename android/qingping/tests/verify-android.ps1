param([Parameter(Mandatory = $true)][string] $Serial)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$sdk = $env:ANDROID_HOME
if (!$sdk) { $sdk = $env:ANDROID_SDK_ROOT }
if (!$sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
$bt = Join-Path $sdk 'build-tools/35.0.0'
$adb = Join-Path $sdk 'platform-tools/adb.exe'
$javac = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/javac.exe' } else { 'javac' }
$jar = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/jar.exe' } else { 'jar' }
$id = [guid]::NewGuid().ToString('N')
$stage = Join-Path $project "build/rules-$id"
$classes = Join-Path $stage 'classes'
[void][IO.Directory]::CreateDirectory($classes)
$remote = "/data/local/tmp/qingping-rules-$id.jar"

$src = Join-Path $project 'app/src/main/java/app/qingping/android'
& $javac --release 8 -encoding UTF-8 -cp "$sdk/platforms/android-35/android.jar" -d $classes "$src/AdRules.java" "$src/AdWindow.java" "$src/SkipImage.java" "$PSScriptRoot/AdRulesCheck.java" "$PSScriptRoot/ZhihuWindowCheck.java" "$PSScriptRoot/ImageCheck.java"
if ($LASTEXITCODE) { throw 'Could not compile the ad detection checks.' }
& $jar --create --file "$stage/classes.jar" -C $classes .
if ($LASTEXITCODE) { throw 'Could not package the compiled checks.' }
& "$bt/d8.bat" --min-api 26 --lib "$sdk/platforms/android-35/android.jar" --output "$stage/test.jar" "$stage/classes.jar"
if ($LASTEXITCODE) { throw 'D8 failed.' }

try {
    & $adb -s $Serial push "$stage/test.jar" $remote
    if ($LASTEXITCODE) { throw 'Could not transfer the checks to the device.' }
    & $adb -s $Serial shell dalvikvm -cp $remote app.qingping.android.AdRulesCheck
    if ($LASTEXITCODE) { throw 'Android runtime regression check failed.' }
    & $adb -s $Serial shell "CLASSPATH=$remote app_process / app.qingping.android.ZhihuWindowCheck"
    if ($LASTEXITCODE) { throw 'Android window scan check failed.' }
    if ([int](& $adb -s $Serial shell getprop ro.build.version.sdk) -ge 34) {
        & $adb -s $Serial shell "CLASSPATH=$remote app_process / app.qingping.android.ImageCheck"
        if ($LASTEXITCODE) { throw 'Android image check failed.' }
    }
} finally {
    & $adb -s $Serial shell rm -f $remote | Out-Null
}
