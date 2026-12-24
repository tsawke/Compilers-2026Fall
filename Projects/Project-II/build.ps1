param(
    [ValidateSet('build', 'run', 'test', 'handin')]
    [string]$Task = 'handin'
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

function Invoke-Checked {
    param([string]$Executable, [string[]]$Arguments)
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Executable exited with code $LASTEXITCODE."
    }
}

Push-Location $PSScriptRoot
try {
    $javaExecutable = (Get-Command java.exe -ErrorAction Stop).Source
    $javaSettings = & $javaExecutable -XshowSettings:properties -version 2>&1
    $jdkDirectory = $null
    foreach ($setting in $javaSettings) {
        if ($setting.ToString() -match '^\s*java\.home\s*=\s*(.+)$') {
            $jdkDirectory = $Matches[1].Trim()
            break
        }
    }
    if (-not $jdkDirectory) {
        throw 'Unable to locate the active Java development kit.'
    }
    $compilerExecutable = Join-Path $jdkDirectory 'bin/javac.exe'
    $jarExecutable = Join-Path $jdkDirectory 'bin/jar.exe'
    $antlrJar = Join-Path $PSScriptRoot 'libs/antlr-4.13.2-complete.jar'
    foreach ($dependency in @($compilerExecutable, $jarExecutable, $antlrJar)) {
        if (-not (Test-Path -LiteralPath $dependency)) {
            throw "Required dependency is missing: $dependency"
        }
    }

    $generatedDirectory = 'src/main/java/generated'
    $classDirectory = 'bin/classes'
    New-Item -ItemType Directory -Path $generatedDirectory, $classDirectory, 'target' -Force | Out-Null
    Invoke-Checked $javaExecutable @(
        '-Xms16m', '-Xmx256m', '-XX:MaxMetaspaceSize=128m', '-XX:+UseSerialGC',
        '-jar', $antlrJar, '-visitor', '-no-listener', '-package', 'generated',
        '-o', $generatedDirectory, 'Splc.g4'
    )
    $javaSources = @(Get-ChildItem -LiteralPath 'src/main/java' -Recurse -Filter '*.java' |
        ForEach-Object FullName)
    Invoke-Checked $compilerExecutable (@(
        '-J-Xms16m', '-J-Xmx256m', '-J-XX:MaxMetaspaceSize=128m', '-J-XX:+UseSerialGC',
        '-encoding', 'UTF-8', '-cp', $antlrJar, '-d', $classDirectory
    ) + $javaSources)
    Invoke-Checked $jarExecutable @(
        '--create', '--file', 'target/project2.jar', '--main-class', 'Main',
        '-C', $classDirectory, '.'
    )

    if ($Task -eq 'run') {
        Invoke-Checked $javaExecutable @(
            '-Xms16m', '-Xmx128m', '-XX:MaxMetaspaceSize=128m',
            '-cp', "target/project2.jar$([IO.Path]::PathSeparator)$antlrJar", 'Main'
        )
    }
    if ($Task -in @('test', 'handin')) {
        $pythonExecutable = (Get-Command python.exe -ErrorAction Stop).Source
        Invoke-Checked $pythonExecutable @('-X', 'utf8', 'work/test_project.py')
    }
    if ($Task -eq 'handin') {
        Invoke-Checked $jarExecutable @(
            '--create', '--file', 'target/project2.zip', '--no-manifest',
            '-C', '.', 'Splc.g4',
            '-C', 'src/main/java', 'ConstExprVisitor.java',
            '-C', 'src/main/java/framework/project2', 'Project2ErrorStrategy.java'
        )
        Invoke-Checked $pythonExecutable @('-X', 'utf8', 'work/test_project.py', '--verify-archive')
        Write-Output 'Submission ready: target/project2.zip'
    }
}
finally {
    Pop-Location
}
