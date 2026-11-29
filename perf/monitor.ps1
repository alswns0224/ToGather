# 시험 중 서버 상태 기록: 10초마다 java(8080) CPU·메모리, perf DB 연결 수, 서버 로그 ERROR·WARN 누적 수
# -Stop 파일이 생기면 끝난다.
param([string]$Out, [string]$Stop, [string]$Log = "$PSScriptRoot\results\server.log")
$root = Split-Path $PSScriptRoot -Parent
"time,cpu_seconds,working_set_mb,db_connections,log_errors,log_warns" | Out-File -Encoding utf8 $Out
while (-not (Test-Path $Stop)) {
    $conn = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    $p = if ($conn) { Get-Process -Id $conn.OwningProcess -ErrorAction SilentlyContinue }
    $db = (& python -I "$PSScriptRoot\run_sql.py" -c "SELECT count(*) FROM pg_stat_activity WHERE datname='postgres'" 2>$null | Select-Object -Last 1)
    $err = (Select-String -Path $Log -Pattern ' ERROR ' -SimpleMatch -ErrorAction SilentlyContinue | Measure-Object).Count
    $warn = (Select-String -Path $Log -Pattern ' WARN ' -SimpleMatch -ErrorAction SilentlyContinue | Measure-Object).Count
    $cpu = if ($p) { [math]::Round($p.CPU, 1) } else { '' }
    $mem = if ($p) { [math]::Round($p.WorkingSet64 / 1MB) } else { '' }
    "$(Get-Date -Format 'HH:mm:ss'),$cpu,$mem,$db,$err,$warn" | Out-File -Append -Encoding utf8 $Out
    Start-Sleep 10
}
