#Requires -Version 5.1
# 一键启动：检查 Redis（必要时拉起）→ 检查/构建 jar → 打开浏览器 → 前台运行 Spring Boot
param(
    [switch]$Build,
    [int]$Port = 8080,
    [switch]$NoBrowser
)
$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

# 0) 读取本机 .env（不入库），避免把数据库密码写进源码
$envFile = Join-Path $root ".env"
if (Test-Path -LiteralPath $envFile) {
    Get-Content -LiteralPath $envFile -Encoding UTF8 | ForEach-Object {
        $line = $_.Trim()
        if (-not $line -or $line.StartsWith("#") -or -not $line.Contains("=")) { return }
        $idx = $line.IndexOf("=")
        $key = $line.Substring(0, $idx).Trim()
        $val = $line.Substring($idx + 1).Trim()
        if (($val.StartsWith('"') -and $val.EndsWith('"')) -or ($val.StartsWith("'") -and $val.EndsWith("'"))) {
            $val = $val.Substring(1, $val.Length - 2)
        }
        if ($key -and -not [Environment]::GetEnvironmentVariable($key)) {
            [Environment]::SetEnvironmentVariable($key, $val, "Process")
        }
    }
}

function Resolve-Jdk {
    # 优先使用本机已验证的 JDK 23（target 为 21，Spring Boot 3.3 / LangChain4j 0.36 兼容）
    $preferred = Join-Path $env:USERPROFILE ".jdks\openjdk-23.0.2"
    if (Test-Path (Join-Path $preferred "bin\java.exe")) { return $preferred }
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) { return $env:JAVA_HOME }
    $cmd = Get-Command java -ErrorAction SilentlyContinue
    if ($cmd) {
        $javaPath = $cmd.Source
        if ($javaPath) { return (Split-Path -Parent (Split-Path -Parent $javaPath)) }
    }
    return $null
}

$jdk = Resolve-Jdk
if (-not $jdk) {
    Write-Host "[错误] 未找到 JDK 21+，请安装 JDK 23 或设置 JAVA_HOME。" -ForegroundColor Red
    exit 1
}
$env:JAVA_HOME = $jdk
$env:Path = (Join-Path $jdk "bin") + ";" + $env:Path
$javaExe = Join-Path $jdk "bin\java.exe"

# 已在监听则直接打开页面，避免重复启动
$listener = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue
if ($listener) {
    Write-Host "[提示] 端口 $Port 已有服务在运行，直接打开页面：http://127.0.0.1:$Port" -ForegroundColor Yellow
    if (-not $NoBrowser) { Start-Process "http://127.0.0.1:$Port" }
    exit 0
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
else { Write-Host "[提示] Redis 未连通，会话记忆与草稿将使用进程内缓存降级。" -ForegroundColor Yellow }

# 2) 按需构建（-Build 或 jar 不存在）
$jar = Join-Path $root "target\port-maintenance-agent-java.jar"
if ($Build -or -not (Test-Path $jar)) {
    $mvn = "C:\Java\apache-maven-3.9.13\bin\mvn.cmd"
    if (-not (Test-Path $mvn)) {
        $cmd = Get-Command mvn -ErrorAction SilentlyContinue
        if ($cmd) { $mvn = $cmd.Source }
    }
    if (-not $mvn) {
        Write-Host "[错误] 未找到 Maven，请安装并配置 MAVEN_HOME 或 PATH。" -ForegroundColor Red
        exit 1
    }
    Write-Host "[构建] mvn -B -o -DskipTests package ..." -ForegroundColor Cyan
    & $mvn -B -o -DskipTests package
    if ($LASTEXITCODE -ne 0) {
        Write-Host "[错误] 构建失败，请检查上方 Maven 输出。" -ForegroundColor Red
        exit 1
    }
}

# 3) 3 秒后自动打开浏览器（测试可加 -NoBrowser）
if (-not $NoBrowser) {
    Start-Process powershell -WindowStyle Hidden -ArgumentList "-NoProfile", "-Command", "Start-Sleep -Seconds 3; Start-Process 'http://127.0.0.1:$Port'"
}

Write-Host ""
Write-Host "港口设备检修智能体（Java + LangChain4j）启动中：http://127.0.0.1:$Port  （Ctrl+C 停止）" -ForegroundColor Cyan
Write-Host ""

# 4) 前台运行服务
& $javaExe '-Dfile.encoding=UTF-8' -jar $jar "--server.port=$Port"