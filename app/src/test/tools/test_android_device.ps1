param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [ValidateRange(1, 2)][int]$Runs = 1
)
$ErrorActionPreference = 'Stop'
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$app = Resolve-Path (Join-Path $PSScriptRoot '../../..')
if ((& $adb -s $Serial shell getprop ro.kernel.qemu).Trim() -ne '1') {
    throw 'Use a disposable emulator only.'
}
$debug = Join-Path $app 'build/outputs/apk/debug/app-debug.apk'
$tests = Join-Path $app 'build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'
if (!(Test-Path -LiteralPath $debug) -or !(Test-Path -LiteralPath $tests)) { throw 'Build the test APKs first.' }
& $adb -s $Serial install -r -g $debug
if ($LASTEXITCODE) { throw 'Cannot install debug app.' }
& $adb -s $Serial install -r $tests
if ($LASTEXITCODE) { throw 'Cannot install device tests.' }
foreach ($run in 1..$Runs) {
    $result = (& $adb -s $Serial shell am instrument -w io.yuno.quota.test/io.yuno.quota.QuotaDeviceTests) -join "`n"
    if ($LASTEXITCODE -or $result -notmatch 'PASS: AndroidKeyStore') { throw "Run $run failed: $result" }
    Write-Output $result
}
