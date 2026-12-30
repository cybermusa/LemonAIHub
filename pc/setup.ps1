# Puts everything that LimeAI PC needs into this folder. Nothing is installed elsewhere,
# apart from one shortcut that starts the program with Windows. Running it again repairs or updates.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$here = $PSScriptRoot
$temp = Join-Path $env:TEMP 'limeai-setup'
New-Item -ItemType Directory -Force $temp, "$here\tools" | Out-Null

function Get-Unpacked($url, $name) {
    $zip = Join-Path $temp "$name.zip"
    $folder = Join-Path $temp $name
    Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $zip
    if (Test-Path $folder) { Remove-Item -Recurse -Force $folder }
    Expand-Archive -Path $zip -DestinationPath $folder
    return $folder
}

try {
    if (-not (Test-Path "$here\python\python.exe")) {
        Write-Host '1 of 4: Getting Python (15 MB)...'
        $p = Get-Unpacked 'https://api.nuget.org/v3-flatcontainer/python/3.12.10/python.3.12.10.nupkg' 'python'
        New-Item -ItemType Directory -Force "$here\python" | Out-Null
        Copy-Item -Recurse -Force "$p\tools\*" "$here\python"
    }

    Write-Host '2 of 4: Getting the downloader...'
    & "$here\python\python.exe" -m pip install --quiet --upgrade --no-warn-script-location 'yt-dlp[default]' cryptography
    if ($LASTEXITCODE -ne 0) { throw 'The Python packages could not be installed.' }

    if (-not (Test-Path "$here\tools\ffmpeg.exe") -or -not (Test-Path "$here\tools\ffprobe.exe")) {
        Write-Host '3 of 4: Getting the video tools (about 200 MB, this takes a while)...'
        $f = Get-Unpacked 'https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip' 'ffmpeg'
        Get-ChildItem -Recurse $f -Include ffmpeg.exe, ffprobe.exe | Copy-Item -Destination "$here\tools" -Force
    }

    if (-not (Test-Path "$here\tools\deno.exe")) {
        Write-Host '4 of 4: Getting the helper for YouTube...'
        $d = Get-Unpacked 'https://github.com/denoland/deno/releases/latest/download/deno-x86_64-pc-windows-msvc.zip' 'deno'
        Copy-Item -Force "$d\deno.exe" "$here\tools"
    }

    # Downloaded files are marked, and Windows would ask about them at every start of the PC.
    Unblock-File -Path "$here\Start.bat", "$here\Setup.bat", "$here\lime_pc.py"

    $link = (New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path ([Environment]::GetFolderPath('Startup')) 'LimeAI PC.lnk'))
    $link.TargetPath = "$here\Start.bat"
    $link.WorkingDirectory = $here
    $link.WindowStyle = 7
    $link.Save()

    Remove-Item -Recurse -Force $temp
    Write-Host ''
    Write-Host 'Done. LimeAI PC starts now, and from now on by itself with Windows.'
    Write-Host 'If Windows asks about the firewall, tick "Private networks" and press Allow.'
    Start-Process "$here\Start.bat" -WorkingDirectory $here
} catch {
    Write-Host ''
    Write-Host "Setup stopped: $($_.Exception.Message)"
    Write-Host 'Check the internet connection and run Setup.bat again.'
}
