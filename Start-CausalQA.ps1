param([int]$Port=18780,[string]$Store="causalqa-runs")
$ErrorActionPreference='Stop'
$jar=Join-Path $PSScriptRoot 'causalqa.jar'
if(!(Test-Path -LiteralPath $jar -PathType Leaf)){$jar=Join-Path $PSScriptRoot 'build/causalqa.jar'}
if(!(Test-Path -LiteralPath $jar -PathType Leaf)){throw 'Build first with python scripts/build.py'}
$java=if($env:JAVA_HOME){Join-Path $env:JAVA_HOME 'bin/java.exe'}else{'java'}
& $java -jar $jar serve --port $Port --store $Store
exit $LASTEXITCODE
