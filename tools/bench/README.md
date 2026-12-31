# tools/bench — agrégation et comparaison des benchmarks (C-72)

Ce dossier tient le versant **agrégation et comparaison** du harnais C-72
(PARTIE 33). Il lit les résultats archivés sous
[`benchmarks/results/`](../../benchmarks/README.md) au format schéma 2
(PARTIE 30.4) et raisonne dessus **sans savoir quel harnais les a produits** :
criterion (crate `ax-bench`), JMH ou le harnais en jeu écrivent le même format,
et cet outil les traite tous de la même façon.

C'est le pendant multi-résultats du binaire `bench-ci` (crate `ax-bench`) : là où
`bench-ci` mesure et compare au sein d'une exécution, `bench.py` raisonne sur
l'archive entière, tous producteurs confondus.

## Usage

```bash
python tools/bench/bench.py check   [--root DIR]
python tools/bench/bench.py summary [--root DIR]
python tools/bench/bench.py compare [--root DIR] [--all | --benchmark B --platform P]
python tools/bench/bench.py import-jmh <jmh.json> --commit SHA --date ISO --cpu MODELE --os OS --cores N [--root DIR]
python tools/bench/bench.py import-mesure <rapport.json>... --commit SHA --date ISO --cpu MODELE --os OS --cores N --jvm VERSION [--root DIR]
python tools/bench/bench.py import-b25 <b25.json> --commit SHA --date ISO --cpu MODELE --os OS --cores N [--root DIR]
```

`--root` vaut `benchmarks/results` par défaut.

- **`check`** — vérifie que chaque résultat archivé porte la provenance exigée
  par R-2231 (schéma, benchmark, commit, date, OS, CPU, cœurs, version du
  harnais, échantillons bruts). Sort en erreur au premier fichier mal formé :
  un résultat sans provenance n'est pas reproductible, donc pas citable
  (R-2230). À passer en CI sur tout résultat committé.

- **`summary`** — liste les résultats par benchmark et par plateforme, avec le
  p50/p95/p99 du plus récent.

- **`compare`** — compare le p95 des deux résultats les plus récents d'une même
  plateforme. Une hausse de plus de 20 % bloque (R-2251). `--all` balaie toutes
  les paires benchmark/plateforme de l'archive.

- **`import-jmh`** — convertit une sortie JSON de JMH (`./gradlew :axion-mod:jmh
  -Pjmh.args="-rf json -rff <fichier>"`) en résultats schéma 2 et les archive.
  L'identifiant `B-xx` vient du nom de la classe (`B07FfiRoundtrip` → `B-07`), les
  échantillons bruts des `rawData` de JMH, la JVM de la sortie JMH ; la
  provenance que JMH ne connaît pas — commit, date, machine — est passée en
  argument (R-2231). Une fois importés, ces résultats se `summary`ent et se
  `compare`nt comme les autres : JMH devient un producteur de premier rang.

- **`import-mesure`** — convertit les `rapport.json` de `python tools/campagne/mesure.py --banc --spectateurs 4` (une
  course par fichier, au moins cinq : PARTIE 30.3) en résultats **B-13** (coût CPU d'encodage et d'envoi par tick,
  octets envoyés par tick, d'où octets par seconde par joueur et par assembly) et **B-16** (ce que les écouteurs de
  fin de tick d'AXION prennent, le tick entier gardé en `series`), un résultat par palier de véhicules, une exécution
  par course. Le harnais en jeu est `MesurePerformance` (contenu de développement) ; il garde chaque tick de sa fenêtre
  de 60 s, après 30 s d'établissement, sur un serveur dédié sans client et avec quatre joueurs simulés. La
  configuration archivée dit `reference_hardware: false` : un poste de développement n'est pas le matériel de
  référence (R-2252).

- **`import-b25`** — convertit le `b25.json` de `./gradlew runRenderMesureDeformation` en résultats **B-25** (coût GPU d'un
  sommet déformé), un par cas : plaque rigide, intacte, cabossée de `Q-0` à `Q-4` sur deux finesses de région, pendant le rebond,
  réparée. Un premier tour, de chauffe, n'est pas gardé. Le coût est l'écart à la
  plaque intacte, rapporté aux sommets dessinés. Un cas dont le champ n'est pas celui qu'il devait lire est refusé (R-2231).

## Benchmarks paramétrés et facettes

Un `B-xx` peut porter plusieurs mesures : B-07 mesure à la fois l'aller-retour
vide et le coût d'un transfert en lot, à plusieurs tailles. Elles partagent
l'identifiant mais se distinguent par leurs **paramètres** (`{}` d'un côté,
`{elements: N}` de l'autre). L'archivage suffixe le nom de fichier avec les
paramètres, et `summary`/`compare` regroupent par (benchmark, plateforme,
paramètres) : chaque série se compare à elle-même dans le temps, jamais une
facette à une autre.

## Cohérence avec le crate `ax-bench`

La comparaison est **identique** à celle de `ax-bench::regress` : même métrique
(p95), même seuil de 20 %, et jamais entre deux versions du harnais (ADR-111,
clé `config.harness_version`). Un même couple de résultats reçoit le même verdict
des deux côtés.

## Ce qui n'est pas ici

Les chiffres publiés proviennent de mesures sur matériel de référence documenté
(R-2252) ; cet outil sert à détecter une régression grossière, pas à publier. Il
ne mesure rien lui-même : la mesure est le rôle des harnais (criterion, JMH,
harnais en jeu), cet outil ne fait que lire et comparer ce qu'ils archivent.
