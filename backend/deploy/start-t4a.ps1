<#
  T4a only: auth-service (8081), user-service (8082), api-gateway (8080).
  Least-privilege variant of start-local.ps1 - it only knows about these three jars,
  so it can never stop or start services owned by other tasks (ai/realtime/graph/data).

  ASCII only: Windows PowerShell 5.1 reads .ps1 as GBK, non-ASCII literals fail to parse.

  Usage:
    powershell -NoProfile -ExecutionPolicy Bypass -File backend\deploy\start-t4a.ps1
    powershell -NoProfile -ExecutionPolicy Bypass -File backend\deploy\start-t4a.ps1 -Stop
    powershell -NoProfile -ExecutionPolicy Bypass -File backend\deploy\start-t4a.ps1 -NoWait
#>
param(
    [switch]$Stop,
    [switch]$NoWait,
    [switch]$NoStop
)

$ErrorActionPreference = 'Stop'
$JavaHome = '$JAVA_HOME'
$Java = Join-Path $JavaHome 'bin\java.exe'
$ServicesDir = Split-Path -Parent $PSScriptRoot
$LogDir = Join-Path $ServicesDir '.run-logs'
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

$Targets = @(
    [pscustomobject]@{ Name='auth-service'; Jar='auth-service-1.0.0.jar'; Port=8081; Heap='-Xmx384m'; Extra=@('--spring.profiles.active=h2selfcheck') },
    [pscustomobject]@{ Name='user-service'; Jar='user-service-1.0.0.jar'; Port=8082; Heap='-Xmx384m'; Extra=@('--spring.profiles.active=h2selfcheck') },
    [pscustomobject]@{ Name='api-gateway'; Jar='api-gateway-1.0.0.jar'; Port=8080; Heap='-Xmx320m'; Extra=@('--spring.cloud.nacos.discovery.enabled=false','--spring.cloud.nacos.config.enabled=false','--spring.config.import=','--spring.cloud.gateway.discovery.locator.enabled=false') }
)

function Stop-T4a {
    foreach ($t in $Targets) {
        Get-CimInstance Win32_Process -Filter "Name='java.exe'" |
            Where-Object { $_.CommandLine -and $_.CommandLine.Contains($t.Jar) } |
            ForEach-Object {
                Write-Output ('STOP ' + $t.Name + ' pid=' + $_.ProcessId)
                Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue
            }
    }
}

if ($Stop) { Stop-T4a; exit 0 }

# Stop-T4a matches exactly these three jar names; it can never touch ai-service.jar
# or realtime-service.jar owned by other tasks. -NoStop skips it entirely (used when
# another task's services must stay up and ours are known to be stale).
if (-not $NoStop) { Stop-T4a; Start-Sleep -Seconds 2 }

foreach ($t in $Targets) {
    $workDir = Join-Path (Join-Path $ServicesDir $t.Name) 'target'
    if (-not (Test-Path (Join-Path $workDir $t.Jar))) {
        Write-Output ('SKIP ' + $t.Name + ' (no ' + $t.Jar + ', run: mvn.cmd -f backend/pom-backend.xml clean install)')
        continue
    }
    $out = Join-Path $LogDir ($t.Name + '.log')
    $arguments = @($t.Heap, '-jar', $t.Jar) + $t.Extra
    Start-Process -FilePath $Java -ArgumentList $arguments -WorkingDirectory $workDir -WindowStyle Hidden -RedirectStandardOutput $out -RedirectStandardError ($out + '.err') | Out-Null
    Write-Output ('LAUNCH ' + $t.Name + ' port=' + $t.Port + ' log=' + $out)
}

if ($NoWait) { exit 0 }

$deadline = (Get-Date).AddSeconds(150)
foreach ($t in $Targets) {
    $up = $false
    while ((Get-Date) -lt $deadline -and -not $up) {
        Start-Sleep -Seconds 3
        try {
            $r = Invoke-WebRequest -Uri ('http://127.0.0.1:' + $t.Port + '/actuator/health') -UseBasicParsing -TimeoutSec 3
            Write-Output ('READY ' + $t.Name + ' http=' + $r.StatusCode)
            $up = $true
        } catch {
            $code = 0
            if ($_.Exception.Response) { $code = [int]$_.Exception.Response.StatusCode }
            if ($code -eq 503) { Write-Output ('READY ' + $t.Name + ' http=503 (component DOWN is expected without MySQL/Redis)'); $up = $true }
        }
    }
    if (-not $up) { Write-Output ('NOT-READY ' + $t.Name + ' see ' + (Join-Path $LogDir ($t.Name + '.log'))) }
}

Write-Output ''
Write-Output 'next: bash backend/scripts/verify-e2e.sh'