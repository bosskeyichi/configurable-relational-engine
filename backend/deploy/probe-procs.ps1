$ErrorActionPreference='SilentlyContinue'
Get-CimInstance Win32_Process -Filter "Name='java.exe'" | ForEach-Object {
  $c = $_.CommandLine
  if ($c.Length -gt 110) { $c = $c.Substring(0,110) }
  "$($_.ProcessId) :: $c"
}
"--- listening 8081/8082 ---"
netstat -ano | Select-String ':808[12]' | Select-String 'LISTEN'
