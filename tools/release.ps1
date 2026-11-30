# Publishes the current commit on main as a GitHub release with the signed APK.
# Runs by itself after every commit on main (.githooks/post-commit; enable once with
#   git config core.hooksPath .githooks
# ), or by hand:  powershell -File tools\release.ps1
# Set GLOWJOB_NO_RELEASE=1 to commit without releasing.
#
# Builds here, with the release key in signing/ (it never leaves this PC), pushes main, then creates release
# v<versionName> (1.3.<commit count>) with GlowJob-<version>.apk, marked as the latest.
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot
Set-Location $root

if ($env:GLOWJOB_NO_RELEASE) { Write-Host "release: skipped (GLOWJOB_NO_RELEASE)"; exit 0 }
$branch = (git rev-parse --abbrev-ref HEAD).Trim()
if ($branch -ne "main") { Write-Host "release: not on main ($branch) - skipped"; exit 0 }
if (-not (Test-Path "signing\keystore.properties")) {
    Write-Host "release: no release key (signing\keystore.properties) - skipped"; exit 0
}
if (git status --porcelain --untracked-files=no) {
    Write-Host "release: uncommitted changes - the APK would not match the commit; skipped" -ForegroundColor Yellow; exit 0
}

# toolchain (Windows defaults on the build PC; keep anything already set)
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-17.0.21.102-hotspot" }
if (-not $env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME = "C:\Android\gradle-home" }
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = "C:\Android\Sdk" }
$gh = (Get-Command gh -ErrorAction SilentlyContinue).Source
if (-not $gh) { $gh = "C:\Program Files\GitHub CLI\gh.exe" }

$count = [int](git rev-list --count HEAD).Trim()
$version = "1.3.$count"
$tag = "v$version"
$sha = (git rev-parse HEAD).Trim()
Write-Host "release: building GlowJob $version ($($sha.Substring(0,7)))..." -ForegroundColor Cyan
git submodule update --init --quiet   # theme/: the GlowJob theme at the commit this one points to
& .\gradlew.bat assembleRelease --console=plain -q
if ($LASTEXITCODE -ne 0) { throw "build failed" }
$apk = Join-Path $root "app\build\outputs\apk\release\GlowJob-$version.apk"
Copy-Item "app\build\outputs\apk\release\app-release.apk" $apk -Force

git push -q origin main
if ($LASTEXITCODE -ne 0) { throw "git push failed" }

$subject = (git log -1 --format=%s).Trim()
$body = (git log -1 --format=%b) -join "`n"
$body = ($body -split "`n" | Where-Object { $_ -notmatch '^Co-Authored-By:' }) -join "`n"
$notes = "$subject`n`n$($body.Trim())`n`n**Install:** download GlowJob-$version.apk below on your phone and open it " +
    "(allow installing from this source if Android asks). The AI models download by themselves on first start; " +
    "see the [user guide](https://github.com/vizcraftpl/glowjob-android/blob/main/docs/USER_GUIDE.md)."
$notesFile = Join-Path $env:TEMP "glowjob-release-notes.md"
Set-Content $notesFile $notes -Encoding utf8
& $gh release create $tag $apk --target $sha --title "GlowJob $version" --notes-file $notesFile --latest
if ($LASTEXITCODE -ne 0) { throw "gh release create failed" }
Write-Host "release: published $tag" -ForegroundColor Green
