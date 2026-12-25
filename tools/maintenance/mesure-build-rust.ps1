<#
.SYNOPSIS
    Mesure une variante de build Rust a froid : temps, taille de `target`, et, au choix, les tests (ADR-224).

.DESCRIPTION
    A lancer sur le mini PC, par le lanceur (`-Build`, et `-Sensible` : c'est une mesure de temps), depuis une copie de
    travail. Ne modifie aucun fichier du depot : chaque variante passe par des variables d'environnement ou des
    `--config` de la ligne de commande, et le dossier `target` de la mesure est cree puis supprime par le script.

    Variantes (une seule a la fois, pour que le gain se lise) :
      base    rien (profil du depot tel quel)
      ligne   [profile.dev] debug = "line-tables-only"
      zero    [profile.dev] debug = 0
      deps0   [profile.dev.package."*"] debug = 0 (les dependances perdent leurs symboles, les crates du depot gardent les leurs)
      noinc   [profile.dev] incremental = false
      split   [profile.dev] split-debuginfo = "unpacked"
      lld     editeur de liens rust-lld (lld-link) au lieu de link.exe
      ligne+noinc, deps0+noinc, ligne+lld : combinaisons

    Les drapeaux de determinisme (`-fp-contract=off`, `-fma`) viennent de `.cargo/config.toml` ; aucune variante n'y
    touche et le script refuse de tourner si `RUSTFLAGS` est defini (il les remplacerait en silence).

.PARAMETER Variante
    Une des variantes ci-dessus.
.PARAMETER Cible
    Dossier `target` de la mesure (cree, puis supprime sauf avec -Garder).
.PARAMETER AvecTests
    Apres la compilation, execute `cargo test --workspace --all-features`, et note le nombre de tests et l'empreinte de la
    liste `nom -> resultat` (deux variantes qui donnent la meme empreinte ont rejoue les memes tests aux memes resultats).
.PARAMETER Incremental
    Apres la compilation a froid, ajoute un commentaire a `crates/ax-math/src/lib.rs`, recompile, mesure, puis restaure
    le fichier par `git checkout`.
.PARAMETER Sortie
    Fichier JSON ecrit en fin de mesure.
.PARAMETER Garder
    Ne supprime pas `target` a la fin (pour qu'une autre copie de travail le reprenne).
.PARAMETER Reprendre
    Ne supprime pas `target` au debut : mesure ce que coute un build dans un `target` deja rempli par une autre copie.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('base', 'ligne', 'zero', 'deps0', 'noinc', 'split', 'lld', 'ligne+noinc', 'deps0+noinc', 'ligne+lld')][string]$Variante,
    [Parameter(Mandatory)][string]$Cible,
    [Parameter(Mandatory)][string]$Sortie,
    [switch]$AvecTests,
    [switch]$Incremental,
    [switch]$Timings,
    [switch]$Garder,
    [switch]$Reprendre
)
$ErrorActionPreference = 'Stop'
if ($env:RUSTFLAGS -or $env:CARGO_ENCODED_RUSTFLAGS) { throw 'RUSTFLAGS est defini : il remplace .cargo/config.toml et donc les drapeaux de determinisme (C-16). Mesure refusee.' }

$depot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Set-Location -LiteralPath $depot

function Measure-Dossier {
    param([string]$Chemin)
    $t = [long]0; $n = 0
    if (-not (Test-Path -LiteralPath $Chemin)) { return [pscustomobject]@{ Go = 0.0; Fichiers = 0 } }
    $pile = New-Object 'System.Collections.Generic.Stack[string]'
    $pile.Push('\\?\' + $Chemin)
    while ($pile.Count -gt 0) {
        $c = $pile.Pop()
        try { $es = (New-Object IO.DirectoryInfo $c).GetFileSystemInfos() } catch { continue }
        foreach ($e in $es) {
            if ($e.Attributes -band [IO.FileAttributes]::ReparsePoint) { continue }
            if ($e.Attributes -band [IO.FileAttributes]::Directory) { $pile.Push($e.FullName) } else { $t += $e.Length; $n++ }
        }
    }
    return [pscustomobject]@{ Go = [math]::Round($t / 1GB, 3); Fichiers = $n }
}

# Variante -> variables d'environnement et options `--config`.
$envVar = @{}
$cfg = @()
$parts = $Variante.Split('+')
foreach ($p in $parts) {
    switch ($p) {
        'base' { }
        'ligne' { $envVar['CARGO_PROFILE_DEV_DEBUG'] = 'line-tables-only' }
        'zero' { $envVar['CARGO_PROFILE_DEV_DEBUG'] = '0' }
        # PowerShell 5.1 retire les guillemets internes d'un argument natif sans le \" devant
        'deps0' { $cfg += @('--config', 'profile.dev.package.\"*\".debug=0') }
        'noinc' { $envVar['CARGO_INCREMENTAL'] = '0' }
        'split' { $envVar['CARGO_PROFILE_DEV_SPLIT_DEBUGINFO'] = 'unpacked' }
        'lld' {
            $sysroot = (& rustc --print sysroot).Trim()
            $lld = Join-Path $sysroot 'lib\rustlib\x86_64-pc-windows-msvc\bin\gcc-ld\lld-link.exe'
            if (-not (Test-Path -LiteralPath $lld)) { throw "lld-link absent du sysroot : $lld" }
            # Le chemin du sysroot contient des espaces et PowerShell 5.1 sait mal les passer dans un argument qui porte aussi des
            # guillemets : on donne le chemin court (8.3), sans espace.
            $court = (New-Object -ComObject Scripting.FileSystemObject).GetFile($lld).ShortPath
            $cfg += @('--config', ('target.x86_64-pc-windows-msvc.linker=\"' + $court.Replace('\', '/') + '\"'))
        }
    }
}

if (-not $Reprendre -and (Test-Path -LiteralPath $Cible)) { Remove-Item -LiteralPath $Cible -Recurse -Force }
$env:CARGO_TARGET_DIR = $Cible
foreach ($k in $envVar.Keys) { Set-Item -Path "Env:$k" -Value $envVar[$k] }

$rustc = (& rustc -vV) -join ' ; '
$resultat = [ordered]@{
    variante = $Variante; depot = $depot; commit = (& git rev-parse --short HEAD); rustc = $rustc
    env = $envVar; config = ($cfg -join ' '); debut = (Get-Date).ToString('s')
}

function Invoke-Mesure {
    param([string]$Nom, [string[]]$ArgsCargo, [string]$Journal)
    $sw = [Diagnostics.Stopwatch]::StartNew()
    # cargo ecrit sa progression sur stderr : on la garde dans un fichier, sans que PowerShell la prenne pour une erreur
    $ancien = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & cargo @cfg @ArgsCargo 2>&1 | ForEach-Object { "$_" } | Set-Content -LiteralPath $Journal -Encoding UTF8
    $code = $LASTEXITCODE
    $ErrorActionPreference = $ancien
    $sw.Stop()
    $resultat["${Nom}_secondes"] = [math]::Round($sw.Elapsed.TotalSeconds, 1)
    $resultat["${Nom}_code"] = $code
    return $code
}

$journalBase = [IO.Path]::ChangeExtension($Sortie, $null).TrimEnd('.')
$argsBuild = @('test', '--workspace', '--all-features', '--no-run')
if ($Timings) { $argsBuild += '--timings' }
$code = Invoke-Mesure 'compilation_froid' $argsBuild ($journalBase + '-compilation.log')
$tailles = Measure-Dossier $Cible
$resultat['target_go'] = $tailles.Go
$resultat['target_fichiers'] = $tailles.Fichiers
foreach ($sous in 'debug\deps', 'debug\incremental', 'debug\build') {
    $resultat["target_$($sous.Replace('\', '_'))_go"] = (Measure-Dossier (Join-Path $Cible $sous)).Go
}
$pdb = Get-ChildItem -LiteralPath (Join-Path $Cible 'debug\deps') -Filter '*.pdb' -ErrorAction SilentlyContinue | Measure-Object Length -Sum
$resultat['pdb_nombre'] = $pdb.Count
$resultat['pdb_go'] = [math]::Round(($pdb.Sum / 1GB), 3)

if ($code -eq 0 -and $AvecTests) {
    $journalTests = $journalBase + '-tests.log'
    [void](Invoke-Mesure 'tests' @('test', '--workspace', '--all-features') $journalTests)
    $texte = Get-Content -LiteralPath $journalTests
    $passes = 0; $echecs = 0; $ignores = 0
    foreach ($l in $texte) {
        if ($l -match 'test result: .*?(\d+) passed; (\d+) failed; (\d+) ignored') {
            $passes += [int]$Matches[1]; $echecs += [int]$Matches[2]; $ignores += [int]$Matches[3]
        }
    }
    $lignesTest = $texte | Where-Object { $_ -match '^test .+ \.\.\. (ok|FAILED|ignored)' } | Sort-Object
    $sha = [Security.Cryptography.SHA256]::Create()
    $octets = [Text.Encoding]::UTF8.GetBytes(($lignesTest -join "`n"))
    $resultat['tests_passes'] = $passes
    $resultat['tests_echecs'] = $echecs
    $resultat['tests_ignores'] = $ignores
    $resultat['tests_lignes'] = @($lignesTest).Count
    $resultat['tests_empreinte'] = ([BitConverter]::ToString($sha.ComputeHash($octets)) -replace '-', '').ToLower()
    Set-Content -LiteralPath ($journalBase + '-tests-noms.txt') -Value $lignesTest -Encoding UTF8
}

if ($code -eq 0 -and $Incremental) {
    $fichier = Join-Path $depot 'crates\ax-math\src\lib.rs'
    Add-Content -LiteralPath $fichier -Value '// mesure-build-rust : ligne ajoutee pour la mesure, retiree par git checkout' -Encoding UTF8
    try {
        [void](Invoke-Mesure 'recompilation_apres_edition_ax_math' @('test', '--workspace', '--all-features', '--no-run') ($journalBase + '-incremental.log'))
    } finally {
        & git checkout -- 'crates/ax-math/src/lib.rs'
    }
}

$resultat['fin'] = (Get-Date).ToString('s')
$resultat | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $Sortie -Encoding UTF8
$resultat | ConvertTo-Json -Depth 4 | Write-Host
if (-not $Garder -and (Test-Path -LiteralPath $Cible)) {
    if ($Timings) { Copy-Item -Path (Join-Path $Cible 'cargo-timings') -Destination ($journalBase + '-timings') -Recurse -ErrorAction SilentlyContinue }
    [IO.Directory]::Delete('\\?\' + $Cible, $true)
}
exit $code
