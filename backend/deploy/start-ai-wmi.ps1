$ErrorActionPreference="Stop"
$java = "$JAVA_HOME\bin\java.exe"
$svc = Split-Path -Parent $PSScriptRoot
$log = "$env:TEMP\ai.log"
$line = "cmd.exe /c cd /d $svc && `"$java`" -jar ai-service\target\ai-service.jar --server.port=8086 > `"$log`" 2>&1"
$line
$r = ([wmiclass]"Win32_Process").Create($line)
"ret=$($r.ReturnValue) pid=$($r.ProcessId)"