#requires -Version 7.4
param(
    [Parameter(Mandatory)][ValidateSet('arm64-v8a','x86_64')][string]$Abi,
    [Parameter(Mandatory)][string]$Destination,
    [switch]$Offline
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$PSNativeCommandUseErrorActionPreference = $true
$tar = if ($IsLinux) { 'bsdtar' } else { 'tar' }
$target = if ($Abi -eq 'arm64-v8a') { 'aarch64' } else { 'x86_64' }
$cache = Join-Path $PSScriptRoot "../.gradle/yuno-runtime/termux-0.179.0/$Abi"
[void][IO.Directory]::CreateDirectory($cache)
[void][IO.Directory]::CreateDirectory($Destination)

# Pinned to the Termux Releases signed main index, 2026-12-23.
$hashes = @{
    aarch64 = @{
        codex = 'e6725d715ba471a4eafddb70ee1e5a79a0c910fe428276200451bf1ed6777a83'
        openssl = '7fc9cc8ce4e8212cabb70d782dbfdebffab1a42a5f9aee15b706be19e51a5368'
    }
    x86_64 = @{
        codex = '99b647935dbfb7553004ebe5a122cd0431b6114c86776897fb53b378bdd91d67'
        openssl = 'df37942cf8c626a925392607e920c1ba4e2afd6ff7a38c9b601bbce30c4e240c'
    }
}
function Get-VerifiedPackage([string]$Name, [string]$Path) {
    $package = Join-Path $cache "$Name.deb"
    if (!(Test-Path -LiteralPath $package -PathType Leaf)) {
        if ($Offline) { throw "Run prepareCodex once online, missing $package" }
        $partial = "$package.partial"
        Invoke-WebRequest -Uri "https://packages.termux.dev/apt/termux-main/pool/main/$Path" `
            -OutFile $partial -TimeoutSec 240
        if ((Get-FileHash -LiteralPath $partial).Hash -ne $hashes[$target][$Name]) { throw "Invalid $Name download" }
        Move-Item -LiteralPath $partial -Destination $package
    }
    if ((Get-FileHash -LiteralPath $package).Hash -ne $hashes[$target][$Name]) { throw "Invalid $Name archive" }
    return $package
}
$codex = Get-VerifiedPackage 'codex' "c/codex/codex_0.179.0_$target.deb"
$openssl = Get-VerifiedPackage 'openssl' "o/openssl/openssl_1:4.1.1_$target.deb"
$prefix = './data/data/com.termux/files/usr'
& $tar -xOf $codex data.tar.xz | & $tar -xOf - "$prefix/bin/codex" > (Join-Path $Destination 'libyuno_codex.so')
foreach ($name in 'crypto','ssl') {
    & $tar -xOf $openssl data.tar.xz | & $tar -xOf - "$prefix/lib/lib$name.so.4" > (Join-Path $Destination "libyuno_$name.so")
}
foreach ($name in 'codex','crypto','ssl') {
    $binary = Join-Path $Destination "libyuno_$name.so"
    $header = Get-Content -LiteralPath $binary -AsByteStream -TotalCount 20
    $machine = if ($target -eq 'aarch64') { 183 } else { 62 }
    if ($header.Count -ne 20 -or $header[18] -ne $machine -or ($header[0..4] -join ',') -ne '127,69,76,70,2') {
        throw "Unexpected native format: $name"
    }
}
