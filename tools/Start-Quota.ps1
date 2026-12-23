#requires -Version 7.4
using namespace System.Security.Cryptography
param(
    [Parameter(ParameterSetName='Listen', Mandatory)][ipaddress]$Address,
    [Parameter(ParameterSetName='Listen')][switch]$CopyPairing,
    [Parameter(ParameterSetName='Listen')][switch]$Renew,
    [Parameter(ParameterSetName='Claude', Mandatory)][switch]$Claude
)
$ErrorActionPreference = 'Stop'
if (!$IsWindows) { throw 'This launcher requires Windows DPAPI.' }
. (Join-Path $PSScriptRoot 'BridgeIdentity.ps1')
$node = (Get-Command node.exe -CommandType Application).Source
$homeDir = Join-Path $env:LOCALAPPDATA 'YunoQuota'
$identity = Join-Path $homeDir 'pairing.dpapi'
$scope = [DataProtectionScope]::CurrentUser
if ((Test-Path -LiteralPath $identity) -and !$Renew) {
    $bytes = [ProtectedData]::Unprotect([IO.File]::ReadAllBytes($identity), $null, $scope)
    $config = [Text.Encoding]::UTF8.GetString($bytes) | ConvertFrom-Json -AsHashtable
    if ($config.expires -le [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()) { throw 'Certificate expired. Use -Renew.' }
    if (!$Claude -and $config.address -ne $Address.ToString()) { throw 'Address changed. Use -Renew to pair again.' }
} elseif ($Claude) {
    throw 'Start the bridge first.'
} else {
    if ($Address.ToString() -notmatch '^(10\.|172\.(1[6-9]|2[0-9]|3[01])\.|192\.168\.|100\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.)') {
        throw 'Use a private IPv4 address.'
    }
    $local = [Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces() |
        ForEach-Object { $_.GetIPProperties().UnicastAddresses } | ForEach-Object { $_.Address.ToString() }
    if ($Address.ToString() -notin $local) {
        throw 'This IP is not assigned to a local interface.'
    }
    $config = New-BridgeIdentity $Address.ToString()
    $bytes = [Text.Encoding]::UTF8.GetBytes(($config | ConvertTo-Json -Compress))
    [void][IO.Directory]::CreateDirectory($homeDir)
    [IO.File]::WriteAllBytes($identity, [ProtectedData]::Protect($bytes, $null, $scope))
}
if ($Claude) {
    $status = [Console]::In.ReadToEnd()
    if (!$status -or $status.Length -gt 1MB) { throw 'Missing or excessive status data.' }
    $config = @{ address = $config.address; cert = $config.cert; feed = $config.feed; status = $status }
} elseif ($CopyPairing) {
    Set-Clipboard -Value (Get-BridgePairing $config)
    Write-Host 'Pairing code copied. Clear clipboard history after pairing.'
}
# Never pass the private key, pairing token or status line as command-line arguments.
$start = [Diagnostics.ProcessStartInfo]::new($node)
$start.ArgumentList.Add((Join-Path $PSScriptRoot 'quota-bridge.mjs'))
$start.RedirectStandardInput = $true
$start.StandardInputEncoding = [Text.UTF8Encoding]::new($false)
$start.UseShellExecute = $false
$process = [Diagnostics.Process]::Start($start)
try {
    $process.StandardInput.Write(($config | ConvertTo-Json -Compress))
    $process.StandardInput.Close()
    $process.WaitForExit()
    if ($process.ExitCode) { throw 'YUNO QUOTA connection failed.' }
} finally {
    if (!$process.HasExited) { $process.Kill($true) }
    $process.Dispose()
}
