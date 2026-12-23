function Get-JavaVersionText {
    $ErrorActionPreference = 'Continue'
    if (Get-Command java -ErrorAction SilentlyContinue) { & java -version 2>&1 | Out-String }
}

if ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    $env:Path = "$env:JAVA_HOME\bin;$env:Path"
}
if ((Get-JavaVersionText) -notmatch 'version "21\.') {
    $jdk = Get-ChildItem -LiteralPath (Join-Path $env:USERPROFILE '.jdks') -Directory -Filter 'jdk-21*' -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $jdk) { throw 'Install Java 21 and set JAVA_HOME before running Chunkkeel.' }
    $env:JAVA_HOME = $jdk.FullName
    $env:Path = "$env:JAVA_HOME\bin;$env:Path"
}
if ((Get-JavaVersionText) -notmatch 'version "21\.') { throw 'Java 21 could not be selected.' }
