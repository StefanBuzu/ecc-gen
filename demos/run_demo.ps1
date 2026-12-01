# Starts one of the Reed-Solomon demos. Use the .bat files in this folder, they call this script.
#   browser   the generated circuits in the browser (DigitalJS), needs sbt, Python and Node.js
#   terminal  the terminal session (encode, flip, decode), needs sbt and Java
#   uart      a text over a simulated serial line, damaged and restored, needs sbt and Java
param(
    [Parameter(Mandatory = $true)][ValidateSet("browser", "terminal", "uart")][string]$Demo,
    [string]$Code = "4,2",
    [string]$Port = "8765",
    [string[]]$Rest = @()
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

function Need($command, $hint) {
    if (-not (Get-Command $command -ErrorAction SilentlyContinue)) {
        Write-Host "'$command' was not found on the PATH. $hint" -ForegroundColor Red
        exit 1
    }
}

# the symbol size m and the number of correctable symbols t of a code, and the n and k of its name
function CodeName($code) {
    $m, $t = $code.Split(",") | ForEach-Object { [int]$_ }
    $n = [math]::Pow(2, $m) - 1
    return @{ m = $m; t = $t; n = [int]$n; k = [int]($n - 2 * $t) }
}

# the classpath of the compiled project, saved in target/, made again when a Scala file is newer than it
function Classpath() {
    Need "sbt" "Install sbt (and JDK 17) first, see the README."
    $file = Join-Path $root "target\rs_terminal.classpath"
    $stale = -not (Test-Path $file) -or ((Get-Item $file).Length -eq 0)
    if (-not $stale) {
        $time = (Get-Item $file).LastWriteTime
        $stale = $null -ne (Get-ChildItem (Join-Path $root "src") -Recurse -Filter *.scala | Where-Object { $_.LastWriteTime -gt $time } | Select-Object -First 1)
    }
    if ($stale) {
        Write-Host "Compiling the project (the first run takes a few minutes) ..."
        $lines = & sbt -batch "Test/compile" "export Test/fullClasspath"
        if ($LASTEXITCODE -ne 0) { Write-Host "sbt failed, see its output above." -ForegroundColor Red; exit 1 }
        New-Item -ItemType Directory -Force (Split-Path $file) | Out-Null
        Set-Content -Path $file -Value ($lines | Select-Object -Last 1) -Encoding ascii
    }
    return (Get-Content $file -Raw).Trim()
}

switch ($Demo) {
    "browser" {
        Need "sbt" "Install sbt (and JDK 17) first, see the README."
        Need "python" "Install Python 3 and run: pip install yowasp-yosys"
        Need "node" "Install Node.js, it is used to convert the circuits for DigitalJS."
        $codes = @("3,1", "4,2", "5,3", "6,4")   # RS(7,5), RS(15,11), RS(31,25), RS(63,55). RS(255,239) is terminal only: its circuit is too big to draw in a browser
        $args2 = @()
        foreach ($c in $codes) {
            $i = CodeName $c
            if (-not (Test-Path "generated\rs\RsDecoder_$($i.n)_$($i.k).sv") -or -not (Test-Path "generated\rs\RsEncoder_$($i.n)_$($i.k).sv")) {
                Write-Host "Generating the Verilog of RS($($i.n),$($i.k)) ..."
                & sbt -batch "runMain ecc.rs.RsGen $($i.m) $($i.t)"
                if ($LASTEXITCODE -ne 0) { Write-Host "sbt failed." -ForegroundColor Red; exit 1 }
            }
            $args2 += @("--code", $c)
        }
        # the first free port from the given one upwards (an older server may still use it)
        $portNumber = [int]$Port
        while (Get-NetTCPConnection -LocalPort $portNumber -State Listen -ErrorAction SilentlyContinue) { $portNumber++ }
        if ($portNumber -ne [int]$Port) { Write-Host "Port $Port is in use, using port $portNumber." }
        $Port = "$portNumber"
        $i = CodeName $Code
        $enc = "http://127.0.0.1:$Port/enc_$($i.n)_$($i.k).html"
        $dec = "http://127.0.0.1:$Port/dec_$($i.n)_$($i.k).html"
        Write-Host ""
        Write-Host "Pages: $enc"
        Write-Host "       $dec"
        Write-Host "The browser opens in a few seconds. All sizes have pages (enc_N_K.html and dec_N_K.html), but the bigger the circuit the longer the drawing: RS(31,25) about 2 minutes, RS(255,239) did not finish in 40 minutes, use the terminal demo for that size. Ctrl+C stops the server."
        Write-Host ""
        Start-Process cmd -WindowStyle Hidden -ArgumentList "/c timeout /t 8 /nobreak >nul & start `"`" $enc & start `"`" $dec"
        & python "scripts\digitaljs\build.py" @args2 --serve --port $Port
    }
    "terminal" {
        Need "java" "Install JDK 17."
        $cp = Classpath
        Write-Host "Terminal session for code $Code. Type help for the commands, quit to leave."
        & java -cp $cp ecc.rs.RsTerminal --code $Code @Rest
    }
    "uart" {
        Need "java" "Install JDK 17."
        $cp = Classpath
        Write-Host "A text over a simulated serial line for code $Code, damaged and restored."
        & java -cp $cp ecc.rs.RsUartHost --code $Code @Rest
    }
}
