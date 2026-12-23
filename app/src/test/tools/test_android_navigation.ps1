param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [Parameter(Mandatory)][string[]]$Steps
)
$ErrorActionPreference = 'Stop'
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$root = Resolve-Path (Join-Path $PSScriptRoot '../../../..')
if ((& $adb -s $Serial shell getprop ro.kernel.qemu).Trim() -ne '1') {
    throw 'Only an emulator may run these tests.'
}
function Get-Tree {
    $raw = (& $adb -s $Serial exec-out uiautomator dump /dev/tty) -join ''
    if ($raw.IndexOf('</hierarchy>') -lt 0) { throw 'No UI hierarchy available.' }
    return [xml]$raw.Substring(0, $raw.IndexOf('</hierarchy>') + 12)
}
function Get-Ui {
    $tree = Get-Tree
    $auth = $null -ne $tree.SelectSingleNode('//node[@text="OpenAI 设备授权"]')
    $tree.SelectNodes('//node') | Where-Object {
        ($_.package -eq 'io.yuno.quota' -or $_.package -match '^com\.(android|google\.android)\.documentsui$') -and
        ($_.text -or $_.'content-desc') -and $_.password -ne 'true' -and
        (!$auth -or $_.text -in @('OpenAI 设备授权','打开官方授权页','取消授权'))
    }
}
foreach ($step in $Steps) {
    if ($step -eq 'launch') {
        & $adb -s $Serial shell am start -W -n io.yuno.quota/.Launcher
        if ($LASTEXITCODE) { throw 'Cannot start app.' }
    } elseif ($step -eq 'dark' -or $step -eq 'light') {
        $night = if ($step -eq 'dark') { 'yes' } else { 'no' }
        & $adb -s $Serial shell cmd uimode night $night
        if ($LASTEXITCODE) { throw 'Cannot switch emulator night mode.' }
        Start-Sleep -Milliseconds 700
    } elseif ($step -eq 'back') {
        & $adb -s $Serial shell input keyevent KEYCODE_BACK
    } elseif ($step -eq 'scroll') {
        $panel = (Get-Tree).SelectSingleNode('//node[@package="io.yuno.quota" and @scrollable="true"]')
        if (!$panel -or $panel.bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
            throw 'No scrollable app panel.'
        }
        $x = [int](([int]$Matches[1] + [int]$Matches[3]) / 2)
        $start = [int](([int]$Matches[2] + 4 * [int]$Matches[4]) / 5)
        $end = [int]((4 * [int]$Matches[2] + [int]$Matches[4]) / 5)
        & $adb -s $Serial shell input swipe $x $start $x $end 370
    } elseif ($step -match '^secure-field:(.+)$') {
        $label = $Matches[1]
        $boxes = (Get-Tree).SelectNodes('//node[@package="io.yuno.quota" and @class="android.widget.EditText"]')
        # Compose can expose the accessible label as a child of the protected EditText.
        $box = $boxes | Where-Object {
            $_.'content-desc' -ceq $label -or $_.SelectNodes('./node/@content-desc').Value -ccontains $label
        } | Select-Object -First 1
        if (!$box -or $box.password -ne 'true' -or $box.enabled -ne 'true') { throw "Missing protected field: $label" }
        if ($box.bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw 'Invalid field bounds.' }
        $width = [int]$Matches[3] - [int]$Matches[1]
        $height = [int]$Matches[4] - [int]$Matches[2]
        $density = (& $adb -s $Serial shell wm density | Select-Object -Last 1) -replace '\D', ''
        $dp = [int]$density / 160
        if ($width -lt 140 * $dp -or $height -lt 48 * $dp) { throw "Field clipped: $label ($width x $height)" }
        Write-Output "Protected $label ($width x $height)"
    } elseif ($step -eq 'list') {
        Get-Ui | ForEach-Object { "$($_.text)$($_.'content-desc') $($_.bounds)" }
    } elseif ($step -eq 'check:no-update-download') {
        $labels = @(Get-Ui | ForEach-Object { $_.text })
        if ($labels -notcontains '已是最新版本') { throw 'Expected the up-to-date state.' }
        if ($labels -match '^(下载当前版本|下载更新|安装 v)') { throw 'Download shown without a newer release.' }
        Write-Output 'Verified: latest version, no download or install action'
    } elseif ($step -match '^shot:([a-z-]+)$') {
        $name = $Matches[1]
        $path = Join-Path $root "docs\screenshots\$name.png"
        if ((Get-Tree).SelectSingleNode('//node[@password="true" or @text="OpenAI 设备授权"]')) { throw 'Cannot capture a credential form.' }
        $ui = @(Get-Ui)
        if (!$ui.Count -or $ui[0].package -ne 'io.yuno.quota') { throw 'App not visible.' }
        & $adb -s $Serial exec-out screencap -p > $path
        Write-Output "Captured $name"
    } else {
        $assert = $step.StartsWith('check:')
        $target = $step -replace '^check:', ''
        $ui = @(Get-Ui)
        $node = $ui | Where-Object { $_.text -ceq $target -or $_.'content-desc' -ceq $target } | Select-Object -First 1
        if (!$node) { throw "Expected control is missing: $target" }
        Write-Output "Found $target"
        if ($assert) { continue }
        if ($node.package -ne 'io.yuno.quota' -and $target -notin @('test_backup_offline.json','Downloads','下载')) {
            throw 'Unexpected file picker action.'
        }
        if ($node.bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw 'Invalid bounds.' }
        $x = [int](([int]$Matches[1] + [int]$Matches[3]) / 2)
        $y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2)
        & $adb -s $Serial shell input tap $x $y
    }
    Start-Sleep -Milliseconds 550
}
