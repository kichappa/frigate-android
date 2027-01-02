# Publishes a new version. Installed apps offer it at their next launch, and (if local.properties
# has releaseNotifyUrl) the alert relay pushes an "update available" notification right away.
#   .\release.ps1 1.0.1 "What changed, shown in the update prompt"
# Bumps appVersionName and builds the release APK UNSIGNED. The signing server signs it, but only
# after a fingerprint approval on a trusted phone (the script prints the number to tap), and hands
# back the signed APK plus the approval. Then it commits, tags vX.Y.Z, pushes, and creates the
# GitHub release with the signed APK and its approval attached. Installed apps refuse an update
# without a valid approval from a pinned phone.
#
# Needs the signing client from the Kichapps dash project ($Signer below) and this PC set up as
# one of its clients.
param(
    [Parameter(Mandatory = $true)][string]$Version,
    [string]$Notes = "",
    [string]$Signer = "D:\Code\kichappsDash\client\release_approve.py"
)
$ErrorActionPreference = "Stop"

if ($Version -notmatch '^\d+\.\d+\.\d+$') { throw "Version must look like 1.2.3" }
if (-not (Test-Path $Signer)) { throw "Signing client not found: $Signer" }
if (-not $Notes) { $Notes = "Version $Version." }
$parts = $Version.Split('.') | ForEach-Object { [int]$_ }
$code = $parts[0] * 10000 + $parts[1] * 100 + $parts[2]   # same rule as app/build.gradle.kts

$gh = (Get-Command gh -ErrorAction SilentlyContinue).Source
if (-not $gh) { $gh = "$env:USERPROFILE\.local\gh\bin\gh.exe" }

$jdk = Get-ChildItem "$env:USERPROFILE\.jdks" -Directory -Filter "jdk-17*" -ErrorAction SilentlyContinue |
    Select-Object -First 1
if (-not $jdk) { throw "No JDK 17 under $env:USERPROFILE\.jdks" }
$env:JAVA_HOME = $jdk.FullName

Push-Location $PSScriptRoot
try {
    if (git tag --list "v$Version") { throw "Tag v$Version already exists" }

    $props = [IO.File]::ReadAllText("$PSScriptRoot\gradle.properties")
    $props = $props -replace '(?m)^appVersionName=.*$', "appVersionName=$Version"
    [IO.File]::WriteAllText("$PSScriptRoot\gradle.properties", $props)

    & .\gradlew.bat assembleRelease --console=plain
    if ($LASTEXITCODE -ne 0) { throw "Gradle build failed" }
    & .\gradlew.bat --stop | Out-Null   # the daemon holds ~1 GB
    $unsigned = "app\build\outputs\apk\release\app-release-unsigned.apk"
    if (-not (Test-Path $unsigned)) { throw "No unsigned release APK at $unsigned" }

    # Signing server: upload, tap the number on the phone, get back the signed APK + approval.
    $out = Join-Path $PSScriptRoot "build\signed-$Version"
    New-Item -ItemType Directory -Force $out | Out-Null
    $env:KICHAPPS_APK_DIR = $out
    & python $Signer app.frigate.shell $code $Version (Resolve-Path $unsigned).Path
    if ($LASTEXITCODE -ne 0) { throw "Signing was not approved or failed" }
    $apk = Join-Path $out "Frigate-$Version.apk"
    $approval = Join-Path $out "Frigate-$Version.approval.json"
    foreach ($f in $apk, $approval) { if (-not (Test-Path $f)) { throw "Missing $f from the signing server" } }

    # git writes ordinary progress and line-ending notices to stderr, which "Stop" turns into a
    # failure in Windows PowerShell; the exit codes below are what decide.
    $ErrorActionPreference = "Continue"
    git add -A
    git diff --cached --quiet
    if ($LASTEXITCODE -ne 0) {
        git commit -m "Release v$Version"
        if ($LASTEXITCODE -ne 0) { throw "git commit failed" }
    }
    git tag "v$Version"
    git push origin HEAD --tags
    if ($LASTEXITCODE -ne 0) { throw "git push failed" }

    & $gh release create "v$Version" $apk $approval --title "v$Version" --notes $Notes
    if ($LASTEXITCODE -ne 0) { throw "gh release create failed" }
    Write-Host "Released v$Version"

    # Ask the alert relay to tell the phones now. The poke carries nothing: the relay reads the
    # latest release from GitHub itself and pushes only if it is new, so no secret is needed and
    # certificate checks are skipped (a fake relay could only fail to notify). The relay address
    # is private, so it lives in the git-ignored local.properties as releaseNotifyUrl=https://host:8091
    $lp = Join-Path $PSScriptRoot "local.properties"
    $relay = if (Test-Path $lp) {
        (Select-String -Path $lp -Pattern '^\s*releaseNotifyUrl\s*=\s*(\S+)' | Select-Object -First 1).Matches.Groups[1].Value
    }
    if ($relay) {
        $poke = @'
import ssl, sys, urllib.request as u
c = ssl.create_default_context(); c.check_hostname = False; c.verify_mode = ssl.CERT_NONE
try:
    r = u.urlopen(u.Request(sys.argv[1].rstrip("/") + "/push/app-release", data=b"", method="POST"), context=c, timeout=20)
    print("Relay:", r.status, r.read().decode(errors="replace")[:200])
except Exception as e:
    print("Relay not reached (phones still see the update at next launch):", e)
'@
        & python -c $poke $relay
    } else {
        Write-Host "No releaseNotifyUrl in local.properties: phones see the update at next launch."
    }
} finally {
    Pop-Location
}
