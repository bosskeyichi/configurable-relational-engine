$ErrorActionPreference = 'Stop'
$java = '$JAVA_HOME\bin\java.exe'
$svc = Split-Path -Parent $PSScriptRoot
$log = Join-Path $svc '.run-logs'
New-Item -ItemType Directory -Force -Path $log | Out-Null

$items = @(
  @{ name='auth-service';    jar='auth-service-1.0.0.jar';    heap='-Xmx384m'; extra=@('--spring.profiles.active=h2selfcheck') },
  @{ name='user-service';    jar='user-service-1.0.0.jar';    heap='-Xmx384m'; extra=@('--spring.profiles.active=h2selfcheck') },
  @{ name='graph-service';   jar='graph-service.jar';         heap='-Xmx512m'; extra=@('--graph.store=memory') },
  @{ name='api-gateway';     jar='api-gateway-1.0.0.jar';     heap='-Xmx320m'; extra=@('--spring.profiles.active=local','--spring.config.import=') }
)

foreach ($i in $items) {
  $wd = Join-Path (Join-Path $svc $i.name) 'target'
  $jp = Join-Path $wd $i.jar
  if (-not (Test-Path $jp)) { Write-Output ('SKIP ' + $i.name + ' no jar'); continue }
  $running = Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -and $_.CommandLine.Contains($i.jar) }
  if ($running) { Write-Output ('ALIVE ' + $i.name); continue }
  $args = @($i.heap, '-jar', $i.jar) + $i.extra
  Start-Process -FilePath $java -ArgumentList $args -WorkingDirectory $wd -WindowStyle Hidden -RedirectStandardOutput (Join-Path $log ($i.name + '.log')) -RedirectStandardError (Join-Path $log ($i.name + '.log.err')) | Out-Null
  Write-Output ('LAUNCH ' + $i.name)
}
