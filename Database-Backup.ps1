
$ErrorActionPreference = "Stop"

$pgDump = "C:\Program Files\PostgreSQL\18\bin\pg_dump.exe"
$pgRestore = "C:\Program Files\PostgreSQL\18\bin\pg_restore.exe"
$secrets = "$PSScriptRoot\agent-backend\secrets.properties"
$backupDir = "G:\Drive'$([char]0x0131)m\CuriosityStudio\db-backups"

$localDir = "$env:LOCALAPPDATA\CuriosityStudio\db-backups"
New-Item -ItemType Directory -Force -Path $localDir | Out-Null

$config = Get-Content $secrets -Raw | ConvertFrom-StringData
$env:PGPASSWORD = $config["spring.datasource.password"]

$date = Get-Date -Format "yyyy-MM-dd_HH-mm-ss"
$file = "youtube_agent_$date.dump"
$localFile = Join-Path $localDir $file

try {
    & $pgDump -h localhost -p 5432 -U postgres -Fc -f $localFile youtube_agent

    if ($LASTEXITCODE -ne 0) {
        throw "Database backup failed."
    }

    & $pgRestore -l $localFile | Out-Null

    if ($LASTEXITCODE -ne 0) {
        throw "Backup validation failed."
    }

    New-Item -ItemType Directory -Force -Path $backupDir | Out-Null

    Get-ChildItem $localDir -Filter "youtube_agent_*.dump" | ForEach-Object {
        Copy-Item $_.FullName -Destination $backupDir -Force
        Remove-Item $_.FullName
    }

    Get-ChildItem $backupDir -Filter "youtube_agent_*.dump" -File |
        Where-Object { $_.LastWriteTime -lt (Get-Date).AddDays(-30) } |
        Remove-Item

    Write-Host "Backup completed successfully."
}
finally {
    Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
}
