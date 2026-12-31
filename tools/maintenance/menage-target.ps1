<#
.SYNOPSIS
    Menage quotidien des dossiers `target` de Cargo (ADR-224).

.DESCRIPTION
    Supprime les `target` des copies de travail finies et des projets Rust inactifs. Tout ce qu'il retire se regenere
    au prochain build : il ne supprime donc jamais plus que de la place.

    Un `target` n'est retire que si TOUTES ces conditions tiennent :
      - il se trouve dans un projet qui est un enfant direct d'une racine listee (`-Racines`), ou dans un sous-projet de
        ce projet (profondeur 2 au plus), et ce projet a un `Cargo.toml` ;
      - c'est un vrai dossier (pas une jonction ni un lien) qui s'appelle `target` et porte la marque que Cargo y pose,
        `CACHEDIR.TAG` avec sa signature ; un autre dossier appele `target` n'est jamais touche ;
      - son fichier le plus recent a au moins `-SeuilJours` jours (`-SeuilJoursCopie` pour une copie de travail) ;
      - pour un projet qui n'est pas une copie de travail : ses sources n'ont pas bouge depuis autant de jours non plus ;
      - aucun processus de la chaine d'outils (cargo, rustc, gradle, java, l'editeur de liens, un binaire sorti de
        `target`) ne touche le projet, par sa ligne de commande, son executable, celle de ses parents ou de ses enfants ;
      - aucune ligne des fichiers de verrou du lanceur (`lancement-build*.txt`, `lancement-minecraft*.txt`, fichiers
        d'attente compris) ne nomme le projet.

    Ne sont jamais touches : `.cargo`, `.gradle` et les autres caches partages (le script ne supprime que des dossiers
    `target`), un projet sans `Cargo.toml`, tout ce qui est hors des racines, un lecteur reseau.

    Les verrous du lanceur vivent sur le PC fixe, pas sur le mini PC : sur le mini PC, passer leurs lignes par
    `-LignesVerrou` (voir docs/guides/BUILD-RUST.md). Sans verrou lisible, la detection par processus et la regle
    d'anciennete restent seules a proteger un build, et le script le dit dans son journal.

.PARAMETER Racines
    Dossiers dont les ENFANTS directs sont des projets. Par defaut : ceux de la liste qui existent sur la machine
    (`C:\srv\projet`, `D:\Mods Minecraft\AXIONENGINE`).

.PARAMETER SeuilJours
    Anciennete minimale, en jours sans modification, pour un projet qui n'est pas une copie de travail. Defaut 3.

.PARAMETER SeuilJoursCopie
    Idem pour une copie de travail (nom qui correspond a `-MotifsCopie`). Defaut : la valeur de `-SeuilJours`.

.PARAMETER MotifsCopie
    Motifs (`-like`) des noms de copies de travail. Defaut : `*-wt-*` (donc `depot-wt-*` et `AXIONENGINE-wt-*`).

.PARAMETER FichiersVerrou
    Fichiers de verrou et de file du lanceur. Defaut : `D:\verrou-minecraft\lancement-*.txt` s'ils existent.

.PARAMETER LignesVerrou
    Lignes de verrou fournies a la main (le mini PC n'a pas les fichiers du PC fixe).

.PARAMETER Journal
    Fichier de journal (ajout). Defaut : `%LOCALAPPDATA%\axion-menage-target\journal.log`, tronque a 1 Mo.

.PARAMETER DryRun
    Liste ce qui serait supprime, avec les tailles, sans rien supprimer.

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File tools\maintenance\menage-target.ps1 -DryRun
#>
[CmdletBinding()]
param(
    [string[]]$Racines,
    [int]$SeuilJours = 3,
    [int]$SeuilJoursCopie = -1,
    [string[]]$MotifsCopie = @('*-wt-*'),
    [string[]]$FichiersVerrou,
    [string[]]$LignesVerrou = @(),
    [string]$Journal,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
if ($SeuilJours -lt 1) { throw 'SeuilJours doit valoir au moins 1 : un target modifie aujourd''hui n''est jamais supprime.' }
if ($SeuilJoursCopie -lt 0) { $SeuilJoursCopie = $SeuilJours }
if ($SeuilJoursCopie -lt 1) { throw 'SeuilJoursCopie doit valoir au moins 1.' }

$signatureCache = '8a477f597d28d172789f06886806bc55'
$nomsJamaisCandidats = @('.cargo', '.gradle', '.rustup', '.git')
$exclusionsSources = @('.git', 'target', '.gradle', 'build', 'node_modules', '.idea')
$processusOutils = '^(cargo|rustc|rustdoc|rustfmt|cargo-clippy|clippy-driver|rust-analyzer|rust-lld|lld-link|link|cl|ml64|cmake|ninja|ld|sccache|gradle|gradlew|java|javaw|kotlin-compiler|python|python3)(\.exe|\.bat|\.cmd)?$'
$maintenant = Get-Date

# ----------------------------------------------------------------------------------------------------------------
# Journal
# ----------------------------------------------------------------------------------------------------------------
if (-not $Journal) {
    $base = $env:LOCALAPPDATA
    if (-not $base) { $base = [IO.Path]::GetTempPath() }
    $Journal = Join-Path $base 'axion-menage-target\journal.log'
}
$dossierJournal = Split-Path -Parent $Journal
if ($dossierJournal -and -not (Test-Path -LiteralPath $dossierJournal)) { New-Item -ItemType Directory -Path $dossierJournal -Force | Out-Null }
if ((Test-Path -LiteralPath $Journal) -and ((Get-Item -LiteralPath $Journal).Length -gt 1MB)) {
    $fin = Get-Content -LiteralPath $Journal -Tail 2000
    Set-Content -LiteralPath $Journal -Value $fin -Encoding UTF8
}

function Write-Trace {
    param([string]$Niveau, [string]$Message)
    $ligne = '{0:yyyy-MM-dd HH:mm:ss} | {1,-9} | {2}' -f (Get-Date), $Niveau, $Message
    Write-Host $ligne
    Add-Content -LiteralPath $Journal -Value $ligne -Encoding UTF8
}

function Format-Taille {
    param([long]$Octets)
    if ($Octets -ge 1GB) { return ('{0:N2} Go' -f ($Octets / 1GB)) }
    if ($Octets -ge 1MB) { return ('{0:N1} Mo' -f ($Octets / 1MB)) }
    return ('{0:N0} Ko' -f ($Octets / 1KB))
}

# ----------------------------------------------------------------------------------------------------------------
# Parcours d'arbre : taille et fichier le plus recent. Ne suit jamais une jonction ni un lien symbolique.
# ----------------------------------------------------------------------------------------------------------------
function Get-CheminLong {
    param([string]$Chemin)
    if ($Chemin.StartsWith('\\?\')) { return $Chemin }
    if ($Chemin.StartsWith('\\')) { return '\\?\UNC\' + $Chemin.Substring(2) }
    return '\\?\' + $Chemin
}

function Measure-Arbre {
    param(
        [string]$Chemin,
        [string[]]$Exclure = @(),
        [Nullable[datetime]]$ArreterSiPlusRecentQue = $null
    )
    $taille = [long]0
    $fichiers = 0
    $recent = [datetime]::MinValue
    $erreurs = 0
    $pile = New-Object 'System.Collections.Generic.Stack[string]'
    $pile.Push((Get-CheminLong $Chemin))
    while ($pile.Count -gt 0) {
        $courant = $pile.Pop()
        try {
            $entrees = (New-Object IO.DirectoryInfo $courant).GetFileSystemInfos()
        } catch {
            $erreurs++
            continue
        }
        foreach ($e in $entrees) {
            if ($e.Attributes -band [IO.FileAttributes]::ReparsePoint) { continue }
            if ($e.Attributes -band [IO.FileAttributes]::Directory) {
                if ($Exclure -contains $e.Name) { continue }
                $pile.Push($e.FullName)
            } else {
                $fichiers++
                $taille += $e.Length
                if ($e.LastWriteTime -gt $recent) { $recent = $e.LastWriteTime }
                if ($null -ne $ArreterSiPlusRecentQue -and $recent -gt $ArreterSiPlusRecentQue) {
                    return [pscustomobject]@{ Taille = $taille; Fichiers = $fichiers; Recent = $recent; Erreurs = $erreurs }
                }
            }
        }
    }
    return [pscustomobject]@{ Taille = $taille; Fichiers = $fichiers; Recent = $recent; Erreurs = $erreurs }
}

# ----------------------------------------------------------------------------------------------------------------
# Racines
# ----------------------------------------------------------------------------------------------------------------
if (-not $Racines -or $Racines.Count -eq 0) {
    $Racines = @('C:\srv\projet', 'D:\Mods Minecraft\AXIONENGINE') | Where-Object { Test-Path -LiteralPath $_ -PathType Container }
}

$racinesValides = @()
foreach ($r in $Racines) {
    if (-not (Test-Path -LiteralPath $r -PathType Container)) { Write-Trace 'IGNORE' "racine absente : $r"; continue }
    $complet = (Get-Item -LiteralPath $r).FullName.TrimEnd('\')
    if ($complet.StartsWith('\\')) { Write-Trace 'IGNORE' "racine reseau (UNC) refusee : $complet"; continue }
    try {
        $lecteur = New-Object IO.DriveInfo ($complet.Substring(0, 1))
        if ($lecteur.DriveType -eq [IO.DriveType]::Network) { Write-Trace 'IGNORE' "racine sur un lecteur reseau refusee : $complet"; continue }
    } catch {
        Write-Trace 'IGNORE' "lecteur de la racine illisible : $complet"
        continue
    }
    $racinesValides += $complet
}
if ($racinesValides.Count -eq 0) { Write-Trace 'ERREUR' 'aucune racine utilisable'; exit 2 }

# ----------------------------------------------------------------------------------------------------------------
# Verrous du lanceur
# ----------------------------------------------------------------------------------------------------------------
if (-not $FichiersVerrou) {
    $dossierVerrou = 'D:\verrou-minecraft'
    if (Test-Path -LiteralPath $dossierVerrou) {
        $FichiersVerrou = @(Get-ChildItem -LiteralPath $dossierVerrou -Filter 'lancement-*.txt' -File -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
    }
}
$lignesVerrouLues = New-Object System.Collections.Generic.List[string]
$fichiersLus = 0
foreach ($f in $FichiersVerrou) {
    if (-not (Test-Path -LiteralPath $f)) { continue }
    $fichiersLus++
    foreach ($l in (Get-Content -LiteralPath $f -ErrorAction SilentlyContinue)) {
        if ($l -and $l.Trim().Length -gt 0) { $lignesVerrouLues.Add($l.Trim()) }
    }
}
foreach ($l in $LignesVerrou) { if ($l -and $l.Trim().Length -gt 0) { $lignesVerrouLues.Add($l.Trim()) } }
$verrousConnus = ($fichiersLus -gt 0) -or ($LignesVerrou.Count -gt 0)

# ----------------------------------------------------------------------------------------------------------------
# Processus : on prend un instantane, sans les ancetres du script lui-meme (la tache planifiee qui le lance porte
# son propre chemin dans sa ligne de commande).
# ----------------------------------------------------------------------------------------------------------------
$tousProcessus = @(Get-CimInstance Win32_Process)
$parPid = @{}
$enfantsDe = @{}
foreach ($p in $tousProcessus) {
    $parPid[[int]$p.ProcessId] = $p
    $pere = [int]$p.ParentProcessId
    if (-not $enfantsDe.ContainsKey($pere)) { $enfantsDe[$pere] = New-Object System.Collections.Generic.List[object] }
    $enfantsDe[$pere].Add($p)
}
$miens = New-Object 'System.Collections.Generic.HashSet[int]'
$cur = [int]$PID
for ($i = 0; $i -lt 32 -and $parPid.ContainsKey($cur) -and -not $miens.Contains($cur); $i++) {
    [void]$miens.Add($cur)
    $cur = [int]$parPid[$cur].ParentProcessId
}

function Get-TexteProcessus {
    param($Proc)
    $cl = [string]$Proc.CommandLine
    $texte = $cl + ' ' + ([string]$Proc.ExecutablePath)
    # le lanceur passe ses commandes au mini PC par `powershell -EncodedCommand <base64>` : le dossier du build n'est
    # lisible qu'une fois decode (UTF-16 LE)
    if ($cl -match '(?i)\s-e(?:nc(?:odedcommand)?)?\s+([A-Za-z0-9+/=]{16,})') {
        try { $texte += ' ' + [Text.Encoding]::Unicode.GetString([Convert]::FromBase64String($Matches[1])) } catch { }
    }
    return $texte
}

function Find-ProcessusTouchant {
    param([string]$CheminProjet)
    $nu = $CheminProjet.TrimEnd('\')
    # le chemin du projet, suivi d'un caractere qui ne prolonge pas un nom (AXIONENGINE ne doit pas matcher AXIONENGINE-wt-x)
    $motif = '(?i)(' + [regex]::Escape($nu) + '|' + [regex]::Escape($nu.Replace('\', '/')) + ')(?![\w.-])'
    $cle = $nu + '\'
    $trouves = @()
    foreach ($p in $tousProcessus) {
        $id = [int]$p.ProcessId
        if ($miens.Contains($id)) { continue }
        $exe = [string]$p.ExecutablePath
        $estOutil = $p.Name -match $processusOutils
        $dansProjet = $exe -and $exe.StartsWith($cle, [StringComparison]::OrdinalIgnoreCase)
        if (-not ($estOutil -or $dansProjet)) { continue }
        $textes = New-Object System.Collections.Generic.List[string]
        $textes.Add((Get-TexteProcessus $p))
        # parents (ligne de commande du shell qui a fait `cd dossier; cargo ...`), sans les miens
        $a = [int]$p.ParentProcessId
        for ($i = 0; $i -lt 6 -and $parPid.ContainsKey($a) -and -not $miens.Contains($a); $i++) {
            $textes.Add((Get-TexteProcessus $parPid[$a]))
            $a = [int]$parPid[$a].ParentProcessId
        }
        # enfants (rustc lance par cargo porte les chemins), sur deux niveaux
        if ($enfantsDe.ContainsKey($id)) {
            foreach ($c in $enfantsDe[$id]) {
                if ($miens.Contains([int]$c.ProcessId)) { continue }
                $textes.Add((Get-TexteProcessus $c))
                if ($enfantsDe.ContainsKey([int]$c.ProcessId)) {
                    foreach ($g in $enfantsDe[[int]$c.ProcessId]) { $textes.Add((Get-TexteProcessus $g)) }
                }
            }
        }
        foreach ($t in $textes) {
            if ($t -match $motif) {
                $trouves += ('{0} (pid {1})' -f $p.Name, $id)
                break
            }
        }
    }
    return $trouves
}

function Find-LigneVerrou {
    param([string[]]$Jetons)
    foreach ($l in $lignesVerrouLues) {
        foreach ($j in $Jetons) {
            if ($j -and $l.IndexOf($j, [StringComparison]::OrdinalIgnoreCase) -ge 0) { return $l }
        }
    }
    return $null
}

# ----------------------------------------------------------------------------------------------------------------
# Inventaire des candidats
# ----------------------------------------------------------------------------------------------------------------
function Test-CibleTarget {
    param([string]$Chemin)
    if ((Split-Path -Leaf $Chemin) -ne 'target') { return $false }
    if (-not (Test-Path -LiteralPath $Chemin -PathType Container)) { return $false }
    $item = Get-Item -LiteralPath $Chemin -Force
    if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { return $false }
    $tag = Join-Path $Chemin 'CACHEDIR.TAG'
    if (-not (Test-Path -LiteralPath $tag -PathType Leaf)) { return $false }
    $contenu = Get-Content -LiteralPath $tag -TotalCount 3 -ErrorAction SilentlyContinue
    return (($contenu -join "`n") -match $signatureCache)
}

function Get-TargetsDuProjet {
    param([string]$Projet)
    $liste = @()
    $dossiers = @($Projet)
    foreach ($n1 in (Get-ChildItem -LiteralPath $Projet -Directory -Force -ErrorAction SilentlyContinue)) {
        if (($exclusionsSources + $nomsJamaisCandidats) -contains $n1.Name) { continue }
        if (Test-Path -LiteralPath (Join-Path $n1.FullName 'Cargo.toml')) { $dossiers += $n1.FullName }
        foreach ($n2 in (Get-ChildItem -LiteralPath $n1.FullName -Directory -Force -ErrorAction SilentlyContinue)) {
            if (($exclusionsSources + $nomsJamaisCandidats) -contains $n2.Name) { continue }
            if (Test-Path -LiteralPath (Join-Path $n2.FullName 'Cargo.toml')) { $dossiers += $n2.FullName }
        }
    }
    foreach ($d in $dossiers) {
        $t = Join-Path $d 'target'
        if (Test-CibleTarget $t) { $liste += $t }
    }
    return $liste
}

$mode = if ($DryRun) { 'ESSAI A BLANC (rien n''est supprime)' } else { 'REEL' }
Write-Trace 'DEBUT' ("menage-target, {0} ; racines : {1} ; seuil {2} j (copies {3} j) ; {4} ligne(s) de verrou lue(s) dans {5} fichier(s)" -f $mode, ($racinesValides -join ', '), $SeuilJours, $SeuilJoursCopie, $lignesVerrouLues.Count, $fichiersLus)
if (-not $verrousConnus) {
    Write-Trace 'NOTE' 'aucun fichier ni ligne de verrou : seuls les processus et l''anciennete protegent un build en cours.'
}

$resultats = @()
$totalLiberable = [long]0
$totalLibere = [long]0
$totalGarde = [long]0
$echecs = 0

foreach ($racine in $racinesValides) {
    foreach ($projet in (Get-ChildItem -LiteralPath $racine -Directory -Force -ErrorAction SilentlyContinue)) {
        if ($nomsJamaisCandidats -contains $projet.Name) { continue }
        if (-not (Test-Path -LiteralPath (Join-Path $projet.FullName 'Cargo.toml'))) { continue }   # pas identifie comme Rust
        if ($projet.Attributes -band [IO.FileAttributes]::ReparsePoint) { continue }

        $targets = @(Get-TargetsDuProjet $projet.FullName)
        if ($targets.Count -eq 0) { continue }

        $estCopie = $false
        foreach ($m in $MotifsCopie) { if ($projet.Name -like $m) { $estCopie = $true } }
        $seuil = if ($estCopie) { $SeuilJoursCopie } else { $SeuilJours }
        $genre = if ($estCopie) { 'copie' } else { 'projet' }
        $limite = $maintenant.AddDays(-$seuil)

        # nom du projet dans les fichiers de verrou : `depot*` vit sous `...\AXIONENGINE\`, `X-wt-y` est une copie de X
        $nomProjet = $projet.Name -replace '-wt-.*$', ''
        if ($projet.Name -like 'depot*') { $nomProjet = Split-Path -Leaf $projet.Parent.FullName }
        $jetons = @($nomProjet, $projet.FullName)
        if ($projet.Name -notlike 'depot*') { $jetons += $projet.Name }

        $activiteSources = $null
        foreach ($cible in $targets) {
            $mesure = Measure-Arbre -Chemin $cible
            $taille = $mesure.Taille
            $recent = $mesure.Recent
            if ($mesure.Fichiers -eq 0) { $recent = (Get-Item -LiteralPath $cible -Force).LastWriteTime }
            $ageJours = ($maintenant - $recent).TotalDays
            $raison = $null

            if ($recent -gt $limite) {
                $raison = ('modifie il y a {0:N1} j (seuil {1} j)' -f $ageJours, $seuil)
            }
            if (-not $raison) {
                $lv = Find-LigneVerrou $jetons
                if ($lv) { $raison = "nomme par un verrou du lanceur : $lv" }
            }
            if (-not $raison) {
                $pr = @(Find-ProcessusTouchant $projet.FullName)
                if ($pr.Count -gt 0) { $raison = 'processus en cours : ' + ($pr -join ', ') }
            }
            if (-not $raison -and -not $estCopie) {
                if ($null -eq $activiteSources) {
                    $activiteSources = Measure-Arbre -Chemin $projet.FullName -Exclure $exclusionsSources -ArreterSiPlusRecentQue $limite
                }
                if ($activiteSources.Recent -gt $limite) {
                    $raison = ('projet actif : sources modifiees il y a {0:N1} j' -f (($maintenant - $activiteSources.Recent).TotalDays))
                }
            }

            $res = [ordered]@{
                Projet = $projet.Name; Genre = $genre; Cible = $cible; Taille = $taille; AgeJours = [math]::Round($ageJours, 1)
                Decision = 'GARDE'; Raison = $raison; Libere = [long]0
            }

            if ($raison) {
                $totalGarde += $taille
                Write-Trace 'GARDE' ("{0} | {1} | {2} | {3}" -f $cible, (Format-Taille $taille), $genre, $raison)
            } elseif ($DryRun) {
                $res.Decision = 'SERAIT SUPPRIME'
                $res.Raison = ('inactif depuis {0:N1} j' -f $ageJours)
                $totalLiberable += $taille
                Write-Trace 'SUPPRIMERAIT' ("{0} | {1} | {2} | inactif depuis {3:N1} j ({4} fichiers)" -f $cible, (Format-Taille $taille), $genre, $ageJours, $mesure.Fichiers)
            } else {
                # derniere verification juste avant d'agir : un build a pu demarrer pendant la mesure
                $pr2 = @(Find-ProcessusTouchant $projet.FullName)
                $lv2 = Find-LigneVerrou $jetons
                if ($pr2.Count -gt 0 -or $lv2) {
                    $res.Raison = 'un build a demarre pendant la mesure'
                    $totalGarde += $taille
                    Write-Trace 'GARDE' ("{0} | {1} | {2} | {3}" -f $cible, (Format-Taille $taille), $genre, $res.Raison)
                } else {
                    try {
                        [IO.Directory]::Delete((Get-CheminLong $cible), $true)
                        $apres = 0
                        $res.Decision = 'SUPPRIME'
                    } catch {
                        $echecs++
                        $res.Decision = 'ECHEC'
                        $res.Raison = $_.Exception.Message
                        $apres = (Measure-Arbre -Chemin $cible).Taille
                    }
                    $libere = $taille - $apres
                    $res.Libere = $libere
                    $totalLibere += $libere
                    if ($res.Decision -eq 'SUPPRIME') {
                        $res.Raison = ('inactif depuis {0:N1} j' -f $ageJours)
                        Write-Trace 'SUPPRIME' ("{0} | {1} liberes | {2} | inactif depuis {3:N1} j" -f $cible, (Format-Taille $libere), $genre, $ageJours)
                    } else {
                        Write-Trace 'ECHEC' ("{0} | {1} liberes sur {2} | {3}" -f $cible, (Format-Taille $libere), (Format-Taille $taille), $res.Raison)
                    }
                }
            }
            $resultats += [pscustomobject]$res
        }
    }
}

if ($DryRun) {
    Write-Trace 'FIN' ("essai a blanc : {0} serait libere ; {1} garde" -f (Format-Taille $totalLiberable), (Format-Taille $totalGarde))
} else {
    Write-Trace 'FIN' ("{0} libere ; {1} garde ; {2} echec(s)" -f (Format-Taille $totalLibere), (Format-Taille $totalGarde), $echecs)
}
$resultats | Select-Object Decision, Projet, Genre, @{ n = 'Taille'; e = { Format-Taille $_.Taille } }, AgeJours, Raison | Format-Table -AutoSize | Out-String -Width 250 | Write-Host
if ($echecs -gt 0) { exit 1 }
exit 0
