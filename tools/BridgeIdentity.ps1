#requires -Version 7.4
using namespace System.Security.Cryptography
using namespace System.Security.Cryptography.X509Certificates

function New-BridgeIdentity([string]$Address) {
    function New-Secret {
        [Convert]::ToBase64String([RandomNumberGenerator]::GetBytes(32)).TrimEnd('=').Replace('+', '-').Replace('/', '_')
    }
    $key = [ECDsa]::Create([ECCurve+NamedCurves]::nistP256)
    $cert = $null
    try {
        $req = [CertificateRequest]::new('CN=YUNO QUOTA', $key, [HashAlgorithmName]::SHA256)
        $san = [SubjectAlternativeNameBuilder]::new()
        $san.AddIpAddress([ipaddress]::Parse($Address))
        $req.CertificateExtensions.Add($san.Build())
        $req.CertificateExtensions.Add([X509BasicConstraintsExtension]::new($false, $false, 0, $true))
        $req.CertificateExtensions.Add([X509KeyUsageExtension]::new([X509KeyUsageFlags]::DigitalSignature, $true))
        $now = [DateTimeOffset]::UtcNow
        $cert = $req.CreateSelfSigned($now.AddMinutes(-5), $now.AddDays(365))
        return @{
            address = $Address
            cert = [Convert]::ToBase64String($cert.RawData)
            key = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes($key.ExportPkcs8PrivateKeyPem()))
            reader = New-Secret
            feed = New-Secret
            expires = $now.AddDays(365).ToUnixTimeSeconds()
        }
    } finally {
        if ($cert) { $cert.Dispose() }
        $key.Dispose()
    }
}

function Get-BridgePairing($Config) {
    'YQ1|https://{0}:8767|{1}|{2}' -f $Config.address, $Config.cert, $Config.reader
}
