param([switch]$Push)

$ErrorActionPreference = 'Stop'
function Invoke-WikiGit {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    $ErrorActionPreference = 'Continue'
    & git @Arguments
    $script:wikiGitExit = $LASTEXITCODE
}

$repoRoot = (Resolve-Path (Split-Path -Parent $PSScriptRoot)).Path
$repoInfo = gh repo view (git -C $repoRoot remote get-url origin) --json nameWithOwner,defaultBranchRef | ConvertFrom-Json
if ($LASTEXITCODE -ne 0 -or -not $repoInfo.nameWithOwner) {
    throw 'Could not resolve the GitHub repository.'
}
$repoName = $repoInfo.nameWithOwner
$branch = $repoInfo.defaultBranchRef.name
$wikiUrl = "https://github.com/$repoName.wiki.git"
$wikiClone = Join-Path ([IO.Path]::GetTempPath()) ("wiki-" + [guid]::NewGuid().ToString('N'))
Invoke-WikiGit clone --quiet $wikiUrl $wikiClone
if ($wikiGitExit -ne 0) {
    throw "Initialize the wiki Home page at https://github.com/$repoName/wiki before cloning."
}

$mapping = [ordered]@{
    'docs/wiki/Home.md' = 'Home.md'
    'docs/wiki/_Sidebar.md' = '_Sidebar.md'
    'docs/ROADMAP.md' = 'Roadmap.md'
    'docs/ARCHITECTURE.md' = 'Architecture.md'
    'docs/ALGORITHMS.md' = 'Algorithms.md'
    'docs/API.md' = 'API.md'
    'docs/DESIGN.md' = 'Design.md'
    'docs/SECURITY-ENGINEERING.md' = 'Security.md'
    'docs/QUALITY.md' = 'Quality.md'
    'docs/MILESTONE-ACCEPTANCE.md' = 'Milestone-Acceptance.md'
}
$rootPrefix = $repoRoot + [IO.Path]::DirectorySeparatorChar
foreach ($source in $mapping.Keys) {
    $sourcePath = Join-Path $repoRoot $source
    $content = [IO.File]::ReadAllText($sourcePath)
    $content = [regex]::Replace($content, '(!?)\[([^\]\r\n]+)\]\(([^)\s]+)\)', {
        param($match)
        $target = $match.Groups[3].Value
        if ($target -match '^(?:[a-zA-Z][a-zA-Z0-9+.-]*:|#|/)' -or $target -match '^\[\[') {
            return $match.Value
        }
        $parts = $target -split '#', 2
        $absolute = [IO.Path]::GetFullPath((Join-Path (Split-Path -Parent $sourcePath) $parts[0]))
        if (-not $absolute.StartsWith($rootPrefix, [StringComparison]::OrdinalIgnoreCase)) {
            throw "Wiki link escapes the repository: $target"
        }
        if (-not (Test-Path -LiteralPath $absolute)) {
            throw "Wiki link target does not exist: $target (in $source)"
        }
        $relative = $absolute.Substring($rootPrefix.Length).Replace('\', '/')
        $anchor = if ($parts.Count -eq 2) { '#' + $parts[1] } else { '' }
        if ($mapping.Contains($relative)) {
            $page = [IO.Path]::GetFileNameWithoutExtension($mapping[$relative])
            $url = "https://github.com/$repoName/wiki/$page$anchor"
        } elseif ($match.Groups[1].Value -eq '!') {
            $url = "https://raw.githubusercontent.com/$repoName/$branch/$relative$anchor"
        } elseif (Test-Path -LiteralPath $absolute -PathType Container) {
            $url = "https://github.com/$repoName/tree/$branch/$relative$anchor"
        } else {
            $url = "https://github.com/$repoName/blob/$branch/$relative$anchor"
        }
        return '{0}[{1}]({2})' -f $match.Groups[1].Value, $match.Groups[2].Value, $url
    })
    [IO.File]::WriteAllText((Join-Path $wikiClone $mapping[$source]), $content, [Text.UTF8Encoding]::new($false))
}

Invoke-WikiGit -C $wikiClone status --short
if ($wikiGitExit -ne 0) { throw 'Could not inspect wiki status.' }
if (-not $Push) {
    Write-Output "Preview prepared at $wikiClone. Run with -Push after reviewing the approved source."
    return
}
$wikiPages = @($mapping.Values)
Invoke-WikiGit -C $wikiClone add -- @wikiPages
if ($wikiGitExit -ne 0) { throw 'Wiki staging failed.' }

Invoke-WikiGit -C $wikiClone diff --cached --check
if ($wikiGitExit -ne 0) { throw 'Wiki diff contains whitespace errors.' }
Invoke-WikiGit -C $wikiClone diff --cached --quiet
if ($wikiGitExit -eq 0) {
    Write-Output "Wiki is already current: https://github.com/$repoName/wiki"
    return
}
if ($wikiGitExit -ne 1) { throw 'Could not inspect wiki changes.' }
Invoke-WikiGit -C $wikiClone commit -m 'docs: synchronize engineering and milestone guides'
if ($wikiGitExit -ne 0) { throw 'Wiki commit failed.' }
Invoke-WikiGit -C $wikiClone push --quiet
if ($wikiGitExit -ne 0) { throw 'Wiki push failed.' }
Write-Output "Published https://github.com/$repoName/wiki"
