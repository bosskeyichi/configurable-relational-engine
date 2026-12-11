$free = @()
foreach ($p in @(8181,8182,18081,18082,28081,28082,38081,38082,9001,9002,19081,19082)) {
  try {
    $l = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $p)
    $l.Start(); $l.Stop()
    $free += $p
  } catch { }
}
Write-Output ('FREE: ' + ($free -join ','))
