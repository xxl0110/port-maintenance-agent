#Requires -Version 5.1
# 一键启动：检查 Redis（必要时拉起）→ 打开浏览器 → 前台运行 Uvicorn
$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$py = Join-Path $root ".venv\Scripts\python.exe"
if (-not (Test-Path $py)) {
    Write-Host "[错误] 未找到虚拟环境：$py" -ForegroundColor Red
    Write-Host "请先执行：uv venv .venv；再按 README 安装依赖。"
    exit 1
}

# 1) Redis 连通性检查；未启动且本机有 RedisService.exe 时后台拉起
$redisCli = "D:\redis\redis-cli.exe"
$redisUp = $false
if (Test-Path $redisCli) {
    try {
        $pong = & $redisCli -h 127.0.0.1 -p 6379 ping 2>$null
        if ($pong -match "PONG") { $redisUp = $true }
    } catch { }
}
if (-not $redisUp -and (Test-Path "D:\redis\RedisService.exe")) {
    Write-Host "[启动] Redis 未运行，正在后台拉起 ..."
    Start-Process -FilePath "D:\redis\RedisService.exe" `
        -ArgumentList "run", "-c", "D:\redis\redis.windows.conf", "--dir", "D:\redis\data", "--foreground" `
        -WindowStyle Hidden
    Start-Sleep -Seconds 1
}
if ($redisUp) { Write-Host "[就绪] Redis 127.0.0.1:6379 已连接" -ForegroundColor Green }
else { Write-Host "[提示] Redis 未连通，会话记忆将使用进程内缓存降级。" -ForegroundColor Yellow }

# 2) 3 秒后自动打开浏览器
Start-Process powershell -WindowStyle Hidden -ArgumentList "-NoProfile", "-Command", "Start-Sleep -Seconds 3; Start-Process 'http://127.0.0.1:8000'"

Write-Host ""
Write-Host "港口设备检修智能体启动中：http://127.0.0.1:8000  （Ctrl+C 停止）" -ForegroundColor Cyan
Write-Host ""

# 3) 前台运行服务
& $py -X utf8 -m uvicorn app.main:app --host 127.0.0.1 --port 8000