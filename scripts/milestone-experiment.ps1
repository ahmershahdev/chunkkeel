$ErrorActionPreference = 'Stop'
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    . (Join-Path $PSScriptRoot 'use-java21.ps1')
    $scratch = Join-Path (Get-Location) '.local/milestone-experiment'
    New-Item -ItemType Directory -Force -Path $scratch | Out-Null
    & .\mvnw.cmd -q test-compile dependency:build-classpath '-Dmdep.outputFile=target/benchmark-classpath.txt' '-DincludeScope=test'
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    $dependencies = (Get-Content -Raw target/benchmark-classpath.txt).Trim()
    $classpath = "target/test-classes;target/classes;$dependencies"
    & java -Xms64m -Xmx256m -cp $classpath dev.ahmershah.chunkkeel.engine.MilestoneExperiment $scratch
    exit $LASTEXITCODE
} finally { Pop-Location }
