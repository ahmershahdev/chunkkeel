param([ValidateRange(1024,65535)][int]$Port = 8080)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
Push-Location $project
try {
    if (-not $env:CHUNKKEEL_ADMIN_PASSWORD) {
        $local = Join-Path $project '.local'
        New-Item -ItemType Directory -Force -Path $local | Out-Null
        $credentialPath = Join-Path $local 'operator.credential.xml'
        if (Test-Path -LiteralPath $credentialPath) {
            $credential = Import-Clixml -LiteralPath $credentialPath
        } else {
            $random = [Security.Cryptography.RandomNumberGenerator]::Create()
            try {
                $bytes = New-Object byte[] 32
                $random.GetBytes($bytes)
                $password = ConvertTo-SecureString ([Convert]::ToBase64String($bytes)) -AsPlainText -Force
                $credential = [PSCredential]::new('operator', $password)
                $credential | Export-Clixml -LiteralPath $credentialPath
            } finally { $random.Dispose() }
        }
        $env:CHUNKKEEL_ADMIN_PASSWORD = $credential.GetNetworkCredential().Password
        Write-Host "Operator credential stored in $credentialPath (Windows user-encrypted)."
    }
    $env:CHUNKKEEL_PORT = $Port.ToString()
    $env:CHUNKKEEL_BIND = '127.0.0.1'
    $env:CHUNKKEEL_SECURE_COOKIES = 'false'
    . (Join-Path $PSScriptRoot 'use-java21.ps1')
    Write-Host "Chunkkeel console: http://127.0.0.1:$Port/console"
    & .\mvnw.cmd spring-boot:run
    exit $LASTEXITCODE
} finally { Pop-Location }
