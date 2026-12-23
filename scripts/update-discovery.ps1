$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    $readme = Get-Content README.md -Raw -Encoding UTF8
    $readme = $readme -replace '(?ms)\A<p align="center">.*?</p>\s*<h1 align="center">Chunkkeel</h1>\s*<p align="center">.*?</p>\s*', "## Project overview`n`n"
    $readme = $readme -replace '(?ms)^## Interface screenshots.*?(?=^## Engineering documentation)', ''
    $readme = $readme -replace '(?m)^!\[[^\]]*\]\(src/main/resources/static/assets/social\.png\)\r?\n', ''
    $quality = (Get-Content docs/QUALITY.md -Raw -Encoding UTF8) -split '## Continuous tests'
    $sections = @(
        '# Chunkkeel complete reference'
        '> Source and public engineering documentation: https://github.com/ahmershahdev/chunkkeel. The local application has the configured canonical domain https://chunkkeel.ahmershah.dev.'
        $readme
        (Get-Content docs/ARCHITECTURE.md -Raw -Encoding UTF8)
        (Get-Content docs/API.md -Raw -Encoding UTF8)
        ((Get-Content docs/ALGORITHMS.md -Raw -Encoding UTF8) -split 'The core of the project')[0]
        ((Get-Content docs/SECURITY-ENGINEERING.md -Raw -Encoding UTF8) -split '## Trust boundaries and engineering controls')[0]
        $quality[0]
        (Get-Content docs/MILESTONE-ACCEPTANCE.md -Raw -Encoding UTF8)
    )
    $content = $sections -join "`n`n"
    $content = $content -replace '(?m)^!\[[^\]]*\]\([^)]+\)\r?\n', ''
    $content = $content -replace '\]\((docs/[^)]+)\)', '](https://github.com/ahmershahdev/chunkkeel/blob/main/$1)'
    $content = $content -replace '\]\((README\.md|CONTRIBUTING\.md|SECURITY\.md|CODE_OF_CONDUCT\.md|LICENSE|llms\.txt|llms-full\.txt)\)', '](https://github.com/ahmershahdev/chunkkeel/blob/main/$1)'
    $content = $content -replace '\]\((ROADMAP\.md|QUALITY\.md|MILESTONE-ACCEPTANCE\.md|ARCHITECTURE\.md(?:#[^)]+)?|ALGORITHMS\.md|SECURITY-ENGINEERING\.md(?:#[^)]+)?|DESIGN\.md|API\.md|verification/[^)]+|benchmarks/[^)]+)\)', '](https://github.com/ahmershahdev/chunkkeel/blob/main/docs/$1)'
    $content = $content -replace '\]\(\.\./README\.md(#[^)]+)?\)', '](https://github.com/ahmershahdev/chunkkeel/blob/main/README.md$1)'
    [System.IO.File]::WriteAllText((Join-Path $root 'llms-full.txt'), ($content.TrimEnd() + "`n"), [System.Text.UTF8Encoding]::new($false))
} finally { Pop-Location }
