param(
  [string]$Maven = "",
  [string]$MavenSettings = "",
  [switch]$SkipTests,
  [switch]$SkipInstall
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

function Write-Step([string]$text) {
  Write-Host ""
  Write-Host "==> $text" -ForegroundColor Cyan
}

if (-not $Maven) {
  $mvnCmd = Get-Command mvn -ErrorAction SilentlyContinue
  if ($mvnCmd) { $Maven = $mvnCmd.Source }
}
if (-not $Maven) {
  $candidates = @(
    "$env:MAVEN_HOME\bin\mvn.cmd",
    "E:\apache-maven\apache-maven-3.9.14\bin\mvn.cmd",
    "C:\Program Files\apache-maven\bin\mvn.cmd",
    "C:\apache-maven\bin\mvn.cmd"
  )
  foreach ($c in $candidates) { if ($c -and (Test-Path $c)) { $Maven = $c; break } }
  if (-not $Maven) {
    $found = Get-ChildItem "E:\apache-maven","C:\Program Files","C:\tools" -Filter "mvn.cmd" -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($found) { $Maven = $found.FullName }
  }
}
if (-not $Maven -or -not (Test-Path $Maven)) {
  throw "未找到 Maven。请安装 Maven 3.9+，或用 -Maven 指定 mvn.cmd 的完整路径。"
}

Write-Step "构建前端（Vue 3 + Vite）"
Push-Location (Join-Path $root "frontend")
try {
  if (-not $SkipInstall) {
    if (Test-Path "package-lock.json") { & npm ci --no-audit --no-fund } else { & npm install --no-audit --no-fund }
    if ($LASTEXITCODE -ne 0) { throw "npm install 失败。" }
  }
  & npm run build
  if ($LASTEXITCODE -ne 0) { throw "前端构建失败。" }
} finally {
  Pop-Location
}

Write-Step "构建后端并打包内嵌前端的可执行 JAR（Spring Boot）"
$mvnArgs = @()
if ($MavenSettings) { $mvnArgs += @("-s", $MavenSettings) }
if ($SkipTests) { $mvnArgs += "-DskipTests" }
$mvnArgs += @("clean", "package")
Push-Location (Join-Path $root "backend")
try {
  & $Maven @mvnArgs
  if ($LASTEXITCODE -ne 0) { throw "Maven 打包失败。" }
} finally {
  Pop-Location
}

Write-Step "复制成品到 release/"
New-Item -ItemType Directory -Force (Join-Path $root "release") | Out-Null
Copy-Item (Join-Path $root "backend\target\icla.jar") (Join-Path $root "release\icla.jar") -Force

$jar = Get-Item (Join-Path $root "release\icla.jar")
Write-Host ""
Write-Host "构建完成：$($jar.FullName) ($([math]::Round($jar.Length / 1MB, 1)) MB)" -ForegroundColor Green
Write-Host "启动：.\启动知课.cmd  或  java -jar release\icla.jar"
