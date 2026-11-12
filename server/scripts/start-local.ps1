# server/scripts/start-local.ps1 · 本地一键启动服务端（local profile，端口 8099）
#
# 前置：server/.local/env.ps1 里已填好 INFOCENTER_DB_PASSWORD
# 用法：在 server/ 目录执行 .\scripts\start-local.ps1

$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
  if (-not (Test-Path '.\.local\env.ps1')) {
    throw '缺少 server/.local/env.ps1，请先复制模板并填入数据库口令'
  }
  . .\.local\env.ps1

  if (-not $env:INFOCENTER_DB_PASSWORD -or $env:INFOCENTER_DB_PASSWORD -like '__FILL*') {
    throw '请先在 server/.local/env.ps1 中填入真实的 INFOCENTER_DB_PASSWORD'
  }
  if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME\bin\javac.exe")) {
    throw "JAVA_HOME 不可用：$env:JAVA_HOME（需要 JDK 21+ 根目录）"
  }

  $mvn = $null
  $mvnCmd = Get-Command mvn.cmd -ErrorAction SilentlyContinue
  if ($mvnCmd) { $mvn = $mvnCmd.Source }
  if (-not $mvn -and (Test-Path 'C:\Users\Hooya\tools\apache-maven-3.9.9\bin\mvn.cmd')) {
    $mvn = 'C:\Users\Hooya\tools\apache-maven-3.9.9\bin\mvn.cmd'
  }
  if (-not $mvn) { throw '未找到 mvn，可用 Maven 3.9.x 或设置 PATH' }

  Write-Host "使用 Maven: $mvn" -ForegroundColor Cyan
  Write-Host "使用 JDK:   $env:JAVA_HOME" -ForegroundColor Cyan
  Write-Host "服务端口:   $env:INFOCENTER_PORT" -ForegroundColor Cyan

  & $mvn spring-boot:run '-Dspring-boot.run.profiles=local'
}
finally {
  Pop-Location
}
