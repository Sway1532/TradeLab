# Keeps the live runner up on Windows: restarts it 15 seconds after any exit.
# Usage (PowerShell, in the tradelab folder): copy deploy\live.env.example to deploy\live.env,
# fill it in, then:  powershell -ExecutionPolicy Bypass -File deploy\run-live.ps1
Set-Location (Join-Path $PSScriptRoot "..")
Get-Content deploy\live.env | Where-Object { $_ -match '^\s*[^#].*=' } | ForEach-Object {
    $name, $value = $_ -split '=', 2
    Set-Item -Path "Env:$($name.Trim())" -Value $value.Trim()
}
while ($true) {
    $liveArgs = $env:TRADELAB_ARGS -split '\s+'
    & java -jar tradelab.jar live @liveArgs
    Write-Host "$(Get-Date) runner exited; restarting in 15 seconds (Ctrl+C to stop)"
    Start-Sleep -Seconds 15
}
