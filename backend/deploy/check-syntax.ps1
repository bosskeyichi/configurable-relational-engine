$files = @('start-local.ps1','start-t4a.ps1')
foreach ($f in $files) {
    $path = Join-Path $PSScriptRoot $f
    $tokens = $null
    $errs = $null
    $null = [System.Management.Automation.Language.Parser]::ParseFile($path, [ref]$tokens, [ref]$errs)
    if ($errs -and $errs.Count -gt 0) {
        Write-Output ($f + ' : ' + $errs.Count + ' parse error(s)')
        $errs | ForEach-Object { Write-Output ('  ' + $_.Extent.StartLineNumber + ': ' + $_.Message) }
    } else {
        Write-Output ($f + ' : SYNTAX OK')
    }
}
