<#
  Local launcher (start only). It never stops or kills any java process:
  shared Windows box, other tasks own ai-service/realtime-service/graph-service,
  so a "stop-all" helper here would break them.

  ASCII only: Windows PowerShell 5.1 parses .ps1 as GBK, non-ASCII literals break parsing.

  Usage:
    powershell -NoProfile -ExecutionPolicy Bypass -File backend\deploy\start-local.ps1
    powershell -NoProfile -ExecutionPolicy Bypass -File backend\deploy\start-local.ps1 -Only auth-service,user-service
#>
param([string[]]$Only = @())

$ErrorActionPreference = 'Stop'
$JavaHome = '$JAVA_HOME'
$Java = Join-Path $JavaHome 'bin\java.exe'
$ServicesDir = Split-Path -Parent $PSScriptRoot
$LogDir = Join-Path $ServicesDir '.run-logs'
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

$Services = @(
    [pscustomobject]@{ Name='auth-service'; Jar='auth-service-1.0.0.jar'; Port=8081; Heap='-Xmx384m'; Extra=@('--spring.profiles.active=h2selfcheck') },
    [pscustomobject]@{ Name='user-service'; Jar='user-service-1.0.0.jar'; Port=8082; Heap='-Xmx384m'; Extra=@('--spring.profiles.active=h2selfcheck') },
    [pscustomobject]@{ Name='api-gateway'; Jar='api-gateway-1.0.0.jar'; Port=8080; Heap='-Xmx320m'; Extra=@('--spring.cloud.nacos.discovery.enabled=false','--spring.cloud.nacos.config.enabled=false','--spring.config.import=','--spring.cloud.gateway.discovery.locator.enabled=false') },
    [pscustomobject]@{ Name='ai-service'; Jar='ai-service.jar'; Port=8086; Heap='-Xmx768m'; Extra=@() },
    [pscustomobject]@{ Name='realtime-service'; Jar='realtime-service.jar'; Port=8085; Heap='-Xmx768m'; Extra=@('--spring.profiles.active=dev') }
)

if ($Only.Count -gt 0) { $Services = $Services | Where-Object { $Only -contains $_.Name } }

foreach ($s in $Services) {
    $workDir = Join-Path (Join-Path $ServicesDir $s.Name) 'target'
    if (-not (Test-Path (Join-Path $workDir $s.Jar))) {
        Write-Output ('SKIP ' + $s.Name + ' (no ' + $s.Jar + ')')
        continue
    }
    $already = Get-CimInstance Win32_Process -Filter "Name='java.exe'" |
        Where-Object { $_.CommandLine -and $_.CommandLine.Contains($s.Jar) }
    if ($already) {
        Write-Output ('ALIVE ' + $s.Name + ' pid=' + (($already | ForEach-Object { $_.ProcessId }) -join ','))
        continue
    }
    $out = Join-Path $LogDir ($s.Name + '.log')
    $arguments = @($s.Heap, '-jar', $s.Jar) + $s.Extra
    Start-Process -FilePath $Java -ArgumentList $arguments -WorkingDirectory $workDir -WindowStyle Hidden -RedirectStandardOutput $out -RedirectStandardError ($out + '.err') | Out-Null
    Write-Output ('LAUNCH ' + $s.Name + ' port=' + $s.Port + ' log=' + $out)
}
