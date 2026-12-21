param(
    [switch]$Push
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$repoName = gh repo view (git -C $repoRoot remote get-url origin) --json nameWithOwner --jq .nameWithOwner
if ($LASTEXITCODE -ne 0 -or -not $repoName) {
    throw 'Could not resolve the GitHub repository.'
}

$wikiUrl = "https://github.com/$repoName.wiki.git"
$wikiClone = Join-Path ([IO.Path]::GetTempPath()) ("wiki-" + [guid]::NewGuid().ToString('N'))
git clone $wikiUrl $wikiClone
if ($LASTEXITCODE -ne 0) {
    throw "Create the initial Home page at https://github.com/$repoName/wiki before cloning the wiki."
}

$mapping = [ordered]@{
    'docs/wiki/Home.md' = 'Home.md'
    'docs/wiki/_Sidebar.md' = '_Sidebar.md'
    'docs/ROADMAP.md' = 'Roadmap.md'
    'docs/ARCHITECTURE.md' = 'Architecture.md'
    'docs/ALGORITHMS.md' = 'Algorithms.md'
    'docs/DESIGN.md' = 'Design.md'
    'docs/SECURITY-ENGINEERING.md' = 'Security.md'
    'docs/QUALITY.md' = 'Quality.md'
}
foreach ($source in $mapping.Keys) {
    Copy-Item -LiteralPath (Join-Path $repoRoot $source) -Destination (Join-Path $wikiClone $mapping[$source])
}
git -C $wikiClone status --short
if (-not $Push) {
    Write-Output "Preview prepared at $wikiClone. Run with -Push to publish."
    return
}

git -C $wikiClone add -- Home.md _Sidebar.md Roadmap.md Architecture.md Algorithms.md Design.md Security.md Quality.md
if ($LASTEXITCODE -ne 0) { throw 'Wiki staging failed.' }

git -C $wikiClone diff --cached --quiet
if ($LASTEXITCODE -eq 0) {
    Write-Output "Wiki is already current: https://github.com/$repoName/wiki"
    return
}
if ($LASTEXITCODE -ne 1) { throw 'Could not inspect wiki changes.' }

git -C $wikiClone commit -m 'docs: publish project engineering guide'
if ($LASTEXITCODE -ne 0) { throw 'Wiki commit failed.' }
git -C $wikiClone push
if ($LASTEXITCODE -ne 0) { throw 'Wiki push failed.' }

Write-Output "Published https://github.com/$repoName/wiki"
