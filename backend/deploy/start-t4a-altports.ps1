$ErrorActionPreference = 'Stop'
$java = '$JAVA_HOME\bin\java.exe'
$svc = Split-Path -Parent $PSScriptRoot
$logDir = Join-Path $svc '.run-logs'

# 8081/8082 are held by net_updater32 (Services session). 8181/8182 are also blocked for
# wildcard bind because that process keeps CLOSE_WAIT sockets on 10.250.47.152:8181/8182.
# Binding to loopback only (:8181) avoids the wildcard conflict; the gateway talks to
# 127.0.0.1, so loopback-only is enough for local integration.
$authTarget = Join-Path $svc 'auth-service\target'
$authArgs = @('-Xmx384m', '-jar', 'auth-service-1.0.0.jar', '--spring.profiles.active=h2selfcheck', '--server.port=8181', '--server.address=127.0.0.1')
Start-Process -FilePath $java -ArgumentList $authArgs -WorkingDirectory $authTarget -WindowStyle Hidden -RedirectStandardOutput (Join-Path $logDir 'auth-alt.log') -RedirectStandardError (Join-Path $logDir 'auth-alt.log.err')
Write-Output 'LAUNCH auth-service 127.0.0.1:8181'

$userTarget = Join-Path $svc 'user-service\target'
$userArgs = @('-Xmx384m', '-jar', 'user-service-1.0.0.jar', '--spring.profiles.active=h2selfcheck', '--server.port=8182', '--server.address=127.0.0.1')
Start-Process -FilePath $java -ArgumentList $userArgs -WorkingDirectory $userTarget -WindowStyle Hidden -RedirectStandardOutput (Join-Path $logDir 'user-alt.log') -RedirectStandardError (Join-Path $logDir 'user-alt.log.err')
Write-Output 'LAUNCH user-service 127.0.0.1:8182'
