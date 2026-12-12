[CmdletBinding()]
param(
        [switch]$ForceDocker,
        [string[]]$Tasks = @('verifyMinecraftCompatibility')
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot

function Get-JavaMajorVersion {
    param([string]$JavaExecutable)

    if (-not $JavaExecutable) {
        return 0
    }
    $previousPreference = $ErrorActionPreference
    $ErrorActionPreference = 'SilentlyContinue'
    $versionOutput = (& $JavaExecutable -version 2>&1 | Out-String)
    $ErrorActionPreference = $previousPreference
    if ($versionOutput -match 'version "(?:1\.)?(\d+)') {
        return [int]$Matches[1]
    }
    return 0
}

$javaCommand = Get-Command java -ErrorAction SilentlyContinue
$javaMajor = if ($javaCommand) { Get-JavaMajorVersion $javaCommand.Source } else { 0 }

if (-not $ForceDocker -and $javaMajor -ge 21) {
    $javaHome = Split-Path -Parent (Split-Path -Parent $javaCommand.Source)
    if (Test-Path (Join-Path $javaHome 'bin\javac.exe')) {
        $env:JAVA_HOME = $javaHome
    }
    & (Join-Path $repoRoot 'gradlew.bat') --no-daemon @Tasks
    exit $LASTEXITCODE
}

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw "JDK 21+ was not found and Docker is unavailable. Install JDK 21 or Docker Desktop."
}

$docker = (Get-Command docker).Source
$previousPreference = $ErrorActionPreference
$ErrorActionPreference = 'SilentlyContinue'
& $docker image inspect eclipse-temurin:21-jdk *> $null
$imageInspectExit = $LASTEXITCODE
$ErrorActionPreference = $previousPreference
if ($imageInspectExit -ne 0) {
    Write-Host 'Pulling eclipse-temurin:21-jdk...'
    & $docker pull eclipse-temurin:21-jdk
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
}

$wrapperProperties = Get-Content -Raw (Join-Path $repoRoot 'gradle\wrapper\gradle-wrapper.properties')
$gradleVersionMatch = [regex]::Match($wrapperProperties, 'gradle-([0-9.]+)-bin\.zip')
$gradleDistributionHome = $null
if ($gradleVersionMatch.Success) {
    $distributionRoot = Join-Path $env:USERPROFILE ".gradle\wrapper\dists\gradle-$($gradleVersionMatch.Groups[1].Value)-bin"
    $gradleDistributionHome = Get-ChildItem $distributionRoot -Recurse -Filter gradle -File -ErrorAction SilentlyContinue |
            Where-Object { $_.Directory.Name -eq 'bin' -and $_.Directory.Parent.Name -like 'gradle-*' } |
            Select-Object -First 1 -ExpandProperty Directory |
            ForEach-Object { $_.Parent.FullName }
}

$dockerArguments = @(
        'run', '--rm',
        '--volume', "${repoRoot}:/workspace",
        '--volume', 'stockexchange-gradle-cache:/root/.gradle',
        '--workdir', '/workspace'
)

if ($gradleDistributionHome) {
    $dockerArguments += @(
            '--volume', "${gradleDistributionHome}:/opt/gradle:ro",
            'eclipse-temurin:21-jdk',
            '/opt/gradle/bin/gradle'
    )
} else {
    $dockerArguments += @(
            'eclipse-temurin:21-jdk',
            'bash', '-c',
            'tr -d "\r" < gradlew > /tmp/gradlew && chmod +x /tmp/gradlew && ln -sfn "$PWD/gradle" /tmp/gradle && exec /tmp/gradlew "$@"',
            'bash'
    )
}

$dockerArguments += @(
        '--no-daemon',
        '--continue',
        '--project-cache-dir', '/tmp/stockexchange-project-cache'
) + $Tasks

& $docker @dockerArguments
exit $LASTEXITCODE
