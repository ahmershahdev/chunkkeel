$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    $readme = Get-Content README.md -Raw -Encoding UTF8
    $readme = $readme -replace '(?ms)^## Interface screenshots.*?(?=^## Engineering documentation)', ''
    $readme = $readme -replace '(?m)^!\[[^\]]*\]\(src/main/resources/static/assets/social\.png\)\r?\n', ''
    $sections = @(
        '# Chunkkeel complete reference'
        '> Canonical public documentation: https://chunkkeel.ahmershah.dev/docs'
        $readme
        (Get-Content docs/ARCHITECTURE.md -Raw -Encoding UTF8)
        (Get-Content docs/API.md -Raw -Encoding UTF8)
        ((Get-Content docs/ALGORITHMS.md -Raw -Encoding UTF8) -split 'The core of the project')[0]
        ((Get-Content docs/SECURITY-ENGINEERING.md -Raw -Encoding UTF8) -split '## Trust boundaries and engineering controls')[0]
    )
    $content = $sections -join "`n`n"
    $content = $content -replace '\]\((docs/[^)]+)\)', '](https://github.com/ahmershahdev/chunkkeel/blob/main/$1)'
    $content = $content -replace '\]\((README\.md|CONTRIBUTING\.md|SECURITY\.md|CODE_OF_CONDUCT\.md|LICENSE)\)', '](https://github.com/ahmershahdev/chunkkeel/blob/main/$1)'
    $content = $content -replace '\]\((ROADMAP\.md|QUALITY\.md)\)', '](https://github.com/ahmershahdev/chunkkeel/blob/main/docs/$1)'
    [System.IO.File]::WriteAllText((Join-Path $root 'llms-full.txt'), ($content.TrimEnd() + "`n"), [System.Text.UTF8Encoding]::new($false))
} finally { Pop-Location }
