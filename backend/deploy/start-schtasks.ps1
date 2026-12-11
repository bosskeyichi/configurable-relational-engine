$ErrorActionPreference="Continue"
$java = '$JAVA_HOME\bin\java.exe'
$svc = Split-Path -Parent $PSScriptRoot
$ai = "cmd.exe /c cd /d $svc && \"$java\" -jar ai-service\\target\\ai-service.jar --server.port=8086 >> %TEMP%\\ai.log 2>&1"
$rt = "cmd.exe /c cd /d $svc && \"$java\" -jar realtime-service\\target\\realtime-service.jar --server.port=8085 --spring.profiles.active=dev >> %TEMP%\\rt.log 2>&1"
# schtasks 由 Task Scheduler 服务托管进程，父进程独立于任何 shell/job，避免 ^C 被连带终止
$a = Join-Path $env:TEMP "t4d-ai.cmd"
$b = Join-Path $env:TEMP "t4d-rt.cmd"
Set-Content -Path $a -Value $ai -Encoding OEM
Set-Content -Path $b -Value $rt -Encoding OEM
schtasks /delete /tn "CampusT4dAI" /f 2>$null | Out-Null
schtasks /delete /tn "CampusT4dRT" /f 2>$null | Out-Null
schtasks /create /tn "CampusT4dAI" /tr $a /sc once /st 00:00 /f | Out-Null
schtasks /create /tn "CampusT4dRT" /tr $b /sc once /st 00:00 /f | Out-Null
schtasks /run /tn "CampusT4dAI" | Out-Null
schtasks /run /tn "CampusT4dRT" | Out-Null
"scheduled"