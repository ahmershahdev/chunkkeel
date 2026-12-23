param([switch]$Smoke)

$ErrorActionPreference = 'Stop'
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    . (Join-Path $PSScriptRoot 'use-java21.ps1')
    & .\mvnw.cmd -q test-compile dependency:build-classpath '-Dmdep.outputFile=target/benchmark-classpath.txt' '-DincludeScope=test'
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    $dependencies = (Get-Content -Raw target/benchmark-classpath.txt).Trim()
    $classpath = "target/test-classes;target/classes;$dependencies"
    $options = @('-rf','json','-rff','target/benchmark-results.json','-jvmArgs','-Xms64m -Xmx256m')
    if ($Smoke) { $options += @('-wi','1','-i','2','-f','1','-w','500ms','-r','500ms','-p','size=1000') }
    & java -cp $classpath org.openjdk.jmh.Main '.*EngineBenchmark.*' @options
    exit $LASTEXITCODE
} finally { Pop-Location }
