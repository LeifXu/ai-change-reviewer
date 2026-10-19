# Forward one Codex notify JSON argument to the Windows IDE loopback entry.
# This script does not edit ~/.codex/config.toml.
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [string]$Payload
)

$ErrorActionPreference = "Stop"

function Convert-ToWindowsPath {
    param(
        [string]$Path,
        [string]$Distro
    )
    if ([string]::IsNullOrWhiteSpace($Path)) {
        return $Path
    }
    $trimmed = $Path.Trim()
    $slashed = $trimmed -replace '\\', '/'
    if ($slashed -match '^[A-Za-z]:(?:/.*)?$') {
        $drive = $slashed.Substring(0, 1).ToUpper()
        $rest = $slashed.Substring(2).TrimStart('/') -replace '/', '\'
        if ([string]::IsNullOrEmpty($rest)) { return "${drive}:\" }
        return "${drive}:\$rest"
    }
    if ($slashed.StartsWith("//")) {
        return "\\" + ($slashed.Substring(2) -replace '/', '\')
    }
    if ($slashed -match '^/mnt/([A-Za-z])(?:/(.*))?$') {
        $drive = $Matches[1].ToUpper()
        $rest = $Matches[2]
        if ([string]::IsNullOrEmpty($rest)) { return "${drive}:\" }
        return "${drive}:\" + ($rest -replace '/', '\')
    }
    if ($slashed.StartsWith("/") -and -not [string]::IsNullOrWhiteSpace($Distro)) {
        $rest = $slashed.TrimStart("/") -replace '/', '\'
        return "\\wsl`$\$Distro\$rest"
    }
    return $trimmed
}

if ($env:AI_CHANGE_REVIEWER_SELFTEST -eq "1") {
    $distro = "Ubuntu"
    $checks = @(
        @{ In = "/mnt/c/Users/me/proj"; Out = "C:\Users\me\proj" },
        @{ In = "/mnt/d"; Out = "D:\" },
        @{ In = "/home/me/proj"; Out = "\\wsl$\Ubuntu\home\me\proj" },
        @{ In = "C:/Work/App"; Out = "C:\Work\App" }
    )
    foreach ($check in $checks) {
        $actual = Convert-ToWindowsPath -Path $check.In -Distro $distro
        if ($actual -ne $check.Out) {
            Write-Error "path $($check.In) became '$actual', expected '$($check.Out)'"
        }
    }
    Write-Output "ok"
    exit 0
}

try {
    $data = $Payload | ConvertFrom-Json
} catch {
    Write-Error "notify payload is not json"
    exit 1
}

$distro = $env:WSL_DISTRO_NAME
if (-not $data.cwd -or [string]::IsNullOrWhiteSpace([string]$data.cwd)) {
    $data | Add-Member -NotePropertyName cwd -NotePropertyValue (Get-Location).Path -Force
}
$converted = Convert-ToWindowsPath -Path ([string]$data.cwd) -Distro $distro
$data.cwd = $converted
if (-not $data.source -or [string]::IsNullOrWhiteSpace([string]$data.source)) {
    if ($data.PSObject.Properties.Name -contains "source") {
        $data.source = "codex"
    } else {
        $data | Add-Member -NotePropertyName source -NotePropertyValue "codex"
    }
}

$endpointFile = $env:AI_CHANGE_REVIEWER_ENDPOINT
if (-not $endpointFile) {
    $roots = @()
    if ($env:LOCALAPPDATA) { $roots += (Join-Path $env:LOCALAPPDATA "JetBrains") }
    if ($env:USERPROFILE) { $roots += (Join-Path $env:USERPROFILE ".cache\JetBrains") }
    $found = @()
    foreach ($root in $roots) {
        if (Test-Path $root) {
            $found += Get-ChildItem -Path $root -Filter endpoint.json -Recurse -ErrorAction SilentlyContinue |
                Where-Object { $_.FullName -like "*ai-change-reviewer*" }
        }
    }
    $endpointFile = $found | Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $endpointFile -or -not (Test-Path $endpointFile)) {
    Write-Error "endpoint.json was not found. Set AI_CHANGE_REVIEWER_ENDPOINT to the file the IDE wrote under its system directory."
    exit 1
}

$endpoint = Get-Content -Raw -Path $endpointFile | ConvertFrom-Json
$uri = "http://127.0.0.1:$($endpoint.port)$($endpoint.path)"
$body = $data | ConvertTo-Json -Compress -Depth 20
$headers = @{ "X-AI-Change-Reviewer-Token" = [string]$endpoint.token }
Invoke-RestMethod -Method Post -Uri $uri -Headers $headers -Body $body -ContentType "application/json; charset=utf-8"
