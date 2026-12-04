$ErrorActionPreference = 'Stop'

function Encontrar-Jdk {
    $candidatos = @()
    if ($env:JAVA_HOME) {
        $candidatos += Join-Path $env:JAVA_HOME 'bin'
    }
    foreach ($proveedor in @('Java', 'Eclipse Adoptium', 'Microsoft')) {
        $instalaciones = Join-Path $env:ProgramFiles $proveedor
        if (Test-Path -LiteralPath $instalaciones -PathType Container) {
            $candidatos += Get-ChildItem -LiteralPath $instalaciones -Directory -Filter 'jdk-*' |
                Sort-Object Name -Descending |
                ForEach-Object { Join-Path $_.FullName 'bin' }
        }
    }
    $candidatos += Get-Command javac.exe -CommandType Application -All -ErrorAction SilentlyContinue |
        ForEach-Object { Split-Path -Parent $_.Source }

    foreach ($carpeta in $candidatos | Select-Object -Unique) {
        $compilador = Join-Path $carpeta 'javac.exe'
        $empaquetador = Join-Path $carpeta 'jar.exe'
        if ((Test-Path -LiteralPath $compilador -PathType Leaf) -and
            (Test-Path -LiteralPath $empaquetador -PathType Leaf)) {
            $version = & $compilador -version
            if ($LASTEXITCODE -eq 0 -and "$version" -match 'javac\s+(\d+)' -and [int]$Matches[1] -ge 17) {
                return @{ Javac = $compilador; Jar = $empaquetador; Version = $version }
            }
        }
    }
    throw 'Se requiere un JDK 17 o posterior. Configura JAVA_HOME con la carpeta del JDK y vuelve a compilar.'
}

$build = Join-Path $PSScriptRoot 'build'
$staging = $null
$codigo = 0

try {
    $jdk = Encontrar-Jdk
    $fuentes = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'src/main/java') -File -Recurse -Filter '*.java' |
        Sort-Object FullName | ForEach-Object { $_.FullName })
    if ($fuentes.Count -eq 0) {
        throw 'No se encontraron fuentes Java en src/main/java.'
    }
    $null = New-Item -ItemType Directory -Path $build -Force
    $build = (Resolve-Path -LiteralPath $build).ProviderPath
    $staging = Join-Path $build ('compilar-' + [guid]::NewGuid().ToString('N'))
    $clases = Join-Path $staging 'classes'
    $null = New-Item -ItemType Directory -Path $clases -Force

    Write-Host "Compilando StreamFlix con $($jdk.Version) para Java 17..."
    & $jdk.Javac --release 17 --add-modules jdk.httpserver -encoding UTF-8 -d $clases @fuentes
    if ($LASTEXITCODE -ne 0) {
        throw "javac termino con el codigo $LASTEXITCODE. Revisa los errores anteriores."
    }
    if (-not (Test-Path -LiteralPath (Join-Path $clases 'streamflix/App.class') -PathType Leaf)) {
        throw 'No se encontro la clase principal streamflix.App en las fuentes compiladas.'
    }

    Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'src/main/resources') -Force | ForEach-Object {
        Copy-Item -LiteralPath $_.FullName -Destination $clases -Recurse -Force
    }
    $jarProvisional = Join-Path $staging 'StreamFlix.jar'
    & $jdk.Jar --create --file $jarProvisional --main-class streamflix.App -C $clases .
    if ($LASTEXITCODE -ne 0) {
        throw "jar termino con el codigo $LASTEXITCODE. Revisa los errores anteriores."
    }

    $jarFinal = Join-Path $build 'StreamFlix.jar'
    try {
        if (Test-Path -LiteralPath $jarFinal -PathType Leaf) {
            [IO.File]::Replace($jarProvisional, $jarFinal, [NullString]::Value)
        } else {
            [IO.File]::Move($jarProvisional, $jarFinal)
        }
    } catch [IO.IOException] {
        # Some Windows workspace links do not allow renaming even within the same directory.
        [IO.File]::Copy($jarProvisional, $jarFinal, $true)
    }
    Write-Host "Paquete listo en $jarFinal"
} catch {
    Write-Host "Error de compilacion. $($_.Exception.Message)" -ForegroundColor Red
    $codigo = 1
} finally {
    if ($staging -and (Test-Path -LiteralPath $staging -PathType Container)) {
        $temporal = Get-Item -LiteralPath (Resolve-Path -LiteralPath $staging).ProviderPath -Force
        if ($temporal.Parent.FullName -eq $build -and $temporal.Name -match '^compilar-[0-9a-f]{32}$' -and
            -not ($temporal.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            Remove-Item -LiteralPath $temporal.FullName -Recurse -Force
        }
    }
}

exit $codigo
