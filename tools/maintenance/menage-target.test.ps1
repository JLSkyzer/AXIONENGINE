<#
.SYNOPSIS
    Essais de menage-target.ps1 sur un arbre factice (ADR-224). Ne touche a rien hors d'un dossier temporaire.

.DESCRIPTION
    Construit une racine avec des projets de tous les cas (copie ancienne, copie recente, projet inactif, projet actif,
    dossier sans Cargo.toml, `target` sans marque de Cargo, verrou du lanceur, processus de la chaine d'outils en cours,
    sous-projet), puis verifie l'essai a blanc (rien ne bouge) et l'execution reelle (seul ce qui est perime disparait).
    Code de sortie 0 si tout passe.
#>
$ErrorActionPreference = 'Stop'
$script = Join-Path $PSScriptRoot 'menage-target.ps1'
$racine = Join-Path ([IO.Path]::GetTempPath()) ('menage-target-essai-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$journal = Join-Path $racine 'journal.log'
$ancien = (Get-Date).AddDays(-10)
$echecs = 0
$procEssai = $null
$procEncode = $null

function Assert-Vrai {
    param([bool]$Condition, [string]$Message)
    if ($Condition) { Write-Host "  ok   $Message" } else { Write-Host "  ECHEC $Message"; $script:echecs++ }
}

function New-Projet {
    param([string]$Nom, [switch]$Cargo, [switch]$Tag, [switch]$Vieux, [switch]$SourcesRecentes, [string]$SousDossier)
    $dir = Join-Path $racine $Nom
    New-Item -ItemType Directory -Path $dir -Force | Out-Null
    if ($Cargo) { Set-Content -LiteralPath (Join-Path $dir 'Cargo.toml') -Value '[package]' }
    $base = $dir
    if ($SousDossier) {
        $base = Join-Path $dir $SousDossier
        New-Item -ItemType Directory -Path $base -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $base 'Cargo.toml') -Value '[package]'
    }
    $t = Join-Path $base 'target\debug\deps'
    New-Item -ItemType Directory -Path $t -Force | Out-Null
    if ($Tag) {
        Set-Content -LiteralPath (Join-Path $base 'target\CACHEDIR.TAG') -Value 'Signature: 8a477f597d28d172789f06886806bc55'
    }
    Set-Content -LiteralPath (Join-Path $t 'x.rlib') -Value ('x' * 5000)
    $src = Join-Path $dir 'src'
    New-Item -ItemType Directory -Path $src -Force | Out-Null
    Set-Content -LiteralPath (Join-Path $src 'lib.rs') -Value 'fn main() {}'
    if ($Vieux) {
        foreach ($f in (Get-ChildItem -LiteralPath (Join-Path $base 'target') -Recurse -Force)) { $f.LastWriteTime = $ancien }
        foreach ($f in (Get-ChildItem -LiteralPath $dir -Recurse -File -Force | Where-Object { $_.FullName -notlike '*\target\*' })) { $f.LastWriteTime = $ancien }
    }
    if ($SourcesRecentes) { (Get-Item -LiteralPath (Join-Path $src 'lib.rs')).LastWriteTime = Get-Date }
    return $dir
}

try {
    New-Item -ItemType Directory -Path $racine -Force | Out-Null

    $vieilleCopie = New-Projet 'AXION-wt-vieille' -Cargo -Tag -Vieux
    $recenteCopie = New-Projet 'AXION-wt-recente' -Cargo -Tag
    $inactif = New-Projet 'projet-inactif' -Cargo -Tag -Vieux
    $actif = New-Projet 'projet-actif' -Cargo -Tag -Vieux -SourcesRecentes
    $sansCargo = New-Projet 'pas-rust' -Tag -Vieux
    $sansTag = New-Projet 'AXION-wt-sans-tag' -Cargo -Vieux
    $verrou = New-Projet 'BETA-wt-verrouillee' -Cargo -Tag -Vieux
    $enCours = New-Projet 'AXION-wt-en-cours' -Cargo -Tag -Vieux
    $encode = New-Projet 'AXION-wt-encode' -Cargo -Tag -Vieux
    $sousProjet = New-Projet 'AXION-wt-fuzz' -Cargo -Tag -Vieux
    # sous-projet (fuzz) : target ancien, marque de Cargo, projet principal sans target
    $fuzzDir = Join-Path $sousProjet 'fuzz'
    New-Item -ItemType Directory -Path (Join-Path $fuzzDir 'target') -Force | Out-Null
    Set-Content -LiteralPath (Join-Path $fuzzDir 'Cargo.toml') -Value '[package]'
    Set-Content -LiteralPath (Join-Path $fuzzDir 'target\CACHEDIR.TAG') -Value 'Signature: 8a477f597d28d172789f06886806bc55'
    Set-Content -LiteralPath (Join-Path $fuzzDir 'target\f.rlib') -Value ('f' * 2000)
    foreach ($f in (Get-ChildItem -LiteralPath (Join-Path $fuzzDir 'target') -Recurse -File)) { $f.LastWriteTime = $ancien }
    $cacheCargo = Join-Path $racine '.cargo'
    New-Item -ItemType Directory -Path (Join-Path $cacheCargo 'registry') -Force | Out-Null
    Set-Content -LiteralPath (Join-Path $cacheCargo 'Cargo.toml') -Value '[package]'
    Set-Content -LiteralPath (Join-Path $cacheCargo 'registry\crate.bin') -Value 'cache partage'

    # un faux rustc dont la ligne de commande nomme le projet « en-cours »
    $faux = Join-Path $racine 'rustc.exe'
    Copy-Item -LiteralPath "$env:SystemRoot\System32\cmd.exe" -Destination $faux
    $procEssai = Start-Process -FilePath $faux -ArgumentList @('/c', 'ping -n 60 127.0.0.1 >nul & rem', ('"' + $enCours + '"')) -WindowStyle Hidden -PassThru
    # un faux cargo lance par un shell dont la commande est encodee en base64, comme le fait le lanceur sur le mini PC :
    # le dossier du build n'est lisible qu'une fois la commande decodee
    $fauxCargo = Join-Path $racine 'cargo.exe'
    Copy-Item -LiteralPath "$env:SystemRoot\System32\cmd.exe" -Destination $fauxCargo
    $cmdEncodee = "Set-Location -LiteralPath '$encode'; & '$fauxCargo' /c 'ping -n 60 127.0.0.1 >nul'"
    $b64 = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($cmdEncodee))
    $procEncode = Start-Process -FilePath 'powershell' -ArgumentList @('-NoProfile', '-EncodedCommand', $b64) -WindowStyle Hidden -PassThru
    Start-Sleep -Seconds 3

    $verrouTxt = Join-Path $racine 'verrou.txt'
    Set-Content -LiteralPath $verrouTxt -Value 'BETA -- build -- 25/12 03:00 -- sensible : non'

    $args1 = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $script, '-Racines', $racine, '-SeuilJours', '3', '-FichiersVerrou', $verrouTxt, '-Journal', $journal)

    Write-Host 'Essai a blanc'
    $sortie = & powershell @args1 -DryRun | Out-String
    Assert-Vrai ($LASTEXITCODE -eq 0) 'code de sortie 0'
    foreach ($d in @($vieilleCopie, $recenteCopie, $inactif, $actif, $sansCargo, $sansTag, $verrou, $enCours, $encode, $sousProjet)) {
        Assert-Vrai (Test-Path -LiteralPath $d) "dossier intact : $(Split-Path -Leaf $d)"
    }
    Assert-Vrai (Test-Path -LiteralPath (Join-Path $vieilleCopie 'target\debug\deps\x.rlib')) 'essai a blanc : target de la vieille copie intact'
    Assert-Vrai (Test-Path -LiteralPath (Join-Path $inactif 'target\debug\deps\x.rlib')) 'essai a blanc : target du projet inactif intact'
    Assert-Vrai ($sortie -match 'SUPPRIMERAIT.*AXION-wt-vieille') 'essai a blanc : annonce la vieille copie'
    Assert-Vrai ($sortie -match 'SUPPRIMERAIT.*projet-inactif') 'essai a blanc : annonce le projet inactif'

    Write-Host 'Execution reelle'
    $sortie = & powershell @args1 | Out-String
    Assert-Vrai ($LASTEXITCODE -eq 0) 'code de sortie 0'
    Assert-Vrai (-not (Test-Path -LiteralPath (Join-Path $vieilleCopie 'target'))) 'copie ancienne : target supprime'
    Assert-Vrai (Test-Path -LiteralPath (Join-Path $vieilleCopie 'src\lib.rs')) 'copie ancienne : sources intactes'
    Assert-Vrai (-not (Test-Path -LiteralPath (Join-Path $inactif 'target'))) 'projet inactif : target supprime'
    Assert-Vrai (-not (Test-Path -LiteralPath (Join-Path $fuzzDir 'target'))) 'sous-projet fuzz : target supprime'
    Assert-Vrai (Test-Path -LiteralPath (Join-Path $recenteCopie 'target\debug\deps\x.rlib')) 'copie recente : target garde'
    Assert-Vrai (Test-Path -LiteralPath (Join-Path $actif 'target\debug\deps\x.rlib')) 'projet actif (sources recentes) : target garde'
    Assert-Vrai (Test-Path -LiteralPath (Join-Path $sansCargo 'target\debug\deps\x.rlib')) 'sans Cargo.toml : target garde'
    Assert-Vrai (Test-Path -LiteralPath (Join-Path $sansTag 'target\debug\deps\x.rlib')) 'target sans marque de Cargo : garde'
    Assert-Vrai (Test-Path -LiteralPath (Join-Path $verrou 'target\debug\deps\x.rlib')) 'nomme par un verrou : target garde'
    Assert-Vrai (Test-Path -LiteralPath (Join-Path $enCours 'target\debug\deps\x.rlib')) 'processus de la chaine d''outils en cours : target garde'
    Assert-Vrai (Test-Path -LiteralPath (Join-Path $encode 'target\debug\deps\x.rlib')) 'cargo lance par une commande encodee en base64 : target garde'
    Assert-Vrai (Test-Path -LiteralPath (Join-Path $cacheCargo 'registry\crate.bin')) '.cargo : cache partage intact'
    Assert-Vrai ($sortie -match 'processus en cours') 'le journal dit pourquoi le processus protege'
    Assert-Vrai ((Get-Content -LiteralPath $journal -Raw) -match 'SUPPRIME') 'journal ecrit'

    Write-Host 'Deuxieme passe : plus rien a faire'
    $sortie = & powershell @args1 | Out-String
    Assert-Vrai ($sortie -notmatch 'SUPPRIME ') 'idempotent : rien de nouveau a supprimer'
} finally {
    if ($procEssai -and -not $procEssai.HasExited) { Stop-Process -Id $procEssai.Id -Force }
    if ($procEncode -and -not $procEncode.HasExited) {
        Get-CimInstance Win32_Process -Filter "ParentProcessId=$($procEncode.Id)" | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
        Stop-Process -Id $procEncode.Id -Force -ErrorAction SilentlyContinue
    }
    if (Test-Path -LiteralPath $racine) {
        Start-Sleep -Milliseconds 300
        Remove-Item -LiteralPath $racine -Recurse -Force -ErrorAction SilentlyContinue
    }
}

if ($echecs -gt 0) { Write-Host "$echecs verification(s) en echec"; exit 1 }
Write-Host 'Tout passe.'
exit 0
