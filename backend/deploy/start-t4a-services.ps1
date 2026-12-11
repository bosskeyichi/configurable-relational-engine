$ErrorActionPreference = 'Stop'
$java = '$JAVA_HOME\bin\java.exe'
$svc = Split-Path -Parent $PSScriptRoot
$log = Join-Path $svc '.run-logs'
New-Item -ItemType Directory -Force -Path $log | Out-Null
$stamp = Get-Date -Format 'HHmmss'

$items = @(
  @{ name='auth-service'; jar='auth-service-1.0.0.jar'; heap='-Xmx384m'; extra=@('--spring.profiles.active=h2selfcheck') },
  @{ name='user-service'; jar='user-service-1.0.0.jar'; heap='-Xmx384m'; extra=@('--spring.profiles.active=h2selfcheck') }
)
foreach ($i in $items) {
  $wd = Join-Path (Join-Path $svc $i.name) 'target'
  $jp = Join-Path $wd $i.jar
  if (-not (Test-Path $jp)) { Write-Output ('SKIP ' + $i.name); continue }
  $args = @($i.heap, '-jar', $i.jar) + $i.extra
  $out = Join-Path $log ($i.name + '-' + $stamp + '.log')
  Start-Process -FilePath $java -ArgumentList $args -WorkingDirectory $wd -WindowStyle Hidden -RedirectStandardOutput $out -RedirectStandardError ($out + '.err') | Out-Null
  Write-Output ('LAUNCH ' + $i.name + ' log=' + $out)
}
