$ErrorActionPreference="Stop"
$java = "$JAVA_HOME\bin\java.exe"
$svc = Split-Path -Parent $PSScriptRoot
$aiLog = "$env:TEMP\ai.log"
$rtLog = "$env:TEMP\rt.log"
$aiArgs = ' -jar ai-service\target\ai-service.jar --server.port=8086'
$rtArgs = ' -jar realtime-service\target\realtime-service.jar --server.port=8085 --spring.profiles.active=dev'
# WMI 创建：父进程是 WmiPrvSE，脱离本 shell 进程树，不会被会话清理回收
$r1 = ([wmiclass]"Win32_Process").Create("cmd.exe /c cd /d $svc && `"$java`"$aiArgs > `"$aiLog`" 2>&1")
$r2 = ([wmiclass]"Win32_Process").Create("cmd.exe /c cd /d $svc && `"$java`"$rtArgs > `"$rtLog`" 2>&1")
"ai ret=$($r1.ReturnValue) pid=$($r1.ProcessId)"
"rt ret=$($r2.ReturnValue) pid=$($r2.ProcessId)"