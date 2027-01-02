# Leçons

Une ligne par piège rencontré, avec la règle qui évite de le revivre.
Format : `[date] | ce qui a mal tourné | règle`.

À relire au démarrage de chaque session, avant de toucher au code.

---

## Build et outillage

**[2026-09-09] | `processResources` a échoué sur `mods.toml` avec
`Unexpected input: '(' @ line 1` | Ne jamais écrire `${` dans un fichier traité
par `expand` de Gradle, commentaires compris.**

La tâche `processResources` passe `META-INF/mods.toml` et `pack.mcmeta` au
`SimpleTemplateEngine` de Groovy, qui évalue **toute** séquence `${...}` comme
du code, y compris dans une ligne de commentaire. Le commentaire
« les valeurs `${...}` sont développées au build » suffisait à casser le build.
Écrire « les valeurs entre accolades » ou échapper en `\${`.

**[2026-09-09] | `cargo metadata` a échoué avec `os error 123` sur
`crates\*\Cargo.toml` | Un workspace Cargo dont le glob de membres ne
correspond à aucun crate est invalide sous Windows.**

`members = ["crates/*"]` sur un dossier `crates/` vide fait échouer toute
commande cargo. Tant qu'aucun crate n'existe, écrire `members = []`, puis
repasser au glob dès le premier crate créé — le glob les reprend alors tous
automatiquement.

**[2026-09-09] | `rtk git commit -F -` a avorté sur « empty commit message » |
Ne pas passer de message de commit par l'entrée standard à travers `rtk`.**

Le wrapper `rtk` ne relaie pas stdin jusqu'à git. Écrire le message dans un
fichier temporaire du répertoire de travail temporaire de session, puis
`rtk git commit -F <fichier>`.

**[2026-09-09] | Un heredoc bash contenant beaucoup d'apostrophes françaises a
été coupé par `unexpected EOF while looking for matching quote` | Écrire les
fichiers de texte français avec l'outil d'écriture, pas avec un heredoc.**

Les apostrophes de « l'index », « n'existe », « d'allocations » finissent par
casser le quoting du wrapper de shell sur les gros contenus. Les heredocs
restent adaptés au code et aux fichiers courts sans apostrophes.

---

## Méthode

**[2026-09-09] | `axion.mixins.json` a été écrit avec
`"compatibilityLevel": "JAVA_17"`, alors que la base de connaissances documentait
déjà que Forge 47 plafonne à `JAVA_16` | Consulter `D:\BDC` **avant** d'écrire un
fichier de configuration Forge, pas après.**

Sur Forge 47, la version de Mixin embarquée plafonne à `JAVA_13` et son service
annonce `JAVA_16` ; déclarer `JAVA_17` produit un avertissement au lancement,
même si le mod est bien compilé pour Java 17. La version du langage et le niveau
de compatibilité de Mixin sont deux échelles indépendantes. Le fait était déjà
consigné dans `D:\BDC` — la relecture du coffre aurait évité l'aller-retour.
Voir `Minecraft/compatibilityLevel des mixins sur Forge 47`.

---

## Code

**[2026-09-09] | Le profil release portait `panic = "abort"`, que R-312 interdit
explicitement | Ne pas poser d'option de profil de compilation « par réflexe
d'optimisation » sans la confronter au cahier des charges.**

`abort` avait été mis en M0.1 avec `lto` et `codegen-units = 1`, comme un
réglage de performance banal. Mais chaque point d'entrée FFI doit être
enveloppé dans `catch_unwind` pour qu'aucune panic ne traverse la frontière
(INV-05) : avec `abort`, le processus meurt avant toute capture, et le jeu
crasherait au lieu de basculer en `DISABLED`. Le réglage annulait donc une
garantie centrale, sans rien casser de visible — aucun test ne l'aurait montré
avant le premier vrai panic en production.

**[2026-09-09] | La détection de plateforme classait macOS comme Windows :
`"darwin".contains("win")` est vrai | Ne jamais identifier un système par une
sous-chaîne courte sans vérifier l'ordre des tests.**

`os.name` vaut `Darwin` sur certaines JVM macOS. Un test `contains("win")` placé
avant celui de macOS l'attrape, et la plateforme était refusée — aucun binaire
Windows ARM n'existant. Corrigé en testant macOS d'abord et Windows par
`startsWith("windows")`.

Le test l'a attrapé parce que la table des cas contenait `Darwin` en plus de
`Mac OS X` : **une table de plateformes ne vaut que par les valeurs réellement
rapportées par les JVM**, pas par celles qu'on suppose.

**[2026-09-10] | Un test d'intégration importait `ax_ffi::` et ne compilait pas |
Le crate `ax-ffi` produit une bibliothèque nommée `axion_native` : c'est ce nom
qu'on importe, pas celui du paquet.**

`[lib] name = "axion_native"` est imposé par R-420, qui exige un nom de
bibliothèque propre au projet. Le nom du paquet Cargo et celui de la
bibliothèque sont alors deux choses distinctes, et c'est le second que voient
`use` et le linker.

**[2026-09-10] | Un fichier Java généré est sorti avec neuf espaces
d'indentation parasites sur chaque ligne | Dans un générateur de code, assembler
des lignes plutôt qu'un littéral à continuations `\`.**

Les continuations de ligne d'un littéral Rust recopient l'indentation du source
dans la chaîne produite. Assembler un `Vec<String>` puis le joindre n'a pas ce
défaut, et se relit mieux. Le fichier compilait quand même : seule l'inspection
visuelle l'a montré — d'où l'intérêt de relire une sortie générée au moins une
fois.

**[2026-09-10] | Les codes d'erreur `E-1005` et `E-1006` avaient été inventés en
M0.2 ; T-023 les a trouvés dès son écriture | Ne jamais attribuer un identifiant
normatif que le cahier des charges ne définit pas.**

L'obligation 4.8 veut que tout nouveau code figure à l'ANNEXE A.1. Le cahier des
charges étant gelé, cette voie est fermée : un code inventé produit un message
qu'aucun utilisateur ne peut rechercher et qu'aucun support ne sait expliquer.
La conduite juste est de réutiliser un code existant s'il est sémantiquement
exact, sinon de n'en attribuer aucun — et d'écrire un ADR
(`docs/decisions/ADR-102.md`).

La leçon vaut au-delà des codes d'erreur : `R-`, `T-`, `INV-` et les autres
familles se citent, elles ne s'inventent pas.

**[2026-09-10] | `validateJar` signalait une empreinte manquante alors que le
fichier `.sha256` était bien dans le JAR | En Groovy, `List<String>.contains(GString)`
est toujours faux.**

`entries.contains("${lib}.sha256")` interpole en `GString`, dont `equals` avec une
`String` renvoie faux. Le test échouait donc sur un artefact correct. Concaténer
— `lib + '.sha256'` — ou appeler `.toString()`. Le piège vaut pour toute
comparaison, pas seulement `contains`.

**[2026-09-10] | Un test JUnit a échoué sur « Failed to delete temp directory »
après avoir chargé la bibliothèque native | Une bibliothèque chargée par
`System.load` reste verrouillée par la JVM jusqu'à sa fin.**

Sous Windows, son fichier ne peut plus être supprimé, et `@TempDir` échoue en
tentant de vider le répertoire. Utiliser `@TempDir(cleanup = CleanupMode.NEVER)`
pour un test qui charge réellement, et un binder simulé partout ailleurs.

C'est aussi la raison d'être du chemin versionné par empreinte
(`<racine>/axion/native/<sha256>/`) : une mise à jour n'a jamais à écraser un
fichier que la JVM tient peut-être encore ouvert.

**[2026-09-10] | Deux constructions du même code produisaient deux JAR
différents | Le manifeste portait un `Implementation-Timestamp`, hérité du
modèle MDK.**

R-2342 impose un build reproductible. Une date d'assemblage suffit à rendre deux
artefacts du même code différents, donc à priver toute empreinte publiée de sa
valeur. Retiré, avec `preserveFileTimestamps = false` et
`reproducibleFileOrder = true` sur les archives. La vérification tient en deux
constructions et une comparaison de SHA-256.

**[2026-09-10] | Le mod ne se chargeait plus : `NoSuchMethodException:
AxionForgeEntrypoint.<init>()` | Sur Forge 47, le bus d'événements ne s'injecte
pas dans le constructeur du mod.**

`FMLJavaModLoadingContext.get().getModEventBus()` est marqué déprécié, et j'avais
« corrigé » l'avertissement en déclarant un constructeur prenant `IEventBus` —
forme valable sur des versions ultérieures, absente de Forge 47. Le mod
échouait au chargement, ce qu'aucun test n'aurait montré : seul un lancement
réel le révèle.

**Un avertissement de dépréciation n'autorise pas à employer une API absente de
la version visée.**

**[2026-09-10] | Gradle a refusé le build : deux tâches se disputaient
`build/natives` | ForgeGradle y extrait déjà les natifs de LWJGL avec sa propre
tâche `extractNatives`.**

Le répertoire d'AXION s'appelle désormais `build/axion-natives`. Gradle a
raison de refuser : sans dépendance déclarée, l'ordre des deux tâches n'est pas
garanti, et le résultat aurait pu être correct un jour sur deux.

**[2026-09-10] | Le premier démarrage réel du serveur a signalé `E-2003` à
l'arrêt | Le bootstrap acquérait un tampon de contrôle sans jamais le rendre.**

Le bilan d'allocations de R-322, écrit une heure plus tôt, a trouvé son premier
défaut dès sa première exécution en conditions réelles. Le tampon est maintenant
relâché après vérification, et un test de non-régression le couvre. Le protocole
veut de toute façon qu'on acquière à chaque tick plutôt que de conserver une vue.

---

## Structure du projet

**[2026-09-09] | Le MDK Forge a été généré avec `mod_id=axionengine` et
`fr.eriniumgroup.axionengine`, alors que le CDC impose `axion` et `dev.axion` |
Vérifier l'identité du mod contre le CDC avant d'écrire la moindre classe.**

Le `mod_id` entre dans les espaces de noms `assets/`, `data/`, les
`ResourceLocation` et les clés NBT persistées : le changer après coup casse les
mondes existants. Corrigé avant tout code — voir `docs/decisions/ADR-100.md`
pour la tension R-401 / PARTIE 33 sur le point d'entrée.

## 2026-09-10 | Un événement d'arrêt ne dit pas toujours que le processus s'arrête

`ServerStoppingEvent` était traité comme la fin du jeu. Sur un client, il n'est
que la fin d'un monde solo : le contexte natif était fermé au retour au menu
principal, et AXION restait mort pour toute la session, sans erreur ni message.

**Règle.** Sur un client, tout ce qui touche au serveur décrit une *session*,
pas le processus. La fin du processus, c'est `GameShuttingDownEvent`, émis des
deux côtés — et Forge l'émet **après** `ServerStoppingEvent` sur un serveur
dédié, l'inverse de ce que laisse croire la lecture du bytecode de
`DedicatedServer.stopServer`. Vérifier l'ordre réel dans un log, pas le déduire.

**Corollaire.** Les états d'un cycle de vie qu'aucun événement n'atteint sont
des états morts : `RUNNING_CLIENT` existait depuis M0.1 sans que rien n'y mène.
Chercher, pour chaque état déclaré, l'événement qui y fait entrer.

## 2026-09-10 | Une structure qui traverse la frontière n'est pas un registre

La structure `Budgets` de DM-18 avait l'air d'être la liste des budgets. Elle en
porte dix-sept sur vingt : c'est le sous-ensemble qui traverse la frontière avec
le profil de qualité, pas le registre. Trois budgets seraient restés hors audit.

**Règle.** Avant de prendre une structure du cahier des charges pour une liste
de référence, chercher la **table** qui l'énumère — ici la PARTIE 25.2. Une
structure sert un transport ; une table sert un inventaire. Écrire l'audit dans
les deux sens le montre tout de suite : « tout élément de la liste est dans le
code » ne suffit pas, il faut aussi « tout élément du code est dans la liste ».

**Corollaire.** Deux listes qu'on écrit soi-même ne se valident pas l'une
l'autre. Le test qui compte est celui qui compare le code à la source figée.

## 2026-09-11 | Une plage écrite dans une annexe n'est pas deux valeurs

T-023 vérifie que tout code `E-xxxx` cité dans le code figure à l'ANNEXE A.1.
Il en extrayait les codes par expression régulière — et lisait
`E-3020..E-3060` comme deux codes isolés. Les trente-neuf codes intermédiaires
passaient pour non documentés, alors que la ligne les déclare précisément
ensemble.

**Règle.** Un test qui lit une source figée doit lire sa **notation**, pas
seulement ses jetons. Une plage, un « et suivants », un renvoi : chacun demande
d'être compris, sinon le test refuse ce que la source autorise — et l'on finit
par contourner le test au lieu de le corriger.

## 2026-09-11 | Un événement de plateforme n'arrive pas quand on le croit

La découverte d'assets exigeait que le cycle de vie soit « en cours ». Forge
émet `AddReloadListenerEvent` AVANT `ServerStartingEvent` : la condition n'était
jamais vraie, et la découverte passait à côté à chaque démarrage sans qu'aucune
erreur ne le dise.

**Règle.** Avant de conditionner un traitement à une phase, vérifier dans un log
réel l'ordre des événements qui la produisent. L'ordre supposé est faux une fois
sur deux, et l'erreur est silencieuse : il ne se passe rien, ce qui ressemble à
« il n'y avait rien à faire ».

**Corollaire.** Un traitement qui réussit doit le dire, pas seulement échouer
bruyamment. Un silence ne distingue pas un travail réussi d'un travail qui n'a
pas eu lieu — c'est en ajoutant une ligne de compte rendu que le défaut est
apparu.

---

## 2026-09-11 | Un garde-fou à l'entrée ne garantit pas la sortie

`quantize_i8` et `dequantize_i8` refusaient tous les deux un pas non fini, nul ou
négatif, et le module promettait en toutes lettres de ne jamais rendre de valeur
non finie. Les deux mentaient.

`v / step` déborde quand le pas est subnormal : le quotient devient un infini,
que `clamp` ramène à sa borne **basse** — une valeur franchement positive
quantifiait donc en pas franchement négatif, c'est-à-dire en son opposé.
`dequantize_i8` rendait un infini dès que `128 × pas` n'entrait plus dans un
`f32`. Aucun des deux n'était atteignable par une entrée plausible, et aucun test
écrit à partir de la formule ne les voyait.

**Règle.** Quand une fonction promet quelque chose sur sa **sortie**, la vérifier
sur les extrêmes du **type**, pas sur ceux de l'usage attendu : subnormaux,
`f32::MAX`, `i8::MIN`, infinis, `NaN`, et les valeurs à un ULP d'une frontière.
Les deux défauts ci-dessus ont été trouvés en dressant cette liste pour les
vecteurs d'or — avant d'exécuter quoi que ce soit.

**Corollaire.** `i8::MIN` vaut `-128` quand la quantification n'émet que `-127`.
Un garde-fou en sortie se raisonne à partir de ce que le type admet, car la
valeur peut venir d'un fichier plutôt que du moteur.

---

## 2026-09-11 | Un fichier d'or ne tire pas ses entrées de ce qu'il fige

Le générateur des 10 000 vecteurs d'or de C-16 aurait pu tirer ses entrées avec
`DetRng`. Il aurait alors suffi de modifier `DetRng` pour que **toutes** les
lignes du fichier changent à la régénération suivante, et la différence entre
deux versions de l'artefact — la seule chose qui dise ce qui a bougé — serait
devenue illisible.

**Règle.** Les entrées d'un fichier de référence viennent d'une source
indépendante de ce qu'il fige : ici un xorshift écrit en clair dans le
générateur. La différence entre deux versions est alors exactement la liste des
sorties qui ont changé.

**Corollaire.** Le fichier porte la version dans son nom
(`kernel-v1.txt`). Incrémenter `DET_KERNEL_VERSION` sans régénérer laisse le
rejeu sans fichier, donc en échec : un noyau qui change ne peut pas rester sans
vecteurs à jour.

---

## 2026-09-11 | `write_text` de Python réécrit les fins de ligne sous Windows

Trois fichiers sont passés en CRLF sans que rien ne le signale, parce que
`pathlib.Path.write_text` applique la traduction de fins de ligne de la
plateforme. Le dépôt a `core.autocrlf=true`, donc `git status` ne montrait rien
d'anormal — la conversion se voyait seulement en lisant les octets.

**Règle.** Pour modifier un fichier du dépôt en Python, lire et écrire en
**binaire** (`read_bytes` / `write_bytes`) et gérer les fins de ligne
explicitement : les normaliser en saut simple pour éditer, restituer le style
d'origine à l'écriture. `tasks/todo.md` et `tasks/lessons.md` sont en CRLF — le
premier avec BOM —, la plupart des autres fichiers en LF.

---

## 2026-09-11 | `gradlew` n'avait pas son bit d'exécution

Le dépôt a été initialisé sous Windows, où le bit d'exécution n'existe pas. Git
a donc enregistré `gradlew` en mode `100644`. Tant que le build ne tourne que
sur cette machine, rien ne le dit : `gradlew.bat` prend le relais. Le premier
runner Linux, lui, aurait répondu `./gradlew: Permission denied` — et l'erreur
n'aurait désigné ni le dépôt, ni Windows, ni le mode du fichier.

**Règle.** Avant d'ajouter un job de CI qui exécute un script du dépôt, vérifier
son mode : `git ls-files -s <script>` doit rendre `100755`. Se corrige par
`git update-index --chmod=+x <script>`, et le mode voyage alors dans le commit.

**Corollaire.** La même question se pose pour tout ce qu'un dépôt né sous
Windows exécute ailleurs : scripts d'outillage, crochets, entrypoints.

---

## 2026-09-11 | Un autotest qui se cherche dans sa propre définition ne prouve rien

`tools/ci/lint_no_fiction.py` s'exclut du balayage — il contient forcément les
motifs qu'il traque. Pour boucher ce trou, la première version vérifiait que
chaque expression régulière se reconnaissait dans le fichier. C'était creux : le
fichier contient le texte de l'expression, donc une expression **mal écrite** s'y
reconnaissait tout aussi bien. La mutation l'a montré — `\bFIXMEZZZ\b` passait au
vert.

**Règle.** Un autotest se juge sur des exemples écrits **indépendamment** de ce
qu'ils testent, et dans les deux sens : une liste de cas qui doivent être
attrapés, une liste de cas légitimes qui ne doivent pas l'être. La seconde n'est
pas un luxe : un motif trop large est pire qu'absent, parce qu'on finit par le
contourner.

**Corollaire.** C'est la liste des innocents qui a fait apparaître que
`\bplaceholder\b` ne reconnaissait pas `PLACEHOLDER_ROUGE` — la limite de mot
échoue devant un tiret bas. Le motif était trop étroit, et seule une mesure
extérieure pouvait le dire.

---

## 2026-09-11 | Un « ok » de `rtk git push` ne prouve pas que le commit est parti

Un second commit a été poussé, la sortie a affiché `ok`, et le dépôt distant est
resté sur le premier. Rien ne l'aurait dit : c'est la CI, restée sur l'ancien
commit, qui a trahi l'affaire — le correctif poussé n'y changeait rien puisqu'il
n'y était pas.

`rtk` compacte la sortie des commandes, et la compaction ne distingue pas
toujours ce qui a réussi de ce qui n'a rien fait. Le risque est propre à la règle
qu'on suit ici : « pousser dans la foulée de chaque commit » n'a de valeur que si
la poussée a eu lieu.

**Règle.** Après un push, constater l'état distant plutôt que lire la sortie :

```bash
git ls-remote origin <branche>
```

Le SHA rendu doit être celui de `git rev-parse HEAD`. En cas de doute, repasser
par `git push` sans `rtk` : sa sortie nomme explicitement l'avance de référence
(`d6e06b0..9fbd349`).

---

## 2026-09-11 | Un analyseur tiers panique sur ce qu'il ne modélise pas

La première campagne de fuzzing, dix minutes par cible, a trouvé deux paniques.
Aucune dans notre code, les deux dans des dépendances :

- `gltf` 1.4.1 : `read_indices()` fait `unreachable!()` dès que le
  `componentType` de l'accesseur d'indices n'est pas un entier non signé ;
- `tobj` 4.0.5 : le contrôle de bornes s'écrit `vn * 3 + 2 >= normal.len()`, et
  calcule le produit **avant** de comparer — un indice négatif hors bornes
  déborde.

Les deux sont atteignables depuis un pack de contenu, c'est-à-dire depuis un
fichier que le projet ne contrôle pas.

**Règle.** Ce qu'une dépendance accepte en entrée n'est pas ce qu'elle
**modélise**. Avant de lui confier une donnée tierce, vérifier soi-même ce que
le format autorise — et se souvenir qu'un `Result` dans sa signature ne promet
rien sur les chemins où elle a écrit `unreachable!()`.

**Corollaire.** Les deux vérifications ajoutées sont **conformes au format**,
pas des contournements : glTF 2.0 n'admet que des indices non signés, et un
indice OBJ hors des comptes déclarés n'est valide sous aucune lecture. Une
vérification qui se justifie par la spécification survit à la mise à jour de la
dépendance ; un contournement qui se justifie par le bug d'une version, non.

**Corollaire.** Une panique contenue reste un défaut. Le pool de jobs et la
frontière FFI captent celles-ci, donc rien ne tombe — mais l'asset remonte une
panique opaque au lieu d'une erreur diagnosticable, et R-903 exige la tolérance
zéro. « Ça ne casse rien » n'est pas « c'est correct ».

---

## 2026-09-11 | Un fuzzer part des graines qu'on lui donne, et y revient

Les deux entrées fautives trouvées ci-dessus sont des **mutations de graines du
corpus** : `triangle.gltf` dont un `5123` est devenu `5122`, et
`mtllib-indices-negatifs.obj` dont un `-1` est devenu `-21`. Dix minutes par
cible ont suffi.

**Règle.** Un corpus de graines valides n'est pas une commodité, c'est ce qui
détermine la profondeur de la campagne. Partir de rien ferait passer l'essentiel
du temps à réinventer un en-tête que le format rejette.

**Corollaire.** Les graines gagnent à être **variées dans leurs pathologies**,
pas seulement valides. `mtllib-indices-negatifs.obj` a été écrit pour couvrir
des indices comptés depuis la fin — une forme légale et rarement testée. C'est
précisément celle que le fuzzer a poussée jusqu'au débordement.

**Corollaire.** Une entrée fautive devient une graine de régression **et** un
test nommé. Le corpus constate qu'on ne panique plus ; le test dit qu'on refuse
pour la bonne raison, et c'est lui qui échouera si la vérification est un jour
remplacée par un `catch_unwind`.

---

## 2026-09-12 | Couvrir une famille de défauts ne dit rien des autres

Le durcissement du chemin glTF a demandé **cinq** passages. À chaque fois, la
campagne butait sur une nature de défaut que le passage précédent n'avait pas
rendue visible :

1. indices hors bornes — `"POSITION": 99` ;
2. énumérations inconnues — `"mode": 99` ;
3. formes d'attribut — `POSITION` déclaré en `SCALAR` ;
4. champs obligatoires — une image sans `uri` ni `bufferView` ;
5. contraintes numériques — `"count": 0`, `byteStride` aberrant.

Après le premier passage, tout indiquait que c'était réglé : la campagne allait
plus loin, la couverture montait, et le raisonnement ne suggérait rien d'autre.
Elle butait dix minutes plus tard.

**Règle.** Devant un analyseur qui fait confiance à son entrée, ne jamais
conclure d'un correctif qu'il ferme le sujet. Relancer jusqu'à ce qu'une
campagne **longue** passe — ici vingt minutes, puis une heure. La couverture qui
monte à chaque tour (3069, 4282, 5414, 6168) est le signe qu'on atteint du code
neuf, pas qu'on a fini.

**Corollaire.** Chaque vérification ajoutée se justifie par la **spécification**,
jamais par le bug d'une version : glTF fixe les valeurs de ses énumérations, la
forme de chaque sémantique, les champs obligatoires d'une image, les bornes de
`count` et `byteStride`. Une vérification ainsi fondée survit à la mise à jour
de la dépendance ; un contournement, non.

**Corollaire.** Écrire la réciproque à chaque fois. Refuser en bloc aurait
rejeté des fichiers légaux — un attribut personnalisé `_BATCHID`, un
`byteStride` de 12, les trois types d'indices que glTF admet.

---

## 2026-09-12 | Un défaut qui ne plante pas en release est le plus dangereux

Deux des cinq familles ci-dessus **ne paniquent pas** dans le binaire livré :

- la forme d'attribut est gardée par un `debug_assert_eq!`, absent en release :
  le lecteur poursuit et rend une géométrie fausse, sans rien dire ;
- `count: 0` fait calculer `stride * (count - 1)`, qui **boucle** l'entier en
  release au lieu de déborder : l'accesseur rend silencieusement du vide.

Le fuzzer ne les a vues que parce que `cargo-fuzz` construit avec les assertions
de débogage et les contrôles de débordement actifs.

**Règle.** Le fuzzing vaut même quand rien ne « plante » en production. Un
`debug_assert!` ou un débordement d'entier signale une hypothèse violée ; qu'elle
soit silencieuse en release la rend pire, pas bénigne — le défaut devient une
donnée fausse au lieu d'un arrêt net.

**Corollaire.** Ne pas conclure « ça ne casse rien en release » d'une panique qui
n'apparaît qu'en debug. Lire ce que le code fait **sans** l'assertion : c'est
cela, le comportement livré.

---

## 2026-09-11 | Une porte de validation ne peut pas exiger ce qu'elle valide

R-516 veut qu'une configuration ne soit déclarée déterministe qu'après avoir
rejoué les vecteurs d'or. J'ai donc ajouté un drapeau `validated`, et fait
échouer `is_in_validation_matrix()` sans lui. Le test qui vérifie que la machine
courante appartient à la matrice s'appuyait sur cette même fonction : sur
`x86_64-apple-darwin`, en attente de sa première validation, il a échoué — et en
échouant, il a **arrêté la suite avant les vecteurs d'or**. La configuration ne
pouvait donc être validée que si elle l'était déjà.

**Règle.** Séparer la propriété **de la machine** du fait **du dépôt**. Ici,
`is_matrix_target()` — le triplet et le jeu d'instructions correspondent — et
`is_in_validation_matrix()` — quelqu'un l'a rejouée et archivée. La porte de
validation s'appuie sur la première, jamais sur la seconde.

**Corollaire.** Le symptôme trompait : le job s'appelait `det-vectors` et
échouait, ce qui ressemblait à une divergence de bits — un défaut bloquant. Il
n'y en avait aucune ; les vecteurs n'avaient simplement pas été joués. Avant de
conclure d'un job en échec à ce que son nom suggère, lire **quel test** a échoué.

---

## 2026-09-13 | Une valeur par défaut valide efface le signal d'absence

Les trois importeurs écrivaient `[0, 127, 0, 0]` quand la source ne portait pas
de normale, avec le commentaire « C-23 la calculera ». C-23 ne l'aurait jamais
pu : cette valeur est aussi un `+Y` parfaitement légitime, et une fois écrite,
plus rien ne distinguait « l'auteur n'a rien dit » de « l'auteur a dit +Y ». Le
validateur, lui, l'acceptait. L'intention était juste ; la représentation
rendait l'étape suivante impossible sans que rien ne le signale.

Même famille, trouvée en écrivant la fusion : le STL reportait la normale de
chaque facette sur des sommets que `stl_io` avait déjà partagés par position.
La dernière facette gagnait, et le test ne voyait qu'un triangle — jamais deux
facettes voisines.

**Règle.** Une absence que l'aval doit traiter se **marque**, elle ne se
remplace pas par une valeur valide. Soit une valeur que le validateur refuse
(`[0; 4]`), soit un marqueur à côté (`missing_normals`) — ici les deux, pour
que la normale écrite nulle reste refusée.

**Corollaire.** Un test d'importeur sur une seule primitive ne dit rien de ce qui
se passe à la jonction de deux. Tester au moins une arête partagée.

---

## 2026-09-13 | Gson est celui de Minecraft, pas le dernier publié

`SchemaExport` appelait `JsonObject.isEmpty()`. La compilation a échoué : Gson
n'est pas une dépendance d'AXION, c'est celui que Minecraft 1.20.1 fournit, et
sa version est antérieure à cette méthode. La documentation en ligne décrit la
dernière version, pas celle qui est sur le classpath.

**Règle.** Côté Java, une bibliothèque héritée de la plateforme (Gson,
NightConfig, Mixin) s'emploie avec l'API de **sa** version. Préférer les
méthodes anciennes et stables (`size()` plutôt que `isEmpty()`) et compiler
avant de conclure, plutôt que se fier à une documentation.

## 2026-09-15 | `git add tools/bench/` a emporté un `__pycache__/*.pyc` généré

Après avoir écrit un outil Python et l'avoir exécuté, `git add tools/bench/` a
stagé le dossier entier — y compris le `__pycache__/bench.cpython-314.pyc` que
l'interpréteur venait de produire. Le commit est parti avec, sur le remote,
avant que je le remarque : un fichier d'état local dans l'historique, ce que le
CLAUDE.md interdit explicitement.

**Règle.** Ne jamais `git add <dossier>/` quand le dossier a pu recevoir des
fichiers générés (bytecode, sorties de build, caches). Stager les fichiers
**nommés**, ou relire `git status --short` **avant** de committer et refuser
tout ce qui n'a pas été écrit à la main. Exécuter un script Python crée un
`__pycache__/` dans la foulée ; l'ignorer (`.gitignore`) ne protège que
l'avenir, pas le `git add` du même tour.

**Corollaire.** Le correctif : `git rm --cached` le fichier, ajouter la règle
`.gitignore`, committer la suppression. La règle d'ignore seule ne retire pas ce
qui est déjà suivi.

## 2026-09-15 | JMH resplit `-jvmArgs` sur les espaces, un chemin en pâtit

Le benchmark JMH B-07 devait charger la bibliothèque native depuis un dossier
passé au JVM forké par `-jvmArgsAppend "-Daxion.native.dir=<chemin>"`. Le run
échouait sur `ClassNotFoundException: Minecraft\AXIONENGINE\target\release` :
le chemin du dépôt contient un espace (`Mods Minecraft`), et JMH **découpe la
valeur de ses `-jvmArgs` sur les espaces** avant de la passer au fork. La
seconde moitié du chemin devenait un argument, pris pour une classe principale.
Le processus JMH rendait pourtant `0`, sans mesure : un échec silencieux au
niveau du build.

**Règle.** Ne jamais passer à JMH un `-jvmArgs` dont la valeur contient un
espace. Pour transmettre un chemin au JVM forké, une **variable
d'environnement** (`environment 'X', valeur` sur la tâche `JavaExec`) : le fork
en hérite, et une variable porte un espace sans être coupée. Le benchmark la lit
par `System.getenv`.

**Corollaire.** Un harnais qui rend `0` n'a pas forcément mesuré. Vérifier qu'un
run de benchmark produit bien une ligne de résultat (`Score`), pas seulement un
code de sortie nul — comme pour un push qui affiche `ok` sans avoir avancé le
remote.

## 2026-09-19 | Deux constantes censées être égales dérivent en silence

La fiche C-25 (R-562) veut que `COMPILER_VERSION` soit la même côté Rust
(`ax_asset::compile`) et côté Java (`dev.axion.asset.CompilerVersion.CURRENT`) :
la première l'estampille dans l'en-tête A3D, la seconde la mêle à la clé de
cache. Le Rust était passé à 5 au fil de C-23 (A/B/C) puis de la section
`NODE` ; le Java était resté à 1. Rien ne le disait — le cache restait
cohérent avec lui-même —, mais la clé ne reflétait plus la version réelle du
compilateur : un asset produit par un compilateur plus ancien aurait été
repris, et R-562 existe précisément pour l'empêcher.

**Règle.** Quand une exigence demande à deux valeurs d'avancer ensemble dans
deux fichiers, la seule garde qui tienne est un contrôle qui les **compare**,
branché en CI — pas une consigne dans un commentaire. La spec le disait
(« vérifié en CI ») ; tant que le contrôle n'existait pas, la consigne n'a rien
retenu. `tools/ci/check_compiler_version.py` le fait maintenant.

**Corollaire.** Un tel contrôle doit échouer aussi quand il ne **trouve pas**
la constante : un renommage la cacherait, et un contrôle qui ne lit plus rien
passe au vert en ne comparant rien. Le silence ne prouve pas l'égalité, il
prouve l'absence de mesure.

## 2026-09-19 | `convex_hull` de parry tolère les coplanaires, pas les confondus

Un test de C-31 supposait que `SharedShape::convex_hull` rendrait `None` pour
quatre points **coplanaires** (aucun volume). Faux : parry en fait une
enveloppe plate et rend `Some`. Il ne rend `None` que pour une entrée
réellement dégénérée — points confondus ou colinéaires, moins de trois points
distincts. Le test échouait en refusant ce que la bibliothèque accepte.

**Règle.** Avant d'affirmer dans un test qu'une bibliothèque **refuse** une
entrée limite, vérifier son vrai seuil de refus dans sa source, pas dans
l'intuition géométrique. Le contrat qu'on expose (ici `DegenerateConvexHull`)
doit refléter le comportement réel de la dépendance, sous peine d'un garde-fou
qui ment sur ce qu'il rejette. Même famille que les paniques de `gltf`/`tobj` :
ce qu'une dépendance accepte n'est pas ce qu'on suppose.

## 2026-09-19 | rapier 0.35 rattrape les corps rapides sans CCD (contacts spéculatifs)

Un test voulait prouver la CCD de C-31 en faisant traverser un mur fin à une
bille rapide **sans** CCD, puis en l'arrêtant **avec**. La bille ne traversait
jamais, même à ~0.3 m de déplacement par pas contre un mur de 4 cm : rapier
0.35 emploie des **contacts spéculatifs** qui prédisent le contact dans une
marge et arrêtent les corps rapides avant le tunneling, CCD ou non.

**Règle.** Ne pas éprouver une option par un comportement que la dépendance
assure déjà par un autre mécanisme : on finit par tuner une scène de plus en
plus extrême contre la robustesse du moteur. Tester ce que **notre** code
contrôle — ici la pose du drapeau (`is_ccd_enabled` round-trip) et l'absence
de régression de la simulation — et laisser l'anti-traversée au contrat de
rapier, qui le teste chez lui.

## 2026-09-20 | `effective_world_inv_inertia` de rapier est la *racine* de l'inverse

Pour calculer la masse effective au contact (R-615), il faut le terme
angulaire `(r×n)·I⁻¹·(r×n)`. Le champ public `RigidBodyMassProps::
effective_world_inv_inertia` a un nom qui laisse croire à l'inverse de
l'inertie, mais sa doc et le code de `effective_angular_inertia()` le montrent :
c'est la **racine** de cet inverse (S, avec S·S = I⁻¹). La méthode
`effective_angular_inertia()`, elle, **inverse** cette racine et rend l'inertie
non inversée. Deux pièges de nom opposés dans la même structure.

**Règle.** Le terme angulaire se calcule `|S·(r×n)|²` (`mul_vec` puis
`length_squared`), pas `(r×n)·M·(r×n)` avec la méthode. Vérifié par un test
d'impact : au contact bas d'une sphère `r×n = 0`, donc la masse effective doit
valoir exactement la masse du corps — un repère numérique qui tranche entre
les deux lectures possibles.

**Corollaire.** Quand le nom d'un champ d'une dépendance et sa doc semblent se
contredire, lire le code qui le produit ou le consomme, et se donner un cas
analytique (ici `r×n = 0`) qui distingue les interprétations.

## 2026-09-20 | rapier 0.35 neutralise déjà le non-fini (quarantaine) | garde-fou FM-20/R-181

**Ce qui a coûté.** Écrit un garde-fou R-181 qui, après le pas, détectait une
pose/vitesse NaN pour la restaurer. Le test à impulsion NaN échouait
(`invalid_state_count == 0`) : la bille ne bougeait pas et sa vitesse revenait
à zéro. rapier 0.35 a un module `quarantine` (pipeline) qui détecte le non-fini
(NaN, infini) à deux points de contrôle, ramène la pose au dernier état valide,
annule vitesses et forces, **désactive** le corps (`set_enabled(false)`) et le
reporte via `PhysicsWorld::quarantine().bodies()` (vidé à chaque pas). Il
contient aussi la propagation par contacts/CCD. Un garde-fou maison ne voit donc
jamais le NaN : rapier l'a neutralisé avant.

**Règle.** Pour FM-20/R-181, consommer `quarantine().bodies()` après le pas
(compter l'E-2030, convertir la désactivation en sommeil forcé) au lieu de
redétecter. La quarantaine ne couvre **que** le non-fini : le fini-hors-monde
reste à la charge du moteur (borne de coordonnée locale).

**Corollaire.** rapier plafonne aussi la vitesse linéaire à
`normalized_max_linear_velocity` (défaut **400 m/s**) avant intégration : un
corps dynamique ne peut donc pas sortir du monde en un pas, et R-180 (clamp à
300 m/s) s'applique **après** le pas, par-dessus ce plafond global. Un cas de
garde-fou qui ne peut être atteint par la dynamique se teste en **plaçant** le
corps dans l'état fautif (spawn hors borne), pas en l'y poussant.

## 2026-09-23 | `cargo fmt` jamais vérifié → format cassé accumulé, masqué par une CI bloquée | vérifier fmt avant commit

**Ce qui a coûté.** Plusieurs commits de C-31 (4b-iii → 4d) poussés sans
`cargo fmt --all -- --check`. La CI, bloquée pour une raison de **facturation**
GitHub (jobs jamais démarrés, tous en échec), ne les a jamais rattrapés : le
format a divergé sur 10 fichiers ax-ffi/ax-physics, invisible tant que la CI
était rouge pour une autre cause.

**Règle.** Lancer `cargo fmt --all -- --check` avant chaque commit Rust, au même
titre que `clippy -D warnings` et les tests — la toolchain est épinglée
(`rust-toolchain.toml`, 1.94.0), donc le rustfmt local produit exactement ce que
la CI exige. Un vert local **partiel** (tests + clippy sur un crate) n'est pas
une CI verte.

**Corollaire.** Une CI rouge en continu peut masquer des régressions de qualité
(format, lint) qu'on ne voit qu'au déblocage. Devant des échecs Actions, lire la
cause réelle (`gh run view <id>`) avant de conclure : ici « job not started —
account payments failed / spending limit », soit un problème de compte, pas de
code.


## 2026-09-25 | Le bootstrap de `gradlew` réclame un JAVA_HOME, même en toolchain auto

**Ce qui a coûté.** `./gradlew` (Bash comme PowerShell) échoue d'emblée :
« JAVA_HOME is not set and no 'java' command could be found ». Aucun JDK n'est
sur le PATH de cette machine, et le projet s'appuie sur l'auto-provisioning de
toolchain Gradle — mais ce mécanisme sert la *compilation*, pas le lancement de
la JVM Gradle elle-même, qui a besoin d'un JDK pour démarrer.

**Règle.** Avant tout `gradlew` ici, pointer JAVA_HOME vers le JDK 17 que Gradle
a déjà provisionné, sous `~/.gradle/jdks/eclipse_adoptium-17-amd64-windows/`
(dossier `jdk-17.0.20.1+1`). En PowerShell : `$env:JAVA_HOME = "<...ce JDK...>"`
puis `.\gradlew.bat`. Un JDK 21 provisionné est aussi présent ; Forge 1.20.1
veut du 17.

## 2026-09-25 | Message de commit multi-ligne accentué : `-F`, jamais un here-string PowerShell

**Ce qui a coûté.** `git commit -m @'...'@` (here-string PowerShell) passé à
l'outil Bash, qui est du POSIX sh : la syntaxe n'existe pas, le message a été
découpé sur les espaces (« pathspec 'validée' did not match ») et les
parenthèses ont cassé la ligne.

**Règle.** Pour un message multi-ligne, a fortiori en français, l'écrire dans un
fichier (scratchpad) et `git commit -F <fichier>`. Le heredoc Bash `<<'EOF'`
convient aussi ; `-F` reste le plus sûr avec accents et parenthèses.


## 2026-09-27 | Un item « différé » a souvent un ADR qui l'a différé — le lire avant de le construire

**Ce qui a coûté.** Sur « go C-32 masse/COM », j'ai failli construire la masse/COM
pré-calculée puis la surcharge déclarée. Deux fois, la relecture a montré que la
voie était **bloquée en amont** (pas d'effort en cause) : ADR-115, *ratifié*,
avait déjà tranché — masse/COM **calculées au runtime par rapier depuis les
densités** (ce que j'ai livré), la surcharge **déclarée** confiée à CREATE_ASSEMBLY
*avec sa source* (les definitions, non câblées), et le **pré-calcul BodyDesc**
renvoyé à un ADR distinct « si un besoin émerge ». Construire l'un des deux
maintenant, c'était du transport avant son producteur — l'anti-pattern qu'ADR-115
proscrit lui-même.

**Règle.** Avant de traiter un item de la liste « Différé », relire l'ADR (ou la
note) qui l'a différé : il dit en général **pourquoi** et **à quelle condition**
le reprendre. Un producteur/consommateur absent est une dépendance, pas un manque
d'effort — passer en effort max ne le lève pas. Choisir alors un item **débloqué**
(ici : colliders ConvexHull, dont ADR-115 §1 avait pré-autorisé l'annexe PHYS).

## 2026-10-01 | Ne jamais écrire « vérifié en jeu » avant de l'avoir observé

**Ce qui a coûté.** Le message de commit de la boucle entité (901dea3) affirmait
« comportement vérifié en jeu » alors que rien n'avait été lancé — et que c'était de
toute façon invérifiable sans definition+asset à colliders (0 definition livrée). Une
correction publique a été nécessaire (commit vide 491e0e4).

**Règle.** « vérifié en jeu » / « testé » ne s'écrit **qu'après** avoir observé le
résultat (log lu, écran, assertion passée). Compilation + tests unitaires ≠ vérifié en
jeu : le dire explicitement (« compile + testé unitairement ; comportement en jeu à
confirmer ») tant que l'observation n'a pas eu lieu.

## 2026-10-01 | Un accumulateur à pas fixe se nourrit du temps réel écoulé, pas de son pas

**Ce qui a coûté.** La frontière FFI passait `SIM_TICK_DT = 1/60` à `advance_all` à chaque
tick serveur, alors qu'un tick Minecraft dure 1/20 s. L'accumulateur de R-283 (pas fixe
`sim.fixed_dt` = 1/60, clampé à `max_substeps`) n'exécutait donc qu'un sous-pas par tick au
lieu de trois : la simulation avançait à 1/3 de la vitesse réelle. Chute au ralenti, perçue
en jeu comme du lag/saccade, qu'aucun test unitaire ne voyait — ils appellent `advance_all`
avec leur propre dt.

**Règle.** Un accumulateur à pas fixe reçoit le **temps réel écoulé** depuis le dernier
appel, jamais la taille de son pas. Sur un serveur à cadence fixe (Minecraft, 20 Hz), c'est
la période du tick, 1/20 s ; l'accumulateur en déduit le nombre de sous-pas. Injecter le
pas fixe lui-même neutralise l'accumulateur (un seul sous-pas, jamais de rattrapage) et
divise la vitesse par `réel / fixe`. La présence d'un clamp anti-spirale est justement
l'indice qu'on attend du temps réel, pas un pas constant.

**Corollaire.** Une erreur de vitesse de simulation reste invisible en test unitaire quand
les tests fixent eux-mêmes le dt ; elle ne se révèle qu'en jeu, ou par un test d'intégration
mesurant la distance de chute par seconde réelle. Nommer la constante d'après ce qu'elle est
(`SERVER_TICK_DT`) plutôt que d'après le pas de sim évite la confusion sémantique qui a
produit le bug.

## 2026-10-01 | Un corps recréé au chargement coule si son sol n'est pas bâti en priorité

**Ce qui a coûté.** Au retour dans un monde solo (déconnexion/reconnexion = redémarrage du
serveur intégré), le cube d'assembly apparaissait enfoncé sous les blocs. Le planificateur
de tuiles de collision (C-38) repart de zéro à chaque démarrage : `onChunkLoad` invalide
toutes les sections chargées, puis la reconstruction est amortie à `tiles_per_tick`. La
section portant le corps était reconstruite quand son tour venait dans ce backlog, mais
`AssemblyRuntime.onJoin` recrée le corps dynamique **aussitôt** — il tombait donc sans sol
plusieurs ticks. Au premier spawn de la même session, les tuiles autour du joueur étaient
déjà chargées : pas de trou, donc bug invisible jusqu'au rechargement.

**Règle.** Quand un consommateur est créé aussitôt (un corps physique) mais que son
producteur (le sol de collision) est produit de façon amortie et repart froid à chaque
démarrage, prioriser explicitement ce dont le consommateur a besoin au tick même de sa
création. `WorldTilePlanner` vide désormais en tête de file les sections **abritant** une
assembly, à budget constant : le sol existe au tick où le corps est créé.

**Corollaire.** Un défaut de séquencement au démarrage à froid ne se reproduit pas en régime
établi. Le tester, c'est repartir de zéro (nouveau planificateur, backlog plein) et vérifier
que la ressource critique sort en tête — pas observer l'état stable.

## 2026-10-02 | Un indicateur de jeu peut ignorer la classe d'objet testée — vérifier sa source avant d'en faire un test

**Ce qui a mal tourné.** Pour vérifier la visée d'une assembly (R-702), j'ai demandé de lire la
ligne « Targeted Entity » de l'écran F3. Elle est restée vide, et la visée a été déclarée
cassée — à tort : `GameRenderer.pick` ne renseigne `crosshairPickEntity`, qui alimente cette
ligne, que pour une `LivingEntity` ou un `ItemFrame` (bytecode lu). Une `AxionEntity` n'est ni
l'un ni l'autre (R-700) : le test ne pouvait que « échouer ». Le « Targeted Block » du même
écran vient d'un rayon propre à F3, qui ignore les entités : il ne prouve rien non plus.

**Cause.** Un indicateur choisi sur sa promesse (« entité visée ») sans vérifier ce qu'il lit
réellement ni pour quels types il le lit.

**Règle.** Avant de donner un indicateur comme critère de vérification, lire ce qui le
renseigne et vérifier qu'il couvre le type testé. À défaut, exposer la grandeur vraie soi-même
— ici `Minecraft.hitResult`, affichée dans le libellé de debug (« — visée »).

## 2026-10-02 | Une garde qui déduit la provenance du contenu casse quand le contenu s'enrichit

**Ce qui a mal tourné.** Chaque `/axion spawn` incliné journalisait « assembly … inerte — NBT
sans axion:v ni axion:def », alors que l'entité était liée l'instant d'après. La garde de
`readAdditionalSaveData` taisait l'avertissement pour une entité « fraîche de commande »,
reconnue à son NBT sans clé `axion:*` (`stored.isEmpty()`). T2c a fait d'`axion:rot` une clé
légitime au spawn : la garde ne reconnaissait plus l'entité. Elle taisait aussi, à tort, une
assembly invoquée par `/summon` sans données — réellement inerte.

**Cause.** La provenance (« vient de `/axion spawn`, sera liée ») était déduite de la forme des
données lues, qui n'en dit rien et qu'une autre tranche a changée.

**Règle.** Juger un état au moment du cycle de vie qui le tranche, pas sur la forme des données
lues avant : ici l'entrée dans le monde (`onAddedToWorld`), après la liaison. Quand une tranche
ajoute une clé ou un champ, chercher les gardes qui testent « vide » ou « absent » sur la même
structure.

## 2026-10-02 | Une exigence transverse de la PARTIE 19 s'impose sans que la fiche du composant la rappelle

**Ce qui a mal tourné.** L'overlay `colliders` (C-67, T-b d'ADR-121) a été dessiné au stage
`AFTER_ENTITIES`, dans la passe des assemblies. R-1570 (§19.10) place la passe DEBUG à
`AFTER_PARTICLES`. L'écart, livré et validé en jeu, n'a été vu qu'en préparant T3 de C-61.

**Cause.** Ni la fiche de C-67 (5.54) ni l'ADR ne citent R-1570 : seuls la fiche et le
contrat de l'ADR avaient été lus avant de dessiner.

**Règle.** Avant tout dessin, lire §19.10 (passes et stages) et §19.2bis (invariants entre
backends) : ce sont des exigences transverses qu'aucune fiche de composant ne rappelle. Plus
largement, chercher la notion en jeu (« passe », « stage ») dans `docs/spec/INDEX.md`, pas
seulement l'identifiant du composant.

## 2026-10-02 | Une CI rouge ne se voit pas tant qu'on ne regarde pas le run

**Ce qui a mal tourné.** La CI de `master` a échoué à chaque push du 2026-09-25 au 2026-10-02,
pour quatre causes indépendantes : `COMPILER_VERSION` désaccordé (Rust 6, Java 5), `NOTICE`
périmé, un marqueur R-001 dans un commentaire, un test de chemin qui ne passait que sous
Windows. Les vérifications locales (Windows) passaient toutes ; seul le contrôle de parité,
jamais lancé localement, aurait vu la première.

**Cause.** Un push était tenu pour vérifié dès que `git ls-remote` égalait `HEAD` ; le run de CI
du commit n'était jamais consulté. Et les contrôles de `tools/ci/` ne tournaient qu'en CI.

**Règle.** Une tranche n'est terminée qu'avec le run de CI de son dernier commit au vert
(`gh run list --limit 1`, puis `gh run view <id>`). Avant de pousser, lancer aussi les
contrôles de `tools/ci/` et `tools/deps/gen_notice.py` : ils sont rapides et voient ce qu'un
build Windows ne voit pas. Un test qui manipule des chemins se lit en pensant à Linux.

## 2026-10-03 | Des continuations `\` de chaînes Rust ont disparu en laissant leurs espaces

**Ce qui a mal tourné.** Quatre messages d'erreur portaient une longue suite d'espaces au
milieu d'une phrase : trois dans `gltf_refs.rs` (depuis `f6dab7e`), un dans `import/mod.rs`
écrit pendant T-a2. Le `\` de fin de ligne et le saut de ligne avaient disparu, l'indentation
de la ligne suivante était restée. Le code compilait ; seul un `cat -A` l'a montré.

**Cause.** Constatée le 2026-10-03 (Python 3.14, bash 5.3) : une chaîne Python non brute
(`"""…"""`) et un heredoc bash non cité (`<<EOF`) suppriment tous deux `\` + saut de ligne. Du
Rust qui transite par l'un d'eux perd ses continuations de littéral.

**Règle.** Écrire du code source par un script : chaîne brute `r"""…"""` en Python, heredoc
cité `<<'EOF'` en bash — ou l'outil d'édition. Pour retrouver les dégâts :
`grep -rnP '"[^"\n]*[^\s"] {12,}[^\s"][^"\n]*"' --include=*.rs crates`.

## 2026-10-03 | Cinq mutations « survivantes » qui étaient toutes attrapées

**Ce qui a mal tourné.** Le script de mutation de T-b1 a déclaré survivantes les cinq
mutations de `MeshCache`. Rejouée à la main, la première était attrapée par le test prévu.

**Cause.** Deux défauts cumulés. `subprocess.run(["cmd", "/c", "gradlew.bat", …])`
échouait : l'environnement pose `NoDefaultCurrentDirectoryInExePath=1`, et `cmd` ne cherche
alors plus dans le répertoire courant. Et le script lisait ensuite le rapport JUnit du build
précédent, resté sur le disque, sans aucun échec.

**Règle.** Appeler `gradlew.bat` par son chemin absolu. Avant chaque passage d'une
mutation, effacer le rapport qu'on va lire, et traiter son absence comme une erreur — jamais
comme un résultat. Une mutation déclarée survivante se rejoue à la main avant d'y croire.

## 2026-10-03 | Une texture libérée pendant la frame qui pouvait encore la lier

**Ce qui a mal tourné.** T-b1 libérait les textures d'un asset remplacé dès que
`MeshCache.schedule` voyait le nouveau contenu. Or `schedule` tourne pendant la collecte des
assemblies d'une frame : une autre assembly de cette frame avait pu recevoir l'ancien asset
juste avant, et T-b2 allait lier ses textures. Trouvé à la relecture du collage, pas par un
test : aucun ne liait encore de texture.

**Cause.** Le moment de la libération était pensé du point de vue du cache — l'asset n'est
plus servi —, pas de celui de la frame — plus personne ne le dessine.

**Règle.** Une ressource du fil de rendu ne se libère pas pendant la frame qui peut encore
s'en servir : la libération se confie au passage suivant du fil de rendu. Relire chaque chemin
de libération en se demandant qui tient encore la ressource à cet instant.

## 2026-10-03 | Un PNG de plus de 64 Kio aurait arrêté le chargement des textures

**Ce qui a mal tourné.** T-b1 décodait les textures par `NativeImage.read(byte[])`, qui copie
le PNG sur la pile de LWJGL (`MemoryStack`, 64 Kio par défaut, que rien ne règle ici). Une
texture plus grosse — la plupart — l'aurait fait déborder : `OutOfMemoryError`, une `Error`
qu'aucun `catch` du cache ne rattrapait ; la tâche de fond s'arrêtait, l'asset restait en
chargement. Relevé dans le bytecode pendant T-b3 ; les tests, sans Minecraft, ne décodent
aucune image, et rien n'a encore tourné en jeu.

**Cause.** Une API adossée à du natif employée sans lire où elle alloue.

**Règle.** Avant d'employer un décodeur adossé à du natif, lire où il alloue et ce qu'il lève.
Le contenu d'essai de T-b4 compte une texture de plus de 64 Kio.

## 2026-10-03 | Un désassemblage filtré a fait croire à un défaut qui n'existait pas

**Ce qui a mal tourné.** Pendant T-b3, un `javap` filtré par `grep` a montré `read(byte[])`
appeler `read(ByteBuffer)`, et j'en ai conclu qu'un format nul gardait celui du PNG : un PNG RGB
serait sorti en RGB. Le filtre avait retiré l'instruction décisive, `getstatic Format.RGBA`.
La « correction » et sa justification étaient écrites quand la lecture de la méthode entière
les a démenties — avant tout commit.

**Cause.** Une conclusion tirée de ce que le filtre laissait voir, pas de la méthode.

**Règle.** Lire une méthode entière, sans filtre, avant d'en déduire un défaut ; un `grep` sur un
désassemblage sert à trouver, pas à conclure.

## 2026-10-03 | Deux tests existants écrasés, sur la foi d'une recherche tronquée

**Ce qui a mal tourné.** Pour la case 4d-iii de C-31, un `grep -rln … | head` sur les sources a
listé dix fichiers, coupés par `head` ; `BodyStateTest` et `PhysicsEventTest` étaient au-delà.
J'en ai conclu qu'ils manquaient et les ai réécrits : `Write` les a remplacés sans erreur (« updated »,
non « created »). Vu au `git diff --stat`, avant tout commit ; versions d'origine restaurées. La
case était seulement restée ouverte.

**Cause.** Une absence conclue d'une liste tronquée, et un signal d'écrasement non lu.

**Règle.** Avant de créer un fichier, en vérifier l'absence par son chemin exact (`Glob`, `ls`),
jamais par une recherche passée à `head`. Lire « updated » sur une création comme un écrasement,
et relire `git diff --stat` avant de se fier à un fichier « nouveau ».

## 2026-10-03 | M1 dit « prêt à prononcer » sans son contrôle mécanique ni un fuzzing à jour

**Ce qui a mal tourné.** `tasks/todo.md` tenait les preuves de M1 pour réunies depuis le 12/09 ;
il ne restait, croyait-on, qu'un passage complet de la CI. À la clôture, deux choses ont manqué :
`MilestoneTestsCoveredTest` (R-2392), jamais exécuté avec M1, ne reconnaissait pas la convention
`fn tNNN_` des tests Rust — quinze identifiants semblaient absents ; et la cible `gltf`, fuzzée
une heure sans incident trois semaines plus tôt, a paniqué en 110 000 exécutions sur l'import
élargi depuis par C-26 (indices `VEC4`).

**Cause.** Des preuves tenues pour acquises une fois pour toutes, alors qu'elles portaient sur un
code qui avait changé, et un contrôle mécanique qu'on n'avait jamais fait tourner sur le jalon.

**Règle.** Avant de prononcer un jalon : l'ajouter à `COMPLETED_MILESTONES` et faire passer
R-2392 ; rejouer le fuzzing sur le code courant si les cibles ont changé depuis la dernière
campagne. Une preuve se date avec le commit qu'elle couvre.

## 2026-10-04 | Deux champs de `PhysicsEvent` faux depuis leur création, faute d'un test qui les lise

**Ce qui a mal tourné.** En étiquetant les tests de R-615 (T-305), `tangent_impulse` s'est révélé
toujours nul — le frottement « simplifié », défaut de rapier 0.35, n'écrit aucune impulsion
tangentielle par contact — et `relative_velocity` nul au moment même d'un choc, calculé avec les
vitesses d'après la résolution. Les deux champs étaient publiés depuis la tranche 3c ; les tests
lisaient la normale, le point, l'impulsion normale et la masse effective, jamais ces deux-là. Les
dégâts aux entités prévus en T5c (h = v²/2g) n'auraient jamais rien infligé.

**Cause.** Un champ publié tenu pour juste parce que ses voisins étaient testés.

**Règle.** Chaque champ d'une structure publiée (DM, événement, rapport) a au moins une assertion
qui en lit une valeur non triviale, dans une scène où la physique lui donne une valeur connue. Un
champ que rien ne lit est présumé faux.

## 2026-10-04 | Une formule de poussée ratifiée, fausse d'un facteur (m + m_eff) / m

**Ce qui a mal tourné.** ADR-123 §7, que j'avais rédigé et que Killian a ratifié, posait la poussée
d'une entité vanilla à `Δv = J·n / m`. Mais `J` vient d'un contact contre un proxy cinématique, de
masse infinie (§10.2) : c'est l'impulsion qui arrête l'assembly comme contre un mur. Une poule de
112 kg heurtée à 10 m/s par une voiture d'une tonne serait repartie à 89 m/s. Vu en chiffrant un
exemple au moment d'écrire `EntityImpacts`, avant tout code de la poussée ; corrigé en
`J / (m + m_eff)`, précisé dans l'ADR et signalé.

**Cause.** Une formule physique écrite sans être confrontée à un cas chiffré aux masses très
inégales.

**Règle.** Toute formule physique d'un ADR se chiffre sur deux cas limites — l'un des corps bien
plus lourd que l'autre, dans les deux sens — avant d'être soumise à ratification. Une correction
trouvée à la mise en œuvre se consigne en précision de l'ADR et se signale au mainteneur.

## 2026-10-04 | « Collect refusé » consigné pendant les ticks, jamais imprimé

**Ce qui a mal tourné.** `AxionRuntime.driveSimulation` ajoutait « collect refusé » à son journal
des transitions. Or la couche Forge n'imprime ce journal qu'autour des transitions qu'elle
enveloppe (`logTransitions`), et `onTick` ne l'était pas : la ligne restait en mémoire, et R-281
(« jamais un abandon silencieux ») n'était pas tenu en jeu. Vu en branchant le journal des faits de
simulation de T5c-4.

**Cause.** Une ligne écrite dans un journal sans vérifier ce qui l'imprime — la règle sur les
champs publiés que rien ne lit (ci-dessus), appliquée aux journaux.

**Règle.** Avant d'écrire dans un journal, suivre la ligne jusqu'au log. Ce qui naît pendant un
tick passe par un canal vidé après chaque tick (`drainSimulationJournal`).

## 2026-10-04 | Une campagne de mutations perdue sur `cmd /c gradlew.bat`

**Ce qui a mal tourné.** Le premier passage du script de mutations Java a rendu seize « échecs sans
test identifié » : `cmd` répondait que `gradlew.bat` « n'est pas reconnu ». L'environnement des
agents porte `NoDefaultCurrentDirectoryInExePath=1`, déjà consigné dans la BDC, que je n'avais pas
relue. Restaurations vérifiées, aucun dégât ; relancé avec le chemin absolu.

**Cause.** Un script d'outillage écrit sans consulter l'index de la BDC, qui avait la réponse.

**Règle.** Avant d'écrire un script qui lance des outils, lire la section Développement de
`D:\BDC\Index.md`. Appeler `gradlew.bat` par son chemin absolu.

## 2026-10-04 | Une représentation du terrain choisie sans la mesurer à l'échelle d'un vrai monde

**Ce qui a mal tourné.** C-38 T1 a posé une tuile comme un corps portant un collider par boîte,
en écartant le compound au vu du plafond de 64 formes filles du §10.3. Testé sur des tuiles
d'une ou deux boîtes, le choix tenait. Dans un vrai monde, trois cubes ont fait naître
731 136 colliders, et rapier refait tout l'arbre de sa phase large à chaque retrait de
collider : 20 ms pour un proxy retiré, un p95 de 62,9 ms relevé en jeu par FM-21.

**Cause.** Une représentation de donnée de masse validée sur un cas jouet, et une règle du CDC
lue isolément (§10.3) quand une lecture conjointe avec la fiche 5.30 — des compounds de
64 boîtes — satisfaisait les deux.

**Règle.** Une représentation de donnée de masse (terrain, particules, débris) se mesure à
l'échelle du jeu réel avant d'être figée, par un banc qui en reproduit l'ordre de grandeur
(`charge_tuiles`). Quand deux exigences semblent s'exclure, chercher la lecture qui les
satisfait ensemble avant d'en sacrifier une.

## 2026-10-05 | Une variable ajoutée à `NativeBridgeTest` heurte une homonyme plus bas

**Ce qui a mal tourné.** En ajoutant au test de la vraie bibliothèque le contrat des métriques
du pas, la variable `pas` a fait échouer la compilation : la même méthode en déclare une autre
plus bas. C'était déjà arrivé le 2026-10-04 avec `etat`.

**Cause.** `cycleCompletAtraversLaFrontiere` est une seule méthode de plusieurs centaines de
lignes, où chaque composant de la frontière ajoute ses étapes ; un nom choisi en lisant
l'endroit de l'insertion ne voit pas les déclarations qui suivent.

**Règle.** Avant d'ajouter une variable locale à cette méthode, chercher son nom dans tout le
fichier ; préférer un nom propre à l'étape (`pasDecompose`, `corpsChute`).

## 2026-10-05 | Une attente de test bornée en sondages a lâché sur un runner macOS lent

**Ce qui a mal tourné.** La CI de 36239fe a échoué sur `t210` (macOS aarch64) : la compilation
d'asset, sondée cent mille fois avec `yield_now`, était encore en cours. Le binaire de test a
tout fini en 0,05 s, quand il finit d'ordinaire en 0,01 s ; la relance du même commit est
passée.

**Cause.** Une attente bornée par un nombre d'itérations, et non par un temps : sa durée dépend
de la machine et de sa charge, et sur ce runner elle valait moins de 50 ms.

**Règle.** Un test qui attend un travail asynchrone le sonde jusqu'à une échéance de temps
large (30 s ici), jamais un nombre fixe de fois. Un échec de CI isolé se relance sur le même
commit avant de conclure — un délai allongé masquerait sinon un vrai ralentissement —, puis
se corrige à la cause.

## 2026-10-06 | Des ticks lents comptés pour une synthèse future, tus par l'arrêt du serveur

**Ce qui a mal tourné.** Le journal des ticks lents disait le premier aussitôt et comptait les
suivants pour une ligne de synthèse, une minute plus tard. Le premier essai en jeu a duré 36 s :
seul le tick 1 a été imprimé, et ce qui a pu suivre s'est perdu à l'arrêt — la couche Forge
ne vidait ce journal qu'à la fin de chaque tick, et l'arrêt du processus le remplace par un
neuf.

**Cause.** La règle « suivre la ligne jusqu'au log » appliquée aux lignes écrites pendant un
tick, mais pas à un état qui diffère une ligne : un compte en attente n'est pas encore une
ligne.

**Règle.** Tout état qui diffère une ligne de journal — compte, synthèse, débit — se vide à
l'arrêt du serveur, avant que le journal ne soit remplacé, et un test le vérifie. Un essai en
jeu se rejoue assez longtemps pour que les fenêtres qu'on observe se ferment (ici, plus de
trois fenêtres de 100 ticks).

## 2026-10-06 | Une poussée d'Archimède vérifiée sur des cubes droits seulement

**Ce qui a mal tourné.** La flottabilité multipliait la fraction immergée par le volume de
l'AABB du corps. Les tests posaient des cubes droits, dont l'AABB est le cube : tout passait.
En jeu, un cube de la densité de l'eau, tournant en tombant, en a jailli plus haut que d'où il
était tombé, puis a rebondi sans fin — l'AABB d'un cube tourné le dépasse jusqu'à √3³ ≈ 5,2
fois.

**Cause.** « V approché par 8 points de l'AABB » (§10.6) lu comme « V = volume de l'AABB »,
alors que les points n'approchent que la part immergée d'un volume, celui du corps.

**Règle.** Un modèle physique dont l'approximation dépend de l'orientation se teste aussi sur
un corps tourné et sur un corps qui tourne ; un corps de la densité du fluide doit rester
immobile, et un corps lâché ne doit jamais remonter plus haut que son point de départ.

## 2026-10-06 | Les tuiles d'eau gardaient le défaut que T4 avait retiré aux tuiles solides

**Ce qui a mal tourné.** C-38 T4 a fusionné les blocs pleins en boîtes maximales après avoir
mesuré qu'une boîte par bloc écrasait le pas. La même lecture de section produisait aussi les
volumes d'eau, toujours une boîte par bloc, cherchés par un parcours linéaire de toutes les
boîtes du monde : 388 864 boîtes pour un lac, 28,6 ms par pas, et la simulation descendue
jusqu'à DEGRADED_3 au premier essai près de l'eau.

**Cause.** La correction a visé la représentation mesurée, sans examiner sa sœur produite par
le même code — la règle « couvrir une famille de défauts ne dit rien des autres »
(2026-09-12), oubliée.

**Règle.** Quand une représentation de masse se corrige, chercher toutes celles que produit la
même source et les mesurer au même banc avant de clore (`charge_tuiles`, `charge_eau`).

## 2026-10-06 | La priorité donnée à la section d'un corps ne couvre pas celles où il déborde

**Ce qui a mal tourné.** La règle du 2026-10-01 faisait passer en tête la section qui *abrite*
un corps — celle de sa position, un point. Un cube lâché dans l'océan au démarrage du serveur
débordait sur la section voisine, dont la tuile d'eau est arrivée sept ticks après lui :
poussée sur une moitié du cube, 47 rad/s. J'avais d'abord écarté ce retard en calculant de
tête l'ordre du planificateur, sur une file supposée vide.

**Règle.** Ce dont un consommateur a besoin se déduit de son étendue et de sa course, jamais
d'un point qui le représente. Une hypothèse écartée par un calcul ne l'est que si ses prémisses
sont vérifiées : rejouer le vrai code sur les vraies données (le planificateur sur les
positions de la trace, `mergeFluids` sur la grille de la sauvegarde). Dans une trace, une force
qui saute entre deux ticks alors que le corps bouge vite signale une donnée arrivée, pas une
frontière dans l'espace.

## 2026-10-06 | Le bus d'événements de Forge mêle client et serveur — un gestionnaire qui touche l'état du serveur doit écarter le client

**Ce qui a mal tourné.** La trace des tuiles a montré cinq sections reconstruites à chaque tick,
sans fin et sans jamais sortir de la file : des entrées que le parcours du `LinkedHashSet`
trouvait, mais que `remove` et `contains` ne trouvaient plus. `WorldTileBridge.onChunkLoad`
acceptait tout `Level` ; or un client intégré publie aussi `ChunkEvent.Load` pour ses chunks
(`ClientChunkCache.replaceWithPacketData`, vu au `javap`), sur son thread de rendu. Le client
modifiait la file du serveur pendant que le serveur la parcourait.

**Règle.** Sur le bus commun, un gestionnaire qui touche l'état du serveur filtre
`ServerLevel` (ou `isClientSide()`, comme `AssemblyRuntime`), et l'état du serveur ne se
modifie que sur son thread : un événement y entre par une file partagée, vidée au tick. Des
entrées qu'un parcours trouve mais que la recherche ne trouve plus signalent une structure de
hachage corrompue — chercher l'accès concurrent avant tout autre chose.

## 2026-10-06 | Un corps libre qui gagne de l'énergie trahit une force non conservative — la mesurer sur un fond inégal

**Ce qui a mal tourné.** La poussée avait été vérifiée sur un cube qui tombe dans l'eau et sur un
cube posé à plat. Posé à cheval sur une marche du fond, le cube a pris 186 kJ en vingt ticks :
les coins de son AABB qui débordaient dans la roche comptaient comme secs, et la poussée décentrée
faisait un couple constant.

**Règle.** Un modèle de force approché par échantillonnage dit ce que vaut un point qui n'est ni
dedans ni dehors — ici, pris dans un solide. Et on le teste en mesurant l'énergie d'un corps libre
sur des centaines de ticks, posé sur un relief inégal : sans moteur, elle ne doit jamais croître.

## 2026-10-06 | Un accumulateur à pas fixe en f32 perdait un sous-pas — vu par une chute libre mesurée en jeu

**Ce qui a mal tourné.** `PhysicsWorld::advance` accumule le temps du tick en `f32` et retire des
sous-pas de 1/60 s tant qu'il en reste un entier. 1/20 s n'en contient pas exactement trois en
`f32` : après deux soustractions, le reliquat valait 0,9999998 sous-pas. Le premier tick d'un
monde n'en faisait que deux, puis la simulation restait d'un sous-pas en retard sur le serveur.
Aucun test ne le voyait : ils comptaient les sous-pas avec d'autres pas, ou jugeaient des états
d'équilibre. Le premier GameTest, qui compare une chute à ½·g·t², l'a trouvé : −1,45 % à 2 s.

**Règle.** Une boucle à pas fixe compare son accumulateur avec une tolérance relative au pas, et
ne le laisse pas passer sous zéro. Et une intégration se juge aussi contre sa loi analytique,
mesurée depuis le départ réel : un décalage de temps s'y voit, là où un état final le cache.

## 2026-10-06 | « Un BlockEvent invalide la tuile » ne valait que pour deux d'entre eux

**Ce qui a mal tourné.** La fiche 5.30 veut qu'un changement de bloc invalide sa tuile. Le pont
n'écoutait que la casse et la pose par une entité, et le chargement d'un chunk ; une commande, la
redstone, un piston, un fluide, une porte ou un gabarit de structure laissaient la simulation sur
l'ancien monde. Les GameTests l'ont montré : des cubes traversaient une dalle tout juste posée, un
autre restait sur un pilier retiré par `setBlock`.

**Règle.** Quand une exigence nomme une famille d'événements, recenser toutes les façons dont
l'état change (commande, joueur, redstone, structure, mod) et vérifier au `javap` lequel les
publie ; puis tester un changement de chaque sorte. Un événement qui ne couvre que l'action d'un
joueur ne dit rien du reste du monde.

## 2026-10-06 | Le serveur de GameTests reprenait le monde de développement

**Ce qui a mal tourné.** Lancé dans `run/`, le serveur de GameTests ouvrait le monde que nomme
`server.properties` — celui du serveur de développement — et le sauvegardait à l'arrêt. Les cubes
et gabarits d'un passage restaient pour le suivant : leurs tuiles se construisaient avant la pose
des nouveaux gabarits, et un test échouait selon ce qu'avait laissé le précédent.

**Règle.** Des tests en jeu partent d'un monde neuf, dans un dossier à eux, effacé avant chaque
passage (R-2190) ; ils ne touchent jamais le monde de développement.

## 2026-10-06 | « État restauré » de l'acceptance de M3 n'était pas une sauvegarde

**Ce qui a mal tourné.** Le plan de l'acceptance de M3 avait rangé « état restauré » dans les
scénarios de gameplay, comme une sauvegarde suivie d'un rechargement. Le critère côtoie « aucune
erreur GL » et « bascule sous shaderpack », et la liste des tests du jalon le réalise par T-472 :
l'état GL et le FBO restaurés après chaque passe (§19.13). La persistance est en M4. Un scénario
inutile aurait été écrit, et le vrai critère laissé sans test.

**Règle.** Avant de planifier un critère d'acceptance, trouver le test qui le porte dans la liste
des tests du jalon et le lire dans son voisinage : un critère de deux mots ne se traduit pas seul.

## 2026-10-10 | La garde de `tobj` ne vérifiait que `f`, alors que `tobj` lit `l` de la même façon

**Ce qui a mal tourné.** Après un premier crash de fuzzing (indice de normale négatif), une passe
bornait les indices des lignes `f` avant de confier l'OBJ à `tobj`. La campagne du 2026-10-09 a
fait paniquer `tobj` par une ligne `l` : son analyseur aiguille `f` et `l` vers le même code, et
la passe ne le savait pas. Elle-même calculait `-indice`, qui déborde pour `i64::MIN`.

**Règle.** Une garde placée devant un analyseur tiers recopie la grammaire **de son code**, pas
celle du format : lire son aiguillage (`Some("f") | Some("l")`) et couvrir chaque branche qui
mène au chemin protégé. Et une garde contre le débordement ne calcule jamais ce qui déborde :
comparer `indice < -deja_vus`, pas `-indice > deja_vus`.

## 2026-10-10 | « Le backend vanilla ne touche pas l'état GL » : faux au stage d'une couche de blocs

**Ce qui a mal tourné.** ADR-118 réservait la discipline d'état GL au backend natif : le backend
vanilla passe par des `RenderType`, censés gérer l'état. Le banc de rendu a montré l'inverse dès
qu'il a pu mesurer : au stage `AFTER_TRANSLUCENT_BLOCKS`, Forge publie l'événement pendant que la
couche translucide est encore en place, et les `RenderType` d'AXION, en se refermant, coupaient
mélange et test de profondeur — 30 654 états non restaurés en un passage.

**Règle.** Une passe se juge à l'état qu'elle laisse, mesuré contre celui qu'elle trouve, pas à
ce que ses outils sont censés faire. Avant d'affirmer qu'un mécanisme « gère » l'état, lire à quel
moment l'hôte appelle le gestionnaire (ici `dispatchRenderStage` avant `clearRenderState`).

## 2026-10-10 | Un banc qui compare des images doit mesurer ses propres hypothèses

**Ce qui a mal tourné.** Trois des premiers passages du banc de rendu ont échoué sur le banc
lui-même : `createFreshLevel` rend des frames avant de rendre la main, et l'étape en cours s'est
rejouée depuis elle-même ; un délai fixe de 20 à 40 frames supposait la scène stable, alors que
des sections se recompilaient encore ; le glowstone du décor faisait vaciller au hasard, à chaque
tick, l'éclairage de ce qui l'entourait.

**Règle.** Un banc qui juge au pixel n'affirme rien qu'il ne mesure : il attend une image stable
— des relevés identiques —, se protège des rappels faits depuis ses propres actions, et bannit de
sa scène ce qui varie seul (textures animées, lumière de bloc). Une comparaison instable est un
échec du banc, jamais un verdict sur le code.

## 2026-10-10 | Le §19.4 numérote 18 attributs de sommet ; OpenGL 3.3 n'en garantit que 16

**Ce qui a mal tourné.** Le premier passage du banc en natif levait `GL_INVALID_VALUE` à chaque
passe (20 002 erreurs sur 10 001 frames) : le bloc d'instance occupait les emplacements 9 à 17,
comme le §19.4 les numérote, et le pilote NVIDIA, qui offre exactement le minimum de seize, refusait
16 et 17. Le contrôle de R-1503 ne disait que « 0x501 » ; c'est le journal de débogage GL de
Minecraft qui a nommé la cause (« `<index>` exceeds the maximum number of vertex attributes »).

**Règle.** Un format d'attributs se compte contre `GL_MAX_VERTEX_ATTRIBS` au minimum garanti par la
version visée (16 en 3.3), pas contre la machine de développement. Devant un `glGetError` muet,
lire d'abord les messages `GlDebug` du journal du client : le pilote y dit quel argument il refuse.

## 2026-10-10 | Une boucle qui recompile l'arbre de travail a recompilé mon code en cours

**Ce qui a mal tourné.** Pour reproduire `empilement_60s` (environ un échec sur dix en CI), une boucle
relançait `runGameTestServer` en arrière-plan pendant que j'écrivais D3 dans le même arbre. Au huitième
passage, Gradle a recompilé une réécriture à moitié faite : échec de compilation, chasse avortée, et
sept passages verts qui n'ont rien appris — le défaut, rare en local, ne s'y est pas montré.

**Règle.** Une boucle longue qui construit le dépôt tourne sur un arbre figé — un `git worktree` du
commit voulu —, jamais sur l'arbre où l'on écrit. Et un défaut intermittent qui se montre en CI se
chasse d'abord là : la CI garde la trace des GameTests en artefact quand ils échouent.

## 2026-10-11 | Banc de rendu relancé pour un simple renommage

**Ce qui a mal tourné.** Après deux passages verts du banc (vanilla et natif) pour T-491d, j'ai renommé
l'identifiant de la vérification dans le rapport, puis relancé les deux bancs. Deux lancements du jeu
inutiles ; Killian a demandé pourquoi le jeu se relançait sans cesse.

**Cause.** Prudence mal placée : rejouer un test qui lance le jeu pour un changement qui ne touche
aucune logique — chaîne d'affichage, commentaire.

**Règle.** Un banc qui lance le jeu se rejoue quand la logique jugée ou le code rendu a changé, pas
pour un libellé : la compilation suffit alors, et la CI rejouera le banc au push. Annoncer à Killian
chaque lancement et ce qu'il doit prouver.

## 2026-10-12 | Le garde GL supposait l'état par défaut hors couche ; Embeddium et Oculus l'ont démenti

**Ce qui a mal tourné.** Sous Oculus et Embeddium, shaderpack coupé, 584 passes OPAQUE du natif ont laissé
`GL_DEPTH_TEST` éteint après l'avoir trouvé allumé (R-1503). Et le premier choix du backend, fait au chargement
du monde, retenait le natif alors qu'un pack était chargé.

**Cause.** Deux suppositions vraies sous Minecraft seul : que `AFTER_ENTITIES` arrive à l'état par défaut (les
passes y finissent) ; que l'API d'Oculus dise l'état du pack à tout moment — elle répond « aucun » tant que son
pipeline de frame n'est pas préparé.

**Règle.** Un garde rend l'état qu'il a **lu**, jamais celui qu'il croit trouver, dès qu'un autre mod peut
passer avant lui. Un état publié par un autre mod se lit là où il est garanti valide — ici, dans la frame,
au stage `AFTER_ENTITIES` —, pas au premier événement venu. Le banc sous mods tiers est celui qui trouve ces
suppositions.

## 2026-10-12 | Un critère d'à-coup jugé contre des frames témoins bruitées a laissé passer un à-coup réel

**Ce qui a mal tourné.** Le premier critère de T-904 comparait la frame la plus lente de la remise en service à la
plus lente de 600 frames témoins, plus 2 ms. Il a passé vert alors qu'AXION ajoutait 3,6 ms au render thread en une
frame : une frame témoin isolée de 5,5 ms couvrait l'à-coup.

**Cause.** Le maximum d'une série bruitée n'est pas une référence ; et le temps de frame mêle le travail d'AXION à
tout le reste.

**Règle.** Un critère de performance porte d'abord sur le travail attribuable, mesuré directement (ici, le temps des
variantes au render thread, contre `budgets.render_prep_ns`) ; le temps de frame ne vient qu'en second. Et une
mesure qui demande plusieurs lancements du jeu (mesurer, instrumenter, vérifier) s'annonce à Killian d'un bloc,
avant la série, avec le nombre de lancements prévu.

## 2026-10-12 | Un champ de definition validé n'était lu par personne

**Ce qui a mal tourné.** `physics.mass`, `center_of_mass`, les amortissements et `ccd` étaient validés par le
schéma depuis des semaines, sans que rien ne les transmette au natif : déclarer une masse ne changeait rien. Et le
schéma acceptait une masse négative, que le natif aurait refusée en silence.

**Cause.** Le schéma a été écrit d'après le CDC, champ par champ, avant ses consommateurs ; rien ne vérifiait
qu'un champ accepté ait un lecteur.

**Règle.** Un champ de definition validé a un lecteur et un test qui en montre l'effet, ou il est refusé avec un
message qui dit pourquoi ; son domaine dans le schéma est celui que le natif accepte. En cherchant un test
manquant, chercher aussi les champs acceptés et ignorés.

## 2026-10-12 | Un défaut intermittent venait du monde des tests, pas du moteur

**Ce qui a mal tourné.** `empilement_60s` échouait 2 fois sur 27 ; une chasse de dix passages n'a rien trouvé. Le
jour où deux scénarios ont échoué ensemble, j'ai d'abord soupçonné mon changement d'ABI.

**Cause.** Le serveur de GameTests, sans `server.properties`, générait un monde normal à graine aléatoire : selon la
graine, l'eau d'un aquifère gagnait une arène et y lançait un cube, qui en percutait un autre.

**Règle.** Un environnement de test se fige entièrement — type de monde, graine, créatures, météo — avant de chasser
un intermittent. Et un échec en CI se lit dans sa trace avant d'accuser le dernier changement : ici, le drapeau
`IN_FLUID` d'un cube au repos l'a dit en une ligne.

## 2026-10-12 | Un couple jamais remis à zéro, pris d'abord pour un défaut du modèle d'eau

**Ce qui a mal tourné.** Un cube que l'eau gagnait s'emballait à 47 rad/s. J'ai d'abord accusé l'échantillonnage
aux coins de l'AABB du monde et corrigé de ce côté : le balayage s'est aggravé (39 cas sur 400 au lieu de 13).

**Cause.** `apply_aero_forces` remettait les forces à zéro à chaque sous-pas, pas les couples ; or
`add_force_at_point` ajoute aussi au couple. Le couple s'accumulait sans fin, et persistait hors de l'eau.

**Règle.** Avant de corriger un modèle physique, tracer la dynamique tick par tick : une vitesse angulaire qui
croît linéairement en vol libre, sans aucune force, dit « état non remis à zéro », pas « modèle faux ». Et
retirer une hypothèse démentie avant d'en essayer une autre.

## 2026-10-13 | Un commentaire faisait d'un seuil de bibliothèque la règle du cahier des charges

**Ce qui a mal tourné.** `set_ccd_enabled` affirmait que le seuil interne de `rapier` « joue le rôle de
`|v|·dt > 0.5·min_dim` » : la CCD automatique de la fiche 5.23 passait pour faite. Elle ne l'était pas. Un
corps non déclaré n'avait jamais la CCD complète, et traversait une plaque cinématique à 200 m/s.

**Cause.** Le commentaire décrivait ce que la bibliothèque était supposée faire, sans que sa source ait été
lue : `rapier` 0.35 ne balaie d'office que le décor fixe, à un autre seuil.

**Règle.** Un commentaire qui fait correspondre une exigence du cahier des charges à un comportement de
bibliothèque se vérifie dans la source de la bibliothèque, puis par un test qui échoue sans le mécanisme
(ici : la plaque cinématique, traversée sans la bascule).

## 2026-10-13 | Une section du suivi insérée en LF dans un fichier en CRLF

**Ce qui a mal tourné.** La section « Definition of Done de M3 » de `tasks/todo.md`, écrite le 2026-10-12
par un script Python, l'avait été avec des fins de ligne LF : 65 lignes LF dans un fichier en CRLF, et une
recherche suivante, écrite en CRLF, ne la trouvait plus.

**Cause.** Le script insérait un texte entre triples guillemets sans convertir ses fins de ligne.

**Règle.** Un script qui écrit `tasks/todo.md` normalise tout le texte (CRLF vers LF), travaille en LF, et
réécrit tout le fichier en CRLF ; puis il vérifie qu'il ne reste aucun LF isolé, et que le BOM et les deux
octets NUL sont toujours là.

## 2026-10-13 | Une garantie de l'export reposait sur une stabilité que rien ne vérifiait

**Ce qui a mal tourné.** Dès que l'export des métriques a porté la mémoire native vivante (allocateur
compteur, ADR-133 D2), `cycle_abi` a échoué : le document écrit au second appel n'avait plus la longueur
annoncée au premier. `NativeBridge.metricsJson` affirmait qu'« une seconde tentative suffit toujours » et
qu'« aucun chemin » ne fait grossir l'export entre deux appels.

**Cause.** Le protocole en deux temps (longueur, puis écriture) supposait un document stable ; une jauge
vivante le rend instable — le tampon que l'appelant alloue entre les deux appels est lui-même compté.

**Règle.** Une garantie de protocole s'obtient par construction, pas par l'absence constatée de
contre-exemple : le natif garde le document qui n'a pas tenu et l'écrit au rappel. Avant d'ajouter une
valeur volatile à un document échangé en plusieurs appels, relire ce que ses appelants supposent. Et un test
qui lit un compteur global au processus isole ce qu'il mesure (arène à lui, binaire à lui), sans quoi des
tests parallèles se voient l'un l'autre.

## 2026-10-13 | L'allocateur compteur a commis deux comportements indéfinis que seul Miri voyait

**Ce qui a mal tourné.** `CountingAllocator` (ADR-133 D2) a été commité vert en local (tests, clippy, bilan
exact) ; le job `miri (ax-mem)` de la CI l'a refusé deux fois. D'abord (794b1c9) : « attempting a read access …
but that tag does not exist in the borrow stack », dans `dealloc`. Puis, une fois ce point corrigé (8296228) :
« deallocating while item [Unique] is weakly protected », sur un `drop(boxed)`. Vert en 38e63ff.

**Cause.** Sous Stacked Borrows, le pointeur qu'un `Vec` ou un `Box` rend à l'allocateur n'a de droits que sur
son contenu. (1) `dealloc` relisait l'arène dans l'en-tête par `ptr.sub(1)` : hors de ces droits. (2) Le premier
correctif rendait le bloc au système par la seule provenance du bloc entier, exposée à l'allocation : cette
écriture retirait ses droits au `Box`, encore protégé tant que la fonction qui l'a reçu par valeur n'a pas rendu
la main. Aucun test natif ne voit l'un ni l'autre.

**Règle.** Un allocateur à en-tête expose **deux** provenances : celle du bloc entier à l'allocation, celle du
pointeur de l'appelant à la libération ; il relit l'en-tête et rend le bloc par
`with_exposed_provenance_mut`. Les tests qui le gardent : libérer par un pointeur tiré d'une tranche du contenu
(unitaire), et un `Box` libéré par la fonction qui le reçoit (allocateur installé). Miri n'est pas installé sur
le poste : un changement `unsafe` d'ax-mem n'est fini qu'au job Miri vert — et un correctif qui fait passer
un premier test Miri peut en révéler un second, plus loin dans le même binaire.

## 2026-10-13 | La garantie « par construction » de l'export en deux temps avait un trou

**Ce qui a mal tourné.** Le correctif de D2 gardait le document qui n'avait pas tenu ; `cycle_abi` est pourtant
devenu rouge une fois sur deux (6391 octets annoncés pour 6389) dès que la mémoire vivante a frôlé une
puissance de dix.

**Cause.** Un document gardé qui ne tenait toujours pas était jeté et remplacé par un document frais, dont la
longueur était annoncée. La « construction » ne couvrait que le chemin heureux ; le test ne la mettait à
l'épreuve que par le hasard du nombre de chiffres d'une jauge.

**Règle.** Une garantie de protocole se teste en provoquant ce qu'elle prétend neutraliser, de façon
déterministe : changer le document entre les appels (un compteur qui gagne neuf chiffres), puis vérifier chaque
branche — trop petit, juste assez, nouvelle demande de longueur.

## 2026-10-13 | `cargo fmt --check` chaîné par `;` : un fichier mal formaté commité

**Ce qui a mal tourné.** 086e89e a été commité et poussé alors que `cargo fmt --all -- --check` venait
d'échouer ; il a fallu un commit de style derrière.

**Cause.** La commande enchaînait la vérification et le commit par `;` : l'échec de la première n'arrêtait pas
le second.

**Règle.** Toute vérification qui précède un commit s'enchaîne par `&&`, jamais par `;` — fmt, clippy, tests.

## 2026-10-13 | La compilation produisait un asset que le chargement refusait ; seul un outil qui enchaîne les deux l'a vu

**Ce qui a mal tourné.** Un objet OBJ sans face compilait, mais le conteneur portait un node vers un mesh absent
(`GEOM` non écrite faute de sommets) : `axion_asset_load` l'aurait refusé. Aucun test ne le voyait — ceux de la
compilation relisaient le conteneur section par section, ceux du chargement partaient de conteneurs sains.

**Cause.** Chaque étape était testée seule ; leur composition — compiler, puis charger le résultat comme le jeu —
ne l'était pas.

**Règle.** `axion-cli validate <source>` compile puis charge par le code du jeu : c'est le test de composition.
Tout nouveau cas limite de la chaîne d'assets se passe aussi par ce chemin, et une sortie du compilateur qui
change fait monter `COMPILER_VERSION` des deux côtés (R-892).

## 2026-10-14 | `serde_json` ajouté au runtime sans relire la table 32.2, qui l'écarte

**Ce qui a mal tourné.** Le lecteur des options `.axion.json` (3464a16) a fait de `serde_json` une dépendance
directe d'`ax-asset`, lié à la bibliothèque native. La table 32.2 écarte pourtant « `serde_json` en runtime jeu ».
L'option de transport recommandée à Killian pour l'ADR-135 allait déjà contre cette règle. L'écart a été vu en
relisant un commentaire de `gltf_extras.rs`, après le push ; Killian l'a accepté et borné par l'ADR-136.

**Cause.** La table 32.2 a été consultée pour ce qu'elle retient (`serde`, `ciborium`), pas pour ce qu'elle
écarte. `cargo deny` ne voit rien : il juge les licences et les sources, pas les choix d'architecture.

**Règle.** Avant d'ajouter une dépendance à un crate du runtime — ou de recommander une option qui en suppose
une —, relire la table 32.2 en entier, la liste « Écarté » comprise, et chercher dans le code les commentaires
qui la citent.

## 2026-10-14 | Une branche d'erreur testée par doublure, que l'implémentation réelle n'atteignait jamais

**Ce qui a mal tourné.** `AssetRegistry` et `DefinitionRegistry` traitent l'`IOException` de
`AssetSource.read()` — asset de secours, definition refusée —, et leurs tests le vérifient par une
`FakeSource` qui lève à la lecture. En jeu, `ResourceAssetSource` écartait pourtant une ressource illisible
dès l'énumération : ces branches étaient mortes, et un `.axion.json` illisible aurait laissé compiler sa
source avec les défauts, sans autre trace qu'un avertissement du journal. Vu en relisant la tranche 7 de
l'ADR-135 avant son commit ; un test sur la vraie classe l'a confirmé (la source partait en compilation).

**Cause.** La doublure promettait un comportement — « lisible à l'énumération, illisible à la lecture » — que
l'implémentation réelle ne produisait pas, et rien ne testait l'implémentation réelle : elle dépend d'un
`ResourceManager`, réputé impossible à fabriquer hors du jeu.

**Règle.** Quand une branche d'erreur n'est exercée que par une doublure, vérifier que l'implémentation réelle
peut la déclencher, et la tester si ses dépendances se simulent. Un `ResourceManager` se fabrique en test
(`ResourceAssetSourceTest`) : `ResourceAssetSource` n'a plus d'excuse.

## 2026-10-15 | `/axion bench --json` écrivait au chemin reçu, au niveau de permission 2

**Ce qui a mal tourné.** La tranche 9 de C-72 passait l'argument de `--json` tel quel à `Path.of` : un
opérateur de niveau 2 pouvait écrire ou écraser n'importe quel fichier que le processus du serveur atteint
(un JAR de mod, une configuration). `/axion metrics export`, lui, écrivait déjà sous `<gameDir>/axion/`.
Relevé par l'audit de la Definition of Done de M2, corrigé le jour même.

**Cause.** Le réflexe d'une CLI — un chemin libre, puisqu'elle tourne avec les droits de celui qui la lance —
appliqué à une commande de serveur, qui agit avec les droits du serveur pour le compte d'un opérateur.

**Règle.** Une commande en jeu qui écrit un fichier n'accepte qu'un nom simple et écrit sous
`<gameDir>/axion/<sous-dossier>/` (`SchemaTwoWriter.targetIn`, `export`, `trace`) ; elle journalise le
chemin et l'auteur (R-810).

## 2026-10-15 | Une option recommandée sans avoir lu la surface qu'elle implémente

**Ce qui a mal tourné.** Pour C-70, j'ai recommandé à Killian un « fournisseur minimal » d'`AxionApi`, et il
l'a retenu. En lisant ensuite la surface, il est apparu irréalisable sans bouchons : chaque accesseur doit
rendre un service réel, et `Assembly` porte vingt-quatre méthodes dont la moitié relève de M4 à M9. Il a
fallu lui reposer la question.

**Cause.** L'option a été formulée d'après le rapport d'audit — qui énumérait ce qui manquait — et non
d'après le code de l'interface à implémenter.

**Règle.** Avant de recommander une option d'implémentation, lire la surface qu'elle devra remplir en entier
(signatures, types rendus, leurs propres méthodes) et vérifier qu'aucune partie ne relève d'un jalon à
venir. Un rapport dit ce qui manque, pas ce que coûte de le combler.

## 2026-10-15 | INV-08 : l'audit avait vu meshoptimizer, pas zstd

**Ce qui a mal tourné.** L'audit de M2 signalait que meshoptimizer allouait hors du compteur. En le
corrigeant, une recherche systématique des bibliothèques C liées a trouvé zstd dans le même cas — et
zstd tourne aussi en jeu, à chaque chargement d'asset. Corriger la seule ligne de l'audit aurait laissé
l'invariant faux.

**Cause.** Un invariant d'allocation a été jugé sur le code Rust et sur la dépendance qu'on venait de lire,
pas sur l'arbre des dépendances compilées.

**Règle.** INV-08 se vérifie en recensant les crates qui compilent du C ou du C++ (`cc`, `*-sys`, dans
`Cargo.lock` et `cargo tree -p ax-ffi`) ; chacune passe par `ax_asset::foreign_heap` ou un équivalent
avant d'entrer (ADR-138).


## 2026-10-15 | ADR-139 avait perdu une clause de l'option tranchée par Killian

**Ce qui a mal tourné.** Killian a retenu l'option « tout fichier sous `axion/models/` qui n'est ni une
source, ni un `.axion.json`, ni une image, **borné par `max_source_bytes`** ». ADR-139 et la première
implémentation reprenaient tout sauf la borne. Relu dans la transcription avant le commit, rétabli : un
voisin plus grand reste énuméré mais n'est pas lu.

**Cause.** L'ADR a été rédigé d'après le libellé court de l'option, pas d'après sa description complète.

**Règle.** Avant d'implémenter une décision prise par `AskUserQuestion`, relire la description de l'option
retenue clause par clause et cocher chacune dans l'ADR et dans le code. Une clause absente de l'ADR est
une décision non appliquée.

## 2026-10-15 | Deux ADR datés du lendemain

**Ce qui a mal tourné.** ADR-138 et ADR-139 portaient la date du 2026-10-16, ainsi que la todo et une
leçon, alors que la session se déroulait le 2026-10-15 — ADR-138 a été poussé ainsi. Corrigé au commit
suivant.

**Cause.** La date a été déduite du fil (une session qui passe minuit), pas lue.

**Règle.** Une date écrite dans un ADR, la todo ou une leçon se lit avec `date` au moment de l'écrire.

## 2026-10-15 | La CI locale lancée pendant qu'on édite encore les sources

**Ce qui a mal tourné.** `local_ci.py` tournait en arrière-plan pendant que je modifiais des fichiers
Java : le job GameTests a compilé un état intermédiaire et a échoué sur des symboles absents.

**Cause.** Un job lancé en arrière-plan lit l'arbre de travail au moment où il compile, pas au moment où
on le lance.

**Règle.** Pendant une CI locale, ne modifier que des fichiers qu'aucun job ne lit (todo, leçons,
ADR) ; un échec obtenu sur un arbre modifié en cours de route ne vaut ni rouge ni vert : relancer.

## 2026-10-15 | `meshopt_setAllocator` déclaré à la main alors que le crate le lie déjà

**Ce qui a mal tourné.** ADR-138 affirmait que le crate `meshopt` 0.6.2 n'expose pas
`meshopt_setAllocator`, et `foreign_heap` le redéclarait dans un bloc `extern "C"` écrit à la main.
En rédigeant la note de la base de connaissances, une recherche dans la source du crate l'a trouvé :
`src/ffi.rs` inclut `gen/bindings.rs`, générés par bindgen, et `meshopt::ffi::meshopt_setAllocator`
est public. Corrigé : la liaison du crate remplace la déclaration manuelle.

**Cause.** L'absence a été conclue de l'API de haut niveau du crate (`lib.rs`), sans chercher dans ses
liaisons brutes.

**Règle.** Avant de déclarer une fonction étrangère soi-même, chercher son nom dans la source du crate
`-sys` ou du module `ffi` (`~/.cargo/registry/src/*/<crate>-<version>/`). Une signature recopiée à la
main peut diverger de l'en-tête sans qu'aucun compilateur ne le dise.

## 2026-10-15 | M3 ouvert sur une recommandation qui taisait que M1 et M2 n'étaient pas clos

**Ce qui a mal tourné.** Le 2026-09-19, une question sur C-70 proposait « Démarrer M3 (recommandé) ».
Killian l'a retenue. La todo disait alors « Jalon en cours : M1 » ; la Definition of Done de M1 n'était
pas prononcée, celle de M2 n'avait jamais été vérifiée. Trois semaines de M3 se sont empilées sur deux
jalons ouverts, ce que l'audit de M2 n'a mis au jour que le 2026-10-13 — et Killian l'a appris en
demandant, le 2026-10-15, si M2 était fini.

**Cause.** L'option a été présentée comme une direction de travail, sans le fait qui la conditionnait :
l'état des Definition of Done des jalons précédents. Une recommandation qui omet ce fait fait trancher
l'utilisateur à l'aveugle.

**Règle.** Aucun travail d'un jalon N+1 tant que la Definition of Done du jalon N n'est pas prononcée par
Killian. Toute question qui propose d'ouvrir un jalon, ou de travailler hors du jalon courant, énonce
d'abord en clair, dans la question, ce qui reste ouvert dans les jalons précédents — et ne recommande pas
de l'ouvrir tant qu'il en reste. Depuis le 2026-10-15 : M2 d'abord ; M3 seulement sur demande explicite.

## 2026-10-16 | Blender planté par le script d'export de la caisse

**Ce qui a mal tourné.** Pour écarter du GLB une propriété de l'addon MCP (`blendermcp_server_running`),
le script mettait de côté les propriétés système de la scène, les supprimait, exportait, puis les
réaffectait. Blender s'est fermé sur `EXCEPTION_ACCESS_VIOLATION` à la réaffectation. Rien n'a été
perdu : le `.blend` était sauvegardé et le GLB écrit avant la ligne fautive.

**Cause.** Une valeur composée lue dans un groupe d'IDProperty est une référence vers la mémoire de
Blender, pas une copie. Supprimée, la propriété libère cette mémoire ; la réaffecter fait lire de la
mémoire libérée.

**Règle.** Ne jamais modifier les propriétés de la scène de Killian pour un export. Exporter chaque
modèle depuis une scène temporaire qui ne porte que sa hiérarchie (`bpy.data.scenes.new`, export
`use_active_scene`, scène supprimée ensuite), puis relire le bloc JSON du GLB produit : aucun extra de
scène, `doubleSided` seulement sur le tissu. Sauvegarder le `.blend` après chaque modèle.

## 2026-10-16 | Un job de CI annulé, pris un instant pour un échec à comprendre

**Ce qui a mal tourné.** Le run de `10fb013` est revenu `cancelled`, `test-render` annulé et non vert.
La cause n'était pas le code : `ci.yml` règle `concurrency: cancel-in-progress: true` sur `master`, et
le run planifié du fuzzing, parti entre-temps sur le même ref, a annulé le run en cours. Une poussée
rapprochée fait de même.

**Cause.** Un run annulé a été lu comme un run du commit, alors qu'il n'a rien jugé.

**Règle.** Un run `cancelled` ne vaut ni vert ni rouge. Vérifier le run du dernier commit qui porte le
code — il couvre les précédents — ou relancer les jobs annulés (`gh run rerun <id> --failed`). Ne
jamais annoncer une CI verte sur un run dont un job est annulé.

## 2026-10-16 | Une mutation a suspendu la suite une heure et demie, et `@Timeout` n'y pouvait rien

**Ce qui a mal tourné.** Une mutation de `PhysicsMaterials` retirait la détection des cycles
d'héritage. Le test du cycle n'a pas échoué : la marche d'héritage de `resolve` a bouclé sans fin, et
la campagne de mutations est restée suspendue jusqu'à l'arrêt à la main de l'exécuteur de tests. Un
`@Timeout(10 s)` ajouté ensuite n'a rien changé : le run a encore tenu 618 s, jusqu'à un nouvel arrêt.

**Cause.** La marche reposait sur un invariant établi ailleurs (le point fixe de `load`) ; et
`@Timeout` de JUnit, dans son mode par défaut, interrompt le thread du test, ce qu'une boucle de calcul
qui ne consulte jamais l'interruption ignore.

**Règle.** Toute boucle qui suit des liens venus de données (parents, références) est bornée par le
nombre de nœuds, dans le code même : un cycle qui échapperait à sa détection donne alors un résultat
faux, que les tests voient, et jamais une suspension. Ne pas compter sur `@Timeout` contre une boucle de
calcul. Lancer les campagnes de mutations avec un délai par exécution et surveiller l'heure de départ
de l'exécuteur de tests.

## 2026-10-17 | Un lecteur de tampon qui accepte « toute version depuis N » lit de travers la suivante

**Ce qui a mal tourné.** `NativeDebugLoader` acceptait tout schéma de `DEBUG` supérieur ou égal à 1, sur
la foi d'un commentaire de `BufferKind::schema_version` : une charge n'évoluerait que par ajout en fin.
L'amendement A1 d'ADR-121 a remplacé `DebugBody` (24 o) par `DebugRange` (32 o) au schéma 2 : l'ancien
lecteur l'aurait accepté et lu de travers, sans erreur.

**Cause.** La règle d'évolution « par ajout en fin » n'était qu'un commentaire, ni dans le CDC (R-262 dit
seulement « schéma versionné ») ni dans un ADR. Le lecteur s'appuyait sur une promesse que rien ne tenait.

**Règle.** Un lecteur de tampon compare la version de schéma à **la** version qu'il sait lire, à
l'égalité ; « depuis N » seulement si un ADR garantit l'évolution par ajout en fin pour ce kind. Le
commentaire de `schema_version` dit désormais la vraie règle.

## 2026-10-17 | Une mutation du natif « passe » le test JNI parce que Gradle a chargé une autre bibliothèque

**Ce qui a mal tourné.** Dans la campagne d'ADR-148, la mutation du pont JNI (`jni_asset_diagnostics`
rendant une taille nulle) a survécu à `NativeBridgeTest`, qui l'aurait pourtant vue. Le script imposait
`CARGO_TARGET_DIR` à toutes ses commandes, Gradle compris : Gradle a construit la bibliothèque mutée
dans cette cible, et le test a chargé celle de la cible par défaut, non mutée. Une mutation non exercée
passait pour une mutation survivante — l'inverse, une mutation crue tuée sans l'être, était tout aussi
possible.

**Cause.** `CARGO_TARGET_DIR` sert ici à contourner le verrou LNK1104 des tests Rust ; il ne vaut que
pour `cargo`. La bibliothèque que charge la JVM est celle que Gradle construit dans `target/`.

**Règle.** Dans un script de mutations, `CARGO_TARGET_DIR` ne va qu'aux commandes `cargo` ; une commande
Gradle garde l'environnement tel quel. Une mutation du natif jugée par un test Java se vérifie d'abord
rouge sur un cas connu avant de croire son verdict.

## 2026-10-17 | Un test d'échappement écrit par l'outil Write ne testait pas l'échappement

**Ce qui a mal tourné.** Le test `une_cle_echappee_compte_comme_nodes` (`gltf_scenes.rs`) devait
porter la clé `no\u0064es` ; l'outil Write a décodé l'échappement, et le fichier portait `nodes`. Le
test passait sans rien vérifier de ce que son nom annonce ; la mutation « clé échappée ignorée » a
survécu, et les verdicts croisés des mutations voisines étaient incohérents.

**Cause.** Un échappement Unicode voulu littéral dans le contenu d'un appel d'outil arrive décodé
(note BDC : « Un échappement Unicode voulu littéral dans un appel d'outil de Claude Code peut arriver décodé dans le fichier »).

**Règle.** Un antislash-u littéral s'écrit par un script qui construit l'antislash (`chr(92)`), et se
relit par `grep` sur le disque. Une mutation qui survit se lit d'abord dans le fichier de test avant
qu'on touche au code.

## 2026-10-18 | Une mutation du chemin de compilation survit au banc parce que le cache du client est chaud

**Ce qui a mal tourné.** Dans la tranche 2 d'ADR-150, la mutation « compilation client jamais pompée »
a survécu au banc de rendu : le nouveau cache `client-cache` n'était pas effacé par `runRenderTest*`,
et chaque modèle y était repris à la découverte, sans compilation. Le banc vert ne prouvait rien du
chemin de compilation du client.

**Cause.** Le nettoyage du banc ne connaissait que `axion/cache` : un répertoire de cache ajouté n'y
entre pas de lui-même, et un cache court-circuite exactement le code qu'une telle mutation retire.

**Règle.** Tout nouveau cache s'ajoute au nettoyage des tâches qui jugent ce qu'il cache (bancs,
GameTests). Une mutation d'un chemin qu'un cache court-circuite se juge cache neuf ; une mutation qui
survit se regarde d'abord sous cet angle.

## 2026-10-18 | Un décodeur réseau a borné un champ plus étroitement que l'option qu'il transporte

**Ce qui a mal tourné.** Dans la tranche 3b d'ADR-150, `ServerHandshake.decode` refusait un retard
d'interpolation au-delà de 5 000 ms, alors que `net.interpolation_delay_ms` admettait tout entier
positif : un serveur configuré à 6 000 ms aurait vu chaque client ignorer son handshake, et au-delà
de 65 535 l'encodeur aurait levé. Relevé en préparant la tranche 3c, avant tout usage.

**Cause.** La borne du décodeur a été choisie pour le message, sans regarder le domaine de l'option
qui le remplit ; les tests ne faisaient passer que des valeurs choisies à la main.

**Règle.** Quand un message porte une option, le domaine du décodeur contient celui de l'option, et
un test fait passer par le message chaque borne lue dans `ConfigSchema`. Une option sans borne
haute que le fil doit porter prend la borne du type du fil, dans `ax-model`.

## 2026-10-18 | Une campagne de mutations a compté pour rouges des passages qui n'atteignaient pas les tests

**Ce qui a mal tourné.** Pendant la campagne de l'étape 4b d'ADR-150, j'ai modifié le générateur Rust
(`tools/codegen`) sans régénérer le Java. La tâche Gradle `test` dépend de `codegen`, qui lance les tests
de parité Rust : chaque passage suivant a échoué avant les tests, et le script, qui ne regardait que le
code de retour, l'a compté comme une mutation rouge. La restauration finale, rouge, l'a trahi.

**Cause.** Le verdict « rouge » se tirait du seul code de retour de Gradle, et la base n'était pas
vérifiée avant les mutations ; la règle du 2026-10-10 (arbre figé pendant une boucle) ne visait que le
Java, alors que le build Java dépend aussi du Rust.

**Règle.** Un script de mutations vérifie d'abord que la base est verte, ne compte rouge qu'un échec de
tests (« There were failing tests »), et range tout autre échec — compilation, `codegen` — à part. Rien du
dépôt ne se modifie pendant une campagne, Rust compris : le build Java en dépend.

## 2026-10-20 | Le banc de rendu restait vert sans snapshots

**Ce qui a mal tourné.** Après la fin du pont provisoire (tranche 4 d'ADR-150), le banc de rendu est
resté vert avec l'application des snapshots coupée : ses scènes sont immobiles, et les données
d'apparition suffisent à les placer. Le premier verdict de mouvement ajouté, T-410, est resté rouge pour
une autre raison : le cube lâché ne tombait même pas chez le serveur.

**Cause.** Le monde du banc est créé en mode spectateur, et un spectateur n'observe pas (R-612) : sans
observateur, tout corps y dort. Rien ne bouge jamais dans le banc, ce qu'aucun verdict ne voyait.

**Règle.** Un vert du banc ne prouve un chemin que si la mutation de ce chemin le fait rougir : à
vérifier avant de le compter comme preuve. Un verdict de mouvement déclare un observateur
(`ObservateursDeTest.declarer`), et se place en fin de scénario pour qu'aucun autre ne voie la scène
éveillée.

## 2026-10-20 | T-412 rouge à cause de son seuil, pas du code

**Ce qui a mal tourné.** T-412 (20 % de snapshots perdus) exigeait un écart à la trajectoire de
0,05 bloc au plus, un chiffre posé sans calcul. Il échouait à 0,318 bloc. Le même jour, T-413 échouait
sur une saccade de 0,054 bloc.

**Cause.** Pour T-412, le seuil contredisait la spec : trois pertes de suite font 300 ms sans snapshot,
et 21.7 impose 250 ms d'extrapolation puis le figement — 0,319 bloc sur ce cercle. Pour T-413, c'était
bien le code : l'horloge du serveur estimée sautait de 10,77 ms quand l'arrivée retenue sortait de sa
fenêtre, soit exactement 0,054 bloc à 5 m/s. Les deux rouges se ressemblaient ; seule la mesure les a
séparés.

**Règle.** Un seuil de test se dérive du contrat de la spec et du scénario (ici, la borne
d'extrapolation au bout du plus long trou), et le calcul figure dans le test. Un rouge s'instrumente
avant de toucher au code ou au seuil : relâcher un seuil n'est permis que si le calcul montre qu'il
était faux.

## 2026-10-21 | Deux intermittences dans les GameTests du harnais réseau

**Ce qui a mal tourné.** Les GameTests du harnais de joueurs simulés échouaient une fois sur deux ou
trois, sur deux tests différents : T-422 (« état reçu au tick 81, que le serveur n'a pas tenu ») et
T-418 (« le cube 231 n'a pas livré son dernier état »). Une campagne de mutations l'a révélé par sa
restauration rouge.

**Cause.** Les rappels planifiés d'un même tick s'exécutent dans l'ordre d'un `Object2LongOpenHashMap`
(`GameTestInfo`) : le rappel de fin lisait parfois les trames avant que le rappel de chaque tick ait
noté l'état du serveur. Et T-418 jugeait à un tick fixe un système à file d'attente : sous un plafond
serré, l'état récent d'un cube encore éveillé attendait son tour — retardé, pas omis.

**Règle.** Le travail d'un tick qui dépend d'un ordre se fait dans une méthode idempotente, gardée par
le numéro du tick, que tout rappel appelle avant de lire. Une propriété « finit par » se vérifie par une
attente bornée (`succeedWhen`). Un vert de GameTest ne vaut que répété : trois passages de suite, et
une restauration rouge de campagne s'instruit comme un échec.

## 2026-10-22 | Une surveillance de CI qui conclut sur un run annulé ou encore en file

**Ce qui a mal tourné.** La surveillance du commit 20d329f est restée sans conclusion : la poussée
suivante (2733949) avait annulé son run, la CI annulant le run en cours d'une branche à chaque
poussée. Celle de 2733949 a conclu « en attente = 0 » sans lister de job : le run était encore en
file, sans aucun job, et le compte des jobs non terminés valait donc zéro.

**Cause.** Deux suppositions fausses dans la boucle de surveillance : qu'un run lancé aille jusqu'au
bout, et qu'un compte de jobs non terminés nul dise qu'ils le sont tous.

**Règle.** Juger la CI d'une tranche sur le run du dernier commit poussé, qui couvre les précédents ;
un run « cancelled » d'un commit antérieur n'est pas un échec. Attendre le statut `completed` du
run lui-même, et pas seulement l'absence de job en cours.

## 2026-10-22 | Une mutation classée « COMPILE » par erreur

**Ce qui a mal tourné.** Une mutation de l'étape 1b, rouge en réalité, a été classée « COMPILE » par
le script de campagne, qui cherchait `error[E` dans toute la sortie de `cargo test`.

**Règle.** Une mutation classée « COMPILE » se relance seule, et son verdict se lit dans la sortie
du test, avant de conclure qu'elle ne prouve rien.

## 2026-10-22 | Un multiplicateur de solveur lu comme un effort

**Ce qui a mal tourné.** L'étape 5 des joints lisait `ImpulseJoint::impulses` de Rapier comme l'effort
du joint. Le couple d'un porte-à-faux s'y lisait nul, la force au quart, l'énergie d'un choc à zéro.

**Cause.** Rapier n'y garde que le multiplicateur de son dernier sous-pas interne. Ce multiplicateur
est pris dans une base qu'il orthogonalise lui-même, et l'ordre de cette base change selon la voie,
scalaire ou SIMD, qu'il choisit en interne.

**Règle.** Un multiplicateur de solveur n'est pas un effort. Exiger l'impulsion réellement appliquée
(ADR-152, P3) ou la mesurer ; ne jamais en reconstruire une en rejouant les règles internes du
solveur.

## 2026-10-22 | Un moteur prouvé sans charge

**Ce qui a mal tourné.** T-331 vérifiait le moteur sans gravité. Sous une charge en porte-à-faux, ni le
moteur ni la friction de Rapier tel que publié ne tenaient : la boule tombait de 0,65 bloc en une
seconde, même à force infinie.

**Règle.** Un moteur, une friction ou un servo se testent aussi sous une charge couplée par un bras de
levier, avec la chute ou la flèche attendue chiffrée.

## 2026-10-22 | Un script Python a changé les fins de ligne d'un fichier

**Ce qui a mal tourné.** Une réécriture par `open(p, "w").write(...)` a passé en CRLF un fichier LF de
Rapier vendorisé. Le diff couvrait le fichier entier au lieu de 70 lignes.

**Règle.** Un script qui modifie un fichier du dépôt lit et écrit des octets (`read_bytes`,
`write_bytes`), ou passe `newline="
"` ; on vérifie ensuite avec `file` que les fins de ligne n'ont
pas bougé.

## 2026-10-22 | Une commande bloquée sur l'entrée standard

**Ce qui a mal tourné.** Un `cat > fichier` laissé sans argument dans une commande composée a attendu
l'entrée standard jusqu'au délai, et la mesure qui suivait n'a jamais tourné.

**Règle.** Une commande longue ou lancée en arrière-plan reçoit `< /dev/null`, et ne contient aucun
`cat` sans fichier d'entrée.

## 2026-10-24 | Une exactitude flottante testée sur un seul point

**Ce qui a mal tourné.** Le test de réversibilité du grippage restait vert quand on remplaçait le
rétablissement exact des limites par la formule générale à f = 1. La formule ne redonne pas les
bornes au bit près pour 10 à 40 % des positions, mais le test n'en essayait qu'une, tombée du bon
côté.

**Règle.** Une propriété d'exactitude flottante (« à l'identique », « au bit près ») se teste sur
de nombreuses valeurs ; on mesure d'abord, hors du test, la proportion de cas inexacts du mutant.

## 2026-10-24 | Un banc de rendu bloqué qui remplit 13,8 Go de journal

**Ce qui a mal tourné.** Sur la CI, le banc vanilla de 1f3da8b a tourné 55 minutes et laissé un
journal de 13,8 Go, que ni `gh run view --log-failed` ni `gh api` n'ont pu rapatrier ; le job est
resté « en cours » dans une étape post-run. Le run suivant, même code, était vert.

**Cause.** Sous le rendu logiciel, la fenêtre de chargement anticipée de Forge n'a pas pu s'ouvrir dans
son délai fixe de 30 s. Forge pose alors une question y/n (`tinyfd_messageBox`), qui sans interface
graphique se pose sur la console ; l'entrée standard du banc étant vide, elle s'est reposée 292 562 fois.

**Règle.** Un client ou un serveur lancé sans surveillance a une entrée standard qui répond, et chaque
étape de CI qui le lance a son propre `timeout-minutes`. Un journal de job géant se lit par morceaux
(`curl -m` sur l'API des journaux, puis comptage des lignes répétées), pas en entier. Désactiver
`earlyWindowControl` n'est pas une parade : le banc testerait un autre contexte GL que les joueurs.

## 2026-10-24 | Un exemple de refus devenu une fonction

**Ce qui a mal tourné.** En implémentant l'overlay `joints` (rang 5), quatre tests ont cassé — deux JUnit,
l'essai JNI, un test ABI natif — : chacun le prenait pour l'exemple d'un overlay que le natif refuse.

**Règle.** Avant d'implémenter ce qui était refusé, chercher les tests qui s'en servent comme exemple de
refus (`grep` sur le rang, le nom, le bit), et les porter sur un autre exemple encore refusé dans le même
commit.

## 2026-10-25 | Une GameTest qui jugeait où un corps se pose après une chute

**Ce qui a mal tourné.** Trois GameTests de persistance ajoutées, la charnière rompue de l'étape 5a
d'ADR-151 a échoué, au bit près à chaque essai : `b` posé sur le flanc, à (2,5 ; −0,5) de la racine au
lieu de (2 ; −1). Sans les trois tests, la suite passait. L'hypothèse d'une dégradation du gouverneur a
été écartée : le second essai n'en montrait aucune.

**Cause.** Les GameTests d'un lot sont disposées côte à côte : en ajouter déplace les autres, donc leur
position absolue, donc les arrondis de la simulation. La chute de `b` après la rupture finit dans un
équilibre instable — à plat ou sur le flanc — que ce décalage fait basculer. Le test jugeait la pose de
repos, pas ce qu'il voulait prouver : la pose relative transmise.

**Règle.** Une GameTest physique ne juge pas la pose de repos d'un corps qui tombe, roule ou bascule : elle
juge la propriété visée contre l'état que tient le serveur (ici, la pose relative calculée depuis les
poses monde, au quantum du réseau près), plus une borne grossière sur le mouvement. Un échec qui
apparaît en ajoutant des tests ailleurs se vérifie d'abord en retirant ces tests de la découverte.

## 2026-10-25 | La fenêtre anticipée de Forge bloquée sur la sonde de GL 4.6

**Ce qui a mal tourné.** Le banc vanilla de 887795d a échoué deux fois de suite sur la CI, en dix
secondes, « Timed out trying to setup the Game Window » ; les bancs natif et shaderpack du même job
sont passés. Même image de runner, même Mesa (25.2.8), même Xvfb que le run vert précédent.

**Cause.** La fenêtre anticipée de Forge sonde les versions de GL de la plus haute à la plus basse, sous
un minuteur fixe de 10 s armé avant la première. Sous llvmpipe, qui ne fournit que GL 4.5, la sonde de
4.6 échoue d'habitude aussitôt (run vert : 4.5 obtenu en 0,2 s) ; ici, elle s'est bloquée jusqu'au
minuteur. Le code du commit n'y était pour rien : rien d'AXION ne tourne avant cette fenêtre.

**Règle.** Sous rendu logiciel (`LIBGL_ALWAYS_SOFTWARE=1`), le banc pose
`earlyWindowSkipGLVersions = ["4.6"]` dans le `fml.toml` de son répertoire : même contexte, sans la
sonde. Sur une vraie carte, ne rien changer. Un échec d'infrastructure qui revient à la relance se
compare d'abord, ligne à ligne, au journal du dernier run vert.

**Correction, le même jour.** Le run de 96a05a0 a sauté la sonde 4.6 (« Skipping GL version 4.6 »)
et expiré quand même, sur la sonde 4.5 : c'est la toute première ouverture d'un contexte llvmpipe du
job qui est lente (4 à 5 s d'habitude, plus de 10 s ce jour-là), quelle que soit la version. La sonde
sautée reste juste, mais ne suffisait pas : `tools/ci/banc_de_rendu.sh` rejoue une fois un banc dont
la sortie porte « Timed out trying to setup the Game Window », et seulement celui-là. Ne pas tenir une
cause pour établie sur un seul run vert après un correctif.

## 2026-10-25 | Deux tests qui ne voyaient pas ce qu'ils croyaient voir

**Ce qui a mal tourné.** La mutation « le sommeil de naissance sans effet » a survécu aux tests de
restauration. Et un test ABI d'ADR-151 a cessé de passer quand les racines fixes sont entrées dans la
gestion d'activité ; l'observateur ajouté au flux n'y changeait rien.

**Cause.** Les tests de restauration faisaient leur premier tri d'activité sans joueur : la gestion
d'activité y endort d'elle-même toute assembly, née endormie ou non. L'aide du test ABI annonçait une
seule commande à `axion_sim_submit` (troisième argument), quel que soit son flux : la seconde était
ignorée sans erreur. Le test ABI, lui, n'était vert que grâce au défaut corrigé.

**Règle.** Un test de sommeil ou de réveil met un joueur à portée dès le premier tick, ou il ne
distingue pas « né endormi » de « endormi par le rayon ». Une aide qui soumet un flux compte ses
commandes au lieu de les annoncer. Un test qui casse quand un défaut se corrige s'appuyait sur ce
défaut : sa prémisse se corrige avec lui, pas son assertion.

## 2026-10-27 | Une dépendance montée sans régénérer le NOTICE

**Ce qui a mal tourné.** Quatre avis RustSec sur `zstd` rendaient `deps` rouge ; la montée de `zstd`,
`zstd-safe` et `zstd-sys` a été vérifiée par `cargo deny`, les tests et les empreintes des assets, puis
poussée — et `deps` est resté rouge : l'étape « NOTICE a jour » (R-2290) voyait les anciennes versions,
et une licence changée (`zstd` 0.14 passe de MIT à BSD-3-Clause).

**Cause.** Le NOTICE est engendré depuis l'arbre de dépendances ; rien ne le régénère tout seul, et
`cargo deny check` ne le regarde pas.

**Règle.** Tout changement de `Cargo.lock` se suit de `python tools/deps/gen_notice.py`, et se vérifie par
`python tools/ci/local_ci.py deps` avant de pousser — ce job rejoue exactement l'étape.

## 2026-10-27 | Un client simulé qui écrivait sur une connexion fermée

**Ce qui a mal tourné.** La GameTest `r1690` (un client qui inonde le serveur est déconnecté) échouait une
fois sur trois à dix sur une `ClosedChannelException`, sans trace : le rapporteur des GameTests ne donne
que le message.

**Cause.** Le serveur envoie ses trames en fin de tick, puis déconnecte le joueur abusif dans le même tick.
Au tick suivant, le client simulé lisait la trame restée dans la file de l'`EmbeddedChannel` fermé et y
écrivait son acquittement. À 10 Hz, la dernière trame précédait ou non la déconnexion : d'où
l'intermittence.

**Règle.** Un client simulé lit ce qu'il a reçu, mais n'écrit que si sa connexion est ouverte. Une
intermittence sans trace se reproduit avec une sonde qui imprime la pile, en attrapant `Throwable` :
Netty relance des exceptions vérifiées sans les déclarer. Le test de non-régression force le cas
(ne plus lire pendant dix ticks, puis fermer) au lieu de compter sur le hasard du tick.

## 2026-10-28 | Un audit d'écritures vert en local, rouge en CI, et à demi aveugle

**Ce qui a mal tourné.** L'audit T-437 (JFR et relevé du dossier) passait en local avec trois mutations
rouges, et la première CI l'a fait échouer : la trace de simulation, que seule la CI active par
`JAVA_TOOL_OPTIONS`, s'écrivait à la racine du dossier de jeu. En cherchant pourquoi le volet JFR ne
l'avait pas vue, il est apparu qu'il ne voyait presque rien : `jfr print` ne rend que 5 cadres par pile par
défaut, et toute écriture faite derrière un `BufferedWriter` paraissait sans classe d'AXION.

**Cause.** Deux angles morts. L'environnement local ne reproduisait pas celui de la CI (une option posée
dans `ci.yml` seulement). Et les mutations de l'audit n'éprouvaient que des écritures à pile courte : aucune
ne mettait AXION à plus de 5 cadres de l'écriture.

**Règle.** Un contrôle qui tourne en CI se vérifie en local avec l'environnement de la CI, variables de
`ci.yml` comprises — et sans espace dans les chemins de `JAVA_TOOL_OPTIONS`, qui les coupe. Un outil qui
résume (`jfr print`, un formateur de pile) se lit avec ses limites par défaut en tête : demander la
profondeur voulue, ou lire la source en flux. Les mutations d'un audit couvrent aussi le cas profond, pas
seulement le cas direct.

## 2026-10-28 | Des tests de document à jour sans avoir rien vérifié

**Ce qui a mal tourné.** Les tests qui confrontent `docs/schema/persistence-3.md` au code passaient ;
six mutations du document survivaient pourtant. La tâche `test` restait `UP-TO-DATE` : le document,
lu par un chemin (`axion.repo.dir`), n'était pas une entrée de la tâche. Un premier rejeu des mutations
les a toutes données rouges à tort : Gradle relance toujours une tâche qui vient d'échouer, et la
mutation précédente avait échoué.

**Cause.** Un chemin passé en propriété est une chaîne ; le contenu du fichier n'est pas suivi.

**Règle.** Tout fichier qu'un test lit par chemin est déclaré en entrée (`inputs.files`) — `docs/schema`
l'est désormais. Une mutation se joue après un passage vert, jamais à la suite d'une autre mutation.

## 2026-10-28 | Le culling a rendu muets les témoins du banc de rendu

**Ce qui a mal tourné.** Le premier banc de rendu après le culling (ADR-154) est resté rouge à « la scène
prête » : il attendait dans la frame les assemblies qu'il pose derrière la caméra pour exercer chaque passe
sans les montrer, et le culling les écartait à juste titre.

**Cause.** Le banc tenait « posée hors du champ » pour « dessinée », vrai seulement tant que rien ne
cullait.

**Règle.** Un témoin qui doit être dessiné hors du champ le dit au moteur par un moyen générique
(`noCulling`, que Minecraft honore aussi), jamais par une exception sur son nom dans le moteur. Avant de
livrer un filtre de rendu, chercher ce que les bancs supposent dessiné.

## 2026-10-28 | Le banc de rendu en pause, bloqué dix minutes

**Ce qui a mal tourné.** Un banc de rendu est resté 600 s à « le monde chargé », puis rouge. Killian l'avait
annoncé : une fenêtre qui perd le focus pendant le chargement ouvre l'écran de pause, et l'étape attend un
écran nul qui ne vient jamais. Un premier banc rouge du même après-midi, attribué au seul culling, a
probablement attendu de même.

**Cause.** `pauseOnLostFocus = false` n'était posé qu'à « figer les réglages », après le chargement.

**Règle.** Un banc qui pilote le client coupe la pause au focus perdu avant de charger le monde, et
referme tout écran de pause qui s'ouvre sur un monde chargé tant qu'il tourne.

## 2026-10-29 | `COMPILER_VERSION` montée côté Rust seul, vue par la CI d'une branche

**Ce qui a mal tourné.** La tranche 1 d'ADR-155 a monté `ax_asset::compile::COMPILER_VERSION` à 15 sans
`CompilerVersion.CURRENT` côté Java ; `check_compiler_version.py` l'a refusé dans la CI de la branche
`empreintes-v15`. Le contrôle a tenu, mais la CI locale n'avait pas été rejouée avant de pousser.

**Cause.** La poussée vers une branche temporaire, faite pour obtenir l'empreinte de macOS aarch64, a
été traitée comme une poussée sans conséquence, et `local_ci.py` sauté.

**Règle.** `python tools/ci/local_ci.py` avant toute poussée, branche temporaire comprise. Une montée de
`COMPILER_VERSION` touche trois choses : la constante Rust, `CompilerVersion.java`, et les empreintes R-562
des quatre plateformes. Windows, Linux et macOS x86_64 ont donné les mêmes octets jusqu'ici ; macOS
aarch64 diffère et s'obtient par `gh workflow run CI --ref <branche> -f matrice=true` sur une branche
temporaire : le test en échec imprime le contenu attendu.

## 2026-10-29 | Un chemin serveur testé en natif seul, cassé par le premier asset réel

**Ce qui a mal tourné.** La tranche 3b d'ADR-155 joignait la section `ANIM` à `CREATE_ASSEMBLY` par
`A3dSections.section`, qui refuse toute section compressée ; or le compilateur compresse `ANIM`. Le test
natif de la tranche bâtissait ses octets à la main et passait outre Java. Au premier asset animé réel
(GameTest de la tranche 4), `createBody` a levé, la garde du tick (`HookGuard`) a avalé l'exception, et
tout le tick de simulation a été sauté — sans une ligne au journal. Trois GameTests sont tombés, dont deux
sans rapport apparent (chute libre, T-411), et la glissière n'avait pas de corps : son « bord +x 0,5 »
était la boîte provisoire de l'entité.

**Cause.** Une frontière prouvée d'un seul côté. Le même test natif, sur un corps cinématique qui ne
dort jamais, ne pouvait pas voir non plus que rapier ne réveille pas un corps dont on repose un collider.

**Règle.** Un chemin qui traverse Java et le natif se prouve aussi par un asset compilé par le vrai
compilateur, de bout en bout (GameTest), dans la tranche qui l'ajoute. Des GameTests sans rapport qui
tombent ensemble font d'abord chercher un tick sauté : chercher « AXION : hook tick a échoué » au journal
(écrit, pile comprise, depuis le même jour ; avant, la garde ne l'écrivait qu'à sa désactivation).

## 2026-10-29 | Un test de pagination dont les données tenaient dans la première page

**Ce qui a mal tourné.** T-541 comparait le repli UBO au TBO sur un seul bras skinné. Sa palette commençait
à l'octet 96 de la table, dans la première page d'alignement (256 octets) : un décalage qui oubliait de
retrancher le début de la page donnait le même résultat, et la mutation a survécu.

**Cause.** Le contenu du test rendait la mutation équivalente : rien ne tombait au-delà de la première
page.

**Règle.** Un test de pagination, d'alignement ou de découpage place des données au-delà de la première
unité, et le plus loin possible. T-541 se joue désormais sur 65 bras, dont les 64 palettes s'étalent dans la
table ; la mutation y est rouge.


## 2026-10-29 | Une matrice de capacités restée en retard sur deux livraisons

**Ce qui a mal tourné.** La matrice R-1493 du backend natif annonçait encore l'instancing et le multi-draw
indirect « pas encore livrés » un jour après la clôture de C-65, et le skinning « à venir » après la 5c
d'ADR-155. Le journal du démarrage et `/axion status` le disaient aux joueurs ; aucun test n'a rougi, parce
que le test de la matrice exigeait justement « tout sauf l'éclairage pas encore livré ».

**Cause.** La matrice se met à jour à la main, hors du code qui livre la capacité, et son test figeait l'état
d'un jalon au lieu d'une règle.

**Règle.** Une tranche qui livre une capacité de la matrice du §19.2bis met `RenderCapabilities` à jour dans
le même commit, et son test exige la nouvelle déclaration. Lire la ligne « pas encore livrées » du journal
d'un banc de rendu avant de clore un chantier de rendu.

## 2026-10-29 | Un état de rendu vanilla qui ne coupe rien

**Ce qui a mal tourné.** Les overlays `bones` et `pivots` sont dans la peau du bras : ils se dessinent à
travers elle, par un type de lignes à `NO_DEPTH_TEST`. Au premier banc, ils restaient cachés : seul le bout
d'un axe qui dépassait de la peau se voyait.

**Cause.** Dans Minecraft 1.20.1, l'état `DepthTestStateShard` ne touche à rien pour la fonction
`GL_ALWAYS` (519), celle de `NO_DEPTH_TEST` : relevé dans le bytecode de Forge 47.4.23, la mise en place
comme le nettoyage sautent tout appel. Il suppose le test coupé entre deux types de rendu. Après les
particules, il ne l'est plus, et les lignes passaient le test `LEQUAL` laissé par la passe d'avant.

**Règle.** Un état de rendu vanilla dont l'effet compte se lit dans le bytecode avant de s'y fier. Ce qui
doit se voir à travers une surface se juge par un pixel derrière elle — ici, le milieu de l'os, dans la
colonne —, jamais par la seule présence des plages.

## 2026-10-30 | Un cache adressé par contenu qui servait l'A3D d'un autre asset

**Ce qui a mal tourné.** La tranche 3 d'ADR-156 fait charger les assets du serveur par le natif pour
compiler les definitions. Au banc de rendu de la CI, le modèle d'un datapack — copie, octet pour octet, du
cube du mod — a été refusé : `E-2002`, « le tampon porte l'asset 0x2992…, pas l'asset 0xf142… annoncé ».
Sa definition n'a jamais été compilée, et l'étape T-713f a attendu 120 s.

**Cause.** La clé du cache (C-25) ne tient qu'au contenu, mais l'en-tête A3D porte l'identifiant de
l'asset compilé, et le natif le confronte à celui qu'on lui annonce. Deux chemins aux mêmes octets se
partageaient une entrée au nom du premier. Le défaut datait de C-25 : avant, le serveur lisait ses sections
en Java sans regarder l'en-tête, et le client n'avait jamais eu deux modèles identiques.

**Règle.** Une donnée reprise d'un cache adressé par contenu ne doit rien porter qui ne soit pas dans la
clé, ou se réécrire à la reprise. Un test de cache se fait sur deux sources aux mêmes octets, pas
seulement sur la même source rechargée. Un faux compilateur de test rend un en-tête réel, sinon
l'identité qu'il porte n'est jamais vérifiée.

## 2026-11-05 | Une tranche inachevée laissée dans l'arbre de master, poussée telle quelle

**Ce qui a mal tourné.** La tranche 4 d'ADR-156 s'est arrêtée à mi-chemin à la demande de Killian : le natif
parlait le nouveau `CREATE_ASSEMBLY`, Java encore l'ancien, et le code est resté non commité dans l'arbre de
travail de `master`. Un commit global (`d0613ea`) l'a emporté et poussé, avec les résultats de benchmarks non
suivis : CI rouge sur huit jobs.

**Cause.** Un arbre de travail sale sur la branche principale n'est protégé par rien ; seul `todo.md` disait
que le code n'était pas commitable.

**Règle.** Un travail qui s'arrête avant d'être vert part sur une branche `wip/<sujet>` commitée et poussée,
`master` remis propre ; `todo.md` nomme la branche. Ne jamais laisser sur `master` un arbre que le premier
`git add -A` venu casserait.

## 2026-11-05 | Un contrôle « hors du champ » posé dans le champ de sa scène

**Ce qui a mal tourné.** Le contrôle ADR-157 D2 du banc posait une seconde charnière « derrière la
caméra » à (−4.5, 6.5), sur le modèle de la glissière d'ADR-157 D1, et la trouvait retenue. Une sonde a
montré que la sphère était bien calculée et envoyée : la scène de la charnière tourne la caméra vers
l'ouest, et ce point y était dans le champ.

**Cause.** « Derrière » dépend de la caméra de chaque scène, que `fixerLaCamera` règle par scène.

**Règle.** Au banc, une assembly qu'on veut hors de vue se pose au bout de la rangée `DERRIERE` (au
sud-est), « hors de vue au nord comme à l'ouest ». Un contrôle de culling qui échoue se sonde d'abord
côté Java (ce qui est envoyé) avant de soupçonner le natif.

## 2026-11-09 | Un commit poussé alors que la CI locale était rouge

La commande qui lisait le résultat de `local_ci.py` enchaînait aussi le commit et le push : `tail` a affiché
« ROUGE » trop tard, `1fbd0ac` était parti. Cause : la lecture du verdict et la publication dans le même appel.

**Règle : lire le verdict d'abord, dans un appel à part ; commiter dans l'appel suivant, seulement sur
« CI locale : verte ».** Un code de sortie 0 du processus d'arrière-plan ne dit rien : c'est celui de `tail`.

**[2026-11-09] | Le premier film d'un véhicule affichait « il roule sur la rampe » pendant qu'il restait à 0 m/s |
Une scène filmée juge elle-même ce qu'elle prétend montrer, et le tournage échoue si cela n'a pas eu lieu.**

Une légende écrite à l'avance ment dès que la scène tourne autrement. `FilmDuVehicule.jugement` exige que le
véhicule atteigne le mur et que le véhicule garé tombe ; et les images extraites du MP4 se regardent avant d'annoncer
le film. Cause ce jour-là : une pente de blocs est un escalier à marches plates pour un rayon vertical.

## 2026-11-10 | Une roue intégrée à 60 Hz patinait d'un glissement que rien ne demandait

**Ce qui a mal tourné.** Le premier schéma de la tranche 3 d'ADR-159 intégrait la rotation des roues au sous-pas de
1/60 s, la force du pneu bornée pour ne pas inverser le glissement. Le calcul montre qu'en régime, la borne laisse un
glissement de `F · dt / m_roue` : près de 5 m/s au plein couple d'une berline en première, assez pour passer en queue
de courbe et patiner sans fin.

**Cause.** La roue est légère, prise entre deux masses lourdes (moteur ramené par la boîte, véhicule par le pneu) : un
schéma explicite à ce pas ne voit pas l'équilibre du pneu.

**Règle.** Les rotations des roues, du moteur et de l'embrayage s'intègrent en micro-pas (au plus 1/720 s), le véhicule
au sous-pas ; chaque force y garde sa borne de non-inversion. Avant de juger un schéma de frottement, calculer le
glissement qu'il laisse en régime.

## 2026-11-10 | Un véhicule freiné remontait la pente : Rapier déplace un corps à sa vitesse moyenne

**Ce qui a mal tourné.** Le pneu annulait la vitesse de son contact en fin de sous-pas, gravité comprise ; éveillé,
un véhicule tenu par son frein à main remontait une pente de 10° à 1 cm/s. Sans la gravité, il la descendait.

**Cause, mesurée.** Le solveur TGS de Rapier intègre gravité et positions en `num_solver_iterations` sous-itérations :
la position avance à `v + g·dt·(k + 1)/2k`, et la vitesse lue après le pas n'est pas celle qui a déplacé le corps. Une
impulsion posée avant le pas agit, elle, en entier dès la première sous-itération.

**Règle.** Une impulsion qui doit annuler un déplacement vise la vitesse moyenne du pas Rapier, pas sa vitesse finale.
Comparer `Δposition / dt` à la vitesse rapportée tranche la question en une mesure.

## 2026-11-10 | `sed -i` sous Git Bash a converti un fichier CRLF en LF

Une correction d'un mot par `sed -i` a réécrit tout `commands.rs` en LF. **Règle : un fichier CRLF ne se modifie que
par l'outil d'édition ou par un script qui relit ses fins de ligne et les rend ; `file` le vérifie après coup.**

## 2026-11-10 | Un record Java distingue `-0.0f` de `0.0f`

`VehicleInput.ofKeys` rendait `steer = -left`, soit `-0.0` sans touche latérale : l'égalité d'un record (par
`Float.compare`) le voyait différent de l'entrée nulle, et un test l'a relevé. **Règle : un flottant construit par
négation et comparé par `equals` s'écrit `0f - x`.**

## 2026-11-10 | Un film s'est jugé réussi sans montrer le véhicule

**Ce qui a mal tourné.** La caméra du film, un `ArmorStand` hors du monde, suivait la voiture mais regardait toujours
vers l'avant de la piste : aucune image ne montrait la Charger, et le bilan disait « réussi ».

**Cause.** Pour une entité vivante, la vue suit la tête : `LivingEntity.getViewYRot` lit `yHeadRot`, pas `yRot`. Et
le film ne jugeait que la physique, jamais ce qu'il filmait.

**Règle.** Un film juge sa propre image : à chaque image capturée, l'entité de la caméra de la frame rendue
(`gameRenderer.getMainCamera()`) et l'angle entre son regard et le sujet. Une caméra vivante s'oriente par sa tête.

## 2026-11-10 | Le passager reculait sur son siège à mesure que la voiture accélérait

**Ce qui a mal tourné.** À 15 m/s, le joueur assis apparaissait 75 cm derrière son siège, et son regard ne tournait
pas avec la voiture ; ni le GameTest ni le banc ne le voyaient (ils comparent des positions de tick, au repos).

**Cause.** L'assembly est dessinée à la pose de l'interpolation datée de l'image ; Minecraft dessine une entité entre
ses deux derniers ticks. Posé au tick, le passager avait un tick de retard sur la carrosserie.

**Règle.** Ce qui s'attache à une assembly au client — passagers, caméra du joueur assis — se pose à l'image, au début
de `RenderTickEvent`, depuis la pose dessinée. Un contrôle de suivi se mesure en mouvement, dans le repère de la
carrosserie dessinée ; sa mutation (l'appel retiré) doit le faire échouer : 0,98 m ici.

## 2026-11-10 | ADR-159 a été écrit sans relever qu'aucune lumière, aucun son, aucune touche libre n'existait

**Ce qui a mal tourné.** Le chantier véhicules a été découpé depuis sa seule fiche du CDC. Killian a dû relever que
phares, clignotants, gyrophare et voyants n'avaient aucun chemin ; l'audit qui a suivi a trouvé quatorze manques
du même ordre (son, API d'addons, entrées vers un état, caméra de véhicule…).

**Cause.** Le CDC a été tenu pour complet. Un ADR de chantier n'y vérifiait que la cohérence interne, pas ce qu'un
créateur de contenu attend du sujet.

**Règle.** Avant l'ADR d'un chantier, confronter sa fiche à ce qu'un créateur fera du sujet — les mods de
référence (DynamX, Immersive Vehicles…) et ce que le contenu de test montre (une voiture de police a des feux et une
sirène) — et lister ce qui n'a ni champ, ni règle, ni composant. Un manque se propose, il ne se tait pas
(exigence « aucune impossibilité », 2026-11-10).

## 2026-11-10 | Deux audits ont manqué que les réglages d'un véhicule devaient valoir par instance

**Ce qui a mal tourné.** Après deux audits et trente manques inscrits, la question de Killian sur des améliorations
de moteur a fait apparaître ce qu'aucun n'avait vu : un réglage doit porter sur un véhicule, s'appliquer à chaud, se
sauvegarder, se répliquer et se prédire.

**Cause.** Les audits confrontaient le moteur à des listes de fonctionnalités. Une exigence transversale — par
instance, persistance, réplication, prédiction, bornes, multijoueur — n'est pas une fonctionnalité : une liste ne
la voit pas.

**Règle.** Auditer aussi par scénarios de créateur, suivis couche par couche, et fermer chaque capacité à la grille
transversale d'ADR-160 D7. Un audit ne garantit pas l'exhaustivité ; la grille appliquée à chaque chantier, si.

## 2026-11-11 | Un client lancé par l'agent enfermait la souris de Killian

**Ce qui a mal tourné.** Les clients des films et des bancs capturaient la souris : Killian, qui pilote le PC en
bureau à distance plein écran, restait enfermé dans la fenêtre du jeu, sans pouvoir revenir à son poste.

**Cause.** Minecraft capture la souris à la fermeture de chaque écran et au clic dans le monde ; le film ne la
relâchait qu'après, le banc une seule fois, `runClient` jamais. Relâcher après coup laisse une capture d'une image.

**Règle.** Aucun client lancé par l'agent sans `SourisLibre` (`-Daxion.souris.libre=true`, posé par Gradle) : la
fenêtre y est tenue pour inactive, et `grabMouse()` ne capture alors jamais. Vérifier « souris libre » au journal du
client à chaque lancement.

## 2026-11-11 | Un commit vide de son contenu est parti sur origin

**Ce qui a mal tourné.** `git add` d'une liste de fichiers a échoué en bloc (un chemin, déjà renommé par `git mv`,
n'existait plus) ; la commande suivante, `git commit`, est passée quand même, avec seulement le renommage déjà indexé,
et le push l'a publié (17191c0) sous un message qui décrivait tout 4b-1 et 4b-2.

**Cause.** Les commandes étaient enchaînées par `;` et par des tubes vers `grep` : l'échec de `git add` n'arrêtait
rien, et le filtre en masquait le message.

**Règle.** `git add … && git commit … && git push` — jamais `;` entre eux, jamais de tube après `git add`. Avant le
commit, relire `git diff --cached --stat` : le nombre de fichiers doit être celui du changement. Un fichier passé par
`git mv` ne se redonne pas à `git add` sous son ancien nom.

## 2026-11-11 | Les textures de la Charger étaient floues en jeu

**Ce qui a mal tourné.** Killian trouvait les textures floues en jeu par rapport au rendu de Blender. À l'import du
2026-11-09, l'agent avait réduit à 1024 px toute texture plus grande (« le jeu n'en a pas besoin ») : carrosserie
4096 → 2048, feux et cartes de normales 2048 → 1024, combiné 1280×720 → 1024×576. Les images réduites étaient restées
empaquetées dans le `.blend`, et chaque export suivant les reprenait.

**Cause.** Une réduction de qualité pour raison de coût, décidée en silence, contraire à la règle du projet : le coût
se règle par un budget, un LOD ou un repli (le budget GPU retire déjà des mips au besoin), jamais en appauvrissant la
source.

**Règle.** Ne jamais réduire une texture source à l'import ; garder les originales et laisser le moteur gérer le
coût. Avant un export, comparer la taille des images du `.blend` à celle des fichiers d'origine.

## 2026-11-11 | T-437 refusait le modèle des surcharges d'administrateur

**Ce qui a mal tourné.** La sous-tranche 3b d'ADR-165 écrit `config/axion-server-overrides.toml` au premier
démarrage. La CI locale a rougi sur T-437 : l'audit des écritures (`tools/ci/audit_ecritures.py`) n'admettait que
`config/axion-[a-z]+.toml`, sans tiret, et le fichier n'était déclaré nulle part.

**Cause.** Un fichier écrit hors de `<gameDir>/axion/` n'est admis par R-1711 (lecture d'ADR-153) que s'il est un
fichier de configuration `config/axion-*.toml` déclaré par `CONFIGURATION.md` ; le motif de l'audit était plus étroit
que celui de la règle.

**Règle.** Avant d'écrire un nouveau fichier hors de `<gameDir>/axion/`, le déclarer dans `CONFIGURATION.md` (par
`render_markdown()` d'`ax-model`, puis `gen_config_docs`) et vérifier que T-437 l'admet — en le supprimant du dossier
`.runs/gametest` pour que le passage l'écrive vraiment.

## 2026-11-11 | L'amendement d'ADR-164 manquait au registre 38.9

**Ce qui a mal tourné.** ADR-164 amendait R-570 et l'ANNEXE A.3, mais le registre des amendements (38.9) ne l'avait
pas reçu ; ADR-165 réservait A11, qui revenait en fait à ADR-164. Trouvé en rédigeant 3c, corrigé par A11 et A12.

**Cause.** Le texte du CDC avait été modifié sans passer par la ligne du registre.

**Règle.** Tout commit qui touche le texte gelé du CDC ajoute sa ligne à 38.9 dans le même commit ; avant d'annoncer
un numéro d'amendement, relire la dernière ligne du registre.

## 2026-11-11 | Un véhicule réveillé par la balise d'un test voisin, jugé endormi à un tick fixe

**Ce qui a mal tourné.** `lesBlocsRetiresSousUnVehiculeEndormiLeFontTomber` a échoué une fois en CI locale sur « il
devrait dormir » au tick 200, sur un code vert au passage précédent et sur GitHub.

**Cause.** ADR-159 D3 réveille un véhicule à chaque tuile qui change à portée de ses roues, et une tuile est une
section 16³ entière. Dans `defaultBatch`, la section du véhicule couvre aussi le coin du gabarit voisin, où Minecraft
pose une balise (balise, verre, 3×3 fer : `ReportGameListener.spawnBeacon`) au chargement et à la fin de chaque test.
La trace (`AXION_GAMETEST_TRACE`) l'a montré : chaque reconstruction de la section réveille le véhicule, qui se rendort
9 ticks plus tard ; et un bloc posé au tick 195 à 5,7 m, dans la même section, a reproduit l'échec à l'identique. La fin
des tests voisins varie d'un passage à l'autre. Ce n'était pas la cadence : le natif avance de 1/20 s fixe par tick, et
le serveur de GameTests, qui enchaîne ~100 à 190 ticks/s, ne lui retire aucun pas.

**Règle.** Une GameTest attend par `thenWaitUntil`, dans son délai, un état qui « finit par » arriver (dormir, s'arrêter),
jamais à un tick fixe : sa section 16³ est partagée avec les gabarits voisins du lot, qui la modifient à des instants
qui varient. Un intermittent se prouve en le reproduisant de façon déterministe (la perturbation soupçonnée, posée au
tick critique), pas en relançant jusqu'à l'échec.

## 2026-11-12 | La CI GitHub rouge : le témoin introuvable au lancement des GameTests et du banc

**Ce qui a mal tourné.** 9dd2a94 a ajouté l'addon témoin aux lancements de développement
(`mods { example_addon { source project(':addon-temoin').sourceSets.main } }`). En local, tout était vert ; sur la CI,
`runGameTestServer` et `runRenderTest` ont échoué : « Invalid paths argument, contained no existing paths » sur
`java/addon-temoin/build`.

**Cause.** Sous ForgeGradle 6, citer le source set d'un autre projet dans `mods {}` ne crée aucune dépendance de tâche.
En local, le témoin avait été compilé à la main avant ; un clone neuf n'a pas ses dossiers de sortie. La CI locale ne
pouvait pas le voir : son étape de build compile tout le dépôt avant les GameTests.

**Règle.** Un mod chargé par les lancements depuis un autre projet a sa dépendance explicite
(`tasks.matching { it.name.startsWith('prepareRun') }.configureEach { dependsOn ':projet:classes' }`). Pour vérifier un
changement des lancements, supprimer les sorties concernées et lancer le job seul, comme un clone neuf.

## 2026-11-12 | Une horloge de redstone tenait éveillé tout ce qui reposait dans sa section

**Ce qui a mal tourné.** Mesuré en GameTest : deux observateurs face à face, à plus de 4 m d'un véhicule et 3 m d'un
cube posés dans la même section, les ont tenus éveillés 300 ticks sur 300. La trace comptait 6 382 remplacements de la
tuile, un tous les 2 ticks, tous à 8 boîtes.

**Cause.** C-38 renvoyait au natif chaque section invalidée, même relue identique ; or toute mise à jour de voisin
l'invalide (redstone, observateur, comparateur). Le natif remplace une tuile en bloc, et rapier réveille les corps d'un
contact dont il retire le collider (`remove_pair`, d'origine dans rapier 0.35.3) ; ADR-159 D3 réveille en plus les
véhicules à portée. Un remplacement à l'identique n'est donc jamais neutre.

**Règle.** Une donnée relue n'est renvoyée au natif que si elle diffère de ce qui lui a été envoyé : comparer au
dernier envoi (empreinte), pas à l'événement qui a fait relire. Et un remplacement de collider se traite comme un
changement du monde : il réveille.

## 2026-11-12 | Un script de nettoyage écrit pour un problème qui n'existait pas

**Ce qui a mal tourné.** J'ai affirmé à Killian que Reposilite gardait toutes les copies d'un SNAPSHOT, et qu'elles
s'accumuleraient (21,5 Mo par publication). Sur cette base, il a décidé d'en garder 10, et j'ai écrit, testé et branché
en CI un script de nettoyage. Après cinq publications, une seule copie était sur le dépôt : Reposilite efface lui-même
les copies dépassées (« Preserved snapshots », faux par défaut). Le script a été retiré.

**Cause.** L'affirmation venait de ma mémoire, et de l'absence d'option de nettoyage dans les pages de documentation
lues, pas du code ni d'une observation. Elle a servi de prémisse à une décision de Killian.

**Règle.** Avant de présenter un problème à résoudre, le constater (publier deux fois, compter les fichiers) ou le lire
dans le code de la version installée. Une absence dans la documentation ne prouve pas une absence de comportement.

## 2026-11-12 | Une definition ajoutée au témoin a rougi deux tests que je n'avais pas relus

**Ce qui s'est passé.** `upgradable_crate.json`, ajoutée à l'addon témoin pour le guide « Régler un véhicule », a fait
échouer `ContentCheckTest.leTemoinPasse` (le compte des definitions) et le GameTest `listeEtDetail` (la ligne
`example_addon (2) : crate, heavy_crate` de `/axion defs list`). J'avais pensé aux sorties du guide « Tester », pas
aux tests.

**Cause.** Le témoin est à la fois un exemple, le modèle de mod à télécharger et un appareil de test : son contenu est
compté et listé à plusieurs endroits.

**Règle.** Avant de toucher au contenu du témoin, chercher ses identifiants (`heavy_crate`, `example_addon (`) dans les
tests, les GameTests et les guides, et mettre à jour chaque attente dans le même changement. Un GameTest ajouté au
témoin change aussi le nombre que cite le guide « Tester » (`All N required tests passed`) — resté à 2 de la 5a à la
5c (corrigé le 2026-11-12) — et part dans le modèle téléchargeable, qui doit pouvoir le jouer seul (ce qu'il charge,
comme le contenu de démonstration d'AXION, s'active dans `modele/build.gradle`).

## 2026-11-12 | Le buggy d'exemple ne se chargeait plus, et aucun test ne le voyait

**Ce qui s'est passé.** En tournant le film du mode sport, le buggy d'exemple a été refusé à la compilation
(`E-7001`, « un corps sans collider ») : sa charnière fait du capot un second corps, et le modèle n'avait de collider
que pour le châssis. Le défaut précédait la 5b : même refus avec la fiche de `master` et avec celle du schéma 3.

**Cause.** Le contenu de démonstration est éteint par défaut (`content.examples`, R-1790) ; ni les GameTests ni la CI
ne le chargeaient. Un contenu qu'aucun test ne charge peut se casser en silence.

**Règle.** Tout contenu livré, même éteint par défaut, est chargé et vérifié par au moins un test : le serveur des
GameTests active les exemples, et `ExemplesGameTests` exige que chacun se charge.

## 2026-11-12 | Les journaux à débit limité ne journalisaient rien

**Ce qui s'est passé.** En vérifiant au journal des GameTests qu'une sortie de contrôleur écartée se disait, aucune
ligne n'apparaissait — ni aucun `E-7010`, alors qu'un GameTest de la 5b provoque un refus à la touche. Le défaut
datait de la 5b (`393d449`).

**Cause.** Le dernier tick journalisé partait de la sentinelle `Integer.MIN_VALUE`, et le test de débit faisait
`tickCount - dernier < 20` : la soustraction déborde en négatif, et chaque ligne, la première comprise, était tue.
Aucun test ne lisait le journal : les GameTests jugeaient l'effet (la variable gardait sa valeur), pas la ligne.

**Règle.** Pas de sentinelle extrême dans une soustraction de délai : un drapeau « déjà journalisé », ou une
soustraction en `long` (`JournalThrottle`). Une ligne de journal promise par le CDC (code `E-xxxx`) se vérifie au moins
une fois au journal d'un passage réel, pas seulement par l'effet qu'elle accompagne.

## 2026-11-12 | Un rejeu divergeait : la rotation des roues vivait ailleurs

**Ce qui s'est passé.** Restaurer l'état d'un véhicule puis rejouer 64 ticks s'écartait de 12,9 cm de la course
d'origine. L'état exporté portait `WheelState.spin_speed`, que le pas réécrit depuis `WheelDrive.spin` : la vraie
rotation, gardée par l'entraînement, n'était pas restaurée.

**Cause.** Deux champs pour une même grandeur, l'un état, l'autre copie publiée ; l'export lisait la copie.

**Règle.** Pour exporter ou restaurer l'état d'un sous-système natif, partir de ce que son pas **lit** au début du
sous-pas, pas de ce qu'il publie. Une divergence de rejeu se localise par une restauration « à vide » (l'état présent
reposé : rien ne doit changer), puis par la comparaison tick par tick jusqu'au premier champ qui diffère.

## 2026-11-12 | Aucune correction : un champ paresseux lu sans son accesseur

**Ce qui s'est passé.** Le GameTest de la 6b ne reçoit aucune correction en 20 ticks, et `t411` échoue dans un autre
lot : « les métriques du tick ne disent pas le joueur et ses 49 assemblies ».

**Cause.** `AxionEntity.correctedDriver()` lisait le champ `wheelNodes`, que seule la méthode `wheelNodes()` calcule à
la demande : vide tant que rien ne l'avait appelée, il faisait du véhicule une assembly sans roues. L'échec de `t411`
en découlait : le test échoué n'avait pas atteint `quitter()`, ses deux joueurs simulés restaient connectés, et `t411`
compte un seul joueur synchronisé.

**Règle.** Dans `AxionEntity`, un champ qui a un accesseur du même nom (`wheelNodes`, et les autres caches de la
definition) se lit par l'accesseur. Quand un test qui compte les joueurs échoue après un autre échec, chercher d'abord un
`JoueurSimule` resté connecté par le test qui a échoué avant lui.

## 2026-11-13 | Trois lancements du jeu pour un client resté au menu

**Ce qui s'est passé.** Le client de l'essai de la prédiction devait se connecter seul au serveur ; il restait au
menu principal. Il a été relancé trois fois pour diagnostiquer, Killian le voyant chaque fois s'ouvrir pour rien.

**Cause.** EventBus 6 nomme le gestionnaire qu'il génère d'après le paquet, le nom simple de la classe, la méthode et
l'événement : `EssaiPrediction$Client.tick(ClientTickEvent)` prenait le nom de `EssaiAddonsExiges$Client.tick`, et
n'était jamais appelé (note de la BDC du même jour). La cause se lisait dans le bytecode d'EventBus, sans rien lancer.

**Règle.** Un essai qui ouvre le jeu et ne fait pas ce qu'il doit : l'arrêter, puis chercher la cause dans les
journaux, le bytecode et les sources, et ne relancer qu'une fois la cause établie — jamais pour « voir ». Dans
`dev.axion.forge`, une méthode `@SubscribeEvent` porte un nom à elle, pas `tick`. Avant de lancer un essai, le relire
pour ce qui l'empêcherait d'aboutir (ici aussi : attendre la prédiction pour accélérer, alors qu'un véhicule endormi ne
produit pas de correction).
Et un client lancé par un agent ne doit jamais s'arrêter sur un menu de pause : `clientSilencieux` pose
`pauseOnLostFocus:false` pour tous (SourisLibre dit la fenêtre inactive, et le menu de pause relâche les touches pressées
par l'essai) ; Killian l'a vu avant moi.

[2026-11-13] | Le budget de rejeu de la prédiction refusait tous les rejeux pendant 50 ticks (68 corrections sur 149
acceptées sans rejeu) | l'estimation d'avance, un coût lissé des pas en direct, partait du premier pas d'un monde prédit
(170 ms : tuiles, code froid) quand les suivants coûtent 1,2 ms ; nourrie des seuls rejeux, elle se serait figée, un rejeu
refusé ne mesurant rien | une garde de budget se juge sur la mesure de l'opération en cours (coût moyen de ses propres
pas), jamais sur une moyenne d'échantillons d'une autre nature ; et toute garde qui refuse doit garder un moyen de se
remesurer. Le chiffre qui l'a montré : une colonne du coût lissé dans la trajectoire de l'essai, avant de toucher au code.

[2026-11-14] | Une fausse prédiction de 0,48 m (6c-B), puis deux proxies au lieu d'un : le monde de l'essai gardait les
véhicules des essais précédents, garés sur la piste ; effacer leurs entités ne suffisait pas, le journal latéral les
rendait (22.5.2) | un essai qui pose du contenu dans un monde persistant le retrouve au lancement suivant | un essai en jeu
tourne dans son propre monde et retire lui-même, par le jeu, tout ce qui n'est pas à lui ; et un compte qui surprend (2
proxies pour 1 obstacle) se comprend avant de continuer.

[2026-11-14] | Un rejeu faisait sauter de 28 cm l'image du véhicule prédit (35 m/s d'une image à l'autre) | l'écart se
mesurait à la pose du dernier tick, alors que l'image se dessine entre les deux derniers ; un rejeu de l'avant-dernier
tick seul ne s'y voyait pas | l'écart qu'une correction lisse se mesure au temps exact de ce qui est affiché, pas à un
instant voisin ; et la fluidité se mesure image par image, datée par le tick de rendu (une mesure datée par l'heure de fin
d'image donnait 25 m/s de bruit).

[2026-11-14] | Des heures de capteurs (Netty, JFR, sonde de la clé, banc isolé) pour trouver la cause d'un « Timed out »
de connexion, que la base de connaissances décrivait déjà, mécanisme et remède compris, depuis le 2026-11-06 | je n'ai
cherché dans D:\BDC qu'au moment d'y écrire, pas au moment de diagnostiquer | avant de diagnostiquer un défaut d'outil, de
plateforme ou de jeu (Minecraft, Forge, Netty, JDK, Gradle), chercher dans D:\BDC ses mots-clés et sa signature
(`grep -rli` sur le message d'erreur et les noms en jeu) ; une autre session du même PC a pu le résoudre.

[2026-11-14] | Les GameTests de la 6d-1, en file derrière une autre session, ont échoué à la compilation sur le début de
la 6d-2, commencé entre-temps dans le même arbre | une vérification en attente vérifie l'arbre tel qu'il est quand elle
part, pas tel qu'il était quand on l'a lancée | tant qu'une vérification de l'arbre attend ou tourne, ne pas le modifier :
mettre le travail suivant de côté (`git stash -u` sur ses fichiers) ou attendre ; et ne commiter qu'un arbre dont chaque
job a vu l'état exact.

[2026-11-14] | Une régulation de la file des entrées, essayée d'emblée en jeu, a creusé la file au lieu de la tenir |
elle ne voyait pas la file pendant que le véhicule dormait, et prenait les à-coups du client pour un lien qui tremble |
un régulateur se simule d'abord tick à tick avec les perturbations qu'on sait réelles — file pleine au départ, à-coups
du client, gigue du lien — et ne va en jeu qu'une fois ces simulations vertes.

[2026-11-14] | Un lanceur en file arrêté par TaskStop, puis par pkill, a relancé un essai Minecraft cinq minutes plus
tard, pendant le film d'une autre session que Killian avait demandé de laisser tourner | sous Windows, TaskStop tue le
bash de premier niveau mais pas ses enfants, et le pkill de Git Bash ne voit pas les processus Windows | arrêter un
lanceur, c'est lister ses processus par Get-CimInstance (ligne de commande contenant le script), les arrêter tous par
Stop-Process, puis relister quelques secondes plus tard avant d'annoncer que rien ne tourne.

[2026-11-14] | La file des entrées d'un véhicule garé restait à dix entrées pendant 135 ticks, et la prédiction se coupait au premier appui (618 ms) ; puis le client n'ouvrait son monde prédit qu'au premier appui | le serveur n'envoyait aucune correction à un véhicule endormi : le client n'avait ni acquittement, ni latence, ni profondeur de file — la leçon précédente notait le symptôme sans que la cause ait été traitée | un régulateur ou une mesure qui vit d'un retour (correction, acquittement) doit recevoir ce retour dans tous les états du système, repos compris ; vérifier, dans le journal du serveur, que le retour continue pendant que rien ne bouge.

[2026-11-14] | Le juge de T-416 (5 cm par image) échouait sur des corrections que D5 lisse légitimement | le seuil était choisi à l'œil, pas tiré des paramètres de la décision (200 ms, net.snap_threshold) | le critère d'un test se dérive de la règle qu'il vérifie et de ses paramètres ; un nombre choisi à l'œil juge autre chose que la spécification.

[2026-11-14] | Le client d'un essai à deux processus est resté quatre minutes sans démon Gradle pendant qu'une compilation tournait à côté | cause non établie : seule coïncidence observée, la compilation lancée en parallèle | pendant un essai qui lance Gradle, ne lancer aucun autre build du dépôt ; compiler avant de prendre le verrou.

[2026-11-15] | Trois campagnes de la prédiction ont jugé un budget de rejeu de 2 ms au lieu des 8,2 ms du dépôt, et la Charger échouait pour cela | le dossier de lancement gardait un axion-common.toml généré deux jours plus tôt, sous un défaut provisoire ; une clé déjà écrite n'est jamais régénérée | une mesure ou un test qui juge des défauts part d'une configuration régénérée (effacer les fichiers générés du dossier de lancement), et son rapport cite la valeur effective des options qu'il juge.

[2026-11-15] | Le GameTest de la rafale (6b) a échoué sur la CI GitHub, puis réussi à la relance, sans changement du serveur ; t411 a échoué en cascade | un joueur simulé envoie une entrée par tick et acquitte chaque snapshot : 40 trames par seconde, la limite même de R-1690 ; selon l'alignement de la fenêtre d'une seconde, la limitation jetait les dernières entrées de la rafale (« 2 trame(s) au-delà de 40 par seconde » au journal) | un GameTest qui envoie des entrées tient son débit sous net.max_packets_per_second avec ses acquittements comptés (moins d'une seconde d'entrées par tick, ou une seconde de silence avant une rafale) ; un échec qui disparaît à la relance se cherche au journal du serveur avant d'être dit instable.

[2026-11-15] | La caméra de véhicule (7b) déplaçait la caméra du film ordinaire, qui filme par une entité à part : « le véhicule est à 156° de l'axe de la vue » | VehicleCamera agissait dès que le joueur était assis, sans regarder à quelle entité la vue appartenait | un réglage de caméra ne touche que la vue du joueur lui-même (getCameraEntity() == player, et l'entité de la Camera de l'événement) : un spectateur, un film ou un autre mod peuvent la tenir.

[2026-11-15] | Le GLB de la Charger avait été retouché après son export (échelle 1,5, sièges, pivot du volant) : le réexporter depuis le .blend aurait défait ce travail | le .blend n'est plus la source du GLB, et rien ne le disait | avant de réexporter un modèle, comparer l'export d'essai à l'ancien GLB (nodes, transformations, sommets) ; pour la Charger, une correction locale se fait sur le GLB lui-même, puis se reporte dans le .blend.

[2026-11-15] | Le film du remorquage a échoué trois fois avant de tourner : definition d'exemple « indisponible », buggy au point mort, puis remorque freinée | la tâche n'activait pas axion.content.examples ; la scène du film ne passe pas les rapports d'une boîte manuelle ; une boîte automatique ignore le rapport demandé et freine de son moteur tirée à reculons | un film qui pose un exemple embarqué active axion.content.examples ; un véhicule de film est en boîte automatique ; une remorque est un véhicule sans motopropulseur

[2026-11-15] | Deux hypothèses sur la corde (à-coups d'une corde rigide, puis corde élastique) ont coûté trois films avant de trouver une masse fausse de 6× | aucune vérification que la masse simulée était la masse déclarée ; un centre de masse déclaré empêchait la répartition de physics.mass | devant un effort anormal, faire d'abord le bilan F = m·a avec la masse lue au natif (body_mass), et une remorque détachée comme témoin, avant de toucher au joint

[2026-11-18] | Trois GameTests d'attaches rouges, puis seulement un à la passe suivante ; et un « tête-à-queue » du film qui n'en était pas un | la CI tournait en parallèle d'un film sous Gradle et d'une JVM d'un autre projet ; cap_slalom_deg est une amplitude (max − min), pas un cap | ne jamais lancer la CI locale en même temps qu'un film ; devant un GameTest rouge, le rejouer seul et contre la version d'avant (variable d'essai) avant de conclure ; lire le relevé par tick (serveur.csv) plutôt que le bilan

[2026-11-18] | Un échec intermittent de GameTest a été attribué tour à tour à la charge de la machine, à la corde souple, au sommeil, au plafond de corps actifs | aucune de ces pistes ; la trace native a montré que le natif recevait ATTACH mais ne rapportait jamais l'attache — retirée en silence avec le corps d'une assembly mise de côté par la fin de suivi, et recréée à l'envers quand le retrait et la recréation tombaient dans le même flux (la frontière applique les créations d'abord) | devant un état Java qui ne reçoit plus rien du natif, tracer les deux bouts (commande reçue, rapport produit) avant toute hypothèse physique ; et une trace par tick peut masquer une course : la garder légère

## 2026-11-18 | Deux tests prenaient l'overlay qu'on implémentait pour exemple d'overlay absent

**Ce qui a mal tourné.** En implémentant l'overlay `sockets` (rang 13), deux tests ont échoué : l'un passait le
rang 13 comme « rang inconnu » au rendu, l'autre `/axion debug sockets on` comme « overlay non implémenté ». Le
premier s'est vu aux tests ciblés, le second seulement à la CI locale complète.

**Cause.** Un test qui illustre « ce qui n'existe pas encore » choisit un nom réel du CDC ; il casse le jour où ce
nom existe.

**Règle.** Avant d'implémenter un overlay, une commande ou un identifiant du CDC, chercher son nom **et** son rang dans
`src/test` (`grep -rn 'sockets\|, 13,'`) et déplacer les tests qui s'en servaient comme exemple d'absence vers un
nom encore absent.

## 2026-11-18 | Un overlay neuf fusionné sans le banc de rendu : test-render rouge sur master

**Ce qui a mal tourné.** La clôture de C-48 a ajouté l'overlay `sockets` (`DebugOverlayRenderer`) et a été fusionnée
après une CI locale « verte hors test-render ». Sur master, le banc de rendu a jugé T-550 rouge : il exige une plage
de chaque overlay allumé, et `sockets` n'en comptait aucune — ni compteur dans `debugRangesByOverlay`, ni socket dans
la scène.

**Cause.** Le banc qui ouvre le jeu est sauté par défaut ; je l'ai sauté alors que le rendu était touché.

**Règle.** Un changement dans `forge/client/*Render*`, `DebugOverlay*` ou `AxionRenderPass` lance `local_ci.py
test-render` (sous le verrou) avant de fusionner. Un overlay en Java seul se compte dans `debugRangesByOverlay`, et la
scène du banc doit contenir de quoi le dessiner.

## 2026-11-18 | Un film bloqué a tenu le verrou partagé 48 minutes

**Ce qui a mal tourné.** Le film `sport` a levé une exception dans une tâche confiée au serveur
(`getSingleplayerServer().execute`) : elle s'est perdue dans la boucle du serveur, le client a tourné à vide de
09:32 à 10:20 en tenant le verrou des lancements, pendant qu'une autre session attendait. Puis `TaskStop` sur le
script n'a pas arrêté sa boucle bash, qui a repris le verrou pour le film suivant.

**Cause.** Le harnais des films ne relevait que les fautes du client ; le script n'avait pas de délai maximal ; tuer la
tâche de fond ne tue pas forcément le `bash.exe` qu'elle a lancé sous Windows.

**Règle.** Toute tâche d'un film confiée au serveur passe par `auServeur`, qui relaie sa faute au client et termine le
film. Un script qui enchaîne des lancements sous le verrou porte un délai par lancement (`timeout`), et pour l'arrêter
on vérifie ensuite qu'aucun `bash.exe` ni `java.exe` du projet ne reste (`Win32_Process`), et que le verrou est vide.

## 2026-11-18 | Une `TickTask` à « tick + 1 » ne garantit pas qu'un tick passe

**Ce qui a mal tourné.** Pour attendre que la file des entrées joue une commande, le film sport se reprogrammait
vingt fois par `server.tell(new TickTask(server.getTickCount() + 1, …))` : les vingt vérifications ont pu tourner avant
le moindre tick, et le film a échoué en croyant avoir attendu vingt ticks.

**Cause.** `MinecraftServer.shouldRun(TickTask)` exécute une tâche dès que `tick + 3 < tickCount` **ou** que le serveur
a du temps libre (`haveTime()`) : entre deux ticks, une tâche « du tick suivant » part tout de suite.

**Règle.** Une attente en ticks se compte sur `server.getTickCount()` (ou un événement de tick), jamais sur le nombre
de `TickTask` enchaînées.

## 2026-11-19 | T-365 rouge une fois sur le banc natif, vert au banc relancé seul

**Ce qui a mal tourné.** La CI de 9g1 (qui ne touche ni le rendu ni les roues) a vu T-365 rouge sur le backend natif :
angle × rayon / distance à 0,61 sur les quatre roues ; le banc des shaders a été sauté. Relancé seul juste après, le
banc natif est vert, T-365 compris, puis celui des shaders.

**Cause.** Non établie : la mesure intègre l'angle des roues image par image pendant la roue libre ; une hypothèse est
un relevé fait sur des images où le rendu n'a pas avancé l'angle. Pas reproduite en un essai.

**Règle.** Un rouge du banc sur une tranche qui ne touche pas ce qu'il mesure se relance une fois, seul, avant toute
correction ; un second rouge est un vrai défaut à chercher. Noter ici chaque récidive de T-365, avec ses rapports.

## 2026-11-19 | Deux NBT égaux n'ont pas toujours les mêmes octets ; un schéma publié se lit en dur

**Ce qui a mal tourné.** Ajouter deux clés au NBT d'une assembly (`axion:rev`, `axion:sha`) a fait échouer
`uneSauvegardeArriveAuJournal`, qui comparait les octets du blob journalisé à ceux d'une sauvegarde faite à côté : les
deux `toString()` étaient identiques. Plus tôt dans la même journée, passer le schéma NBT de 5 à 6 avait fait échouer
`lesModificateursPosesSeRelisent`, qui attendait `== 5` en dur.

**Cause.** `CompoundTag` garde ses clés dans une table de hachage : `NbtIo.write` les écrit dans l'ordre de la table,
qui dépend de l'histoire des insertions et du nombre de clés, pas seulement de leur contenu. Quant au `5`, un test
avait recopié la valeur du schéma au lieu de lire `NBT_SCHEMA`.

**Règle.** Comparer deux NBT par leur contenu décodé (`equals`), jamais par leurs octets. Un test qui connaît le numéro
d'un schéma le lit de la constante du code (`AssemblyBinding.NBT_SCHEMA`). Un GameTest qui échoue sans que la tranche
touche à ce qu'il mesure se relance une fois, seul ; deux échecs identiques, c'est un vrai défaut.


## 2026-11-20 | Reliure à chaud : un joueur simulé n'est pas dans `level().getEntity`, et une lambda casse la garde du thread

**Ce qui a mal tourné.** Le GameTest de 10e a échoué (« siège conducteur devenu le rang 1 : 0 ») et
`AuthoritativeThreadTest` (INV-03) aussi, à la même CI locale.

**Cause.** `remapSeats` cherchait l'occupant par `level().getEntity(id)` : un `FakePlayer` n'y figure pas, l'occupant
était donc perdu puis remis au premier siège libre par l'auto-guérison de l'occupation. Et un `eject` appelé depuis une
lambda n'est plus vu comme gardé par l'appelant (`AuthoritativeThread.require()`).

**Règle.** Retrouver un occupant parmi `getPassengers()`, pas dans le niveau. Un appel qui modifie Minecraft depuis une
méthode gardée se fait dans le corps de la méthode, pas dans une lambda.


## 2026-11-24 | Films de l'ADR-176 : comparer à vitesse tenue, calibrer le seuil du film sur le bruit mesuré, ne pas toucher au code pendant qu'un film compile

**Ce qui a mal tourné.** (1) Le film de la pluie jugeait « même accélérateur, même vitesse » : le véhicule mouillé n'atteint pas la
même vitesse (12,6 contre 18,7 m/s en 8 s, le moteur patine), le jugement échouait. (2) Le film des pneus exigeait un témoin à moins de 2 %
d'usure ; le garage qui remet les pneus à neuf à chaque tick laisse 5,9 % entre deux remises. (3) Le premier essai du film du moteur lisait
`netState()` au client, toujours nul : le film attendait 180 s. (4) Une édition du source pendant qu'un film attendait le verrou aurait
cassé sa compilation.

**Cause.** Un jugement écrit avant la première mesure ; une lecture client prise sur l'entité serveur ; un lancement en file qui compile
quand il obtient le verrou, pas quand on le lance.

**Règle.** Comparer deux véhicules à une vitesse tenue, jamais à accélérateur égal. Fixer le seuil d'un film d'après un premier tournage
mesuré, pas d'après le cas idéal. Au client, lire l'état reçu par `networkView().received()`, pas `netState()`. Ne rien éditer entre
l'instant où un film (ou une CI) est mis en file et la fin de son tournage ; faire le travail de source avant, ou le garder en note.
Dans un `bash` du harnais, un heredoc qui contient des apostrophes casse l'analyse : écrire le script Python avec l'outil Write.


## 2026-11-24 | `t891_UneCordeFragileRompt` échoue sur GitHub (Linux) et jamais en local : l'hypothèse « le maillon dort quand la corde se pose » est réfutée

**Observé.** Le GameTest échoue à la CI GitHub sur `ffb8bb46` (puis passe au second essai), sur `47a9045e` et deux fois sur `356a2121`, avec la
corde intacte, `tension=0.0`, `distance=4.03` pour `length=2.0`, et le maillon endormi à la fin. Le banc de rendu a échoué sur D5 (client à
0,068 à 0,093 bloc de la sortie, au lieu de 0,001) à deux backends sur trois, puis est repassé vert au second essai sans changement : bruit de CI,
pas de défaut du commit.

**Essai fait.** Le test a été rejoué en local avec la corde posée à 120 ticks au lieu de 20, le maillon dormant donc sûrement : il passe quand
même. Le sommeil à la pose n'explique pas l'échec.

**Règle.** Ne pas conclure d'un test qui passe en local que celui qui échoue à la CI est du bruit : t891 échoue maintenant trois fois sur cinq à
GitHub, c'est un défaut réel, propre à Linux ou à la charge de la CI. Il faut le reproduire là — un conteneur Linux ou un `workflow_dispatch` qui
rejoue ce seul test en boucle avec le journal de la corde — avant d'y toucher. Le garde-fou en attendant : relancer le job rouge, comparer au dernier
commit vert, et ne jamais bloquer une tranche sur lui seul.

## 2026-11-25 | Le mannequin du joueur écrit d'abord en GameTest : le modèle du joueur ne se charge que dans un client

**Observé.** Le GameTest qui écrivait puis jugeait le mannequin a échoué à son premier passage : « Attempted to load class
net/minecraft/client/model/geom/builders/CubeDeformation for invalid dist DEDICATED_SERVER ». Un JUnit n'y arrive pas non plus : `Bootstrap.bootStrap()`
meurt sur l'initialisation du réseau de Forge, et `Entity` ne se charge pas sans lui.

**Règle.** Tout ce qui lit un modèle ou une classe `@OnlyIn(CLIENT)` de Minecraft se joue **dans un client** : un lancement dédié pour l'écrire
(`./gradlew genMannequin`), le banc de rendu pour le juger — pas un GameTest ni un JUnit. Se demander, avant d'écrire un test, de quel côté vivent les classes qu'il touche.

## 2026-11-25 | Les joueurs factices d'un film sont invisibles ; ceux d'un `JoueurSimule` ne le sont pas

**Observé.** Les conducteurs de `FilmDesParametres` sont des `FakePlayerFactory` : posés dans un véhicule, aucun client ne les voit (ils ne sont pas au monde).
Pour montrer des occupants à l'écran (`FilmDesOccupants`), il a fallu des `JoueurSimule.rejoindre`, qui entrent en jeu comme un vrai joueur et se dessinent chez le client.

**Règle.** Un film qui doit montrer un passager prend un joueur simulé (ou le joueur local), jamais un `FakePlayer` ; on regarde l'image extraite avant de l'annoncer.
La caméra de côté regardant vers +Z a +X à sa gauche : numéroter les véhicules dans l'ordre de l'image, pas dans l'ordre des coordonnées.

## 2026-11-25 | Le support d'un joueur porté effacé par le serveur : en solo, `Entity.equals` confond le client et le serveur

**Observé.** Le banc `ADR-178 D3` : le support du joueur du banc disparaissait aussitôt après être né. Le registre des supports était un
`WeakHashMap<Entity, …>` unique. `Entity.equals` et `hashCode` comparent l'identifiant : en solo, le `LocalPlayer` du client et le
`ServerPlayer` du serveur sont **la même clé**, et la collision du serveur (déplacement à `y` nul) effaçait le support du client.

**Règle.** Un état rangé par entité se range **par côté** (une table pour le client, une pour le serveur), ou par identité. Se demander,
devant toute `Map<Entity, …>`, ce qu'un monde solo y met deux fois — les GameTests (serveur seul) ne le voient pas, un banc client oui.

## 2026-11-25 | Ce qu'un véhicule porte le freinait ; le serveur « perdait » un support qu'il avait

**Observé.** Essai réseau d'ADR-178 : un joueur debout, le véhicule fait 4,3 blocs en 20 s au lieu de 3,2 en 3 s. Puis « support perdu »
au serveur à grande vitesse, alors que la sonde réussissait à chaque tick.

**Cause.** Le proxy du joueur était posé là où le serveur le tient, en retard : il frottait contre ce qui le portait. Et vanilla simule un
joueur serveur à chaque tick (`doTick`) puis le remet en place : cette simulation effaçait le support, rendait `onGround` faux, et l'essai
relevait l'état entre elle et `ServerCarry`.

**Règle.** Un état que la physique voit se pose **dans le repère de ce qui le porte, à sa pose du moment**. Au serveur, ne rien déduire du
mouvement simulé d'un joueur. Un relevé de diagnostic se prend **après** le gestionnaire qui écrit l'état (priorité d'événement). Un
essai qui compare avec un **témoin** (le véhicule seul) dit en un passage si c'est la charge qui gêne. Toute fonction éprouvée « au repos
une seconde » reste non éprouvée en mouvement : l'essai long et rapide a trouvé trois défauts que bancs et GameTests laissaient passer.

## 2026-11-25 | Une vitesse « dessinée » de 58 m/s en CI : deux horodatages de la même image

**Observé.** CI rouge sur `ADR-150 D7` : l'assembly lâchée dessinée à 58 m/s pour 10,85 au plus (0,566 bloc « en 9,7 ms »).

**Cause.** La pose est datée par l'horloge de rendu (`RenderClock.onFrame`), le banc divisait par l'écart de ses propres
`System.nanoTime()`, pris par un autre gestionnaire du même événement. Une pause entre les deux, sur une machine lente, comptait une
chute de 52 ms pour 9,7 ms.

**Règle.** Une vitesse se mesure avec **l'heure à laquelle la valeur est datée**, jamais avec un second horodatage pris à côté. Un
verdict dont le chiffre est physiquement impossible accuse d'abord la mesure : le vérifier avant de toucher au code mesuré.

## 2026-11-25 | Une corde qui ne se tend jamais, une fois sur quelques passages

**Observé.** `t891` échouait par intermittence (CI et local) : maillon endormi, corde distendue, tension nulle. Trois fausses pistes :
gouverneur, plafond de corps, événement de rupture perdu.

**Cause.** L'attache posée au pas même où le corps allait s'endormir : encore éveillé, le joint ne demandait pas de réveil, et le pas
l'endormait avant de le résoudre.

**Règle.** Devant un test intermittent, **enrichir d'abord le message d'échec** de tout ce qui départage les hypothèses : la première
occurrence suivante les a toutes écartées sauf une. Puis balayer en natif **chaque pas** au lieu d'échantillonner (tous les 10 ticks ne
voyait rien ; le défaut tenait dans un seul pas sur 239).

**Suite (2026-11-26).** Une session a été ouverte sur cet échec à partir de runs du 20 novembre, antérieurs au correctif : devant un
échec signalé, comparer d'abord la date des runs rouges aux commits et aux jobs GitHub postérieurs (`gh api
.../runs/<id>/attempts/<n>/jobs`, les relances cachent le premier essai). La même fenêtre d'un tick se reproduit en jeu à coup sûr : un
GameTest temporaire qui fait la même pose une fois par tick sur 25 assemblies (le tick 12 échoue sans le correctif, aucun avec). La
leçon du 2026-11-24 (relancer le job rouge) ne vaut plus pour `t891` : un nouvel échec de ce test est un nouveau défaut.

**Piège rencontré au passage.** Un `batch` de GameTests ajouté change l'ordre des autres lots : avec un lot de plus, des lots
`rechargement_*` sont passés avant le lot par défaut, et `unAvertissementDeCompilationEntreUneFoisAuJournal` a échoué deux fois sur deux
(registre rechargé, asset `CACHED`, aucun diagnostic) ; sans ce lot, 166 sur 166. Ce test dépend de l'ordre des lots : avant d'accuser
un changement, regarder la suite des `Running test batch` au journal.


## 2026-11-25 | Le D5 « intermittent » du banc de rendu n'était pas du bruit : deux assemblies naissaient l'une dans l'autre

**Observé.** ADR-158 D5 échouait de temps en temps sur GitHub (client à 0,068 à 0,093 bloc de la sortie), jamais en local ; noté
« bruit de CI » le 2026-11-24. Les positions écrites à l'échec ont montré que le serveur avait lui-même le joueur ailleurs, 0,37 bloc
plus bas, et que la caisse reposait penchée de 32°.

**Cause.** La caisse à deux sièges (cinq blocs de large) était posée au bout de la rangée des assemblies de derrière la caméra, à 2
blocs de la dernière : son cube gauche naissait dedans. La pose de repos changeait d'une exécution à l'autre ; penchée, elle recevait le
joueur à sa sortie.

**Règle.** Dans une scène de banc, calculer l'emprise de ce qu'on pose et la tenir hors de celle des voisins. Un test intermittent
s'instrumente jusqu'à voir la scène (poses, orientations), il ne se classe pas « bruit ».

## 2026-11-25 | Les chocs contre le monde valaient zéro dès qu'un corps touchait deux formes

**Ce qui a mal tourné.** Un corps posé sur deux boîtes d'une tuile, ou sur un champ de hauteurs, n'émettait aucun
`CONTACT_IMPULSE` et roulait sans frein ; le point d'un contact entre composés tombait à côté. Les tests de matériaux
passaient, tous sur une dalle d'une seule boîte.

**Cause.** Rapier 0.35 regroupe les variétés d'une paire qui en a plusieurs : les impulsions vivent dans
`solver_manifolds()`, celles de `manifolds` restent nulles. La documentation de `contact_clustering` le dit ; la montée
de version ne l'a pas fait relire.

**Règle.** Lire impulsions et points par `solver_manifolds()`, avec `subshape_pos1`. Un test de contact pose au moins un
corps à cheval sur deux formes. À une montée de Rapier, relire les valeurs par défaut de `IntegrationParameters`.

## 2026-11-26 | Un véhicule ne poussait presque pas ce qu'il heurtait : un événement de paire ne portait qu'un point

**Ce qui a mal tourné.** `CONTACT_IMPULSE` annonçait l'impulsion d'un seul point de contact — le quart du poids d'un
cube posé, ou presque rien quand le point choisi n'était pas chargé. La poussée des entités (ADR-123 §7) partageait
cette miette.

**Cause.** L'événement lisait `contact.data.impulse` du point représentatif. Les tests n'exigeaient qu'une impulsion
positive ou au-dessus du seuil, et la chute de référence est une **bille**, qui n'a qu'un point.

**Règle.** Un test d'impulsion compare à une grandeur physique (`m·g·dt` au repos, `m·v` au choc), sur une forme à
plusieurs points d'appui. Quand une règle dit « pour chaque paire », vérifier que la valeur est bien celle de la paire.

## 2026-11-26 | Une poussée continue n'arrivait qu'au tiers à une entité

**Ce qui a mal tourné.** ADR-146 a fait émettre un seul `CONTACT_IMPULSE` par paire et par tick, le plus fort. Le
consommateur écrit avant (ADR-123, T5c) additionnait les événements des sous-pas : il n'en recevait plus qu'un.

**Cause.** La cadence d'un événement a changé sans relire ceux qui le consomment ; aucun test ne disait ce qu'une
entité reçoit sur un tick entier.

**Règle.** Quand on change la cadence ou l'agrégation d'un événement, chercher chaque consommateur et ce qu'il
additionne, compte ou compare ; poser un test qui compare le tick à une grandeur physique (`m·g·dt`).

## 2026-11-26 | La prédiction pesait sans le carburant : le client lisait un champ du serveur

**Ce qui a mal tourné.** Au client, la masse du carburant et le mouillé prédits valaient toujours zéro, depuis leur
livraison.

**Cause.** `AxionEntity` sert les deux côtés ; `netState` n'est rempli qu'au serveur, et le client range ses snapshots
ailleurs. Les tests unitaires prouvaient les calculs, aucun ne prouvait que le client leur donnait une valeur.

**Règle.** Dans une classe commune aux deux côtés, vérifier qui **écrit** un champ avant de le lire côté client. Toute
valeur « prédite » se prouve à deux processus, contre ce que le serveur a, avec un cas où elle diffère de zéro.

## 2026-11-26 | Un verdict attendu dans un banc qui ne le joue pas : CI rouge

**Ce qui a mal tourné.** Le verdict des sièges, ajouté aux trois listes attendues du banc de rendu, manquait sous
shaderpack, dont le scénario saute la scène des sièges ; seul le banc vanilla avait été rejoué avant de pousser.

**Cause.** Les listes attendues et les blocs `if (!SHADERS)` du scénario n'ont pas été confrontés.

**Règle.** Un verdict n'entre dans une liste attendue que si le scénario de ce backend le joue : vérifier le bloc qui
l'entoure avant de pousser.

---

**[2026-11-26] | Une réserve remplie sur un véhicule endormi n'atteignait pas les joueurs : la jauge d'une voiture
garée à la borne ne montait pas | Tout ce que Java pose sur une assembly et que les snapshots portent se rafraîchit dans
`netState()`, pas seulement à la réception d'un rapport du natif.**

**Ce qui a mal tourné.** L'état de véhicule des snapshots (`vehicleState()`) lisait les réserves du dernier
`VehicleReport` ; un véhicule endormi n'en envoie plus. Présent depuis ADR-176 (plein à l'arrêt), vu au film des
énergies, confirmé par un GameTest rouge sur la batterie (sans masse, rien ne la réveille — le carburant, lui, change la
masse et réveille, ce qui masquait le défaut).

**Cause.** `netState()` ne rafraîchissait que ce qui avait déjà été signalé (variables, nodes, capteurs) pour une
assembly endormie ; l'énergie, le mouillé et l'usure passaient par le rapport.

**Règle.** Un état qu'un appel Java change se publie sans attendre la physique : le lire de la valeur que Java tient, et
l'ajouter au rafraîchissement des assemblies endormies ; tester avec une assembly endormie, et une grandeur qui ne la
réveille pas.

---

**[2026-11-26] | Le banc de la mesure client ne recevait aucun tick, et l'essai de prédiction ne filmait ni ne voyait sa
déconnexion | Deux abonnés Forge `Client` du même paquet avec la même méthode et le même événement partagent un relais :
`EventSubscriberNamesTest` le refuse désormais.**

**Ce qui a mal tourné.** `MesureClient.Client.tick` n'a jamais été appelé (30 minutes de campagne perdues, quatre
lancements de diagnostic). La même collision cassait depuis le 2026-11-25 `EssaiPrediction.Client.filmer` et
`deconnexion`, pris par ceux de `EssaiPorteur`.

**Cause.** Le piège était consigné ici le 2026-11-13 et dans la base de connaissances ; je ne l'ai pas relu avant
d'écrire le banc, et rien ne le vérifiait.

**Règle.** Une règle qu'un test peut dire devient un test, pas seulement une leçon. Un client d'essai qui ne fait rien :
tracer le chargement de la classe et le premier appel de chaque abonné avant de soupçonner autre chose.

---

**[2026-11-26] | Une mesure en une passe publiée trois fois trop lente | Un chiffre de performance se rejoue au moins
une fois avant d'être écrit.**

**Ce qui a mal tourné.** La première campagne client donnait 124 images/s et un pas serveur doublé à 128 véhicules ;
j'ai écrit une explication (le client dispute le processeur) avant de rejouer. Deux passes suivantes : 391 et 397
images/s.

**Cause.** Une seule passe sur une machine partagée avec autre chose ; une cause plausible prise pour établie.

**Règle.** Deux passes au moins avant de publier un chiffre ; s'ils divergent, une troisième, et l'écart se dit sans
l'expliquer.

---

**[2026-11-26] | Un verdict de banc rouge sur GitHub seulement, pendant une journée | Un verdict qui juge une position
après une attente juge aussi ce qui bouge pendant l'attente.**

**Ce qui a mal tourné.** ADR-158 D5 comparait la position du joueur 20 ticks après la descente à la sortie choisie :
sur la machine plus lente de GitHub, le joueur, posé en l'air, tombait contre la caisse et la poussée d'ADR-178 le
déplaçait de 7 à 9 cm.

**Cause.** L'attente servait à laisser arriver la position, mais laissait aussi le joueur tomber ; ADR-178, livré le
même jour, a changé ce qui lui arrive pendant la chute.

**Règle.** Juger un évènement au moment où il a lieu (ou au plus près sur la fenêtre), et juger à part l'état d'après ;
quand une nouvelle physique touche un joueur, relire les bancs qui le suivent.

## 2026-11-26 | `CONFIGURATION.md` modifié à la main : le build de l'essai a échoué après quatre minutes d'attente du verrou

**Ce qui a mal tourné.** Pour préciser `physics.carry_max_entities`, `docs/guides/CONFIGURATION.md` (FR et EN) a été
édité directement. Le fichier est généré par `ax-model` : `codegen-parity` a refusé le build de l'essai à deux joueurs.

**Cause.** L'en-tête « ce fichier est généré » n'a pas été relu avant d'écrire ; la CI locale venait de passer **avant**
la modification des docs.

**Règle.** Une description d'option se change dans `crates/ax-model/src/config/defaults.rs`, puis `gen_config_docs` et
`gen_java_config`. La CI locale se rejoue après la **dernière** modification, docs comprises, avant de prendre le verrou.

## 2026-11-26 | ADR-184 : vert au premier passage, rouge filmé au second

**Ce qui a mal tourné.** Le premier passage vert aurait pu clore la tranche. Le second, filmé, était rouge (1,35 bloc) :
la machine chargée fait varier le retard que le serveur estime pour le porté, et la place répliquée en dépend.

**Cause.** La conception fait calculer au serveur une place dans le temps (le retard du porté) ; son erreur ne paraît
que quand la gigue grandit, ce qu'un essai sur une machine au repos ne provoque pas.

**Règle.** Un comportement réseau se prouve au moins **deux fois**, dont une sous charge (filmer suffit à en donner une),
et un relevé tick par tick vaut mieux qu'un verdict seul. Un verdict d'essai juge ce que l'écran dessine, pas seulement
des positions de tick, qui comptent l'ordre de mise à jour des entités.

## 2026-11-27 | ADR-185 : une position de tick en retard d'un tick sur un support mis à jour après

**Ce qui a mal tourné.** Les trois premiers essais verts, le quatrième rouge sur le seul écart au tick (0,42 bloc), le
dessin restant juste.

**Cause.** L'ordre de mise à jour des entités chez un client n'est pas garanti : une entité posée sur le support à son
propre tick lit la pose du tick d'avant quand le support passe après elle.

**Règle.** Ce qui se place sur un support à un tick se repose sur lui à la fin du tick (`ClientTickEvent.END`), les
positions d'avant suivant d'autant ; juger séparément le dessin et la position de tick.

## 2026-11-27 | Un nouveau lot de GameTests a fait échouer un test ancien

**Ce qui a mal tourné.** Un GameTest rangé dans un lot neuf (`batch = "teleportation_ecouteur"`) : le test de
l'avertissement de compilation, du lot par défaut, a échoué (« état CACHED »).

**Cause.** L'ordre des lots n'est pas garanti ; le lot neuf a fait passer les lots de rechargement avant le lot par
défaut, et un rechargement reprend les assets du cache, sans l'avertissement.

**Règle.** Un lot à part seulement quand un test change un état global qu'un autre lit ; sinon le lot par défaut. Le test
de l'avertissement reste dépendant de l'ordre : à rendre indépendant s'il retombe.

## 2026-11-27 | un GameTest de scène à ticks fixes échoue quand d'autres tests allongent la file de création

**Ce qui a mal tourné.** `adr183_laCommandeTeleporteLEnsembleEtDefaitLesAncres` a échoué après l'ajout de trois tests
sans lien : l'attelée n'a pas suivi la téléportation.

**Cause.** La création native s'étale sous budget (R-1730) : avec plus d'assemblies dans le lot, la corde posée au tick 20
n'était pas encore au natif au tick 25. Et la téléportation ne déplaçait les membres que par le natif : sans corps, un
membre restait sur place — un vrai défaut, que le test ne voyait que par ce hasard.

**Règle.** Un GameTest attend l'état qu'il suppose (`hasPhysicalBounds`) au lieu d'un nombre de ticks. Une opération sur
un ensemble applique son effet à chaque membre côté Java, sans supposer que le natif les a.

## 2026-11-27 | une téléportation lointaine faisait descendre le conducteur

**Ce qui a mal tourné.** Un véhicule conduit téléporté à 640 blocs : déchargé à l'arrivée, conducteur éjecté. Les
GameTests de la tranche 2 sautaient de quelques blocs, sans joueur à bord ; le défaut était noté « non éprouvé ».

**Cause.** `Entity.setPos` ne déplace pas les passagers : le joueur, resté au départ, y gardait ses chunks ; le ticket
`POST_TELEPORT` expire en cinq ticks et le chunk d'arrivée se décharge avec l'entité.

**Règle.** Un « non éprouvé » d'une opération sur une entité montée se teste avant de passer à la suite, à une distance
qui sort des chunks chargés, avec un joueur à bord (`JoueurSimule`).

## 2026-11-27 | `/tp` et une copie de NBT ramenaient une assembly à sa place

**Ce qui a mal tourné.** La commande `/tp` de Minecraft annonçait un succès et l'assembly revenait au tick suivant ; une
assembly relue puis posée ailleurs revenait où elle avait été sauvée.

**Cause.** Le natif tient la pose : tout déplacement fait côté Java par Minecraft (`teleportTo`, `moveTo` après lecture)
lui échappait, et l'état sauvé des corps (`axion:pos`) primait sur le `Pos` de l'entité.

**Règle.** Une entité dont la pose vit ailleurs que dans Minecraft reprend chaque chemin par lequel Minecraft la déplace
(`teleportTo`, relecture puis `moveTo`) et le dit au moteur ; chacun a son GameTest.

## 2026-11-27 | un GameTest expiré sur la CI laissait son joueur simulé, et un autre test échouait

**Ce qui a mal tourné.** Sur la CI GitHub, `adr183_unChangementDeMondeEmporteSesCorps` a expiré (chunk du nether généré
trop tard sur une machine lente), puis `t411` a échoué : « les métriques du tick ne disent pas le joueur et ses 49
assemblies ». La CI locale était verte.

**Cause.** Le test attendait un chunk d'une autre dimension sans le forcer, en ticks ; expiré, il ne faisait pas partir
son `JoueurSimule`, compté ensuite par le test réseau du lot suivant.

**Règle.** Un test qui attend un chunk le force et le charge avant (`setChunkForced`, `getChunk`) ; tout ce qu'un test
ajoute au serveur partagé (joueur, observateur) a un nettoyage indépendant de sa réussite (`@AfterBatch`).

## 2026-11-27 | une assembly menée traversait les mobs

**Ce qui a mal tourné.** ADR-183 D4 promettait qu'une assembly menée « pousse ce qu'elle rencontre » ; ses preuves
n'essayaient que des corps du moteur (une caisse). Un mob sur son chemin n'était pas poussé.

**Cause.** La poussée des entités vanilla repose sur les contacts du solveur, absents entre deux corps cinématiques.

**Règle.** Une promesse « elle agit sur X » se prouve pour chaque famille de X — corps du moteur, mobs, objets,
joueurs —, pas pour la plus facile à tester.

## 2026-11-27 | une première passe de mesure donnait un coût seize fois trop grand

**Ce qui a mal tourné.** La première paire (portés contre au sol) donnait 9,56 ms par tick d'écart ; les deux suivantes
0,60 et 0,24.

**Cause.** La passe portée avait été perturbée (cause non identifiée) : son pas physique natif, que le portage ne touche
pas, avait lui aussi plus que doublé.

**Règle.** Une mesure se relève avec son témoin et avec une grandeur que le changement ne peut pas toucher ; si elle
bouge, la passe ne vaut rien. Au moins deux paires avant de dire un chiffre, et le bruit entre témoins à côté de l'écart.

## 2026-12-02 | `jfr print` tronquait les piles à cinq frames et sous-comptait mes attributions

**Ce qui a mal tourné.** Les parts « sous le portage » d'une mesure commitée venaient de piles lues par `jfr print`,
qui n'en montre que cinq frames par défaut : 8,4 % au lieu de 10,0 %, 0,8 % au lieu de 1,3 %.

**Cause.** Une attribution par pile exige la pile entière (`--stack-depth 64`) ; vu en analysant le profil du client, où
rien n'apparaissait. La note existait déjà dans `D:\BDC` (« jfr print ne rend que 5 cadres… »), non consultée.

**Règle.** Chercher dans `D:\BDC` avant d'employer un outil qu'on connaît mal ; avant de compter les piles d'un profil,
vérifier qu'elles ne sont pas coupées (`...` en bas), et recalculer quand une analyse ne trouve rien là où elle devrait.

## 2026-11-27 | une tâche de fond arrêtée a pris le verrou Minecraft ensuite

**Ce qui a mal tourné.** Après l'arrêt d'une mesure qui attendait ou tenait le verrou, ses processus ont continué : le
verrou s'est retrouvé pris, un serveur lancé.

**Cause.** Sous Windows, arrêter une tâche de fond ne tue pas les processus que son shell a lancés (note déjà dans
`D:\BDC`, pas appliquée).

**Règle.** Après tout arrêt : lister les processus qui portent les arguments de la tâche, les arrêter nommément (et leur
serveur), puis relire le verrou et la file. Découper un lancement long en tours courts plutôt que de devoir l'arrêter.

## 2026-12-02 | deux défauts vus tard : un guide généré édité à la main, une classe rangée dans `physics`

**Ce qui a mal tourné.** (1) J'ai modifié à la main `CONFIGURATION.md` et `.en.md`, générés ; le préalable d'un essai de
prédiction a échoué sur la conformité, et l'essai long n'a rien mesuré. (2) `FreezeCauses`, de l'état d'assembly sans
simulation, rangée dans `dev.axion.physics`, a fait rougir le test d'architecture R-701 (`EntityTickPhysicsTest`).

**Cause.** (1) La source est `crates/ax-model/src/config/defaults.rs` (`.en(...)` pour l'anglais), régénérée par
`cargo run -p ax-model --bin gen_config_docs`. (2) Tout ce que `tick()` atteint dans `dev.axion.physics` compte comme
physique.

**Règle.** Avant un essai long, lancer la CI locale : elle attrape ces deux défauts en une minute. Un texte de
configuration se change à sa source, puis se régénère ; l'état d'une assembly sans simulation va dans `dev.axion.entity`.

## 2026-12-02 | monter `COMPILER_VERSION` : quatre fichiers d'empreintes, et pas de Gradle pendant la CI locale

**Ce qui a mal tourné.** (1) Monter `COMPILER_VERSION` à 16 a fait rougir `r562_la_sortie_du_compilateur_ne_change_pas…` : les
empreintes du corpus portent l'en-tête de l'A3D, donc la version. (2) Un `./gradlew :axion-mod:test` lancé pendant que
`local_ci.py test-gametest` construisait le mod a produit des erreurs de compilation absurdes (« cannot find symbol » sur des
classes qui existent) — deux Gradle sur les mêmes `build/`.

**Cause.** (1) Le test attend `tests/golden/compiler-v<N>-<plateforme>.txt` pour chacune des quatre plateformes. (2) Un seul
arbre `build/`, deux constructions concurrentes.

**Règle.** (1) `AXION_R562_BLESS=1 cargo test -p ax-asset --test compiler_fingerprints` sur Windows fige `windows-x86_64` ;
`linux-x86_64` et `macos-x86_64` ont le même corps (copier en changeant le seul nom de plateforme de l'en-tête), mais
**`macos-aarch64` diffère** (les sources `grille.*` font 16 octets de moins : le v15 déjà différait, et seule la CI GitHub l'a
montré au premier push). Pour lui, prendre le bloc « Contenu obtenu » du journal du job `platform (macos-aarch64)` de la CI
(`gh run view <id> --log-failed`) plutôt que de supposer. Monter aussi `CompilerVersion.CURRENT` (Java), lancer
`tools/ci/check_compiler_version.py`, et chercher les tests qui épinglent la valeur (`grep -rn "COMPILER_VERSION, 1" crates`).
(2) Pas de Gradle, ni de Cargo qui reconstruit la bibliothèque native, tant qu'une CI locale ou un GameTest tourne dans le dépôt.

## 2026-12-02 — ADR-189 : une clé NBT publiée, et chaque écriture de donnée synchronisée sous garde

**Ce qui a mal tourné.** Deux tests ont échoué après l'ajout de l'échelle d'instance : `PublishedPersistenceSchemaTest`
(la clé `axion:scale` figurait dans `persistence-6.md` mais pas dans l'étiquette du test) et `AuthoritativeThreadTest` (INV-03 :
un `entityData.set` appelé depuis un chemin non gardé).

**Cause.** (1) Ce test compare les clés du document publié à celles que le code écrit : ajouter une clé au document sans que
l'étiquette de test la porte fait diverger les deux. (2) `tryWanted()` écrivait la donnée synchronisée sans passer par
`AuthoritativeThread.require()`.

**Règle.** (1) Une clé NBT facultative s'ajoute **ensemble** au code d'écriture, au document `docs/schema/persistence-N.md` et à
l'étiquette de `PublishedPersistenceSchemaTest`. (2) Tout chemin qui appelle `SynchedEntityData.set` assert `AuthoritativeThread`
avant ; une fonction partagée avec le client ne l'écrit pas, elle rend un booléen et c'est l'appelant serveur qui écrit.
(3) Le point qui reste en place quand une instance change d'échelle est l'**origine du corps racine**, non son centre de masse
(Java ne connaît pas ce dernier) : écart consigné en précision d'ADR-189.

## 2026-12-03 — Ajouter un lot de GameTests change l'ordre des autres : deux tests déjà là en dépendaient

**Ce qui a mal tourné.** Deux nouveaux lots de GameTests (`batch = "echelle_plafond"`, `"echelle_cout"`) ont fait échouer des tests
sans rapport : `unAvertissementDeCompilationEntreUneFoisAuJournal`, `adr183_unEnsembleSansCorpsSeTeleporteEnsemble`, puis
`adr188_unRapportRegleEnRouteEstSuivi`.

**Cause.** Minecraft range les tests par nom de lot dans une table de hachage : un lot de plus déplace les autres, et les
lots qui rechargent les assets ou les definitions passent avant `defaultBatch`. (1) Un asset repris du cache ne rejoue pas son
avertissement, le registre d'assets d'un rechargement ne l'a plus. (2) Un test qui pose des assemblies dans le tick de
l'appel supposait la definition compilée. (3) Un angle lu modulo un tour saute d'un tour quand un tick dure longtemps.

**Règle.** Un test ne suppose ni l'ordre des lots ni l'état laissé par un autre : il attend ce dont il a besoin (`held(id)`
présent), et mesure un chemin parcouru en le cumulant d'un tick à l'autre. Après avoir ajouté un lot, relire l'ordre des lots du
journal (`Running test batch`) et relancer tout. Pas de rustine qui retire une garantie : ce qu'un test ne peut plus voir
(l'avertissement d'un asset repris du cache) est vu ailleurs (la CI locale lit le journal du démarrage).

## [2026-12-03] Un test de longueur lit un rapport physique, et un test d'angle supporte les ticks lents

**Ce qui a mal tourné.** (1) `adr188_unCouplageEntraineLaSecondeRoue` lisait une fenêtre d'angle étroite : sous des ticks lents, le rattrapage de pas physiques la saute. (2) Le test de longueur d'un treuil lisait `length()` dans le tick de `setWinchLength` (0,0), puis après un délai fixe (1,6) : la longueur vient du rapport physique et le treuil la déroule vers sa consigne. (3) Un fichier de test modifié pendant une passe rendait la passe ininterprétable.

**Règle.** Cumuler le chemin parcouru d'un tick à l'autre plutôt que lire une fenêtre ; attendre la convergence d'une grandeur physique (`thenWaitUntil`, tolérance), jamais un délai fixe ni la lecture dans le tick de la consigne. Une corde sans longueur déclarée dit 0. Ne pas toucher aux sources pendant un lancement de GameTests. Un test qui échoue avant son `discard` laisse ses variantes tenues : les tests de comptage de variantes suivants rougissent par ricochet (hypothèse, vue à la passe mutée du 2026-12-03).


## 2026-12-03 — Un build vert peut cacher un test rouge quand ce que le test lit n'est pas déclaré en entrée

**Ce qui a mal tourné.** `slotted_crate.json`, ajoutée au mod témoin (ADR-190 tranche 2), portait à 6 le nombre de definitions que
`ContentCheckTest.leTemoinPasse` attend à 5. `./gradlew build` est sorti vert et la tranche a été poussée.

**Cause.** Le test lit `java/addon-temoin/src/main/resources` par une propriété système ; Gradle ne connaît pas ces fichiers comme
entrée de la tâche de test, qui est restée à jour (up-to-date).

**Règle.** Tout fichier du dépôt qu'un test lit hors de son propre module se déclare par `inputs.files` sur la tâche de test.
Après avoir ajouté un fichier de contenu, chercher les tests qui comptent ce contenu.

## Frontière native

**[2026-12-03] | Après une panic native, AXION restait « actif » et chaque tick était refusé | Un commentaire qui promet un comportement de l'autre côté d'une frontière ne vaut rien tant qu'un test ne le joue pas.**

**Ce qui a mal tourné.** `abi.rs` disait « `AXION_E_PANIC` est renvoyé à Java, qui bascule en `DISABLED` » (25.7) ; aucun code Java ne le faisait.

**Cause.** La promesse était écrite côté natif, le travail dû côté Java ; aucun test ne couvrait les deux ensemble.

**Règle.** Quand un côté d'une frontière écrit ce que l'autre « fera », chercher le code qui le fait avant de le croire, et le couvrir par un test.

## 2026-12-04 — Un test lisait les corps secondaires par leur rang : l'arène du natif ne garde pas l'ordre

**Ce qui a mal tourné.** `adr188_unCouplageEntraineLaSecondeRoue` en CI (« la roue menée a tourné : -15,9 ») et, depuis le
2026-12-03, `adr188_unRapportRegleEnRouteEstSuivi` par intermittence (« -2,86 puis -9,14 »), attribué à des ticks lents.

**Cause.** Les tests prenaient `netState().bodies().get(0)` pour la roue menée. Les états arrivent dans l'ordre de l'arène
de Rapier, qui réutilise les places libérées (la dernière libérée, la première reprise) : selon les assemblies détruites
avant, la seconde roue passait devant. Les valeurs lues étaient exactement celles de l'autre roue (-2 fois, en sens
inverse).

**Règle.** Un corps secondaire se cherche par son node (`Body.node()`, `secondaryBody(node)`), jamais par son rang dans une
liste d'états — dans un test comme dans le moteur. Et quand une valeur lue est exactement celle d'un voisin, vérifier
d'abord qu'on lit le bon objet avant d'accuser le temps.

**[2026-12-04] | un GameTest attendait que le rayon venu d'en haut touche la pièce « capot » du buggy ; il touche le
châssis | Avant d'attendre qu'une forme soit touchée, lire les bornes des colliders du modèle : une enveloppe convexe
cache tout ce qu'elle englobe.**

**[2026-12-04] | après une correction, trois essais « encore rouges » lus dans un XML périmé : Gradle s'arrêtait avant
les tests (`codegen`, description d'option changée dans le fichier Java généré) ; la même nuit, un script de mutations
déclarait « tuées » des mutations sans que Gradle ait démarré | Effacer le XML avant chaque essai ; un verdict ne vaut
que sur un rapport frais, et « tuée » que sur `There were failing tests`. Une option de configuration se change dans
`crates/ax-model/src/config/defaults.rs`, puis `gen_config_docs` et `gen_java_config`.**

**[2026-12-04] | ADR-192 écrivait « sans limite, le sens des autres budgets » après avoir lu la seule métrique Java :
`budgets.sim_ns_per_tick = 0` compte au natif comme un budget nul, et `budgets.asset_ns_per_tick = 0` bridait les
definitions à une par tick | Avant d'écrire qu'un sens vaut pour « les autres », lire chaque consommateur des options
voisines ; un zéro corrigé se vérifie sur toute la famille.**

**[2026-12-04] | CI rouge sur les cinq jobs après un budget ajouté : un test d'`ax-telemetry` attendait 40 métriques,
et la vérification locale (Gradle, GameTests, `local_ci.py` lint) n'avait pas lancé `cargo test` | Après toute
modification d'un crate, `cargo test --workspace --all-features` avant de commiter : ni Gradle ni les lints de
`local_ci.py` ne rejouent les tests Rust. Un compte attendu se dérive de la liste, il ne s'écrit pas.**

**[2026-12-04] | Le verdict de banc « C-73 » était vert alors que l'overlay s'écrivait en bleu et violet et cachait les
budgets : il ne comparait que des lignes et un compte de pixels | Un texte affiché par Minecraft lit `§` comme un code de
couleur, même dans `Component.literal` : aucune référence au cahier (« §19.5 ») dans un texte montré au joueur. Tout
rendu nouveau se regarde sur sa capture avant le commit, et le verdict juge ce qui a manqué (lignes cachées, `§`).**

**[2026-12-04] | Banc de rendu natif rouge sur le rayon vers `axion:test/maillon`, une seule fois : `axion:test/capteur`,
posé dans la même rangée, emprunte `siege.gltf` (cinq blocs, sièges à ±2) et chevauchait le maillon ; la physique
écartait les deux d'une façon qui dépend du moment | Une fixture posée dans une rangée se pose selon l'emprise de son
asset, pas selon son nom : avant d'en ajouter une, lire la taille du modèle qu'elle emprunte, ou lui donner sa place.**

**[2026-12-04] | Mesure « après » du tick à vide perdue : les commandes envoyées par l'entrée standard après un délai fixe
ont couru pendant la compilation, le serveur les a lues à son premier tick | Une commande envoyée à un serveur de
développement attend la ligne `Done (` de son journal, jamais un délai compté depuis le lancement de Gradle.**

**[2026-12-04] | Les créations d'assemblies étalées d'une au moins par tick : des GameTests attendant leurs corps un nombre
fixe de ticks sont tombés dans les lots chargés, un jour l'un, un autre jour trois autres | Un GameTest attend la condition
(`thenWaitUntil` : le corps répond), jamais un nombre de ticks ; et un étalement garde un plancher de débit.**

**[2026-12-04] | `t171_le_resultat_reste_disponible_au_cycle_suivant` rouge une fois, un client Minecraft d'une autre
session tournant à côté : il laissait 100 000 tours de `yield_now` au worker | Une attente de test sur un autre thread se
borne par une durée, jamais par un nombre de tours.**

**[2026-12-05] | Campagne de prédiction perdue deux fois (« T-415 absent du rapport ») : lancée d'un script en
arrière-plan, le serveur et le client Gradle héritaient du même tube en entrée ; le client est resté bloqué jusqu'à ce
que le serveur d'essai, sans conducteur, s'arrête au bout de 5 min | Un script qui lance deux processus de jeu leur
donne à chacun une entrée propre (`stdin=subprocess.DEVNULL`). Devant un client « lent à démarrer », comparer l'heure
de naissance de son démon Gradle à la fin du serveur : à 2 s près, c'est un blocage, pas de la lenteur.**

**[2026-12-05] | Une passe de prédiction à 73 % de corrections démenties : le monde d'essai gardait les véhicules des
essais précédents, et le véhicule neuf apparaissait poussé de 5 cm avant qu'ils ne soient retirés | Une mesure en jeu
part d'un monde neuf. Un verdict qui change d'une passe à l'autre sans changement de code : comparer d'abord la pose
de départ et l'état du monde, avant le code.**
[2026-12-05] | une extension du parallélisme proposée à Killian (préparer le monde prédit hors du thread) reposait sur une image longue non décomposée ; la mesure suivante montre qu'à chaud le même geste coûte 4 ms | le premier appel d'un chemin paie le chargement des classes et les lambdas, et l'ouverture du monde n'était même pas dans la métrique | avant de proposer un mécanisme contre une latence : rejouer le geste deux fois dans la même JVM (froid, chaud), décomposer, et vérifier que la métrique couvre tout le geste

[2026-12-05] | Un mob assis au siège conducteur faisait refuser le pilotage par un mod, effaçait son entrée et la remplaçait par une entrée nulle ; découvert par un film, aucun test ne le voyait | `driverName()` et le choix de l'entrée lisaient « le siège est occupé » là où le contrat dit « un joueur tient le volant » | Quand un contrat dit « joueur », le test le passe avec un joueur **et** avec un mob ; un seul prédicat (`driverEntity() instanceof Player`) sert aux deux lectures.

[2026-12-05] | Un véhicule conduit perdait tout son élan à la reliure à chaud, et à tout réveil par son conducteur d'une assembly suspendue ; un GameTest à entrée nulle passait, seul le film le montrait | Deux chemins de réveil : la gestion d'activité rendait la vitesse mise de côté, les `wake_up` des véhicules non | Un état « mis de côté » n'a qu'une porte de sortie, par où passe tout réveil. Un test de restauration se joue avec l'entrée qui réveille, pas à entrée nulle. Une trace serveur tick par tick départage en une passe une image figée d'une simulation arrêtée.

[2026-12-05] | Toute assembly à une autre échelle perdait ses textures (nom de texture refusé à cause de `#scale=`) ; seuls des modèles sans texture avaient servi aux essais à l'échelle | Une clé interne (variante d'asset) a servi telle quelle à bâtir un identifiant Minecraft | Une clé interne passe par un nettoyage avant de devenir une `ResourceLocation` ; un essai d'une fonction visuelle se fait avec un modèle texturé, et on lit les avertissements du journal client.

[2026-12-08] | Le GameTest du passager a échoué dès que deux tests, chacun dans son lot, ont décalé les emplacements de la passe ; j'ai soupçonné d'abord les pierres de T-441, puis une assembly laissée vivante, puis la pose du gabarit sans avertissement : trois passes pour rien | Défaut réel du moteur révélé par la disposition : avec 2 200 tuiles en file, un corps naissait avant la tuile de son sol et traversait la dalle (ADR-197) | Quand un test sans lien tombe après un ajout de tests, journaliser d'abord tick par tick sa position et la longueur des files (tuiles, créations), avant toute hypothèse. Un bloc « de trop » sous une sortie peut être la dalle du gabarit : comparer la hauteur de l'assembly à celle de sa pose. Lire le bytecode avant de supposer qu'un chemin vanilla n'émet pas d'événement (`placeInWorld` appelle bien `blockUpdated`).

[2026-12-08] | Le premier GameTest du capteur recréé a vu une liste d'événements vide, alors que le compteur du capteur disait l'entrée | `EcouteursGameTests` se nettoyait en republiant la liste d'écouteurs lue à son départ, et effaçait l'écouteur qu'un essai voisin du lot avait ajouté | Un essai qui ajoute un écouteur passe par `EcouteursDeTest.<LISTE>.ajouter` et `retirer`, qui agissent sur la liste du moment sous son verrou ; jamais `publishX(avant)`. Toutes les listes y sont depuis le 2026-12-31 ; un essai écrit après cette leçon avait refait la faute, `EcouteursDesEssaisTest` la refuse désormais.

[2026-12-09] | L'essai `--recharge` a échoué (écart de prédiction 0,30 m pour 0,3) juste après un changement du rendu ; il passait à 0,0000 m le 2026-11-25 | Rien à voir avec le rendu : le correctif du 2026-12-05 garde l'élan du véhicule à la reliure, qui arrivait donc sur le véhicule garé de l'essai dans la fenêtre jugée, et le poussait au serveur quand le monde prédit bute sur son proxy (poussée prédite, M12) ; une passe sur le code d'avant le changement a donné le même écart | Un verdict qui rougit après un changement se rejoue sur le code d'avant (A/B dans le même créneau) avant d'accuser le changement ; puis on lit la trajectoire tick par tick : un véhicule prédit immobile pendant que le serveur roule désigne un obstacle du monde prédit. Un correctif qui change une vitesse déplace les rencontres des scénarios d'essai : relire où ils posent leurs obstacles.

[2026-12-09] | Une passe de mutation sur `NodeStates` a rendu « 21 mutants tués sur 21 » alors que les rapports JUnit disaient zéro échec | Le script Python lançait `./gradlew` par `subprocess` : sous Windows, il ne s'exécute pas (WinError 193), puis `cmd /c gradlew.bat` ne trouvait pas le fichier ; chaque passe sortait en erreur et l'erreur comptait pour un mutant tué. Rejouée par `bash ./gradlew`, la passe a laissé 9 survivants | Un banc de mutation commence par une passe sans mutant qui doit réussir (sinon il s'arrête), et un mutant ne compte tué que si un test a échoué — pas sur le seul code de sortie

[2026-12-10] | Mutations des couplages (ADR-201) : retirer le tri des couplages dans l'état exporté, ou ne pas remettre le déroulé à zéro à la restauration, survivait à tous les tests | L'aller-retour écrire puis relire est symétrique : un ordre faux des deux côtés se relit juste ; et un engrenage de rapport entier (2) rend un écart faux d'un tour multiple de 2π des deux roues, qui se compense exactement dans `b + 2a` | Un ordre de sérialisation se teste contre une source indépendante (l'état rapporté par rang), jamais par le seul aller-retour ; un essai d'engrenage qui doit voir un déroulé prend un rapport non entier (1,5).

[2026-12-10] | Un banc de mutation Gradle de 40 minutes a tourné pendant qu'une autre session filmait (« sensible a la charge : oui ») | Le verrou n'était lu qu'au lancement du banc, pas avant chacun de ses builds | Un banc de mutation est une suite de builds lourds : arrêté (fichier restauré par `git checkout`) dès qu'une ligne sensible paraît, repris après, en ne rejouant que les mutants restants.

[2026-12-10] | La campagne `prediction.py` lancée depuis une copie de travail neuve a rendu « serveur pas prêt » deux fois, sous le verrou, sans rien éprouver | `.runs/` n'est pas suivi : la copie n'avait ni `eula.txt` ni `server.properties` dans `.runs/server`, et le serveur dédié s'arrête sur le CLUF | Avant le premier `runServer` d'une copie de travail, y copier `.runs/server/eula.txt` (CLUF accepté par Killian le 2026-10-28, voir le fichier) et `server.properties` depuis le dépôt principal.

[2026-12-10] | Un verdict ECHELLE rouge à 150 ms par sens semblait dire « latence près de la coupure » | Rejouée au témoin vert du 2026-12-03 (100 ms) sur le code du lot puis sur celui d'avant, la course rougit partout : régression antérieure de la prédiction à l'échelle | Un verdict rouge à une condition limite se rejoue d'abord à la condition témoin, puis A/B sur le code d'avant, avant d'en tirer une conclusion sur la limite.

[2026-12-10] | Un essai de mesure a planté tout le serveur de GameTests : `IllegalArgumentException` sur une source nommée `speed` dans un `thenExecute` | Le nom d'une source du moteur (`vehicle.speed`) était écrit de mémoire, et hors `GameTestAssertException` une étape différée fait tomber le serveur au lieu de rougir son essai | Un nom de source, de canal ou de métrique se relit dans le registre avant d'être écrit dans un essai ; un essai qui lance un rayon attend d'abord que la physique trouve sa cible (le premier tick n'a pas encore ses formes).

[2026-12-10] | Dans une copie de travail neuve (`git worktree`), trois campagnes de suite ont échoué au créneau : « serveur pas prêt » puis « observateur jamais entré » | `.runs/` n'est pas suivi : le serveur d'essai naît sans `eula.txt` accepté et avec les réglages par défaut (port 25565, `online-mode=true`, monde normal) | Avant le premier essai d'une copie neuve, recopier du dépôt principal `.runs/server/eula.txt`, `.runs/server/server.properties` et les `options.txt` des clients d'essai, et lire le journal du serveur au premier échec plutôt qu'après la fin du créneau

[2026-12-11] | Un essai rouge par sabotage, coupé de force pendant sa course, a laissé le sabotage dans l'arbre (`ClientProxies`, vitesse du proxy à zéro) | Le `trap … EXIT` du script ne s'exécute pas quand son processus est tué | Un script qui sabote garde la copie saine à côté et la reprend **à son début** s'il trouve le sabotage ; après tout arrêt, `git diff` des sources se relit avant le moindre build ou commit

[2026-12-11] | `mesure.py --reliure` rendait le même temps de tick avec et sans reliure | Le pas d'AXION et ses reliures passent à `ServerTickEvent` phase END, que vanilla émet après avoir écrit `MinecraftServer.tickTimes` | Ce que fait un écouteur de fin de tick ne se lit pas dans `tickTimes` : il se chronomètre autour des écouteurs (priorités la plus haute puis la plus basse), et la mesure vérifie que l'intervalle contient ce qu'elle prétend contenir

[2026-12-11] | Une « régression » de la prédiction à l'échelle a été cherchée dans 98 commits : elle n'existait pas. La course verte de référence ne passait que parce qu'une coupure de latence, tombée sur le changement, avait fermé puis rouvert le monde prédit | Le verdict regardait le résultat (la variante ouverte), pas le chemin qui l'y avait menée | Un verdict d'essai affirme le mécanisme éprouvé (ici : aucun tick sans monde prédit) ; avant de bissecter vers un vert ancien, relire son journal et vérifier par quel chemin il avait verdi. Second cas le même jour : T-415 « 1 tick » venait du rebond de réveil d'un véhicule endormi, pas de la conduite (précision d'ADR-168) — un seuil de mouvement ne dit pas ce qui a bougé.

[2026-12-11] | `adr187` rouge au hasard (local et CI) sans changement des contacts | La place d'une structure de GameTest change avec le nombre d'essais ; elle est tombée à cheval sur deux sections, où le sol a deux colliders et un contact de côté dont le rang suit l'ordre d'arrivée des tronçons | Un essai qui juge un contact avec le monde pose sa scène relativement aux faces de section ; avant de dire « instable », reproduire la géométrie en Rust avec les coordonnées du message d'échec, qui doit donc les dire
[2026-12-11] | Une sonde native a d'abord « montré » que les couplages freinaient l'arbre menant (17 rad au lieu de 30) : c'était la sonde | Angles intégrés depuis les vitesses projetées après le pas, puis lus par `2·atan2(z, w)` replié de 2π alors qu'il saute de 4π | Lire les positions sur les orientations, replier par `rem_euclid(τ)`, et toujours un témoin sans la chose mesurée avant de conclure.
[2026-12-11] | T-415 verdissait sans que la conduite ait répondu | la norme 3D comptait le rebond de réveil du véhicule (1,9 mm) pour une réponse | un verdict « réagit à l'entrée » mesure la seule direction que l'entrée produit, avec un seuil entre le bruit relevé et la réponse relevée, et se voit rouge sous sabotage avant d'être cru ; un essai à latence injectée attend en outre une prédiction stable (`-PessaiAttenteStable`), le ping de connexion pouvant dépasser la coupure à l'appui.
[2026-12-11] | Un couplage résolu dans le solveur, ligne seule après les joints, menait la roue au rapport mais faisait perdre 17 % de vitesse à la menante et calait un ascenseur léger | Gauss-Seidel converge au taux de la corrélation entre lignes (0,94 quand la menée est légère) : le moteur de la menante et le couplage se reprennent la vitesse à chaque passe | Une contrainte qui lie deux joints se résout en bloc avec toutes leurs lignes (égalités exactes, bornes projetées sur le complément de Schur), et un test « la menante fait son chemin » accompagne toujours « la menée suit » (ADR-203 D2)
[2026-12-11] | Un `cargo test` complet lancé pendant la mesure « sensible : oui » d'un autre lot (arrêté à la découverte, la mesure peut être à refaire) | La ligne du verrou n'a été lue qu'au premier build, pas avant chacun ; un essai sensible peut aussi commencer pendant un build long | Relire `lancement-minecraft.txt` avant **chaque** build lourd ; une attente du calme en arrière-plan (`grep -q "sensible a la charge : oui"`) précède tout cargo ou gradle
[2026-12-11] | Un ressort mené contre un couple s'arrêtait à 1,76 rad au lieu de 2, figé ; un réducteur lourd à moteur faible s'endormait | Deux roues sur un bâti fixe sont deux îles de `rapier` : l'une dort, l'autre est tenue contre elle comme contre un corps fixe ; réveillée faiblement, la dormeuse se rendormait avant le solveur | Une contrainte qu'AXION ajoute entre îles réveille ses corps ensemble et leur donne le temps d'immobilité du plus actif ; un écart d'équilibre se vérifie aussi sommeil coupé, pour séparer le solveur du sommeil

[2026-12-11] | Une caisse tombée contre la jointure de deux tuiles du sol recevait un contact de côté, selon l'ordre de pose ; un premier correctif l'écartait du solveur, mais l'événement rapportait encore son impulsion | Rapier teste chaque collider seul : la face commune de deux boîtes du monde est pour lui une vraie face (contact fantôme d'arête interne), et l'impulsion qu'elle reçoit ou non dépend de l'ordre de résolution des paires, donc de pose. Et un point de variété que le solveur n'a pas vu garde l'impulsion d'un sous-pas passé | Un contact avec le monde se juge sur l'union des boîtes posées (`world/solids.rs`, ADR-202), jamais collider par collider ; une impulsion se lit sur les seuls points vus par le solveur (`solver_contacts`). Un test de contact pose sa scène sur les trois axes, dans tous les ordres de pose, et se compare à un témoin sans jointure.

[2026-12-11] | Série « couplage » de CAP-53 : aux paliers 64 et 128 le gouverneur était à `SAFE`, la fenêtre mesurait un monde figé (pas plus court à 64 véhicules qu'à 32) | Le relevé disait le palier le plus haut, pas la part de la fenêtre passée dans chaque palier, et le gouverneur reste dégradé d'un palier de véhicules au suivant | Une mesure de coût relève les ticks par palier du gouverneur, et se double d'une course `mesure.py --budget-sim 0` dès qu'un palier descend

[2026-12-11] | Les buggys d'exemple, copiés comme modèle, ne se montaient pas au clic et leurs roues tournaient à l'envers (constats par lecture ; confirmés le même jour : quatre GameTests rouges puis verts, et le calcul de la rotation de chaque piste) | les essais et les films font monter par l'API et filment des définitions de test, pas les exemples livrés ; un copier-coller (`remorque`, `remorqueuse`) propage le défaut ; le sens d'une roue de révolution lisse ne se voit pas à l'image, et le sens du `spin_angle` n'était écrit nulle part | avant de donner une definition en modèle dans un guide, suivre au code chaque geste du joueur (monter, conduire, voir les roues) ; un exemple livré se vérifie par ces gestes ; une convention de signe s'écrit au CDC avec son exemple ; un film qui doit montrer un sens de rotation peint un repère sur la roue ; un test qui balaie tout le dépôt vaut mieux qu'un test par fichier (`VehiculesDuDepotTest`)

[2026-12-11] | T-329 (cent véhicules) : l'essai de la dégradation, écrit d'après le texte du CDC, est resté rouge sur un véhicule que le gouverneur venait d'endormir et de signaler, réveillé dans le même tick | `step_vehicles` réveille tout véhicule dont le conducteur commande, et le conducteur d'un mod (`drive`) n'est pas un observateur : rayon réduit et plafond réduit ne lui ôtaient rien, le `CLAMPED` repartait à chaque tick ; les essais du gouverneur n'avaient jamais de véhicule qui commande | un essai d'un état forcé par une gestion (sommeil, gel, plafond) joue des véhicules **qui commandent** — la commande est ce qui le défait ; l'état est vérifié dans le tick même où il est annoncé, jamais au suivant

[2026-12-11] | Campagne de prédiction mise en file, puis `cargo test` lancé dans ma copie pendant que mon tour du verrou commençait | La file m'a donné le tour pendant que je finissais le code ; l'attente du calme ne retient pas mon propre tour | on met une campagne en file **une fois le code figé et compilé**, jamais avant ; si le tour tombe en cours de travail, cargo et gradle attendent la fin de ma campagne (la lecture et les docs restent possibles) et la course touchée se rejoue

[2026-12-12] | `adr189_lEchelleSeSauveEtSeRelit` rouge deux fois de suite en CI (tentatives 1 et 2 de 809ddcc5), alors que le commit ne touchait ni l'échelle ni ce fichier | Les GameTests sans `batch` se découpent en tranches de cent ; quatre essais ajoutés (246 → 250) ont déplacé la coupure et réuni dans une même tranche deux essais qui tiennent la même variante globale (`cube_entier#scale=2.0`) : l'un affirme qu'elle disparaît, l'autre la tient. Cause établie par lecture du code et des lots du journal, rejouée seulement en CI | Un essai qui affirme l'état d'un registre du monde (« cette variante n'existe plus », « zéro variante ») prend un `batch` à lui, comme `echelle_plafond` ; ajouter des GameTests peut en faire échouer un autre sans le toucher — un rouge constant sans rapport avec le diff se cherche d'abord dans la composition des lots.
[2026-12-12] | T-416 échouait une course sur huit (122 % du permis, 8,8 cm sur une seule paire d'images) | la durée d'une paire se prenait à `System.nanoTime()` en fin d'image, la pose est datée du début d'image : un rendu long déplace du temps d'une paire à la suivante | un critère qui juge ce qui est dessiné se date sur l'horloge qui date la pose (`frameNanos`), jamais sur celle d'un autre moment de l'image ; garder la colonne des deux dans le fichier d'images, c'est ce qui a permis de le voir (ADR-168, précision du 2026-12-12).
[2026-12-12] | un banc B-13 à 0 et 1 véhicule archivé vide | les joueurs simulés ne suivaient aucune assembly à ces paliers (`assemblies_suivies_moyen` = 0) | lire le nombre d'éléments suivis avant d'archiver une série d'octets, et le dire dans la note de mesure au lieu de laisser un zéro se lire comme une mesure.

## 2026-12-12 | Une exigence « tenue » par les tests d'un type que rien n'appelle

**Ce qui a mal tourné.** R-462 (origine flottante rebasée au-delà de 1 024 blocs) avait son type dans `ax-math`, ses
tests et son seuil ; la physique crée chaque origine à zéro et n'appelle jamais `rebase_to`. Même famille : les sources
`body.*` acceptées par le schéma et jamais produites, les blocs `aero` d'une definition sans roue acceptés et ignorés.

**Règle.** Une exigence se prouve chez son **appelant** : un essai du comportement (loin de l'origine, une source lue,
un bloc déclaré qui agit ou qui est refusé), pas un test du type qui saurait le faire. À l'audit, chercher qui appelle
avant d'écrire « existe ».

## 2026-12-12 | Un GameTest qui mesure un corps « en l'air » sans borner depuis quand il tombe

**Ce qui a mal tourné.** CI rouge sur un commit de documentation : `adr183_UneForceTenueUnTickPousseEtNePersistePas`
(« la force ne persiste pas : 0,13 après 3,0 »), vert au commit précédent. Les cubes tombaient de 12 blocs dès leur
création ; l'essai attendait `hasPhysicalBounds` sans borne avant de pousser. Sur un runner chargé, le cube touchait le
sol entre les deux mesures et le frottement rabattait sa vitesse. Reproduit en ajoutant 14 ticks avant la poussée ;
`cap11_UnModPousseUneAssemblyEtLitSaVitesse` avait la même hypothèse (échec à 20 ticks).

**Règle.** Un essai qui exige un corps en l'air le **replace** juste avant d'agir (`teleport(..., true)`) et **affirme**
qu'il est encore en l'air à la mesure, avec un message qui le dit. Une attente d'un état du moteur a une durée inconnue :
rien de ce qui évolue pendant elle (chute, refroidissement, charge) ne se suppose. Un essai intermittent se prouve en
forçant le retard, puis se rejoue avec le même retard une fois corrigé.

## 2026-12-12 | Des GameTests lancés en priorité basse pendant qu'un jeu tourne

**Ce qui a mal tourné.** Une preuve par retard forcé, lancée avec `--priority=low` pendant une partie de Fortnite :
71 GameTests en échec, presque tous avec des vitesses nulles, là où le passage à priorité normale n'en avait que les 2
attendus. L'essai n'a rien prouvé et a coûté 11 minutes de verrou.

**Règle.** Un GameTest qui mesure une simulation ne se juge pas sur une machine affamée : priorité normale et CPU
disponible, sinon on attend. Que la priorité basse soit la cause des vitesses nulles est **supposé**, pas vérifié.
[2026-12-13] | Le GameTest de la luge (T-636) restait à une poussée nulle : l'entrée du joueur, posée une seule fois par `receiveInput`, était muette au-delà de `net.extrapolation_max_ms` et le siège retombait à une entrée nulle | un client envoie son entrée à chaque tick ; l'essai ne le faisait pas | un GameTest qui conduit par un joueur renvoie l'entrée **à chaque tick** (`onEachTick`), comme le client ; ce n'est pas un défaut du moteur.
[2026-12-13] | Mutations de la tranche 2 d'ADR-204 : une impulsion de propulseur oubliant le `× dt` (60 fois trop forte) et un axe non tourné par la pose du corps survivaient aux essais du natif | ils ne bornaient la vitesse que par en dessous, sur un véhicule jamais tourné | un essai de force borne le résultat des deux côtés (une valeur attendue calculée) et pose le corps hors de l'identité ; une garde de réveil se prouve par « il ne s'endort pas tant que… », pas seulement par « il avance ».
[2026-12-13] | M5 a été prononcé sans l'objet ni l'onglet créatif que CAP-27 promettait « dès M5 » : la capacité était rangée en M10 et la clôture n'a relu que la colonne jalon | à la clôture d'un jalon, chercher aussi dans toute l'ANNEXE A.7 les mentions « dès Mx » et « en Mx » du texte des capacités rangées ailleurs
[2026-12-13] | Dans le film de la luge, vue de dehors, la luge sautait à l'écran (jusqu'à 64 mm d'une image à ses voisines, 113 images) alors que le décor semblait lisse et que la vue du siège et la poursuite F5 du jeu étaient propres (< 1 mm) | la caméra du film suivait `getPosition(partiel)` : l'interpolation de Minecraft entre deux poses prises à l'heure où le tick s'exécute, pas à la frontière qu'imagine `partialTick` (jusqu'à 25 mm d'écart à 10 m/s, sans images) ; corrigée vers `renderPose`, elle sautait encore (58 mm) car l'abonné du film passait avant `ClientNetworkEvents`, qui date l'image : il lisait la pose de l'image précédente | ce qui se pose sur une assembly au client — caméra de film, cadre, suivi — lit `renderPose(partiel)`, jamais `getPosition(partiel)`, et s'abonne à `RenderTickEvent` en `EventPriority.LOWEST` ; un film juge la luge **à l'écran** (pose dessinée moins caméra de l'image), pas seulement les images répétées. Les autres films qui suivent encore `getPosition` : FilmDuVehicule, FilmDuGel, FilmDeLaReliure, FilmDesParametres, EssaiPrediction.
[2026-12-13] | La mutation d'un essai de CAP-111 a fait tomber tout le serveur de GameTests : une étape `thenExecute` en échec n'a pas arrêté la séquence, et la suivante a déréférencé le véhicule jamais posé | `thenExecute` consigne l'échec (`parent.fail`) et laisse la suite s'exécuter | une étape qui lit le résultat d'une précédente le vérifie dans son assertion (`pose[0] != null && ...`) ; la mutation d'un essai se juge au nombre d'essais terminés, pas au code de sortie.
[2026-12-13] | `limits.max_assemblies_per_dimension` n'était vérifié que par la voie neuve (l'objet) ; `/axion spawn` et l'API le dépassaient depuis leur création, sans qu'aucun essai de R-2130 ne les joue | une garde posée sur une voie neuve se cherche sur toutes les voies qui créent la même chose (`grep` des `create(`), derrière un seul point ; l'essai d'un plafond se joue au réglage réel, à une unité près, par les voies publiques — ici dans une dimension que les autres essais n'utilisent pas, remplie et vidée dans le même tick.
[2026-12-13] | Le contrôleur de test d'ADR-204 (tranche 4), qui lit deux sources de joint, a été désactivé pour la session en une seconde (E-1011, 100 à 300 µs par appel pour 50 µs) ; les tests unitaires du lecteur étaient verts | la trame des sources disait ses corps « construits à la première lecture » mais rappelait le fournisseur à chaque lecture, et sa construction se comptait dans l'appel du contrôleur ; aucun essai ne faisait tourner en jeu un contrôleur qui lit | un mécanisme qu'un contrôleur doit utiliser se joue une fois en GameTest **par un contrôleur**, pour voir son coût mesuré (`coût mesuré du contrôleur` au journal) ; une promesse de mémoïsation se teste en comptant les constructions. Même lot : le bras « poussé par un joueur » posé de plain-pied reposait sur la dalle — une scène qui doit laisser bouger un corps vérifie d'abord qu'il a la place de bouger.
[2026-12-13] | Un joueur simulé debout sur le bras d'ADR-204 ne l'abaissait pas (k·Δθ = 25 N·m pour 577) ; l'hypothèse notée, « le poids va au corps racine », était fausse : le natif portait le poids d'un corps secondaire à 1 % près | la place que le serveur retient d'un joueur porté flottait de 2 cm au-dessus du bras (place jugée sur une pose en retard de 3 ticks, prise pendant que le bras bougeait encore ; le joueur simulé n'a pas de gravité de client pour la reposer), et un proxy reposé sans vitesse ne tombe que de g·dt²/2 = 1,23 cm par tick : au-delà, il ne touche jamais et ne pèse rien (2 cm : 0 ; 1 cm : 60 % ; au contact : 100 %, au natif) | relever avant de supposer : une ligne par tick (support, place, boîte du proxy, pose du corps) a donné la cause au premier passage ; un état qui se repose à chaque tick sans vitesse « tient » par un seuil de chute, et un écart de quelques centimètres le coupe net ; un support reconnu avec une tolérance se pose sur son corps pour la physique (`ServerCarry.settle`), **à la pose où le proxy sera posé** (sur la pose en retard du joueur, la force arrivait trop tard et faisait osciller) ; et le proxy a **la forme sur laquelle l'entité se tient** (sa boîte) : une capsule au-dessus d'une boîte posée sur un plan penché flotte de 0,3·(sin θ + cos θ − 1), et ne pèse plus dès 0,04 rad.
[2026-12-13] | Après correctif, le bras d'essai oscille sous le joueur simulé (0 à −0,38 rad, ~1,5 s) sans se poser ; trois tentatives sans cause établie | pistes écartées par mesure : basculement du socle (inclinaison < 10⁻⁴), retard de la place (corrigé) ; au natif, retard du régulateur jusqu'à 2 ticks, pose du proxy en retard, vitesse moyenne du dernier tick donnée au proxy, place liée au bras, socle dynamique sur pilier — le banc se pose à chaque fois ; le relevé en jeu montre le proxy qui décolle à la remontée (vitesse du tick écoulé plus grande que celle du bras qui freine) | ne pas reprendre ces pistes ; la suivante : reproduire au natif avec la definition compilée de `test/bras_tenu` en véhicule (le chemin d'ABI réel), ou relever chaque sous-pas en jeu ; un banc natif qui « converge » n'innocente un mécanisme que s'il reproduit d'abord le symptôme.
[2026-12-13] | Le bras d'essai oscillait sous le joueur (0 à −0,38 rad) ; un agent précédent avait écarté sept pistes en trois tentatives sur un banc natif qui se posait à chaque fois | ce banc avait la charnière au milieu du cube, la definition l'a au bas : le dessus tourne loin de l'axe, et le proxy, qui ne tourne pas, recevait la vitesse de ses pieds au lieu de celle du coin où sa boîte s'appuie — il frappait le bras qui descendait et le quittait quand il remontait, un amortissement négatif (≈ 480·ω N) plus fort que le régulateur | bâtir le banc natif sur la géométrie exacte du contenu avant d'innocenter une piste ; relever l'impulsion de contact par tick contre m·g·dt dit d'emblée si un proxy pèse trop ou pas assez ; un corps sans rotation reposé chaque tick sur un corps qui tourne prend la vitesse du point de contact, jamais celle de son centre.
[2026-12-13] | `python tools/ci/local_ci.py` sans argument, lancé après avoir rendu le verrou Minecraft, allait jouer `runGameTestServer` et les trois bancs de rendu hors verrou (arrêté à temps, au lint) | ses jobs `test-gametest` et `test-render` lancent le jeu, et le script ne lit pas le verrou | hors verrou, nommer les jobs sans jeu (`lint-rust lint-no-fiction api-compat compiler-version deps build-and-test docs-site platform-hote`) ; `test-gametest` et `test-render` ne se lancent que verrou pris.
[2026-12-13] | La grille D7 prévue pour l'engin sans roue disait « aucun texte nouveau » et « rename.thrusters » ; en la passant, les jauges de la luge étaient des textes français en dur et un propulseur renommé perdait son réglage de poussée | un « oui » prévu avant le code n'est pas une preuve ; et un renommage ne portait que la clé sauvegardée qui était le nom seul, pas celle qui le contient (`thruster.<nom>.max_thrust`) | fermer une grille en écrivant pour chaque axe l'essai qui le prouve ; à tout nouveau nom renommable, chercher aussi les clés sauvegardées composées avec lui.
[2026-12-13] | Dans un banc de mutation mêlant Rust et Java, le premier mutant Java après un mutant natif restait deux minutes sans rendre, comme bloqué | la restauration d'un crate change sa date, et Gradle recompile le natif avant les essais Java | placer les mutants natifs à la fin du banc, et lire les processus `cargo`/`rustc` avant de conclure à un blocage.
[2026-12-13] | Une definition d'essai nommait un socket « attelage » sur un asset qui n'a pas ce node : les essais Java passaient, trois GameTests de registre échouaient au lancement | T-284 valide le schéma, pas les noms de nodes contre l'asset : seul le jeu le fait (E-7001, étape 4) | à l'écriture d'un contenu, lire les noms de nodes de son asset (chunk JSON du .glb) ; un socket porte le nom d'un node.
[2026-12-13] | Un GameTest vert en CI échouait en local : le couple du ressort dépassait de 10,6 % le poids du joueur | sa référence « au repos » se prenait à la première image où le bras passait à moins de 0,03 rad de l'horizontale, encore en mouvement (+0,0088 rad, 0,016 rad/s), pour une marge de 0,0075 rad | une référence de mesure ne se prend qu'une fois l'état posé, sur une fenêtre, avec un seuil plus serré que la marge du verdict.
[2026-12-13] | Un essai de prédiction d'une force de contrôleur rougissait à p90 0,2 m/s | le contrôleur d'essai changeait de signe d'un coup selon la position : au moindre écart, client et serveur basculaient à un tick d'écart, et 640 N valent 0,2 m/s par tick | le stimulus d'un essai de prédiction est continu en l'état qu'il lit ; le sabotage prouve ensuite qu'il distingue encore.
[2026-12-13] | Une découpe de fichier par `index` du premier motif a supprimé un essai voisin entier | le motif existait dans deux essais | ancrer toute réécriture dans la fonction visée (la borner d'abord), compter les occurrences, et relire le diff avant de compiler.
[2026-12-13] | Le second tournage du film donnait une charnière à 0,000 rad et j'avais « corrigé » la position du bras | le monde du premier tournage était gardé : son bras restait là et le nouveau s'imbriquait dedans, la correction n'a donc jamais été essayée | tout lancement filmé ou essayé repart d'un monde effacé par sa tâche Gradle (`doFirst`) ; avant de corriger la géométrie, compter les entités du monde sauvegardé.
[2026-12-13] | L'overlay `forces` n'a jamais tracé la poussée d'un propulseur chez un client, et la grille D7 disait le diagnostic tenu « au banc de rendu » | le dessin lisait `netState()`, rempli au serveur seul ; le banc exigeait « au moins une flèche », que le couple d'un contrôleur fournissait | un essai d'affichage compte chaque sorte de chose qu'il dit montrer, dans une scène où elle est seule à pouvoir la produire ; au client, lire l'état dessiné (`renderPose`), jamais l'état du serveur.
[2026-12-13] | Le banc shaderpack rougissait deux fois sur R-1490 après l'ajout d'une scène qui passait en vanilla et en natif | l'engin ajouté, libre et long de 3 m, naissait dans le cube de référence et le poussait | une assembly ajoutée à un banc se place d'après les bornes de son modèle, hors de ce que les contrôles suivants relisent ; et un banc à plusieurs variantes ne se dit vert que toutes jouées.
[2026-12-13] | Une compilation lancée à 18:53 pendant la mesure « sensible : oui » d'une autre session | la commande lisait le verrou puis compilait dans la même ligne, sans condition sur ce qu'elle venait de lire | un build lourd s'enchaîne **sous condition** du verrou (`grep -q … && exit`, ou attente en arrière-plan), jamais à côté de sa lecture — faute refaite à 19:25 le même jour (passe cargo lancée par-dessus une capture d'EriniumRoleplay) : afficher le verrou n'est pas le lire ; la commande lourde commence par `if (Select-String 'sensible a la charge : oui' $verrou) { exit 3 }`
[2026-12-13] | ADR-207 supposait un rebasage « sans réveiller » ; `RigidBody::set_position` de `rapier` réveille tout corps qui touche un collider déplacé, et un corps fixe déplacé ses partenaires de joint | un déplacement fait par l'utilisateur passe par `handle_user_changes_*` | translater un monde entier passe par le correctif P6 (`PhysicsWorld::axion_translate`) ; avant de promettre « sans effet » d'une opération `rapier`, lire ce que ses drapeaux de changement déclenchent
[2026-12-13] | Deux jumelles, l'une rebasée, divergeaient de 4 à 6 mm : le rebasage semblait fautif | l'origine d'essai (512, 64, −768) mettait les coordonnées locales à 770 blocs, où l'arrondi d'un `f32` cumulé sur 160 sous-pas fait des millimètres en vol libre ; l'écart de la scène à contacts, lui, venait peut-être aussi des deux états de `rapier` trouvés ensuite (entrée suivante), non remesuré | un essai de jumelles rebasées pose l'origine près des corps (comme la règle) et ne compare au millimètre que du vol libre ; un écart se vérifie d'abord sur un corps seul sans contact avant d'accuser le mécanisme
[2026-12-13] | `Set-Content -Encoding utf8` de Windows PowerShell 5.1 a ajouté un BOM en tête de `world.rs` | l'encodage `utf8` de PowerShell 5.1 écrit l'en-tête | éditer les sources par les outils d'édition ou Python ; après une écriture PowerShell, lire les trois premiers octets
[2026-12-13] | Après le correctif P6, un empilement perdait son palier FM-22 et un véhicule qui se posait restait éveillé et s'enfonçait de 1,4 mm, même pour un rebasage d'un bloc | `rapier` garde d'un pas à l'autre deux états au monde que la translation laissait : l'ancrage gelé d'une paire de contacts recyclée (côté fixe) et la pose du pas précédent du test de sommeil | avant de translater un état de `rapier`, chercher `world space`, `frozen` et `prev` dans ses champs ; isoler un écart en essai par un témoin à la même position sans l'opération (ici le même empilement posé à 2 048 blocs, vert) puis par l'opération réduite à presque rien (un bloc), et relever l'état sous-pas par sous-pas : le sommeil du jumeau a donné la cause en une passe
[2026-12-13] | La tranche 1 d'ADR-207 a rougi la CI sur `cargo fmt --check` : après des essais et un banc de mutation longs, le format n'a pas été rejoué avant le commit | dernière étape avant tout commit de Rust, quelques secondes : `cargo fmt --all -- --check` puis `cargo clippy --workspace --all-targets --all-features -- -D warnings` (le job `lint-rust`), et le brief d'un sous-agent qui commite le dit
[2026-12-15] | L'essai de l'horloge de redstone échouait avec les GameTests des grappes, et j'ai d'abord imputé l'échec au natif (un défaut réel, mais sans lien : le compteur de naissances) | l'ordre des lots est celui d'une table de hachage ; le gouverneur atteint SAFE en fin de passage, où les assemblies naissent figées ; mes lots ajoutés entre sa chute et l'horloge la jouaient en SAFE | avant d'imputer un échec hors périmètre au lot, rejouer la base (copie détachée du dernier commit, retirée ensuite) et comparer les instants des changements de palier ; un nom de lot est une position, à relire au journal (`Running test batch`) après tout ajout ; une série de dizaines d'échecs « l'assembly est simulée » avec un arrêt du fil de 30 ms au journal vient de la machine (Defender, moniteurs), pas du code : rejouer
[2026-12-15] | Le plafond de corps actifs endormait le corps le plus récent d'une grappe neuve | `next_birth` était par monde, donc devenu par grappe : un corps né dans une grappe neuve avait un rang petit et passait pour le plus ancien (R-613) | tout compteur qui ordonne des corps entre mondes se partage dès que le monde se divise (ici `BirthClock`, un par dimension) ; l'essai natif qui le prouve crée d'abord trois corps dans la première grappe, puis un quatrième dans l'autre, à distances égales et sans contact entre boîtes
[2026-12-15] | Deux mutations de la tranche 2 d'ADR-207 survivaient (joint d'attache non retraduit ; compteur de naissances du monde ouvert par `world_or_create`) | l'essai de la migration tombait par hasard sur un rang de joint valide dans le monde d'arrivée, et le chemin muté n'était jamais pris (`apply_dimension_env` ouvre déjà le premier monde) | faire diverger les rangs de départ et d'arrivée dans l'essai, et vérifier par la mutation que le chemin testé est celui qu'on mute ; une boîte de 2 m posée à 2 m d'une autre la touche par l'arête et la réveille : espacer les corps d'un essai de sommeil
[2026-12-16] | La campagne `prediction.py` échouait « T-415 absent du rapport », même à l'origine | le `server.properties` du serveur d'essai était revenu aux défauts du jeu (port 25565, mode en ligne) ; le relais de latence joint 25599 (« Connection refused »). Les anciennes campagnes comptaient sur un fichier réglé à la main, jamais écrit par le script | un script de campagne pose lui-même ce qu'il exige du serveur (`regler_serveur`) ; devant « absent du rapport », lire d'abord le rapport (la ligne d'échec) puis le journal du relais, avant de soupçonner la tranche en cours
[2026-12-16] | La preuve prévue pour la tranche 3 d'ADR-207 (jeu à 1 000 000 de blocs, mutation « sans rebasage » qui ferait rejouer à chaque tick) ne pouvait pas exercer le rebasage | un monde naît sur son premier contenu (tranche 1) : à 1 000 000 de blocs l'origine du monde prédit est déjà près du véhicule, et la piste de 176 blocs ne la dépasse jamais ; le tableau de précision supposait une origine restée au centre du monde | avant de planifier une preuve en jeu, vérifier qu'elle franchit le seuil du mécanisme (ici 1 024 blocs de conduite) ; ce qui se prouve en natif s'y prouve, le jeu montre l'absence de régression, et on le dit ; un essai « ne fait rien » (rôle `Client`) doit d'abord placer le monde dans l'état où la mutation ferait quelque chose, sinon la mutation survit
[2026-12-16] | Le GameTest `adr207_unvehiculequirouleverslautrefusionneavantlechoc` a échoué à la CI sur le commit 4c (« le choc : la garée bouge, la lancée à 63.14 blocs ») puis est passé à la relance du seul job, sans aucun changement, alors que les commits 4a et 4b étaient verts | le commit 4c ne touchait ni la physique ni les grappes (réseau, interpolation, prédiction) ; l'essai dépend d'un temps de rattrapage entre deux véhicules sur un serveur de CI chargé | un GameTest rouge sur un commit qui ne touche pas son domaine se relance (`gh run rerun <id> --failed`) avant de chercher dans le diff ; s'il repasse, noter l'aléa ici et ne pas toucher au code ; s'il revient, c'est un vrai défaut de l'essai à durcir (marge de temps), pas du moteur
[2026-12-16] | La passe GameTest du mini PC a donné 88 rouges (« l'assembly est simulée », « le véhicule est simulé ») au second passage, un seul au premier | le gouverneur de simulation (FM-21) descend de NORMAL à SAFE quand le p95 du tick dépasse 3 ms trois fenêtres de suite ; au premier lot de 100 essais en parallèle, sur un mini PC chargé, il descend avant la fin du lot et les assemblies naissent figées | devant un rouge massif de « simulée », chercher « palier » au journal AVANT le premier échec : si la descente date d'avant, ce n'est pas le code ; relancer à machine calme, et laisser la CI GitHub faire foi. Ajouter un essai au lot par défaut redécoupe ses lots de 100 (defaultBatch:1, :2…)
[2026-12-16] | Les campagnes de jeu d'ADR-207 lancées par le lanceur ont échoué sur « Can't find a primary monitor » | le `.cmd` passait par SSH, qui n'a pas de bureau ; seul le serveur dédié, sans fenêtre, avait tourné | tout client Minecraft se lance avec `-Commande "powershell -NoProfile -ExecutionPolicy Bypass -File C:\srv\outils\en-session.ps1 -Fichier <cmd>"` (tâche planifiée « Interactive »)
[2026-12-16] | `serveur_echelle.py` donnait deux faux échecs : les lignes « surcharge appliquée — … » étaient introuvables | le journal du serveur est écrit en cp1252, le script le lisait en UTF-8 avec remplacement | lire un journal Forge en octets, essayer UTF-8 puis cp1252
[2026-12-16] | La comparaison sur une copie de travail (`git worktree`) n'a pas pu se connecter : le serveur écoutait sur 25565 | `server.properties` et `eula.txt` sont ignorés par git, donc absents de la copie ; l'essai sur la base prenait le port par défaut | copier `.runs/server/server.properties` et `eula.txt` dans la copie avant de rejouer une campagne ; retirer la copie ensuite
[2026-12-16] | Une piste de 1 800 blocs : le véhicule du serveur s'arrête à 59 blocs sur une frontière de chunk quand les chunks de la piste ne sont pas forcés ; le véhicule prédit tombe 50 ticks au départ | cause non isolée (hypothèse : le chemin des tuiles de collision, R-640, pour un chunk chargé trop tard) | forcer le chargement des chunks d'une piste longue (`setChunkForced`) ; ne pas juger T-415 et T-416 sur une telle piste ; si le défaut revient en jeu réel, le rejouer par `prediction.py --longue 1800 --sans-chunks-forces`
[2026-12-16] | Le verdict `PASSAGER` est rouge (jusqu'à 4 m/s pour 1,5) et on a cru à une conséquence de la distance | rejoué près de l'origine et sur le commit d'avant ADR-207 : même ordre de grandeur (2,1 et 2,2) ; ADR-178 mesurait 0,95 le 2026-11-18 | avant d'imputer un essai rouge à un chantier, le rejouer sur la base du chantier dans une copie de travail ; ici le défaut est plus ancien
[2026-12-17] | Un véhicule s'arrêtait contre un mur invisible à une frontière de chunk : la tuile « pleine et solide » posée faute de chunk (R-640) restait | sa reconstruction ne reposait que sur `ChunkEvent.Load` ; un chunk chargé puis resté en mémoire sans ticket fait répondre `hasChunk` faux, puis vrai, **sans nouvel événement** | un repli provisoire s'interroge lui-même à chaque tick (`WorldCollisionSource.available`), il n'attend pas un événement ; pour l'instruire, journaliser la pose de la tuile, l'événement et `hasChunk` sur le même thread et lire leur ordre
[2026-12-17] | La borne Java du bloc d'état oubliait les 16 propulseurs que le natif compte (128 octets) depuis ADR-204 | l'essai « miroir » recopiait la formule Java au lieu de reprendre tous les termes de `MAX_STATE_BYTES` | quand un terme s'ajoute à une borne du natif, l'ajouter au miroir Java ET à son essai, terme par terme depuis la source Rust
[2026-12-17] | La CI `lint-rust` rouge après une tranche verte au PC | la passe jouait les tests Rust et Gradle, pas les deux contrôles du job `lint-rust` (format et lints) | toute passe d'avant-commit qui touche du Rust joue d'abord les deux étapes de `lint-rust`, telles que `ci.yml` les écrit
[2026-12-17] | L'essai de fusion avant le choc échouait une fois sur quelques passes | le monde plat fait naître des animaux à la génération des chunks, et pour la physique tout ce qui n'est pas un joueur est un mur de masse infinie : un cheval touché de biais fait pivoter le véhicule | un essai qui fait rouler loin libère la voie devant lui ; et un échec « raté » dit où la trajectoire a dévié et ce qu'il y avait autour, sinon la cause reste hors d'atteinte
[2026-12-17] | Les roues lues 16 octets trop tôt par le Java après le bloc d'état version 9, essais verts | les essais fabriquaient leurs blocs avec la même taille écrite en dur que le décodeur : les deux avaient tort ensemble | un bloc fabriqué par un essai tire ses tailles de la source du natif (`NativeStateLayout`), jamais d'une copie du nombre lu par le code jugé
[2026-12-17] | Un film rejoué montrait des véhicules superposés (poste et arceau en double) | `Tournage.creerLeMonde` (`createFreshLevel`) reprend le dossier d'un monde de même nom : les assemblies figées des essais précédents y restaient, et le film passait quand même son jugement | un film qui pose des assemblies supprime son monde avant de le créer (`FilmDeLAssiette.oublierLeMonde`), et ses images se regardent avant d'être annoncées
[2026-12-17] | Donner une masse finie à un mob sans IA ne le faisait pas bouger : poussé, il restait en place et le véhicule le heurtait à chaque tick | vanilla n'applique jamais le `deltaMovement` d'un mob sans IA (`travel` ne fait rien sans `isEffectiveAi`) : `Entity.push` reste sans effet sur sa position | un essai qui juge une poussée regarde la position, pas la vitesse ; ce qui doit déplacer un mob sans IA le fait par `Entity.move`, au début de son tick pour que sa vitesse se lise
[2026-12-17] | Une masse finie ne suffisait pas : l'animal freinait le véhicule bien plus que son poids | au sol, vanilla retire près de la moitié de la vitesse d'une entité à chaque tick, que l'assembly lui rend à chaque fois | une poussée vers une entité se juge sur plusieurs ticks ; pour qu'elle reste physique, garder son élan côté AXION (`KnockedEntities`)
[2026-12-17] | Deux GameTests de contrôleurs rouges sur une pile de lots : `axion:test/compteur` coupé par E-1011 (20 appels à 70-140 µs pour 50) ; on soupçonnait la machine ou un lot qui ralentit | le contrôleur d'essai, attaché par `unControleurAttacheSeRelitEtPart` à un véhicule sans sa variable, rattrapait à chaque tick l'exception de `vue.variable` faute de `hasVariable` dans l'API ; la levée sortant du code compilé du moteur coûtait 15 µs sur la base, 33 à 87 µs sur la pile (état du JIT), et sur la base des appels sains d'un autre véhicule du même lot remettaient les fautes à zéro | avant d'accuser l'horloge, instrumenter l'appel (durée, présence de la donnée lue, compte du GC, profondeur, sous-durées) sur base ET pile ; une API qui n'offre que l'exception pour sonder une donnée optionnelle est un défaut dans un code budgété ; l'état de session d'un contrôleur (fautes, désactivation) est partagé par tous les véhicules : un essai qui le laisse tourner touche les lots suivants.
[2026-12-17] | Sous machine chargée, des passes de GameTests perdaient 86 à 91 essais (« assemblies jamais simulées ») : le gouverneur de simulation descendait à SAFE en cours de passage | `budgets.sim_ns_per_tick` juge le temps mural du pas ; aucun GameTest n'éprouve ce budget (le gouverneur se prouve au natif sur des durées données) | la tâche `runGameTestServer` règle `axion.budgets.sim_ns_per_tick` à 0 ; un budget en temps réel ne reste actif en GameTest que si un essai l'éprouve lui-même (contrôleurs, débit réseau, journal de persistance).
[2026-12-17] | La flottaison continue d'ADR-213 entretenait le roulis d'une caisse qui flotte : 2°, puis 3° après une première correction, sans jamais décroître | une poussée posée « au milieu de la part immergée » d'une cellule dont la hauteur dépend de l'orientation ne dérive d'aucune énergie ; et la hauteur `Σ qᵢ·|aᵢ·ŷ|` a un pli à plat, où le schéma d'intégration pompe | une force approchée par cellules se dérive d'une énergie (ici `U = −g∫V_immergé dy`, d'où le couple `−∂U/∂h·∇h`) et lisse (`√Σ(qᵢ·aᵢ·ŷ)²`) ; on la juge sur un corps libre, incliné, sur une minute : un amortissement qui ne réduit rien dit « énergie injectée », pas « amortissement trop faible ». Relever la trace une fois par seconde aliase une oscillation de 1 s : relever le maximum par fenêtre.
[2026-12-17] | Une borne de vitesse relevée à 3 400 m/s (ADR-211) laissait les corps à 400 m/s, et la mesure des contacts semblait dire « ça s'arrête » à toutes les vitesses | `rapier` borne toute vitesse linéaire à la fin de chaque sous-pas de son solveur (`normalized_max_linear_velocity`, 400 m/s par défaut), sous R-180 | avant de relever une borne d'AXION, chercher la borne interne de la bibliothèque qui l'applique déjà (`third_party/rapier3d`, `IntegrationParameters`) ; un essai qui pousse au-delà de la nouvelle borne et lit la vitesse rendue le dit en une passe
[2026-12-17] | Des fichiers CRLF de la copie de travail sont passés en LF : `sed -i` de Git Bash et `cargo fmt` les réécrivent en LF | `core.autocrlf=true` ; les deux outils écrivent des fins de ligne Unix | éditer par l'outil d'édition ou un script Python qui garde les fins de ligne ; après `cargo fmt` ou un `sed -i`, contrôler les fins de ligne des fichiers touchés et les rendre CRLF
[2026-12-17] | Un script d'édition `edit.py` du scratchpad a été remplacé par celui d'une autre session pendant qu'on s'en servait | le scratchpad est partagé par tous les agents de la session | ses fichiers temporaires dans un sous-dossier propre à la copie de travail (`scratchpad/<copie>/`), et des noms qui ne peuvent pas se croiser
[2026-12-17] | `mass` restait sans effet sur toute assembly d'un seul corps, carburant compris, essais verts | chaque essai lisait la valeur effective en Java ou la valeur envoyée, jamais le corps ; les essais natifs de la masse avaient tous plusieurs corps | un réglage physique se juge sur le mouvement du corps (vitesse après une impulsion), et se joue à un corps comme à plusieurs
[2026-12-17] | Des assemblies posées ensemble naissaient dans le désordre, jusqu'à 23 ticks d'écart | ce qui attendait son sol repartait en fin de file, qui tournait de quatre en quatre | une file qui reporte un élément lui garde son tour ; un essai d'ordre se juge sur la file, pas sur la pose de repos des corps
[2026-12-17] | `lapiattacheetretire` et `uneFicheNommeSesControleurs` rouges ensemble ("1 + 3 posé + 1 du contrôleur : 4.0", compteur 0 → 0) | le contrôleur d'essai `axion:test/compteur` a dépassé 50 µs vingt fois de suite et s'est désactivé pour la session ; vu aux trois passages où un nouvel essai était dans le lot par défaut, pas sur la base ni une fois cet essai dans son propre lot (corrélation, mécanisme non établi) | chercher `E-1011` au journal avant d'accuser le code ; donner à un nouvel essai son propre lot (`batch = ...`)
[2026-12-17] | Le builder généré ne compilait plus après une clé de schéma `poses { list, variable }`, puis le générateur refusait `poses` | une clé `list` produit une méthode `list` qui masque l'utilitaire `list(Map, String)` du builder ; un pluriel inconnu de `SINGULARS` arrête `gen_definition_builder`, et le singulier naturel (`pose`) aurait heurté le réglage `pose` | une clé de schéma ne s'appelle ni `list` ni comme un utilitaire du builder ; un tableau nouveau reçoit son singulier dans `SINGULARS` (`tools/codegen`), choisi pour ne pas croiser un champ voisin ; régénérer le builder avant la passe Java
[2026-12-17] | Une caisse de 300 kg/m³ pilonnait sans fin dans l'eau (±3,8 cm, 0,30 m/s) ; 450 et 700 se posaient | `rapier` 0.35 tient une force extérieure constante pendant ses `n` sous-pas internes, entre lesquels il déplace le corps : une force qui dépend de la pose (la poussée), jugée au début du pas, retarde et fait entrer `(n−1)/(2n)·(ω·dt)²` d'énergie par pas ; à une itération, rien | Une force qui dépend de la pose et que `rapier` tient sur un pas se juge à la pose moyenne des sous-pas, `dt·(n−1)/(2n)` plus loin, ou passe par une impulsion avant le pas (Euler symplectique, comme les véhicules). Un défaut d'oscillation se rejoue d'abord à une itération de solveur, puis dans un modèle à un degré de liberté du même schéma : s'il redonne les chiffres mesurés, la cause est trouvée.
[2026-12-17] | Deux GameTests rouges à l'ajout d'autres essais : le cheval devant le véhicule lourd (8,1 à 8,8 blocs pour > 9) et `adr183…NEnvoiePlusRien` (2 à 4 états), attribués au lot de la vitesse maximale | le serveur de GameTests gardait le cycle météo : la pluie tombait d'elle-même vers le tick 14 000 (12 000 ticks après le ciel clair que rend un essai d'ADR-176), et les essais lancés après se mouillaient (ADR-176 D5) — moins d'adhérence, un mouillé qui change et part aux joueurs. Ajouter des essais déplaçait les deux dans le batch d'après, sous la pluie ; les essais de pluie, eux, mouillaient les essais de leur batch | le serveur de GameTests coupe le cycle météo et part d'un ciel clair (`MeteoDesGameTests`) ; un essai qui change un état global du monde (météo, heure, règle de jeu) tourne dans son propre batch et le rend en finissant. Un GameTest qui change de valeur en changeant de batch se trace d'abord avec l'état global du monde (pluie, mouillé) avant d'accuser le dernier lot
[2026-12-17] | `unVehiculePiloteChargeDevantLui` (« le véhicule est simulé ») et `adr204_unEnginSansRoueTientSonAltitude` (écart −3,0 m) rouges une fois chacun ; la piste avancée — `WorldTilePlanner` qui ferait attendre sans fin le sol d'un véhicule de l'End, trié en dernier — était fausse : aucune attente de sol au-delà de 37 ticks, urgences au-delà du budget 15 ticks au plus, mesurées en jeu | (1) `lePlafondParDimensionBorneLesTroisVoies`, du même lot, retirait toutes les assemblies de l'End, dont le véhicule d'à côté, retiré avant son premier état (`isRemoved` vrai dès le tick 40, à l'heure du `/axion spawn` du plafond) ; (2) `test/stationnaire`, sain (20 à 37 µs en moyenne), a fauté vingt appels de suite au temps mural d'une machine chargée (157 µs pour 50) et a été coupé pour la session, `E-1011` au journal du serveur (`.runs/gametest/logs`) | un essai ne retire que ce qu'il a posé, jamais « toutes les assemblies de la dimension » ; le serveur de GameTests ne juge pas au temps mural un budget que nul essai n'éprouve (`vehicle.controller_budget_ns`, comme `budgets.sim_ns_per_tick`). Un GameTest instable se trace d'abord : son entité est-elle encore là (`isRemoved`), un `E-1011` ou un repli global au journal du serveur — avant d'accuser le moteur sur une piste plausible
[2026-12-17] | Le glissement latéral d'un deux-roues penché rapporté dix fois trop grand ; le corriger en lisant la courbe du pneu au glissement du contact a fait dériver la béquille, tomber le relèvement et sortir T-323 de ses ±10 % | le pneu de R-1075 est une liaison bornée : sa borne se lit au glissement « d'essai » (la vitesse qu'il aurait à arrêter, suspension du sous-pas comprise), qui n'est pas celui du contact | séparer ce qu'une grandeur mesure (le rapport) de ce qu'elle borne (la physique) ; avant de changer une lecture qui nourrit une force, rejouer la suite avant/après et comparer les valeurs imprimées au dernier chiffre
[2026-12-17] | La moto d'exemple accélérait 1,5 s gaz coupés puis se couchait en virage ; soupçonné : une injection d'énergie du moteur physique | la roue arrière patinait, et l'inertie du moteur ramenée à la roue (inertie × rapport², 14 kg·m²) valait celle de la moto : la roue lancée rendait son élan. Puis, la direction bornée à toute l'adhérence, un coup de gaz la couchait vers l'intérieur | un véhicule d'exemple se calibre avec un journal tous les cinq ticks dans son GameTest (vitesse, inclinaison, consigne, tangage) et des gaz « au clavier » (à fond ou rien), comme un joueur ; vérifier l'inertie ramenée d'un moteur avant de soupçonner le moteur du jeu
[2026-12-17] | Après un rebase, `SchemaOne` ne compilait plus (une accolade de fermeture perdue), alors que les essais Rust passaient | les conflits résolus par un script qui gardait « les deux côtés » d'un bloc coupé au milieu d'un `if` : la fin du bloc d'en face restait dans le hunk écarté | un conflit dont un côté s'arrête au milieu d'un bloc se résout à la main et se compile avant `rebase --continue` ; un commit ainsi cassé se corrige par `--fixup` puis `rebase --autosquash`
[2026-12-17] | Le schéma 17 ajouté, les definitions au schéma 17 étaient refusées (« clé inconnue ») et ses références d'asset ignorées | `SchemaOne.rootOf` est un `switch` dont le défaut est le schéma 1 : une constante `SCHEMA_SEVENTEEN` sans son `case` et son `ROOT_SEVENTEEN` lit tout au schéma 1 | une version de schéma s'ajoute en même temps à `DefinitionRegistry`, `DefinitionChecker.versionOf`, `SchemaOne.ROOT_*` et `rootOf`, `SchemaExport`, `build.gradle`, `PublishedSchemaTest`, l'exemple `buggy.json` et `DefinitionBuilderTest`
[2026-12-17] | Le générateur du `DefinitionBuilder` échouait (« champ obligatoire qui n'est ni un scalaire ») puis le builder ne compilait plus | un objet ou une liste d'objets obligatoire dans un élément de liste n'a pas de forme de paramètre, et une clé nommée `list` donnait une méthode `list` qui masquait l'aide statique du même nom | dans un élément de liste, un champ non scalaire est facultatif au schéma et exigé par le `check` du domaine (refus nommé) ; le générateur qualifie `DefinitionBuilder.list` pour une clé `list`
[2026-12-17] | Un pied posé de marcheur sautait de 0,65 m en un tick (film des marcheurs, au départ et au passage au trot), et trois corrections ont échoué : lâcher l'appui sans reposer le pied (le marcheur sans équilibre perd un appui, dérive de 1,5 m et tombe au bord du vide), garder le pied posé quelle que soit la portée (la patte tire de loin, le corps monte à 5 m), un pas de plus hors du cycle, à 2 % puis 10 % de tension (affaissement à 0,43 m, lacet hors tolérance, trot en arc) | la patte en appui se tend au-delà de sa portée plus souvent que la géométrie de la foulée ne le prévoit ; la cause de cette tension n'est pas trouvée (placement vu de la hanche à la pose, changement d'allure qui allonge un appui en cours, affaissement à trois appuis : non départagés) | mesurer d'abord pourquoi une patte en appui se tend (journal par patte : distance hanche-pied, phase, allure, à chaque sous-pas) avant de toucher à ce qui se passe quand elle s'est tendue ; l'essai rouge est gardé hors du dépôt (`essai-glissement-rouge.rs` du chantier 12)
[2026-12-17] | ADR-207 promettait `s_eff` = 1 « à moins de `near` de tout collider étranger », mais le jugement ne voyait que le monde de sa grappe (320 blocs) et les tuiles posées (48 blocs) : avec `near` = 2 000, deux engins à 500 blocs avaient l'échelle entière ; signalé par un mod, aucun essai ne prenait une bande plus large que la grappe | les essais de l'échelle tenaient tous dans une grappe, avec la bande par défaut (16, 64) ; la promesse portait sur la dimension, le code sur le monde physique | une règle qui dit « tout voisin », « partout » ou « toute la dimension » s'essaie aux bornes de chaque partition qui la découpe (grappes, portée des tuiles, ce que le client connaît) avec un réglage qui les dépasse ; les essais de l'échelle se jouent avec `near` plus grand que la distance de fusion.
[2026-12-17] | Changer de siège dans la même assembly n'appelait aucun écouteur de siège (`AxionEntity.place`, branche « déjà passager ») ; la reliure et l'arrivée avant compilation se taisaient aussi | ADR-174 avait couvert la montée, la descente voulue et l'éjection, pas les transitions entre sièges | quand une API promet de « suivre » un état (qui occupe un siège), énumérer toutes les transitions de cet état dans le code (`occupancy.sit`, `release`, `storeOccupancy`) et vérifier que chacune prévient ; un défaut d'écouteur qui revient aux méthodes existantes rend justes les mods déjà écrits.
[2026-12-17] | Un GameTest jugeait « le chunk d'après n'est pas là » à deux chunks d'un chunk forcé, et le serveur a planté (NPE dans un `thenWaitUntil`) | un chunk forcé (ticket de niveau 31) porte ses voisins au niveau 33, complets, jusqu'à deux chunks de lui ; l'assertion échouait dans un `thenExecute` qui posait le véhicule, et le lambda suivant lisait un tableau resté nul | le premier chunk absent est le troisième ; un `thenWaitUntil` qui lit ce qu'une étape précédente pose vérifie d'abord qu'il n'est pas nul (une exception autre qu'une assertion fait planter tout le serveur de GameTests)
[2026-12-17] | La mesure du vol donnait 130 blocs parcourus à toutes les vitesses | le joueur simulé (`JoueurSimule`) n'a pas de client : rien ne fait son tick de passager, il reste au départ, et le véhicule s'arrête où ses chunks cessent de tourner | une mesure qui met un joueur simulé à bord le replace sur le véhicule à chaque tick (`setPos` puis `ServerChunkCache.move`) ; relire la distance parcourue contre `vitesse × durée` avant de croire une série
[2026-12-17] | `AssemblyListener.removed` n'était pas appelé au déchargement d'un tronçon ni à l'arrêt du serveur | `EntityLeaveLevelEvent` marque la fin du **suivi**, pas le retrait : un tronçon qui se décharge l'émet sans raison de retrait puis retire sans rien émettre, et un monde qui se ferme ne retire rien ; les essais ne jugeaient que la correspondance des raisons | le retrait d'une entité se lit sur son rappel (`setLevelCallback`, `onRemove`) plus la fermeture du monde ; une promesse « dit quand X » se prouve par la voie réelle du jeu (ici `updateChunkStatus`), pas par la table de correspondance

[2026-12-17] | Un pied posé de marcheur sautait de 0,65 m (suite de la leçon d'avant) : trois corrections au lâcher avaient échoué | le lâcher n'était que le symptôme : le placement posait le pied là où l'appui qui suivait sortait de la portée (départ à la phase 0, pied sous la hanche au début de l'appui ; phase du pas gardée au passage au trot ; placement qui suppose la hanche à la vitesse voulue pendant le vol) ; un journal par patte (pose, levée, lâcher : distance, phase, étape, vitesse) l'a montré en un essai | un pied qui lâche se trace à sa pose, pas à son lâcher ; un placement se juge sur toute la foulée qui suit (portée à la pose et à la levée) ; un cycle à phase ne se reprend pas à une phase quelconque : on la choisit pour les pieds tels qu'ils sont. Refaire le placement à chaque sous-pas fait rebondir le corps : seulement quand la cible ne tient plus
[2026-12-17] | Le film refait échouait encore (pied lâché à 0,635 m à l'arrêt depuis le trot) quand T-401 et une variante balayant l'instant de l'arrêt sur tout un cycle étaient verts | le passage au pas se faisait sur la commande, corps encore à 2,3 m/s ; l'essai natif déclarait le trot avant la marche, l'exemple la marche d'abord, et le moment où le changement d'allure trouvait sa phase n'était pas le même | quand le jeu contredit l'essai natif, mettre le journal du natif derrière une variable d'environnement et le lire au jeu (`set VAR=1&&` passe au client lancé par Gradle) plutôt que deviner la différence ; un essai de contenu prend l'ordre de déclaration du contenu d'exemple

[2026-12-17] | T-465 (`unVehiculePiloteChargeDevantLui`) a échoué deux fois de suite après l'ajout du GameTest du canot (ADR-213) | il lisait `TrajectoryRuntime.current().held()` en entier : les colonnes que tient un autre véhicule piloté, dans un autre GameTest du même lot, y entraient | un GameTest qui lit un état global du serveur (colonnes tenues, observateurs, tickets) le filtre sur ce qui est à lui — sa dimension, son assembly —, car les GameTests d'un lot tournent en même temps

[2026-12-17] | La CI GitHub est restée rouge neuf poussées de suite (`test-render`, puis `Documentation`) : les passes locales ne jouaient pas les bancs de rendu (« CI locale verte hors test-render »), et la leçon du 2026-11-18 n'a pas été appliquée | trois causes : depuis `002d47aa`, `OccupantRender` écoute `Pre` en `LOWEST` et le relevé du banc, inscrit par annotation à la même priorité, passait avant lui (échelle lue 1,0 : il ne mesurait plus rien) ; l'overlay `trajectory` (`c2ea574c`) n'était ni compté dans `debugRangesByOverlay` ni dessiné par la scène ; deux types d'`axion-api` sans leur phrase anglaise dans `api_reference.py` | avant toute poussée, une seule commande, sous le verrou du jeu : `python tools/ci/local_ci.py --tout` (sans `--tout`, les bancs de `test-render` ne se jouent pas, et ce n'est pas une CI verte). Un relevé de banc qui doit passer après un gestionnaire d'AXION s'inscrit à l'exécution (`EVENT_BUS.addListener`), jamais par annotation à la même priorité ; qui change la priorité d'un gestionnaire relit les relevés du banc sur le même événement
[2026-12-18] | Le banc natif a fermé le jeu en plein rendu (`NullPointerException`, `AxionEntity.seating`) après l'activation d'un datapack ; une course, vue une fois sur trois passes | `seating()` lisait `held()` deux fois (`held() == null ? null : held().seating()`), or chez le client `held()` lâche ce qu'il tient quand le registre change, et le serveur intégré le change depuis son fil | un accesseur qui se rafraîchit se lit une fois dans une variable locale, jamais « test puis relecture » ; aucun essai ne force cet entrelacement, c'est la relecture du code qui le garde
[2026-12-17] | Ajouter des GameTests a fait échouer trois essais d'échelle (ADR-189) sans rapport | un essai comparait la somme des trois côtés d'une boîte alignée sur les axes, que fait varier un lacet (13 degrés donnaient 0,565 au lieu de 0,5) ; sa position dans la grille suffit à changer le lacet, et son échec, qui ne retire pas son assembly, faisait tomber les deux essais qui comptent les variantes du monde | une taille se juge par une mesure que l'orientation ne change pas ; devant plusieurs échecs groupés, lire d'abord le premier et chercher ce qu'il laisse derrière lui
[2026-12-17] | Le générateur du builder (`gen_definition_builder`) a refusé `water.ballasts[].command`, déclaré obligatoire au schéma ; et la tâche Gradle `codegen`, qui précède les tests, empêchait alors de régénérer le schéma publié par `PublishedSchemaTest` | le builder ne prend en argument que des champs obligatoires scalaires ; un objet obligatoire le casse, et le schéma publié et le builder se tiennent l'un l'autre | un objet exigé se déclare `opt` au schéma et s'exige au jugement de la definition (comme `torque_curve` des moteurs) ; pour sortir de la boucle, corriger d'abord `docs/schema/definition-<N>.json` à la main, régénérer le builder, puis laisser `PublishedSchemaTest -Daxion.schema.update=true` réécrire le schéma.
[2026-12-18] | Le ballon à gaz de l'essai natif restait suspendu à 1,64 bloc de son équilibre, sans bouger (écart maximal égal à l'écart moyen) | `rapier` endort un corps dont la vitesse reste sous son seuil quelques instants : au sommet d'une oscillation lente (période de 12,6 s), il s'endort, et une force posée par `add_force(…, false)` ne réveille pas | une force qui porte un corps loin de tout contact (enveloppe, sustentation) tient son véhicule éveillé tant qu'elle porte sans contact ; devant un essai d'équilibre raté, comparer l'écart maximal et l'écart moyen : égaux, le corps est figé, pas amorti
[2026-12-18] | T-465 (`unVehiculePiloteChargeDevantLui`) rouge à la CI GitHub sur `90f98ea4` puis `f2ed6e19` (`en vol : (8060.31, 61.89, 8008.0), (0, 0, 0)`), vert sur `f8a79788` ; un échelonnage des distances soupçonné | aucune régression du moteur : la même signature, à la décimale, sort de `f8a79788` avec `-XX:ActiveProcessorCount=2` (3 passages sur 4 rouges ; `f2ed6e19` 2 sur 4). Le serveur de GameTests remplace `waitUntilNextTick` et tourne à 100-200 ticks/s (progression écrite tous les 20 ticks, 3 lignes par 100 ms) : la génération du chunk (504, 500) et le chargement de ses entités se font en temps réel, le véhicule y arrive 40 ticks après le lancement, soit 0,2 s ; la garde de R-648 l'arrête (vitesse nulle) ou, chunk là sans ses entités, le monde ne le suit plus, il perd son corps, le planificateur l'oublie et ses tickets expirent. L'ordre des lots (table de hachage) change quand on ajoute un lot : c'est lui qui a fait passer le flottement du vert au rouge | un essai qui juge une avance du chargement sur la vitesse d'un véhicule tourne à 20 ticks/s (`RythmeDeTest`, lot `adr212_sans_sol`) ; devant une CI rouge sur un essai de chargement ou de temps réel, rejouer la base verte avec 2 processeurs avant d'accuser le dernier commit, et lire le message d'échec avant de changer le moteur. Cadencé : 6 passages sur 7 à 2 processeurs, le rouge restant tombé pendant un arrêt de 5 s du serveur (« Can't keep up », machine chargée par d'autres sessions). `-XX:ActiveProcessorCount=2` passe par `set JAVA_TOOL_OPTIONS=...&&` dans la commande du lanceur (cmd), le hook refusant un `$env:` ou un texte `gradlew … runGameTestServer` écrit ailleurs que par le lanceur

[2026-12-18] | Pour habiter la rame, quatre pièges d'asset et de contenu, chacun muet jusqu'au chargement : le GLB ré-exporté refusait ses sept textures (`E-3004`, JPEG), la definition refusait vingt-cinq sièges (`E-3050`, seize au plus), les sorties d'un siège le posaient sur la voie, et un linteau à 1,9 bloc coinçait un joueur de 1,8 | AXION ne lit que le PNG : ré-encoder chaque image (`img.save` en PNG, puis la relier) avant l'export glTF, le format du `.blend` n'y suffit pas ; seize sièges par definition ; les `exit_offsets` d'un siège sont **dans son repère** (`z` positif vers le dossier, `y` depuis le node du siège), non ceux de la voiture ; une porte se perce à deux blocs de haut au moins, une boîte qui touche juste le linteau se coince.
[2026-12-18] | Le film du train habité semblait prouver qu'un joueur ne passait pas de la voiture 2 à la voiture 1 en roulant, alors que le défaut était dans la cible de marche | le corps 0 est le corps racine : son repère est celui de l'assembly, sa voiture est à `(0, 2, −30,25)` dans ce repère, pas à l'origine ; viser un point d'une voiture par `BodyFrame.toWorld(…, corps 0, point de la voiture)` envoie à 30 m. Poser la cible dans le repère de la caisse, tirer le cap dans le repère du corps qui porte le joueur (pas la droite du monde, que la courbe de l'aiguillage traverse), et vérifier les origines des corps avant de croire à un défaut du moteur.
[2026-12-18] | Un GameTest de descente refusée échouait alors que le journal disait « geste refusé par axion » | un `stopRiding()` explicite du test descendait le joueur sans que la condition de sortie le juge (constaté : le refus était journalisé, le joueur descendait quand même) ; seul le sneak d'un joueur qu'on fait tiquer (`setShiftKeyDown`, deux ticks, puis `EXIT_RETRY_TICKS` avant de retenter) passe par `allowsDismount`. Un essai de refus tient le sneak, il n'appelle pas `stopRiding`.
[2026-12-18] | ADR-216 tranche 4 : trois rouges laissés après trois tentatives — un cochon `carry: false` tué, un item à −0,7998 au lieu de −1,0, `adr187` rouge — et une hypothèse du coordinateur (le crochet de surface tue le cochon) qui n'expliquait qu'une part | (1) le cochon mourait d'un seul choc à 20 m/s : le GameTest le posait par `moveTo` puis `move(−1,5)` dans le même tick, et la vitesse de son proxy, `(y − yo) × 20`, lisait une chute d'un bloc en un tick ; (2) le balayage natif rendait un contact à la fraction 0 quand la boîte, enfoncée d'un rien dans un corps qui bouge, glissait le long d'une face penchée de quelques dix-millièmes vers son pas : un pas nul de temps en temps, rattrapé par la marche chez le cochon, pas chez l'item ; (3) `adr202` et `adr187` publiaient la liste globale des écouteurs de chocs et la rendaient telle qu'ils l'avaient lue au départ : partant avant dans le même lot, `adr202` retirait ceux d'`adr187` | un rouge de GameTest se trace avant de se corriger : un journal ciblé par tick (le pas, la phase, la normale ; les chocs reçus d'une entité avec leur vitesse ; les publications d'un registre global avec leur appelant) a établi les trois causes en deux passes, là où trois tentatives sur hypothèse avaient échoué. Un essai qui ajoute à un registre global n'en retire que ce qu'il a ajouté ; une entité posée par un essai a sa position d'avant remise (`setOldPosAndRot`) ; un contact « déjà là » d'un balayage se juge à ce que le pas l'enfonce, pas à son signe
[2026-12-18] | ADR-216 tranche 5 : les trois GameTests des exemples ont demandé cinq passes de sept minutes, chacune révélant une seule erreur de test ou de contenu | (1) `netState().bodies()` ne liste que les corps secondaires (racine exclue) ; (2) un `ServerPlayer` de GameTest vise avec `getYHeadRot`, que `moveTo` ne pose pas : sans `setYHeadRot` le rayon part ailleurs ; (3) un clic n'atteint qu'un node qui porte un collider (le bouton est un node avec sa vue et son collider) ; (4) `drivenBy` suppose un `vehicle` ; un `rigid_object` à siège reçoit `receiveInput` sans être conduit ; (5) l'inertie d'un corps vient de ses colliders : une roue de 1 500 kg au seul moyeu vibre et explose sous quatre nacelles à 3,2 m, huit blocs sur la jante règlent le rapport | avant d'écrire un GameTest de contenu, lire un test voisin qui fait la même chose (`ExemplesGameTests`, `SiegesGameTests`) ; donner à tout corps tournant chargé ses colliders de masse là où sa masse est ; imprimer l'état par tick (`System.out`) dès le premier rouge, pas après trois passes
[2026-12-18] | ADR-216 point ouvert 10 : l'item de T-975 s'arrêtait sur la bande renversée une passe sur deux ou trois ; la piste précédente (le jeu de 10⁻⁴ bloc d'un contact « pénétrant ») n'expliquait pas tout | parry rend, pour une boîte qui longe une face à quelques millionièmes au-dessus, un contact **non pénétrant** à la fraction 0, et, entre deux faces presque confondues en simple précision, des normales penchées de quelques mrad à 7° ; la glissade (`BoxSlide`) répète quatre fois un pas déjà tangent | ne pas croire la normale d'un balayage face contre face : sur un convexe, la lire à la face qui porte le point de contact (`face_normal`, `box_sweep.rs`) ; un essai natif qui balaie une grille de places et de jeux sur la scène relevée en jeu trouve en 10 ms ce que trois GameTests ne voient qu'une fois sur trois

[2026-12-23] | Mes GameTests de la tranche 4 portaient T-500 et T-501, numéros déjà pris par les surfaces portantes (A158) ; le brief disait « numéros au dernier moment » mais le premier choix était fait de mémoire | personne n'avait relu le CDC avant de nommer | prendre les identifiants de test par un script qui liste les `T-nnn` libres du CDC de `origin/master` (`re.findall(r"T-(\d{3,4})")`), au moment d'écrire le premier test, pas à la fin
[2026-12-23] | Les essais natifs de la traction échouaient : la rame endormie ne repartait pas, la rame freinait puis reculait | `set_vehicle_input` n'était envoyé qu'une fois : une rame endormie ou freinée ne repartait pas sur une entrée unique ; un frein tenu à l'arrêt inverse le sens, comme dans une boîte de voiture, et c'est voulu | dans un essai natif de conduite, renvoyer l'entrée à chaque tick, et ne tenir le frein que le temps de l'arrêt

[2026-12-23] | Le film de la rame habitée a levé un « agitée sur place (FM-22) » à l'arrivée en gare, 2 fois sur 4, que quatre films diagnostiqués n'ont pas suffi à attribuer | le détecteur ne regarde que la position monde du corps ; un corps qui avance de 5,5 m dans la fenêtre pour 0,02 m d'écart net, sa vitesse rapier à −3,6 m/s puis −0,0002 pendant que sa position avance de 0,216 m par pas, se comporte comme un corps posé par position qui marche à contre-sens de son support | un événement non déterministe ne se prend pas au film : écrire d'abord le test natif (rame lourde freinant au heurtoir, corps posé par position à contre-sens) et imprimer l'identité du corps (masse, assembly, colliders) dès la première exécution diagnostiquée, pas à la quatrième | piste ouverte, voir tasks/todo.md chantier 11
[2026-12-23] | ADR-218 tranche 5 : les exemples sur rails ont demandé trois passes de dix minutes de GameTests, chacune révélant une erreur de contenu que les tests JUnit laissaient passer | (1) un socket déclaré doit être un node annoté `axion.role = "socket"` du GLB : `ExampleDefinitionsTest` ne regardait que la definition, et `E-7001` n'est sorti qu'au chargement du jeu ; (2) un wagonnet sans moteur posé à plat dans sa gare n'a aucune force qui le sorte quand la gare le lâche : la gare est sur une pente ; (3) la hauteur du wagonnet se compare à la hauteur du rail (l'origine du wagonnet est au rail), pas à 1 bloc de moins | un test de contenu juge ce que le chargeur juge (rôle d'un node, forme du GLB), et on pose un exemple à la main dans la situation où il doit partir avant d'écrire sa preuve ; le message d'un test long dit l'état du bogie, pas seulement « pas encore » | mettre le rapport complet du bogie (`BogieReport`) dans le message de chaque attente d'un GameTest sur rails

[2026-12-23] | ADR-219 tranche 6 : un marcheur couché ne se relevait pas, ou restait penché après s'être relevé, ou « se relevait » en portant encore par ses pieds | trois causes cumulées, vues une à une par des essais courts (flanc, dos, avec et sans `get_up`) : (1) un marcheur tombé portait encore par ses pieds, qui le tenaient presque debout (`carrying` doit valoir `!fallen`) ; (2) la seconde d'immobilité qui déclenche le relèvement se remettait à zéro dès que le corps tournait, et le couple de relèvement le faisait tourner : une fois la seconde acquise elle ne se remet plus à zéro ; (3) relevé, le corps restait penché sur des pieds posés derrière lui : au passage tombé → debout les pieds se rehomment (`resting = false`) ; la règle plus large « resting avec des pieds hors de chez eux » cassait un essai de pont et a été retirée | un état qui garde une durée (immobile depuis) ne doit pas être remis à zéro par l'effet de l'action qu'il déclenche ; quand un solide est sur le dos, le produit vectoriel avec la verticale est nul et l'axe de rotation doit venir d'ailleurs (l'avant du corps) ; jouer chaque position de départ (flanc, dos) avant de dire qu'un relèvement marche
[2026-12-23] | ADR-219 tranche 6 : un bloc d'état natif refusé par Java à la lecture (`WALKER_BYTES` de 44 octets) et un flux de commande à point en `f32` qui aurait dérivé après un rebasage | Java exige des entrées de 8 octets multiples au bloc d'état ; une position de commande est toujours en `f64` monde (le natif la ramène à son repère local par l'origine flottante), jamais en `f32` local | tout nouveau champ d'un bloc d'état se compte en multiples de 8 octets, avec un octet de remplissage nommé ; toute position qui franchit la frontière dans une commande est un `f64` monde
[2026-12-23] | un lancement du lanceur en `&` depuis un script a laissé un powershell orphelin et une ligne de file que personne ne retirait | le `&` détache le lanceur de la tâche de l'outil : à l'arrêt, rien ne le tue ni ne libère sa ligne | lancer un script de lanceur par `run_in_background` de l'outil, jamais par `&`, et vérifier à la fin qu'aucune ligne de file ne porte un pid qui n'existe plus
[2026-12-23] | ADR-219 tranche 7 : un exemple de guide écrit de mémoire (`"source": "steer"`) n'est pas une source — le validateur dit « absente de l'ANNEXE A.4 » : elle se nomme `vehicle.steer` ; et un essai qui enchaînait trois fautes de contrôleur sur un même lanceur n'en voyait qu'une au journal (débit limité, puis désactivation) | les sources du conducteur sont `vehicle.<champ>`, jamais le champ seul ; un lanceur de contrôleurs garde sa santé d'un appel à l'autre | écrire chaque exemple de guide dans un essai qui le fait lire par le validateur ; en essai, un `ControllerRunner` neuf par cas de faute
[2026-12-23] | ADR-219 tranche 8 : un marcheur endormi restait en place sur une plateforme qui partait (0,000 m pour 1,2 m), et la réaction de ses pieds n'atteignait pas un sol endormi | les pieds ne touchent le sol que par des rayons, que Rapier ne relie à rien : ni le sommeil du marcheur ni celui de son sol ne se lèvent par contact, et une impulsion sans réveil sur un corps endormi est sans effet | tout lien qui n'est pas un contact ou un joint se réveille à la main, dans les deux sens ; l'essai se pose sur un sol qui bouge, pas seulement sur un sol fixe
[2026-12-23] | ADR-219 tranche 8 : un essai de charge posait 120 kg puis 400 kg sur un marcheur de 80 kg : affaissement de 0,2 m, remorque qui ne bouge pas | le soutien d'un pied vaut `m_corps/n·(g + k·(repos − hauteur))`, la charge n'y est pas, et la traction d'un pied est bornée par le frottement × la charge portée : ce sont des limites du modèle, pas des défauts | dériver l'assertion de la formule (`m_charge·g/(m_corps·k)`, mesuré 0,098 pour 0,098 attendu) et dire la limite au guide, plutôt que de gonfler les seuils
[2026-12-23] | un script d'édition a échoué sur un texte que `cargo fmt` venait de reformater (les tests de `legs.rs`) | `cargo fmt --all` du lot précédent a réécrit les lignes que le script cherchait | relire le fichier avant chaque édition scriptée qui suit un `cargo fmt`, et ne chaîner que des éditions qui n'ont pas besoin d'un état intermédiaire
[2026-12-23] | ADR-219 tranche 8 : le film des marcheurs, étendu d'une pente, « glissait » de 0,4 m au trot (0,000 m avant) ; cinq films et trois copies de travail (tranches 5, 6, base) pour le chercher dans le moteur | la pente que j'avais posée dans le décor était sur le trajet du quadrupède (x −12 à −8, z ≥ 8) : ses pieds montaient sur la dalle, la hauteur du corps montait à 0,185 m (0,009 avant) | quand un essai qui passait échoue après qu'on a changé le scénario, comparer d'abord le scénario (décor, trajet, durées) avant de bisecter le code : la hauteur max du corps, 20 fois plus haute, le disait dès le premier bilan ; poser un décor ajouté hors du trajet des plans existants
[2026-12-23] | ADR-219 tranche 8 : une pente de marches d'un demi-bloc ne se gravissait pas avec `step_height` 0,5 | une marche égale à `step_height` n'est pas montée (T-1011 : 0,5 s'arrête au pied, 0,6 gravit trois marches) ; la valeur déclarée est un plafond strict | déclarer `step_height` au-dessus de la marche (0,6 pour un demi-bloc), le dire au guide ; un exemple de contenu se joue sur le terrain qu'il annonce avant d'être donné

[2026-12-23] | ADR-219 fin de lot : six GameTests de marcheurs (T-374, T-383, T-990) rouges, « patte 0 : drapeaux 11 » | la tranche 6 a ajouté le drapeau « au repos » (bit 3, A230) et les tranches 6 à 8 n ont lancé que des essais Rust et Java ciblés ; les GameTests, qui assertaient les drapeaux par égalité stricte, n ont tourné qu à la passe de fin de lot | une tranche qui ajoute un bit à un champ de drapeaux relit tout ce qui le compare (`grep` du champ dans `devcontent` et les tests) et rejoue les GameTests de la famille avant de commiter ; un drapeau d état se teste par masque, pas par égalité

[2026-12-23] | CI test-render rouge sur 44938b19 : « overlays de debug : rails 0 » | le banc de rendu (`BancDeRendu.jugerOverlays`) exige au moins une plage de chaque overlay, sauf ceux qu'il écarte à la main ; un overlay ajouté (rails au rang 41, legs au rang 42) sans voie ni patte dans sa scène le met rouge, et le banc ne tourne qu'à la CI | tout nouvel overlay de `DebugOverlays` se range dans `jugerOverlays` dans le même commit : écarté avec son juge nommé, ou jugé dans la scène
[2026-12-23] | Trois fichiers de mon lot (`dm/tracks.rs`, `world/vehicles/tracks.rs`, `commands.rs`) ont été écrasés par d'autres de même nom | je rapatriais de la copie jumelle les fichiers mis en forme par `cargo fmt` vers `/tmp/chen_$(basename)` : trois `tracks.rs` et deux `commands.rs` portent le même nom de base, le dernier copié a gagné et a été recopié sur le mauvais chemin | rapatrier par un nom plat tiré du chemin entier (`recup.sh` : `/` → `_`), et le faire AVANT de modifier de nouveau ces fichiers ; contrôler `git diff --stat` après tout rapatriement ; ne jamais rejouer des éditions par un script `exec` sur de grands fichiers (un rejeu automatique a inséré 144 000 lignes) — refaire à la main les éditions, avec les paires de la transcription
[2026-12-23] | ADR-217 tranche 5 : le GameTest « 1 200 kg au godet enfoncent la pelleteuse » a échoué quatre fois, par quatre causes, et le contrôleur de la tranche 3 trouvait sa machine à 324 N de charge | (1) j'avais lu `stiffness` en mètres (`g / raideur` contre `max_travel`) : le natif pose un échantillon à la **fraction** `g / raideur` de son débattement (`settled`), et 220 s⁻² ne laissait que 1,3 mm d'effet pour 1 200 kg ; (2) un godet à 10 cm du sol, plié de 4° par 1 200 kg sur ses servos, **touche le sol, qui porte la charge à la place des galets** (+1,6 kN seulement aux chenilles, pour 11,8 kN posés) ; (3) l'engin bascule vers sa charge (galet avant +0,38 de débattement, arrière −0,07) et l'origine de l'entité **monte** de 3 cm : sa hauteur ne dit rien ; (4) un test qui laisse rouler 80 ticks trouve l'engin hors de la dalle de 16 blocs | mesurer une charge portée à `track.<nom>.load` (la somme monte du poids posé), pas à la hauteur de l'origine ; lever le bras avant de charger ; choisir la raideur d'un exemple par `g / raideur` en fraction de course (70 s⁻² : 14 %) ; un test qui fait rouler attend une distance (`thenWaitUntil`), non un nombre de ticks ; mettre dans le message d'échec la charge et la compression des galets avant et après, qui ont donné la cause en une passe
[2026-12-23] | La bande du char d'essai « ne défilait pas » au film : trois sondes, 25 min de files d'attente de film | la texture de la bande se répète tous les 13,5 cm ; à 3,7 m/s elle avance de 0,46 période par image à 60 Hz, ce qui s'échantillonne en va-et-vient, et la corrélation d'un profil d'image se verrouille sur la géométrie fixe (dents) ; la sonde (teinte rouge au shader quand l'uniforme est non nul) a montré que le défilement arrivait au dessin dès la première | juger un défilement à basse vitesse (moins d'une demi-période par image) et par la dérive moyenne signée sur 40 images, pas par une corrélation de deux images lointaines ; commencer par une teinte au shader, qui répond en un film si l'uniforme arrive ; ne jamais conclure « statique » d'un seul film à grande vitesse
[2026-12-23] | `PhysicsMaterialsTest` échouait après l'ajout de deux exemples : il compte les definitions livrées (19 → 21) | le décompte est écrit en dur dans un test sans rapport apparent avec R-1790 | à chaque exemple livré : `grep -rn "definitions.size()" java/axion-mod/src/test` avec `natives.gradle`, `ExemplesGameTests` et `ExampleDefinitionsTest` ; les commandes 9 à 16 d'un siège n'ont aucune touche par défaut (seules 1 à 8 sont sur `G H J K Y U B N`), un exemple qui s'en sert le dit
[2026-12-23] | La campagne `prediction.py` lancée par le lanceur a échoué deux fois sur le tombereau chenillé sans que le moteur soit en cause avéré, et un premier lancement est sorti en une seconde (« syntaxe du nom de fichier … incorrecte ») | (1) le lanceur exécute sa commande par `cmd`, pas PowerShell : `$env:VAR='x'; …` n'y est pas une commande ; (2) la prédiction se coupe au-delà de `net.prediction_max_ping` (400 ms) et le premier pas coûte 36 ms : sur un PC partagé, un pic de latence au départ la coupe avant l'appui (T-415 « ne tournait pas à l'appui »), puis le glissement du véhicule posé (0,7 à 1,4 mm par tick dans le monde prédit) rend sa réponse illisible | écrire `set VAR=valeur&& python …` (sans espace avant `&&`) dans un `-Commande` ; un essai de prédiction se juge sur une machine calme et se rejoue deux fois avant de rien conclure ; attendre le repos du véhicule posé avant l'appui
[2026-12-23] | T-465 encore rouge par moments à la CI (`60651a11`, `12455761`), au même point exact, et vert à chaque essai local ; une cause « lue » dans une file de Minecraft (les quarante colonnes du couloir) avait été écrite partout comme établie avant d'être jugée | le témoin manquait : 17 passages verts **avec** la correction ne prouvaient rien, les 11 joués **sans** elle étaient verts aussi. Cause non trouvée ; écartés, avec leur mesure : ADR-212, « suite de la précision du 2026-12-18 » | jouer le témoin (sans la correction, aux mêmes conditions) avant d'écrire une cause ; un rouge qu'on ne reproduit pas se diagnostique là où il a lieu : faire dire à l'essai l'état au moment de l'arrêt, pas au délai dépassé. Le serveur de GameTests écrit sa ligne de progression tous les 20 ticks : les journaux de CI contiennent donc une horloge en ticks
[2026-12-23] | ADR-213 tranche 1 bis, défaut ouvert : une plaque de 3 × 0,1 × 3 m à 50 kg/m³ saute à 1/30 s, à 20 kg/m³ elle diverge ; la « poussée implicite » proposée n'était pas la seule voie | la raideur d'une cellule `ρ·g·V/(2h)` rend `ω·dt` > 1 dès que le tirant passe sous `g·dt²` ; le pas, non le retard des sous-pas, en est la cause | avant de choisir un schéma implicite, poser le problème à un degré de liberté (modèle en Python de la plaque, huit cellules, `n` sous-pas) et essayer les voies sur lui : celle qui garde les bits du domaine résolu l'a emporté (rampe prolongée vers le haut, `κ` = 2). Un couple de forme dérivé « proprement » pour la rampe prolongée (dérivée selon le bas) a fait chavirer la plaque inclinée : à une limite entre deux régimes, garder la formule de l'autre côté pour que la force et le couple restent continus ; un essai natif qui balaie tailles, densités, pas et itérations (120 cas) a fixé `κ`, que ni le modèle ni la théorie ne donnaient net
[2026-12-23] | ADR-213 tranche 6.2 : les essais d'un safran en eau lancée (braquage, puis lecture de la portance au bout de quelques ticks) lisaient une incidence nulle, et deux d'entre eux étaient rouges | dans l'eau, la coque perd son lacet et sa dérive en trois ticks : la traînée de forme redresse l'écoulement, l'incidence que le braquage créait disparaît presque aussitôt ; ce n'est pas un défaut de la loi à incidence | pour juger une surface dans un fluide dense, imposer l'écoulement (une dérive donnée, lue au premier tick) au lieu de laisser le corps évoluer ; ne lire un régime établi que pour ce que le corps fait (virer), avec des seuils bas
[2026-12-23] | ADR-213 tranche 6.3 : un second propulseur de lacet faisait virer le canot et le sous-marin d'exemple, faute d'un moyen d'orienter la poussée | une poussée orientable n'a besoin ni d'un corps, ni d'un joint, ni d'un moteur de joint : un angle lu à chaque sous-pas dans l'entrée du conducteur suffit, sans état ni changement de rapport natif | quand une capacité « se fait avec un second objet », chercher si une fonction pure de l'entrée la donne ; la commande native d'une capacité sans état n'ajoute ni bloc d'état ni `SIM_OUT`, seulement un opcode et un numéro d'ABI
[2026-12-23] | ADR-213 tranche 6, films : les barres de plongée du sous-marin d'exemple, braquées à ±20°, ne changeaient l'assiette que de 1° dans le film, alors que `eau_safran` les jugeait justes | le sous-marin n'allait qu'à 0,8 m/s : `water.damping` 0,4 s⁻¹ est une force linéaire `c·m·v` (2 800 N à 0,8 m/s pour 8 800 kg) qui tient seule l'hélice de 3 500 N ; la portance d'une gouverne croît comme v², donc invisible à cette vitesse | un exemple de véhicule se juge à sa vitesse établie, pas seulement ses essais unitaires ; afficher au film la vitesse et le braquage (`body.linear_speed`, `surface.<n>.deflection`) montre en une image si la gouverne a de quoi porter ; un `damping` d'eau se compte en newtons avant de se choisir
[2026-12-23] | Une rampe de surface (tranche 6.1) lue par `body_immersion` faussait `BodyState.immersion` (0,18 au lieu de 0,5, `adr204_la_part_immergee_suit_la_surface` rouge à la passe complète, pas aux essais ciblés) | la surface tenue à l'épaisseur que le pas résout est un modèle de la poussée, non une mesure ; deux lecteurs (poussée et rapport) partageaient la même fonction | quand un modèle numérique s'ajoute à une grandeur que d'autres lisent, vérifier chaque lecteur de la grandeur : la passe complète du lot, pas les essais du chantier, est ce qui les trouve
[2026-12-23] | ADR-214 tranche 4 : deux essais natifs de rotor rouges au premier lancement (poussée 19 999,8 au lieu de 20 000 ; effet de sol absent près d'un sol posé) | un propulseur de 20 kN soulève le corps de 10 cm en 0,1 s, la densité de l'air change avec cette hauteur ; et un collider posé n'entre dans le pipeline de requêtes qu'après un pas du monde, donc le rayon de l'effet de sol, tiré au pas même de la pose, ne le voit pas | un essai qui compare une poussée à un chiffre exact la mesure sur un seul pas ; un solide posé juste avant une requête (rayon, balayage) demande un pas à vide avant d'être vu
[2026-12-23] | ADR-214 tranche 6 : une clé que le natif retient (la température de l'air chaud d'une enveloppe) n'était écrite nulle part au NBT : la montgolfière repartait froide ; et un `\r\r\n` glissé dans le CDC par un double remplacement de fins de ligne a fait traiter le fichier entier comme binaire par git (diff de 9 000 lignes) | l'état du natif et ce que la sauvegarde écrit se sont écartés sans test qui les relie ; en Python, `s.replace('\n', nl)` sur un texte déjà passé par `replace` double les `\r` | tout état que le natif tient et qu'une reprise doit rendre a son aller-retour NBT testé ; une fois le texte converti en fins de ligne du fichier, ne plus le reconvertir, et vérifier `git ls-files --eol` (`w/-text` signale un `\r` isolé)
[2026-12-23] | ADR-214 tranches 6, 7 et 8 écrites à la suite sans un seul build : la file du lanceur est restée bloquée plusieurs heures par des essais « sensibles » (films) sur les deux machines, et trois tranches non vérifiées se sont empilées dans les mêmes fichiers (`DEFN`, `SIM_OUT`, bloc d'état), au point qu'un commit par tranche n'était plus possible | la règle « builder et tester après chaque implémentation » a cédé devant une attente sans date de fin ; les tranches 6 et 7 touchent les mêmes fichiers (une version de `DEFN` chacune), donc se découpent mal après coup ; un lancement en file prend la jumelle au moment où il part, et ce qu'on édite ensuite n'y est pas | quand la file bloque, ne pas empiler une tranche de plus : relire et commiter ce qui est fait (même non vérifié, en le disant) avant d'ouvrir la suivante, ou la reporter ; relancer l'essai sur l'état courant plutôt que laisser partir un lancement qui a pris une jumelle périmée
[2026-12-23] | ADR-214 tranche 9 : rebaser l'air sur origin/master (rails, marcheurs) a coûté deux heures de conflits : T-515 à T-518, ABI 68, `DEFN` 12, bloc d'état 13, `SIM_OUT` 19, opcode, `R-1783` et les lignes de l'annexe avaient été pris des deux côtés | les numéros de frontière (ABI, `DEFN`, bloc d'état, `SIM_OUT`) et d'essai se prennent « au dernier moment » mais le brief le disait sans dire de relire origin avant CHAQUE commit ; trois tranches empilées sans fetch ont tout pris d'un coup | `git fetch` et relire les numéros libres d'origin avant chaque commit de frontière, pas seulement à la fin ; prendre les `T-` dans une plage haute et libre (T-1012 et suivants) ; fusionner les longues lignes du CDC mot à mot (`git merge-file` sur un mot par ligne, base = la version du commit d'avant) plutôt qu'à la main
[2026-12-23] | Un film lancé par la file du mini PC a échoué à la compilation sur des marqueurs de conflit : `film-air.sh` synchronise la copie au lancement de la file, et le rebase de la copie du PC fixe était en cours | la synchronisation prend l'état courant de l'arbre, quel qu'il soit | ne jamais synchroniser vers une jumelle, ni lancer un film qui le fait, pendant un rebase, une fusion ou une résolution de conflits ; vérifier `git status` propre d'abord
[2026-12-23] | Une mutation de l'autorotation est restée verte alors que son essai existe | l'essai qui la juge est un test unitaire de `ax-vehicle` (`thruster.rs`), et la commande n'avait lancé que `cargo test -p ax-physics --test rotors` : le jugement est le code de sortie de la commande qui contient l'essai | pour chaque mutation, nommer l'essai qui doit la voir et vérifier qu'il figure dans la commande lancée (`grep -rn "fn <nom>"`) ; rejouée avec `-p ax-vehicle`, elle est rouge
[2026-12-23] | Une commande du lanceur chaînée par `;` (`cargo test ... ; .\gradlew ...`) a donné `;` et le deuxième programme en arguments de `cargo test` : échec immédiat | le lanceur passe la commande à `cmd`, où `;` n'enchaîne rien | enchaîner par `&&` (s'arrêter au premier échec) ou `&` (continuer) dans une commande du lanceur ; `-Build` et `-Sensible` s'excluent aussi : une mesure ou un film se lance sans `-Build`
[2026-12-23] | Les vols d'essai d'avions au clavier oscillaient (le pilote bang-bang, commande −1, 0 ou 1, tournait autour de l'assiette), et les essais de largage voyaient un lancer décalé ou une charge sans vitesse | une gouverne puissante n'est pas tenue par une commande à trois valeurs ; un corps qui tombe fausse un écart ou une vitesse mesurés ; un lancer créé quelques ticks après son porteur n'avait pas d'exclusion parce que la demande exigeait les deux corps | piloter un avion d'essai en proportionnel et dire que le moteur n'a ni manette analogique ni trim au clavier ; tester une vitesse ou un écart sur un maillon sans pesanteur ; une demande qui attend un corps part dans le flux qui le crée (prédicat `hasBody`)
[2026-12-23] | Troisième tentative du film de l'avion de 20 t : il décolle, monte à 41 m et perd le contrôle en roulis (75°) après 55 s ; les deux premières avaient un pilote trop mou (jamais plus de 20 m) puis une dérive latérale jusqu'à un pylône du décor | un pilote qui n'a que des touches (−1, 0, 1 en sigma-delta) et une latence client oscille autour de l'assiette d'une gouverne puissante ; le moteur n'a ni manette analogique ni trim au clavier | règle des trois tentatives : consigné dans ADR-214 « Films » et tasks/todo.md, film non refait ; ne pas toucher au moteur pour un film ; un film d'avion rapide demande d'abord une commande analogique, et un décor sans obstacle à moins de 100 m de l'axe de la piste
[2026-12-23] | Un film `-Sensible` est resté une heure en file derrière une mesure sensible d'une autre session (EriPerf), et la copie qu'il synchronise à chaque nouvelle tentative était celle où je rebasais | le lanceur fait attendre un lancement sensible jusqu'à la fin de tous les autres, et `film-air.sh` recopie l'arbre à chaque tour de la boucle de relance | rebaser et corriger dans une copie jetable à part, ne toucher à la copie du film qu'une fois le film fini ; libérer le verrou dès que le film est écrit (encodage hors verrou)
[2026-12-23] | La tête d'un occupant dans un siège penché regardait ailleurs que le joueur, et les noms restaient droits sur un monde à l'envers, alors que tous les essais de l'assiette étaient verts (ADR-209, tranches 1 à 5) | la tête recevait un angle lu dans le repère du monde (le tangage) sur un corps dessiné dans un repère penché ; le roulis de la vue n'était posé que sur la matrice de vue, quand les étiquettes et les particules lisent `Camera.rotation()` ; et ma première correction (ajouter le roulis à cette orientation) supposait qu'elle était déjà au bon lacet : `Camera.setAnglesInternal` ne la refait pas, elle restait le regard du joueur (179,7° d'écart en poursuite, vu au film seulement, jamais par l'essai unitaire qui partait d'une orientation déjà juste) : chaque essai testait un siège droit ou un seul consommateur de la vue | un angle lu dans un repère se pose dans le repère où il s'applique (ramener la direction par l'inverse du repère, comme `headAngles`), et son essai se fait sur un repère penché, jamais sur le seul repère droit ; quand une transformation (le roulis) se pose à un endroit, chercher **tous** les lieux qui lisent le même état (matrice de vue, `Camera.rotation()`, vecteurs de la caméra, écoute) et juger leur accord à chaque image du film ; un essai de transformation part d'un état **périmé** tout autre que le résultat, jamais d'un état déjà presque juste
[2026-12-23] | Le rebase de l'air sur origin (trois commits, 100+ fichiers de conflits) a livré une tête qui ne compilait pas : un script de renumérotation avait retiré tous les `@` des lignes changées (`@param`, `{@code`, `@Experimental`), une résolution à la main avait coupé l'accolade d'un bras de `match`, une autre un `}` de fin de test, et la fusion du CDC avait fait disparaître sept lignes du registre des amendements d'autres chantiers (A200 à A202, A245 à A248) | une substitution de texte appliquée à toute la ligne, sans lire le résultat ; `git add` sans relire `git diff <origin>..HEAD` côté lignes retirées ; la compilation du natif par gradle n'avait pas repris les sources corrigées | après un rebase : (1) `cargo fmt --check` d'abord (il dit les accolades manquantes en quelques secondes), (2) lire les lignes **retirées** de `git diff origin/master..HEAD` fichier par fichier et justifier chacune, (3) chercher les paires retiré/ajouté qui ne diffèrent que par un caractère, (4) ne jamais renuméroter par script sans motif de marquage hors texte (un caractère `\x00`, pas `@`), puis rejouer clippy, les essais Rust, `gradlew build` et les GameTests sur la tête finale
[2026-12-23] | Une mission décrivait des tranches « rien de livré » alors qu'elles étaient sur origin depuis cinq jours | `tasks/todo.md` n'avait pas suivi les commits du chantier, et le brief le recopiait | avant de coder une tranche annoncée absente, `git log --grep` son ADR et sa précision la plus récente ; le commit qui livre une tranche met sa ligne de `todo.md` à jour
[2026-12-23] | Un cochon restait enfoncé de 5,6 cm dans une plateforme arrêtée après une descente ; aucun essai de portage ne le voyait | les essais jugeaient des corps qui roulent ou montent ; le portage du serveur vient après la chute du mob, donc double le mouvement vers le bas du dernier tick | juger un portage dans les deux sens de la verticale, et après l'arrêt, pas seulement en marche
[2026-12-23] | Le verdict COUPLAGE de `prediction.py` lisait le bloc d'état avec un en-tête de 24 puis 16 octets alors qu'il en fait 32 | l'essai recopiait les décalages du bloc en nombres nus, et l'en-tête a grandi deux fois | un essai qui décode un format prend ses décalages d'une constante nommée d'après le lecteur du moteur ; quand l'en-tête grandit, chercher les nombres nus dans `devcontent` aussi
[2026-12-23] | FM-22 amortissait toute une rame à l'arrivée en gare, sous le nom « assembly #0 » | le corps « agité sur place » était le proxy du joueur, reposé par position à chaque pas : un voyageur qui marche à contre-sens de son support, au pas de celui-ci, fait 5,5 blocs de chemin pour 2 cm de net ; un journal qui ne nomme pas le corps fait supposer que c'est la rame | un détecteur de divergence ne juge que ce que le solveur meut : en exclure les proxies ; un diagnostic porte l'identité du corps dès sa première version
[2026-12-23] | Un joueur debout avait les pieds 3 cm sous le sol à 20 blocs de l'origine d'une rame, sans erreur nulle part | la rotation « smallest three » à 10 bits n'a pas de zéro (1024 pas, pair) : l'identité se lisait 6,9e-4 par composante, 1,4 mrad, multipliés par la longueur de l'assembly | un quantificateur signé a un nombre impair de pas pour rendre zéro exactement ; juger une erreur d'angle au bout du plus long bras, pas en degrés ; mesurer par la corde, le cosinus en flottants arrondit plus que l'erreur
[2026-12-23] | Le film faisait ouvrir les portes par une variable et non par un clic, ce qui cachait qu'un passager assis ne peut rien cliquer de sa propre assembly | les GameTests appellent `interact` directement, alors que le jeu exclut de sa visée l'entité chevauchée (`canRiderInteract`) | un geste du joueur se prouve par sa touche, chez un vrai client (`KeyMapping.click`) ; un GameTest ne prouve que la moitié serveur
[2026-12-23] | Des ticks de 2 à 13 s pendant les films de la rame, cherchés dans la physique pendant deux tranches | le disque D: du PC fixe se bloque environ 8 s sous l'écriture soutenue des images (47 Mo/s), et la machine virtuelle s'arrête avec lui | devant un gel de toute la machine virtuelle, lire `-Xlog:gc,safepoint` avant le code, puis rejouer la charge d'écriture seule, sans le jeu ; écrire les images d'un film sur C:
[2026-12-23] | Le film annonçait « un clic sur le bouton rouge » et aucun bouton ne se voyait, alors que le clic agissait | le node du bouton portait le rôle `collider`, jamais dessiné (R-910), et son collider était d'abord noyé dans celui de la paroi | un bouton se fait d'un node visible et d'un collider qui dépasse de la paroi ; avant d'annoncer un film, chercher à l'image ce que la légende nomme
[2026-12-23] | T-1043 rouge trois fois sur une hypothèse (section du monde non relue) qui n'avait pas été vérifiée | deux causes empilées : le wagonnet posé à plat (essieu soulevé de 0,12 pour un boudin de 1/16), puis un défaut du moteur, un rapport de deux efforts qui n'étaient que du bruit de solveur ; l'attente ne disait que « pas encore trouvé la voie » | une attente de GameTest dit l'état complet de ce qu'elle attend ; un essai rouge deux fois se rejoue au natif avec ses valeurs imprimées ; un rapport d'efforts porte un plancher
[2026-12-23] | `portage.py --quai` et `--bande`, livrés sans avoir été joués, échouaient sur « definition inconnue » | le client chargeait les exemples, pas le serveur dédié : `axion.content.examples` se pose par processus | un essai à deux processus qui pose un exemple demande `axion.content.examples` au client **et** au serveur ; un essai jamais joué se livre comme non éprouvé
[2026-12-23] | T-478 rouge à la CI après un changement de codec réseau, accusé d'abord d'un écart entre les deux chemins de rendu | le banc comparait deux images d'une scène qui se tassait encore : une image fixe dix ticks ne prouve pas une scène immobile, et un fil plus fin laisse voir ce que l'ancien arrondissait | avant de comparer deux rendus, prouver que la scène est la même (poses comparées, corps endormis) et le mettre au verdict ; un lot qui touche le fil ou la pose rejoue les bancs de rendu
[2026-12-23] | T-415 sur le tombereau chenillé échouait deux fois sans qu'on sache pourquoi : le verdict parlait de glissement au repos | deux causes empilées que seul le verdict lu mot à mot et la trajectoire des deux mondes ont séparées : (1) la campagne classait un engin sans roue ni propulseur comme « propulseur » et le jugeait sur un niveau de propulseur que le chenillé n'a jamais ; (2) la dérive était la même dans le monde prédit et dans celui du serveur (0,69 mm par tick des deux côtés) : ce n'était pas la prédiction, c'était la chenille, sans résistance au roulement sur un sol qui n'en déclare pas | avant de chercher une divergence de prédiction, comparer les deux mondes sur la même trajectoire : s'ils dérivent ensemble, le défaut est au serveur et se reproduit sans client dans un GameTest ; et lire ce que le test juge avant de chercher pourquoi il échoue
[2026-12-23] | Une mesure de dérive d'un engin au repos donnait 0,000 mm par tick : l'engin dormait | un véhicule sans commande qui bouge s'endort (`vehicle_asleep`), donc un test de dérive d'un engin « garé » mesure du sommeil ; et un corps qui glisse à quelques cm par seconde s'endort aussi sous le seuil de Rapier | tenir l'engin éveillé par ce qui l'éveille en jeu (conducteur assis, commande tenue, ou un couple de 1 mN·m aux barbotins en essai natif) et vérifier qu'une mutation de la correction fait échouer l'essai : le premier essai natif écrit (impulsion de 2 cm/s) passait avec le plancher à 0, il ne prouvait rien
[2026-12-23] | Quatre tombereaux posés à des places différentes donnaient des résultats incomparables (deux emballés à 3,6 m/s, deux au repos) | places et voies différentes d'un même GameTest ajoutent des variables (bord de dalle, voisinage) que la commande testée ne contrôle pas ; l'emballement du frein est le changement de sens frein/gaz de la boîte automatique en marche arrière (ADR-159 D6), celui de l'embrayage n'a pas été reproduit | pour comparer des commandes, une même scène en voies parallèles et symétriques, et noter un résultat non reproduit comme tel plutôt que de l'expliquer
[2026-12-23] | Une correction juste (plancher de roulement des chenilles) a fait paraître un autre défaut intermittent (bond de 2 m du monde prédit au départ, T-416 : 1 passe sur 6) ; deux sondes temporaires ont d'abord échoué à la compilation et la campagne a rendu « NATIVE_UNAVAILABLE » puis « T-415 absent du rapport » | `cargo` en échec laisse un JAR « marqué partial », et le script de campagne ne dit que « écran de déconnexion » ; une table de six passes dit ce qu'une passe seule cache | compiler une sonde (`cargo check -p ...` par le lanceur) avant de lancer une campagne de 15 minutes ; garder chaque passe dans un tableau (plancher, mesure, bond) avant de conclure qu'une correction cause ou non un défaut ; ne pas attribuer un défaut intermittent à la dernière modification sur trois passes
[2026-12-23] | Le bond du monde prédit au départ a résisté à trois tentatives (forces de chenille, plancher de roulement, trajectoires) ; la cause était le chunk du véhicule, pas encore arrivé chez le client, donc une section pleine (R-640) | on cherchait dans la pièce qui venait de changer, et « le sol des deux mondes est le même » avait été écrit sans être mesuré ; l'essai se jouait près du point d'apparition, où le chunk est presque toujours là | devant un défaut intermittent au départ, tracer d'abord ce qui ARRIVE et dans quel ordre (entité, chunk, tuiles) ; rendre la course perdante à chaque fois (`--loin 4096`) avant de chercher ; toute attente que le serveur observe avant de créer un corps a besoin de son équivalent au client
[2026-12-23] | `rename.legs` et `rename.gaits` étaient donnés pour un chantier d'ABI, et le guide disait « le monde sauvegardé garde l'état des pattes » | en lisant `PersistedState` et `AssemblyTags` : aucune clé NBT ne porte les pattes, `restore_vehicle` n'est appelé que par le monde prédit (`SET_ASSEMBLY_STATE`), un marcheur relu repart donc au repos ; le test T-382 prouvait le bloc d'état, pas la sauvegarde | avant de dire qu'un état « se sauvegarde », lire le chemin d'écriture NBT jusqu'à la clé, et le rejouer (écrire, relire, comparer) ; un test du bloc d'état natif ne dit rien du monde sauvegardé
[2026-12-23] | `AssemblyStateView` lisait les chenilles et le marcheur 16 octets trop tôt dès qu'un joint existait | `JOINT_BYTES` valait 8 : le natif écrit 24 octets par joint depuis ADR-216 (commit 32878700) et personne n'avait relu la constante Java, que seul le bloc des joints de l'essai de couplage connaissait | une constante de disposition recopiée côté Java se compare au natif par un test (`NativeStateLayout.bytes`, qui lit `state.rs`) ; chaque lecteur d'octets neuf se prouve sur un bloc qui porte tout ce qui le précède (joint, roue, chenille)
[2026-12-23] | Un seuil de déclenchement tiré de `rest_heights` (« la hanche est plus haute que sa hauteur de repos de 10 cm ») cassa neuf essais de marche au plat | `rest_heights` est la longueur de repos du ressort de soutien (`g + k·(repos − hauteur) = 0` met la hanche à `repos + g/k`), pas la hauteur où se tient la hanche : au plat, elle est 10 à 24 cm au-dessus (relevé sur le quadrupède d'exemple), et le dernier recours (le pied repris sous la hanche) y joue aussi, même sans marche | pour reconnaître « le corps est monté sur une marche », comparer le **sol** où le pied se poserait au pied (`(point − pied)·haut > 0,1 m`), non la hauteur de la hanche ; mesurer d'abord ce qui se passe au plat (une trace par patte et par tick) avant de choisir le seuil
[2026-12-23] | Le pas de secours d'un pied hors de portée (premier essai) laissait le quadrupède à deux pieds d'appui et le faisait tomber en arrière | une allure à `duty` 0,75 a toujours un pied en vol : en retirer un second laisse deux pieds ; et un pied qui se pose 0,4 s plus tard, là où la hanche était, est déjà hors de portée | un pied n'est levé que si trois autres portent (tous les autres s'ils sont moins de quatre) ; en attendant il reste tendu, au plus 1,25 fois sa portée, avant l'ancien recours ; et le point du pas se place avec le placement de l'allure (`plan`) pour la durée du vol, non sous la hanche d'à présent
[2026-12-23] | Le verdict MARCHE échouait sur un marcheur dont la commande lit l'entrée du siège (13 corrections sur 150, les mêmes chiffres à deux passes d'écart), alors que le quadrupède passait | les sources se lisent dans l'état répliqué du début du tick (ADR-173 D1) : l'entrée appliquée au pas d'avant et la direction que le natif a posée à ce pas-là ; `predictedFrame` lisait l'entrée du pas même : le marcheur prédit partait un tick avant le serveur (phase 0,208 d'avance à l'appui) et lisait d'un coup un virage que le natif rampe sur six ticks ; aucun essai ne faisait lire à une source prédite l'entrée du conducteur | un verdict qui compare deux mondes doit écrire dès sa première version les premières divergences (tick, valeur de chaque côté) : la ligne `commande divergente` a donné la cause en un seul essai, après trois passes qui ne disaient que « échoué » ; et un essai de prédiction couvre une source qui lit l'entrée, pas seulement la commande propre au contenu
[2026-12-24] | Quatre passes de prédiction du bipède sur un mini PC chargé : T-415 échoué trois fois, dont deux sur une coupure de la prédiction | `net.prediction_max_ping` (400 ms) coupe la prédiction quand la machine cale, et l'appui du banc tombe à un tick fixe (ATTENTE) : la latence mesurée (198 à 216 ms) dépassait les 120 à 140 ms configurés | Avant d'imputer un échec de prédiction à deux processus au moteur, lire la latence d'acquittement du rapport et les lignes « prédiction coupée » du journal client ; sous charge, rejouer au calme. Ne pas conclure sans cause prouvée : l'échec « rien ne bouge pendant vingt ticks après une réouverture » reste ouvert.
[2026-12-24] | T-465 rouge par moments à la CI GitHub pendant une semaine, après trois séries de pistes écartées sur la génération et le pool | cause cherchée du côté du moteur et de la machine, jamais du côté de l'essai : un coup de marteau (impulsion unique de 388 × 25) que la garde de R-648 met à zéro ne repart pas, alors que le guide dit « il repart dès que le chunk est là » pour un pilote qui garde la pédale ; reproduit à la décimale seulement avec la JVM bornée à 2 processeurs partagés (`-XX:ActiveProcessorCount=2`, affinité 2, quatre boucles actives) | un essai qui lance un véhicule vers un terrain neuf se pose en conducteur (pédale tenue chaque tick), pas en impulsion ; une intermittence de CI se reproduit en copiant la pauvreté de la machine (processeurs, fils de génération), pas en la mesurant sur une machine rapide ; pour montrer qu'un retard de chunk est géré, le fabriquer (fils de `Util.backgroundExecutor()` tenus) plutôt que l'attendre ; tenir ces fils gèle aussi la promotion des entités : attendre `areEntitiesLoaded` des chunks du couloir avant, sinon l'essai gèle sans que la garde y soit pour rien
[2026-12-23] | Les clics en roulant, crus réglés par la visée au retard du joueur, sont restés rouges debout comme assis | la correction visait une cause plausible, pas mesurée : assis, l'œil du serveur était un tick derrière la voiture (0,300 bloc) ; debout, c'est l'essai qui visait avec un œil en retard | avant de corriger un écart entre client et serveur, écrire des deux côtés l'œil et le regard dans le repère du véhicule, à chaque retard possible : la cause se lit
[2026-12-23] | Un essai à deux processus échouait par moments sans raison visible : 0 tick porté, voiture immobile au serveur alors que le client la voyait rouler | le monde fait naître le joueur au hasard ; à plus de 176 blocs, le lieu de pose n'est pas un chunk d'apparition, l'assembly se décharge et revient sous une autre entité, et l'essai garde l'ancienne | un essai qui pose une assembly et garde sa référence force ses chunks, et refuse de juger une entité retirée du monde
[2026-12-23] | « Un passager assis ne peut rien cliquer de sa propre assembly », écrit dans l'ADR et porté à Killian comme un fait | lu dans `canRiderInteract` sans lire l'appelant : `ProjectileUtil` n'exclut l'entité chevauchée que si l'œil est hors de sa boîte | une limite de Minecraft s'affirme après l'avoir jouée chez un vrai client, ou se dit supposée
[2026-12-23] | Le saut d'un engin à la montée, dit corrigé sur une passe verte, revenait à 50 ms ; un second correctif posé sur une cause devinée (« pas encore de snapshot ») n'y changeait rien | c'est une course de connexion : 11 passes rouges sur 25, au hasard, et j'avais lu les pas sans proxy sans relever pourquoi le proxy manquait | un défaut de montée ou de connexion se juge sur dix passes, avant et après ; on journalise la condition qui refuse, pas seulement son effet, avant de corriger
[2026-12-24] | Les clics en roulant, prouvés par 4 clics sur 4, manquaient dans une courbe une fois sur trois | la passe verte tenait au bord : le serveur estimait 7 ticks de retard, le bouton n'était atteint que de 5 à 7 | mesurer la marge, pas seulement le verdict : journaliser à chaque retard possible ce que la visée touche dit si le vert est au milieu ou au bord
[2026-12-24] | Le juge d'un essai rendait rouge un dessin juste : l'occupant semblait tourner de 4° à 40° par image dans son siège, alors que l'azimut reçu ne bougeait pas | il lisait la matrice à `RenderLivingEvent.Post`, après le dessin du nom, où AXION a déjà remplacé l'inclinaison par un déplacement | avant de corriger un code sur la foi d'un juge neuf, relever l'entrée à côté du verdict (ici l'azimut reçu) ; une matrice d'occupant se lit juste après `Pre`, par un écouteur inscrit après celui d'AXION
[2026-12-24] | Un lacet monde ne se réplique pas comme un écart à un autre lacet monde : 143° au pôle d'une boucle | deux caps qui passent un pôle à des images différentes, dont l'un par le réseau ; et en vue solidaire la source elle-même les mélange | un angle relatif se tient et s'envoie dans son repère, depuis le client qui le connaît ; vérifier la source avant le fil
[2026-12-24] | Un défaut dit « seulement sans `balance` » existait aussi avec : 0,59 m au pas en virage | l'essai qui l'écartait n'allait que tout droit | avant d'écrire qu'un réglage protège d'un défaut, croiser ce réglage avec les autres commandes (virage, pleins gaz), pas seulement le cas qui l'a montré
[2026-12-24] | Un écart de 0,3 % entre deux mondes, laissé « inexpliqué » une tranche, était une fraction : 19/127 | la valeur était comparée en décimal, à un seuil près | un petit écart constant entre serveur et client se cherche d'abord en multiple du pas de quantification (1/127, 1/255) : c'est une lecture d'un côté quantifiée, de l'autre brute
[2026-12-24] | Le heurtoir (20 m/s²) soulevait l'essieu arrière d'un wagon `gravity` court et le faisait dérailler dès 4 m/s ; on avait écrit « 0,067 bloc » sans savoir d'où | l'effort qui arrête le wagon s'appliquait au rail, 0,35 bloc sous son centre de masse : il bascule le wagon dès que `a·h > g·L/2`, soit 7 contre 5,9 pour un empattement de 1,2 ; mesuré, essieu arrière à 0,005 puis 0,025 puis 0,066 bloc à 1, 2 et 4 m/s, le front à 0 | un effort d'arrêt ou de freinage se pose à la hauteur du centre de masse, jamais au rail ; avant de toucher un seuil de déraillement, relever la hauteur de chaque essieu à chaque pas et calculer le moment
[2026-12-24] | `place()` laissait un wagon posé à plat sur une pente : il retrouvait sa voie à un demi-bloc près puis déraillait, un essieu soulevé de plus que son boudin | la pose ne réinitialisait que la recherche de voie, jamais l'assiette ; l'API n'avait pas à connaître la pente | une pose qui cherche une voie la met d'abord à l'assiette de la voie (nœud au rail, haut au haut de la voie, avant dans son sens), d'un mouvement rigide de tous les corps
[2026-12-24] | Le premier jet de l'essai de l'inverseur (T-1162) tenait l'accélérateur 3 s sur une rame relue en marche arrière et attendait qu'elle reste à l'arrêt | l'inverseur se rebascule quand l'autre pédale est tenue 0,3 s à l'arrêt (`REVERSE_HOLD`) : l'accélérateur tenu 3 s remet la marche avant ; vu en relisant `update_drives` avant de jouer l'essai | un essai de la boîte juge la pression courte (0,2 s) pour l'état tenu et la longue pour son changement ; lire la constante avant d'écrire l'attendu
[2026-12-24] | `EntityTickPhysicsTest` (R-701) rouge après avoir lu `BogieReport.reverse()` dans la sauvegarde de l'entité | ce que `addAdditionalSaveData` atteint est atteint par le tick de l'entité, et tout appel à `dev.axion.physics.*` y est interdit | ce que la sauvegarde lit du natif se retient à la réception du rapport (`setBogieState`), dans un tableau de l'entité, pas en rappelant la physique
[2026-12-24] | Un essai de heurtoir (T-1161) vert pour de mauvaises raisons : le wagon, parti à x = 4, n'atteignait pas le bout à 1 m/s (x au plus 10,7) | la distance au bout n'était pas liée à la vitesse | un essai de bout de voie démarre à `bout − vitesse × 1,5 s` et affirme la place d'arrêt, pas seulement l'absence de déraillement
[2026-12-24] | T-415 de l'hélicoptère rouge à chaque passe, pris pour un défaut de prédiction | le critère projetait sur l'avant une poussée verticale, et l'engin ne quitte pas le sol au premier pas, au serveur non plus | avant de chercher un défaut de prédiction, comparer les deux mondes au même pas (séquence acquittée) : s'ils sont d'accord, c'est le critère ou l'entrée
[2026-12-24] | Un essai à deux processus qui appuie à tick fixe rouge cinq fois sur huit sous charge | l'écran de chargement du terrain rend les touches inactives, et le calage de connexion coupe la prédiction par sa latence | attendre une condition (aucun écran, prédiction tenue, pas de calage), jamais un nombre de ticks ; la prouver par un calage forcé, car sur une machine calme le témoin réussit huit fois sur huit
[2026-12-24] | Une perte de contrôle en vol, dite « manque de manette et de trim », venait surtout du pilote d'essai : cap tenu au palonnier, sans amortissement, avec 2 ticks de retard | la cause avait été retenue sans mesure ; et une manette seule échouait encore à 4 ticks | une instabilité se prouve en croisant commande, retard et boucle, un vol par lot, puis en lâchant les commandes après une impulsion : si l'engin s'amortit seul, c'est le pilote
[2026-12-24] | Un vol « FINI, roulis 25° » était tombé de 60 m à 1,5 m et avait touché le sol en virage | le bilan ne disait que l'altitude maximale et l'arrêt | un bilan de vol dit aussi l'altitude minimale en vol, la vitesse verticale à la pose, et se lit tick par tick une fois avant d'annoncer un vol réussi
[2026-12-24] | Dix avions d'essai dans un seul lot de GameTests : quatre secoués au sol, dont deux vols de mesure faussés | le serveur avait jusqu'à 518 ticks de retard ; joués un par un, aucun des quinze ne bouge | un essai qui mesure une dynamique a son lot à lui (`batch` propre) ; un résultat obtenu à dix se rejoue seul avant de conclure
[2026-12-25] | Un film s'est coupé à 97 m/s, « avion arrêté », et trois vols se sont figés | l'outil lisait la vitesse d'une pose figée (0 après 250 ms sans état du serveur), et chaque passage a été rejoué sur une hypothèse au lieu d'une mesure | au premier gel d'un client, relever d'abord le serveur (durée du tick, chunk actif pour les entités, retrait) ; un pilote d'essai ignore la vitesse d'une pose `FROZEN`
[2026-12-25] | `target` d'une copie de travail : 11,0 Go, dont 6,6 Go de `.pdb` (un par exécutable de test, 154 pour 223 exécutables) et 2,3 Go d'incrémental ; celui du clone principal en portait 21,9 | le profil `dev` ne dit pas `debug`, donc symboles complets pour tout le graphe | avant de chercher un cache, mesurer ce qui pèse (`tools/maintenance/mesure-build-rust.ps1`) ; `debug = "line-tables-only"` ramène le `target` à 4,35 Go et le build à froid de 188 à 156 s, tests inchangés (ADR-224)
[2026-12-25] | `lancer-minecraft.ps1 -Build -Sensible` est refusé (code 64) | `-Sensible` n'existe que pour le verrou « jeu » | une mesure de temps de build passe par `-Sensible` sans `-Build` : le lanceur attend la fin des builds en cours et n'en laisse plus démarrer, donc **une mesure = un appel**, jamais une série de dix sous un seul verrou (elle a bloqué les passes natives des autres lots) ; réduire la série à ce qui répond à la question, relâcher entre deux
[2026-12-25] | Une variante `cargo --config 'profile.dev.package."*".debug=0'` a échoué en 0,1 s sous PowerShell 5.1 (« invalid unquoted key ») | PowerShell 5.1 retire les guillemets internes d'un argument natif, et ne met pas de guillemets autour d'un argument qui en contient déjà quand il a des espaces | `\"` pour le guillemet interne, un chemin court 8.3 plutôt qu'un chemin à espaces ; valider l'analyse de l'argument avec `cargo ... metadata --no-deps` avant de prendre un verrou sensible
[2026-12-25] | Le lanceur passe ses commandes au mini PC par `powershell -EncodedCommand <base64>` : le dossier d'un build n'apparaît dans aucune ligne de commande lisible | une détection de « build en cours » par recherche du chemin dans les processus ne voit alors que `rustc` | décoder le base64 (UTF-16 LE) des parents avant de chercher le chemin, et ne jamais compter que sur les processus : l'ancienneté du `target` protège aussi (`menage-target.ps1`, essai dédié)
[2026-12-25] | `git worktree add` lancé par `ssh minipc` écrit un `.git` en `C:/...` que git du PC fixe ne lit pas sur `M:` (« gitfile does not point to a valid repository ») | le fichier `.git` d'une copie garde le chemin vu par la machine qui l'a créée | créée depuis le mini PC, une copie se commite par `ssh minipc` (`git -c user.name=... commit`) ; créée depuis le PC fixe sur `M:`, elle porte un chemin UNC que le mini PC ne lit pas : choisir un côté et s'y tenir
[2026-12-25] | La CI de `fcb773e9` (lot commandes) a rougi sur `adr204_lereglagedelapousseenevautquepoursaluge` : le test compte les sources `thruster.` d'une luge (attendu 8, reçu 10) | le lot a ajouté `thruster.<n>.collective` à chaque propulseur ; il n'a joué que 18 GameTests ciblés et le test qui compte les sources n'en faisait pas partie | un lot qui ajoute ou retire une source, une commande ou une clé doit chercher en clair les tests qui comptent cet ensemble (`grep` du préfixe, du nombre attendu) et les rejouer avant de rendre ; corrigé en `3d46ee40`, égalité gardée exacte
[2026-12-25] | Un engin chenillé chargé avançait seul ; la correction évidente (porter la rampe selon la normale du sol) cassait la montée d'une marche, et sa variante sans la division par le cosinus passait T-344 mais ne montait plus un bloc entier | un ressort sur un rayon incliné agit selon la normale de la surface et vaut sa charge divisée par le cosinus ; oublier l'un ou l'autre, c'est inventer ou perdre de la force ; et l'essai de franchissement ne jugeait qu'une hauteur | avant de changer une loi de contact, relever toute la plage (hauteurs, escaliers, charges devant et derrière) sous l'ancienne loi, puis comparer chaque variante case à case dans une seule passe, la loi choisie par une variable d'essai ; l'essai vert à un seul seuil ne dit pas que rien n'est perdu
[2026-12-25] | Un seuil de téléportation en blocs fixes téléportait pour un tick à 40 m/s | un décalage dans le temps fait un écart proportionnel à la vitesse | un seuil d'écart entre deux mondes s'écrit en durée dès qu'il doit absorber un décalage de cadence, avec le réglage en blocs pour plancher
[2026-12-25] | Un avion rapide disparaissait de son client, et la mesure de vol du 2026-12-17 disait que tout allait bien | le harnais replaçait lui-même le joueur sur le véhicule à chaque tick : il faisait le travail du moteur là où le moteur ne le faisait pas | un harnais ne fait que ce que ferait le client réel ; quand il doit simuler un maillon, vérifier au code de Minecraft que ce maillon fait bien cela, et mesurer l'écart au lieu de le corriger
[2026-12-25] | Dans un chunk complet, une entité n'a pas forcément son tick, et dans un chunk pas complet elle n'est plus suivie du tout | trois états distincts (suivie et qui tourne, suivie sans tourner, pas suivie), confondus sous « chargé » | tout code qui déplace une entité hors de son tick dit ce qu'il fait dans chacun des trois ; `isPositionEntityTicking` pour le premier, `getChunkNow` et `areEntitiesLoaded` pour le dernier
[2026-12-25] | Un monde fermé en cours de partie (dimension éphémère) n'était jamais ramassé dès qu'un véhicule y avait roulé ; un monde sans véhicule l'était en 0,3 s | `AssemblyRuntime.ledger` (écouteur de Forge, vivant jusqu'à l'arrêt) gardait les assemblies, que seul `EntityLeaveLevelEvent` retire, et la fermeture d'un monde n'en dit aucun ; `AssemblyIndex` et `CarrySupports` étaient des `WeakHashMap` dont la valeur (l'assembly) tient la clé (son monde) | toute structure indexée par monde ou par entité se vide à `LevelEvent.Unload`, qui est le seul signal d'un monde qui se ferme ; une `WeakHashMap` dont la valeur retient la clé n'est pas faible ; une fuite se prouve par un test qui garde une `WeakReference`, appelle `System.gc()` à chaque tick et dit la chaîne de références (`ChaineDeReferences`), pas par la lecture du code (ADR-226)
[2026-12-25] | Le parcours de références disait « 0 chemin » alors que le monde restait retenu, trois exécutions de suite | il ne part que des statiques des classes qu'on lui donne (la table des classes d'un chargeur est cachée à la réflexion) : il ne voyait ni `FakePlayer$FakePlayerNetHandler.DUMMY_CONNECTION`, ni les `PlayerAdvancements` que `CriteriaTriggers` écoute, deux statiques de Forge et de vanilla qui gardent tout joueur construit, un figurant compris | quand un parcours Java ne voit rien, ne pas élargir sa liste à tâtons : copier le tas (`HotSpotDiagnosticMXBean.dumpHeap`) et lire le chemin exact depuis la racine du ramasse-miettes (`tools/diag/TasDeFuite.java`) ; un test qui construit un `ServerPlayer` ou un `FakePlayer` rend ce que la construction a laissé (`stopListening`, connexion factice)
[2026-12-25] | Un GameTest qui ouvre un monde à la main n'avait ni engin qui roule ni chunks rouverts, et gardait le monde fermé | Forge range les mondes aussi dans `MinecraftServer.worldArray`, que le serveur parcourt à chaque tick et ne refait que par `markWorldsDirty()` : sans l'appel, le monde neuf ne tourne pas (entités figées, `loadingInbox` jamais vidée) et le monde retiré reste dans le tableau | tout ajout ou retrait d'un monde passe par `forgeGetWorldMap()` puis `markWorldsDirty()` ; et un monde rouvert relit sa liste de chunks forcés sans reposer leurs tickets, donc `setChunkForced` n'y fait rien (poser aussi `updateChunkForced`)
[2026-12-25] | Un GameTest de fuite a arrêté tout le serveur d'essai au premier échec | une exception qui n'est pas `GameTestAssertException`, jetée dans une étape de séquence, remonte à la boucle du serveur (« Game test server crashed ») au lieu de faire échouer le seul test ; un `Thread.sleep` dans le tick, lui, creuse un retard que le serveur rattrape à toute vitesse, et les attentes comptées en ticks expirent avant les chargements de chunks, qui eux sont asynchrones | un échec de test se jette en `GameTestAssertException`, une attente se fait par ticks (le tick dure 50 ms), jamais par un sommeil du thread du serveur
[2026-12-25] | `BuildInfoTest` (R-2231) rouge, « commit lu : inconnu », dans une copie de travail créée depuis le PC fixe | le fichier `.git` de la copie pointe vers un chemin UNC (`//192.168.50.12/C$/…`) que le mini PC ne lit pas : ce n'est pas le code | créer la copie de travail depuis le mini PC (`git worktree add` par `ssh minipc`) pour que `.git` porte un chemin `C:\` ; sinon ce test seul est rouge, et les 2 446 autres passent
[2026-12-25] | Un avion à 43 m/s perdait la moitié d'un pas tous les 16 blocs, et la première lecture accusait la cadence réseau | l'écart affiché avait la taille d'un tick, comme un décalage de cadence ; seule la suite des positions **du serveur** montrait le pas court, vitesse intacte après | une correction ou une saccade se cherche d'abord dans les poses du serveur, pas à pas ; un pas court à vitesse inchangée est la signature de la collision continue de Rapier, et un espacement de 16 blocs celle d'une limite de section (ADR-202, sonde : `local/sondes/sonde_ccd_jointures.rs`, non versionnée)
[2026-12-25] | ADR-202 avait retiré les contacts des faces enfouies, et la collision continue les voyait encore | le correctif était posé sur une seule des deux voies par lesquelles Rapier arrête un corps | un défaut du monde (face cachée, matériau, exclusion) se corrige ou se nomme sur **toutes** les voies qui lisent le monde : contacts, balayage continu, rayons, sondes
[2026-12-25] | Un véhicule arrêté avec un passager tressautait chez son conducteur : 24 à 28 mm par tick, noté « non expliqué » neuf jours | un état restauré sans son histoire : la vitesse du proxy se lisait entre une pose prédite et une pose du serveur | quand une correction restaure un état, toute valeur calculée par différence entre deux ticks doit repartir des deux ticks du serveur ; et la dater par son tick, pas par la séquence d'entrée, qui se répète quand le serveur est à court
[2026-12-25] | T-415 et DEPART rouges sur l'eau et pour l'avion, alors que les deux mondes étaient à 0,0000 m au même pas | l'essai supposait un engin posé, une poussée au premier pas et lisait l'appui un rang trop tard | avant de jouer un juge sur une famille neuve d'engins, écrire ce qu'il suppose (immobile, au sol, poussée directe) et comparer d'abord au même pas
[2026-12-25] | `adr188_uneRevisionGardeSesCouplages` et `t1033` rouges par moments, seulement sous charge | l'un comptait sur un joueur d'un autre essai pour garder ses corps éveillés, l'autre sur un nombre fixe de ticks | un GameTest de physique déclare son observateur, et attend une condition avec une limite, jamais une durée
[2026-12-25] | Un essai de `FakePlayer` était vert sans le correctif | `ChunkMap.move` ne fait rien quand la section du joueur n'a pas changé | jouer l'essai sans le correctif **avant** de l'écrire comme preuve, et affirmer la condition qui rend l'appel atteignable
[2026-12-25] | Les deux engins chenillés livrés ne montaient aucune marche, alors que T-344 et T-1195 (jusqu'à 1,1 bloc) étaient verts | l'engin du banc natif n'avait pas les colliders de bande que la recette documentée et les exemples déclarent | un essai de banc prend les mêmes pièces que le contenu livré (colliders, surfaces, charges), et chaque exemple livré joue en jeu la capacité qu'il illustre
[2026-12-25] | `adr213_unContactAvecLEauEstDitAuxEcouteurs` rouge dès qu'un essai neuf a changé la composition des lots | cinq essais republiaient en finissant la liste d'écouteurs lue à leur départ et effaçaient celui du voisin ; corrigé le 18/12 pour les seuls chocs | un essai qui ajoute à une liste globale ne retire que le sien, de la liste du moment (`EcouteursDeTest.sans`) ; un défaut de ce genre se corrige pour toutes les listes d'un coup
[2026-12-25] | La recette attribuait `PASSAGER` rouge aux limites de section ; ce défaut corrigé, le verdict n'a pas bougé (1,95 m/s) | la cause avait été déduite d'une ressemblance (un pas à 82 %) et de la place du véhicule, sans relever ce que le balayage touchait ; c'était le proxy du passager | une cause se dit établie quand on a relevé l'objet fautif lui-même (cible, point, normale), pas quand le chiffre ressemble ; deux essais rouges n'ont pas forcément la même cause
[2026-12-25] | Le jugement d'impact de P8 sautait une boîte que le corps survolait de 0,1 mm : un pas encore bridé à 25 % dans deux cas sur 288 | l'emprise du corps n'était pas élargie de la portée du balayage, alors que le tri d'origine l'est | quand on refait un tri qu'une bibliothèque a déjà fait, reprendre ses marges ou ne pas le refaire
[2026-12-25] | Un GameTest de vol, vert au bit près douze passes de CI de suite, a rougi au premier commit qui touchait la physique | il se rejouait à l'identique, donc il paraissait sûr ; or son pilote battait de ±5° et le posé dépendait de l'instant où le sol arrivait : décalé d'un à quinze blocs, il était déjà rouge 10 fois sur 18 avant ce commit | un essai déterministe n'est pas un essai robuste : avant d'imputer un rouge à un correctif, rejouer l'essai sur la base **et** sur la base décalée (départ, instant) ; un juge en bout d'une boucle de commande se joue de plusieurs départs, et une commande tout ou rien laisse un écart au moins égal à ce que déplace sa plus petite pression
[2026-12-25] | Trois passes de GameTests perdues dans une copie de travail (`axion.mixins.json` introuvable, `build/resources/main` partiel) | un Gradle de compilation et un Gradle de jeu lancés à la fois dans la même copie : le lanceur les autorise, leurs deux `processResources` s'écrasent | un seul Gradle à la fois par copie de travail ; après un tel croisement, supprimer `build/resources/main` avant de relancer
[2026-12-25] | Une entité portée par un véhicule en chute libre sortait de `carried()` au quatrième tick, depuis le correctif « un mob ne reste plus enfoncé dans une plateforme arrêtée » (A260) | ce correctif ôtait le symptôme (l'enfoncement) d'un retard d'un tick du portage, et cet enfoncement était justement ce qui gardait le contact en descente ; les essais ne jugeaient qu'une plateforme à 1 bloc/s | un écart qui vaut « vitesse × un tick » est un ordre de tick à corriger, pas une position à rattraper ; juger un portage à grande vitesse, dans les deux sens et de côté, support relu à chaque tick
[2026-12-25] | `uneEntiteSuitLAssemblyQuiTombe...` rouge (0,196 bloc) après avoir retiré le retard du portage | l'essai comparait l'entité à `carryPoses(0)`, vieille d'un tick pendant le tick du monde : il tenait le retard pour la référence | un essai de place compare à la pose où le corps **est** (`collisionPoses`), pas à celle qu'un historique garde
[2026-12-25] | `t1034_laPlateformeMonteUnCochonEtUneCaisse` rouge une fois sur quelques passes, « sans dégât », juste après un changement du portage | l'entité d'essai gardait son IA : vitesse de marche nulle, mais une promenade au sort la fait sauter ; rien à voir avec le portage | une créature d'essai « immobile » perd ses buts (`goalSelector.removeAllGoals`) ; avant d'imputer ou d'écarter un rouge intermittent, le tracer tick par tick et multiplier l'essai (douze copies dans le même lot), puis forcer la cause sur la base et sur le correctif
[2026-12-25] | `unMobEtUnItemSuiventLeTapisPuisButentContreUnMur` rouge à chaque passe dès qu'on ajoute des classes d'essais | l'emplacement de l'essai dans la grille change les arrondis : le portage posait l'entité par `setPos`, d'une poussière dans le mur ; au-delà de 1e-7, vanilla ignore le bloc | tout déplacement d'une entité par le moteur passe par la collision des blocs (`Entity.collideBoundingBox`), si petit soit-il ; un essai qui change de couleur avec la grille dit un défaut d'arrondi, pas une instabilité
[2026-12-26] | Un cache de compilation (sccache) promettait de gagner sur les copies de travail, mais l'hypothèse écrite le 25/12 (hits seulement sur les dépendances de crates.io, à cause du chemin des copies) ne disait pas l'essentiel | la mesure confirme les hits d'une copie à l'autre pour crates.io, et montre que sccache ne met pas en cache ce qui est incrémental (les 262 compilations des crates du dépôt en `dev`), ni les binaires, scripts de build et proc-macros ; seules les 119 compilations de dépendances de crates.io le sont, et celles-ci se servent d'une copie à l'autre malgré le chemin | avant d'installer un cache de build, relever ce qu'il peut couvrir (`sccache --show-stats`, « Non-cacheable reasons ») : ici −19 % à froid, 0 sur la boucle édition → rebuild, +9 % à cache vide (ADR-224 D5)
[2026-12-26] | Le témoin de T-386 (« 0,818 pour 0,944 ») serait resté rouge après le bon correctif (1,035) | la valeur attendue supposait que le freinage droit prenait tout le cercle, et la moyenne sur 0,3 s mêlait transfert de charge et correction de roulis | avant de corriger vers une cible, vérifier la cible : relever les forces et la charge au pas même, et juger un instant où une seule chose agit
[2026-12-26] | Le défaut noté « inverseur perdu au transfert de dimension » n'était pas au changement de dimension mais entre deux grappes | il avait été lu au code, jamais joué, et le mot « transfert » recouvre deux chemins | un défaut « lu au code, non joué » se reproduit avant d'être nommé ; tout état natif d'une assembly s'ajoute à l'inventaire de `transfer.rs`
[2026-12-26] | Un engin autonome s'arrêtait à 128 blocs ; ADR-212 accusait les tickets, qui n'y étaient pour rien | l'hypothèse avait été écrite sans relever l'état de l'engin arrêté | un essai de mouvement dit dans son message ce qui départage les causes (distance, vitesse, suivi par le monde, colonnes tenues et laissées) : les deux causes se sont lues au premier rouge
[2026-12-26] | T-465 rouge dès l'ajout de deux essais dans son lot | il juge que plus aucune colonne n'est tenue dans l'End, et les nouveaux en tenaient | un essai qui juge un état de tout le serveur ne partage pas son lot : lire ce que jugent les voisins avant d'y ajouter un essai
[2026-12-26] | `adr183_leConducteurSuitSonVehiculeAuLoin` rouge par intermittence (« suivie à l'arrivée : UNLOADED_TO_CHUNK »), imputé trois fois à « l'instabilité sous charge » sans être instruit | un défaut du moteur : Minecraft décharge une entité avec son chunk, et le ticket de chunks d'un joueur arrive de 12 à plus de 40 ticks après une téléportation quand plusieurs joueurs arrivent ensemble, alors que le ticket de téléportation expire à 5 ; l'essai seul passait, ce sont les essais simultanés d'un même lot qui l'exposaient | un rouge « par intermittence » se reproduit en **multipliant** l'essai dans un même lot (douze copies d'une classe d'essais de diagnostic dans un espace `@GameTestHolder` à part, `-PessaiEspaces=<espace>`, avec le gabarit copié dans `data/<espace>/structures/`, et un journal par tick de ce qui doit tenir) avant de l'imputer à la machine ; ici 12 copies rougissaient 4 passes sur 4, toujours la huitième ; tout ce que le moteur attend de Minecraft « dans les N ticks » se tient par un ticket renouvelé, pas par le ticket d'un délai ; un `@GameTestGenerator` d'un espace de diagnostic n'a rien enregistré (0 essai) : des méthodes `@GameTest` écrites, et le `template` sans espace de noms (Forge le préfixe de celui du holder)
[2026-12-26] | un contenu de test déjà présent (`remorque_citerne.json`) écrasé par un fichier engendré du même nom | le nom a été choisi sans regarder le dossier | avant d'engendrer ou d'écrire un fichier neuf, vérifier qu'il n'existe pas ; `git status` doit le dire `??`, jamais `M`
[2026-12-26] | un passage ciblé de GameTests « réussi » n'en avait joué aucun | Forge ne garde que les essais dont le `templateNamespace` est celui demandé, et le build finit vert à zéro essai | lire « All N required tests passed » et comparer N à l'attendu, jamais « BUILD SUCCESSFUL » seul
[2026-12-26] | « une balle ne traverse pas une dalle à 3 400 m/s » lu comme une borne de tout corps ; une caisse sur un coin la traverse dès 1 700 | une seule forme mesurée | une mesure de contact dit sa forme et son orientation ; en essayer au moins une allongée, sur un coin, avant d'en faire une limite
[2026-12-26] | un mutant compté tué alors que l'essai était déjà rouge sans lui | la campagne partait d'une base rouge | jouer la base avant les mutants, et rejouer tout mutant tué par un essai corrigé depuis
[2026-12-26] | `EntityTickPhysicsTest` (R-701) rouge après l'escamotage des roues : « physique atteinte depuis l'entité » par `DefinitionChecker` | la sauvegarde de l'entité lisait la commande des roues par le même cache que leur géométrie, dont le calcul relit les références d'asset et donc le vérificateur | ce que la sauvegarde ou `tick()` d'`AxionEntity` lit d'une definition a son propre cache, sans la géométrie compilée ; un cache commun tire tout le graphe d'appels
[2026-12-26] | Trois essais de roue escamotable rouges alors que le noyau était juste : hauteur d'ancrage fausse de 0,2, roue « pas au sol », braquage à 0,38 au lieu de la moitié | le témoin était mal choisi : la pose du corps d'après le pas contre un ancrage d'avant lui (en chute), un premier tick avant la chute sur la suspension, la roue opposée d'un essieu qui braque d'un autre angle | le témoin d'une roue est la même roue, au même instant, dans un monde identique sans l'effet jugé ; jamais une autre grandeur « à peu près égale »
[2026-12-26] | Mutation de l'escamotage : retirer « une course en cours tient le véhicule éveillé » ne faisait rougir aucun essai | chaque essai bougeait assez vite pour que le corps reste éveillé de lui-même | ce qui empêche le sommeil se juge sous le seuil de sommeil des corps : une course de 5 mm/s, pas une course ordinaire
[2026-12-26] | Le verdict TRAIN de `prediction.py --train` rouge à chaque passe : une correction sur 144 écartée de 0,0625, un tick de course exactement | le serveur lisait l'entrée du tick même pour un véhicule endormi, celle du pas d'avant sinon ; le client suit la seconde règle | un écart qui vaut un multiple exact du pas est un décalage d'horloge, pas une imprécision : ne pas élargir le seuil, chercher qui lit un tick trop tôt, et d'abord l'état endormi, que `netState()` rafraîchit à part
[2026-12-26] | Un client de `prediction.py` lancé par `ssh` meurt (« Can't find a primary monitor »), et une boucle `while read` qui contient un `ssh` s'arrête après la 1re famille | un client de jeu n'a pas d'écran en session ssh ; `ssh` lit l'entrée standard de la boucle | toute la campagne passe par `C:\srv\outils\en-session.ps1` (tâche planifiée interactive) ; `ssh … < /dev/null` dans une boucle
[2026-12-26] | `prediction.py --reglage 150:60` rouge 0/2 à chaque passe | 2 × 150 + 60 = 426 ms dépasse `net.prediction_max_ping` (400) : le client n'est « jamais prêt », par construction | choisir un réglage dont 2L + gigue reste sous 400 (≤ `120:40`) avant de chercher un défaut
[2026-12-26] | `--luge --forces` rouge 3 passes sur 4, et pareil sur `950a47e3` (avant le chantier 13) ; GEL rouge 1 sur 4 puis 3/3 vert au rejeu | défauts intermittents plus anciens que le lot (FORCES bimodal : p90 0,0006 ou 0,17 à 0,27 m/s pour 0,05 admis) | rejouer un essai rouge sur la base avant de l'imputer au lot ; ne pas élargir le seuil, instruire à part
[2026-12-26] | T-415 de la citerne rouge 3 passes sur 14 : prédiction coupée entre les ticks 40 et 60 « à latence de 401 ms » | le ping mesuré dépasse brièvement 400 ms (pic de ~+100 ms sur 296 ms) ; cause racine non prouvée, le CPU était le même aux passes rouges et vertes | journaliser la cause de coupure (ping mesuré, tick serveur) dans le rapport de l'essai plutôt que « prédiction coupée »
[2026-12-26] | Une ligne de file du lanceur sans pid (jeu refusé) n'est jamais relancée : la file a bloqué tout le monde jusqu'à péremption (30 min) | le lanceur ne relance que ce qui porte un pid | une session dont le jeu est refusé boucle elle-même ; en recette sur machine disputée, compter ~3 fois la durée de jeu
[2026-12-27] | Le serveur d'un essai tombe sous le chien de garde (« a single server tick took 60.00 seconds ») pendant la génération d'un couloir de chunks | `ServerChunkCache.getChunkFuture(…, true)` appelé sur le fil du serveur bloque (`managedBlock`) jusqu'au résultat : 48 demandes à la suite font un tick d'une minute | demander des chunks au serveur par billets (`addRegionTicket` puis `getChunkNow`, retirer le billet) sans jamais attendre un `getChunkFuture` sur son fil ; le billet retiré, le chunk se sauvegarde à son déchargement et le vol le retrouve généré
[2026-12-27] | `-Build -Sensible` refusé (code 64), et `$env:JAVA_HOME=…` dans un `-Commande` ne fait rien (code 255 sans sortie) | le lanceur refuse un build sensible (une mesure passe sans `-Build`), et la commande du mini PC est passée à `cmd /c` | `set JAVA_HOME=C:\…&& gradlew.bat …` (pas d'espace avant `&&`), jamais de syntaxe PowerShell dans `-Commande` ; un jeu, un banc JMH ou un film passe sans `-Build`, avec `-Sensible`
[2026-12-27] | `prediction.py --vitesse` rouge à toute vitesse au-dessus de 100 m/s, sept passes sur sept à 350 m/s, avec le terrain neuf, généré ou gardé chargé, et à 20 ms comme à 100 ms par sens | le client n'a pas le chunk où se trouve l'engin (journal du client : « prédiction coupée : le client n'a pas encore le chunk où se trouve le véhicule »), alors que le serveur le tient chargé sur 640 blocs ; ce qui retient les chunks entre eux n'est pas instruit | ne pas élargir le verdict ni le raccourcir : l'essai est rouge parce que le jeu l'est ; mesurer des deux côtés (colonnes chargées chez le client, terrain chargé devant l'engin chez le serveur) avant de nommer une cause, et séparer la génération (`--terrain-genere`), le maintien en mémoire (`--terrain-charge`) et la latence
[2026-12-27] | Un film de largage où le porteur et le réservoir, côte à côte par deux sockets décalés, basculent et montent de 10 m au lieu de voler droit | la poussée et le poids, appliqués hors de la verticale du centre de masse de l'ensemble, font un couple que la sustentation en bout de socle aggrave | pour une scène sans pilote, mettre les sockets sur la même verticale (le réservoir pendu dessous), les tuyères au niveau du centre de masse, et lire un journal de positions à la seconde avant de regarder des images
[2026-12-27] | JMH `SampleTime` donne « 100 ns » à tous les centiles | l'horloge de Windows a une résolution de 100 ns : sous 1 µs par appel, seul `AverageTime` informe | ne citer que `AverageTime` pour un coût de quelques centaines de ns, et dire l'erreur à 99,9 %
[2026-12-27] | CAP-107, trois tentatives sur la prédiction coupée à grande vitesse, encore rouge à la fin | un seul symptôme (« pas le chunk ») cachait des causes empilées : envoi, promotion du chunk pour les entités, file des demandes, puis l'horloge du serveur ; chacune ne se voyait qu'une fois la précédente levée. Piste écartée : prendre les entrées au début du tick du serveur, sans effet | relever dès la première passe, tick par tick, l'état du chunk (complet, prêt à envoyer, promu), les ticks de l'entité, la file des entrées et le retard de l'horloge, avant tout correctif
[2026-12-27] | GameTests ciblés verts avec 0 test joué | Forge filtre par l'espace du gabarit, pas par la classe | lire « All N required tests passed » avec N attendu, jamais le seul code de sortie
[2026-12-27] | Une campagne de trois passes finie en une minute, sans vol | `docs/guides/CONFIGURATION.md` modifié à la main alors qu'il est engendré par `ax-model` : le test de conformité arrête le build de l'essai | changer une description d'option dans `crates/ax-model/src/config/defaults.rs`, puis `cargo run -p ax-model --bin gen_config_docs`
[2026-12-27] | T-415 de la citerne rouge 3 passes sur 14, « latence de 401 ms » pour un plafond de 400, sur un lien à 250 ms | la latence se mesurait de l'entrée appliquée : une rafale d'entrées attend dans la file du siège, et une file vide réacquitte la même entrée, qui vieillit | une mesure qui coupe une fonction ne compte que ce que son seuil nomme ; relever chaque échantillon avec la profondeur de file avant de soupçonner la machine, et vérifier que la campagne d'après contient bien la situation d'avant (sur le PC fixe, plus rapide, la rafale n'arrivait pas : 16 verts n'y prouvaient rien)
[2026-12-27] | `--luge --forces` bimodal, rouge 3 fois sur 4, pris pour un défaut de la prédiction | le contrôleur d'essai dépassait 50 µs parce que `VehicleView.body()` relisait tout le document à chaque lecture ; `E-1011` le coupait d'un côté ou des deux, et le client ne le disait pas | un résultat à deux régimes se cherche d'abord dans ce qui s'éteint pour la session (`grep E-1011` dans les journaux des deux côtés) ; ce qu'un budget mesure ne doit pas contenir le travail du moteur
[2026-12-27] | Le verdict GEL rouge une passe sur quatre, « 2 corrections rejouées » pour une admise | le juge lisait le compteur de rejeux après la réouverture, où deux corrections arrivées au même tick en comptent chacune un | un juge qui compte des événements « pendant » une phase relève le compteur au dernier tick de la phase, jamais au premier de la suivante ; un juge d'essai s'essaie lui-même sans jeu (`RejeuxDuGelTest`)
[2026-12-27] | L'horloge du serveur prenait 300 ms de retard au départ d'un engin rapide, mis d'abord sur une rafale de demandes de chunks | Minecraft fixe après chaque tick `delayedTasksMaxNextTickTime = max(maintenant + 50, prochain tick)` et vide sa file de chunks jusque-là : file jamais vide, tick = travail + 50 ms, avec ou sans rafale (couloir coupé : même retard) | éteindre la cause supposée avant de la corriger ; un retard qui grandit du travail de chaque tick se cherche dans ce qui suit le tick, pas dedans
[2026-12-27] | Des colonnes « prêtes » loin devant l'engin, et l'engin arrêté devant une rangée proche | une colonne sortait de la file d'attente dès que son chunk était là, alors qu'il fallait aussi ses voisins pour y faire tourner une entité | une file bornée compte ce qui n'a pas encore servi, jusqu'au dernier état dont on a besoin
[2026-12-27] | Un vol perdu, `NoClassDefFoundError` au serveur | une source `main` modifiée pendant l'essai : le client à deux processus recompile les classes sous le serveur qui tourne | ne toucher à aucune source Java pendant une campagne ; documenter ou lire seulement
[2026-12-27] | Des vols à 350 m/s verts puis rouges sans changement de code | une passe isolée ne dit rien près de la limite de la machine : variantes départagées à tort sur un vol | au moins trois passes par variante avant d'en retenir ou d'en écarter une, et dire le compte de toutes les passes jouées
[2026-12-28] | Un engin sans pilote bloqué à 14,8 blocs, attribué d'abord à ses propres demandes de chunks (une colonne par tick, horloge, niveau du ticket) | la génération est commune à la dimension : les tickets 29 et 32 des engins conduits, même arrêtés, faisaient générer leurs voisins devant ses colonnes (63 essais sur 63 bloqués quoi qu'on change chez lui, 36 sur 36 débloqués en touchant aux autres) | un ticket plus bas que 33 se paie en voisins par tous ; avant d'en donner un, mesurer un engin qui n'en a pas, à côté ; et un blocage se cherche aussi chez ceux qui partagent la ressource
[2026-12-28] | Un défaut vu en GameTests et absent à 20 ticks par seconde | le serveur de GameTests ne dort pas entre ses ticks : 120 ticks y durent 1 à 2,5 s, la génération n'a pas le temps de suivre | un essai qui dépend de la génération se joue aux deux cadences (`RythmeDeTest`), et se dit pour celle où il a été mesuré
[2026-12-28] | T-487 rouge par moments, d'abord pris pour une régression du correctif en cours | il relevait « le premier chunk absent » dès que le chunk du départ était là, alors qu'un voisin du même ticket arrivait encore | un essai qui relève un bord de terrain attend tout ce que ses propres tickets chargent ; un rouge voisin se rejoue plusieurs fois sur la base avant d'être imputé
[2026-12-28] | T-415 du sous-marin rouge 4 passes sur 10, « pas 15 contre pas 18 au serveur », pris pour un défaut de prédiction | le juge prenait pour place du serveur avant l'appui le dernier état reçu, vieux de 5 à 11 pas, et l'eau balance l'engin de 4 mm par tick ; le vert, lui, venait de la phase du balancement | un juge qui compare deux mondes prend les deux références au même pas (séquence), jamais « le dernier reçu » ; et un seuil de mouvement ne juge rien sur un engin qui bouge déjà : juger la commande et l'écart au même pas, puis saboter (une entrée un pas trop tard) pour voir le juge rougir
[2026-12-28] | Le même correctif a rougi l'hélicoptère 2 fois sur 2 | un engin endormi ne reçoit aucune correction : le pas d'avant l'appui n'y est jamais acquitté | un changement de juge se rejoue sur une famille de chaque état de départ (endormi, posé éveillé, en mouvement), pas seulement sur celle qui rougissait
[2026-12-28] | T-1278 vert quatre fois sur quatre en passage ciblé, rouge à la CI, et sa cause attribuée à tort à la lenteur de la génération | la valeur rouge, 43,6934928894043, était la même au dernier chiffre partout, vitesse non nulle et rapport `null` à la fin : un engin perdu, pas un engin qui attend ; ces indices étaient dans le premier rouge et n'ont pas été suivis | un rouge identique au dernier chiffre d'une machine à l'autre n'est pas une course contre le temps ; avant de conclure, tracer tick par tick l'essai lui-même, et expliquer **toutes** les valeurs du message d'échec
[2026-12-28] | Un arrêt du moteur (R-649) annulé par un mod qui redit sa vitesse | l'arrêt et la demande s'écrivaient dans la même case, la garde après le pas, le mod avant le suivant : le dernier gagnait | une décision du moteur et une demande d'API ne partagent pas une case ; la priorité s'écrit, elle ne dépend pas de l'ordre des appels
[2026-12-28] | Un correctif jugé sur des essais ciblés, faux en suite complète | l'espace d'essais ciblé n'a ni la charge ni l'ordre de la suite, et cachait une course | un essai neuf qui dépend de la génération se joue aussi une fois dans la suite complète, ou à 2 et 4 processeurs, avant de rendre le commit
[2026-12-28] | T-1278 encore rouge une fois dans une suite complète après le correctif, 98,3 blocs pour 100 | le serveur de GameTests ne dort pas entre deux ticks : un nombre de ticks n'y est pas une durée, et la génération des chunks, elle, avance en temps réel | un essai qui attend un travail d'un autre fil (génération, disque) en un nombre fixe de ticks se joue à 20 ticks par seconde (`RythmeDeTest` dans le `@BeforeBatch` et l'`@AfterBatch` de son lot), et se rejoue sur l'ancien code pour vérifier qu'il y reste rouge ; ne pas baisser son seuil
[2026-12-28] | `Assembly.distanceScale()` restait à 4 après le retrait de la dernière échelle propre, dans une dimension sans échelle (rapporté par un projet utilisateur, lecture de code) | `effective_scales`, une valeur rapportée, ne se réécrivait qu'au jugement ; le monde ne juge plus rien sans réglage, et un ensemble endormi recopie son dernier jugement : le retrait et l'exemption ne l'effaçaient pas (`set_distance_scale(NONE)` le faisait, le cas symétrique non) | tout état qu'un jugement périodique réécrit se purge aussi à l'endroit où le réglage change, pas seulement au jugement suivant ; quand on corrige l'une des deux entrées d'une paire (monde / assembly), relire l'autre ; un essai de non-régression couvre l'état éveillé, l'état endormi et l'ensemble attaché (T-1292 à T-1295)
[2026-12-28] | Le vol à 350 m/s sur terrain neuf, rouge depuis des semaines, a été cherché du côté du terrain qui manque (génération, hôte, mod), jamais du côté de la condition exacte qui tient l'engin | on a mesuré « combien de chunks complets devant l'engin » sans le comparer à ce que R-649 teste vraiment (`getChunkNow` ET `areEntitiesLoaded`) : 95 % des ticks tenus ont trois chunks complets devant, c'est le chargement des entités qui traîne, et le client ne connaît pas la tenue | avant de blâmer la génération ou la machine, relever la condition que le code teste, chunk par chunk, au tick où l'action se déclenche (`masque_suit`, `masque_entites` de `SuiviDesChunks`) ; une action serveur que le client ne reçoit pas (tenue, vitesse imposée) rend rouge tout essai à deux processus qui la déclenche, quelle que soit sa cause
[2026-12-28] | Le retard « chunk complet → entités chargées » du vol à 350 m/s (médiane 1,25 s, p90 2,46 s, max 4,3 s) était cherché dans la lecture des entités, la file du fil principal et le niveau de billet 33 ; ce n'était aucun des trois | `getChunkNow` (statut de génération FULL du chunk seul) a été lu comme « Minecraft suit le chunk » ; or `ChunkHolder.scheduleFullChunkPromotion` annule l'annonce du statut précédent, et pour un billet à 29 la section d'entités n'est annoncée qu'à `ENTITY_TICKING`, qui attend les 24 voisins du carré de 5 × 5 (dernier voisin → entités tournantes : médiane 0 ms, 1 392 colonnes ; lecture des entités : 8 ms), presque toujours un voisin latéral à deux chunks | un « retard d'une étape » se relève étape par étape, promotion par promotion, et se rapporte à ce que Minecraft attend vraiment (ici le voisinage), pas à l'état d'un seul chunk ; un relevé échantillonné par tick ne dit l'ordre de deux étapes qu'à un tick près ; ce que le code dit mais qu'aucune colonne n'a exercé (billet à 33 seul, ordre de génération des voisins) se note « lu, non mesuré »
[2026-12-28] | Le dernier voisin d'un chunk arrive tard et il est latéral : on en a déduit un mauvais ordre de génération, et essayé quatre réglages de niveaux de billet (12 passes) ; aucun ne fait avancer l'engin plus vite, et le délai visé peut baisser d'un tiers pendant que les tenues doublent | le dernier arrivé d'un lot est toujours en retard, quel que soit l'ordre : il ne dit pas si c'est l'ordre ou le débit qui manque ; le compte (cinq chunks complétés par rangée, 37 à 41 par seconde, donc 118 à 131 m/s pour 350 demandés) était calculable sur les relevés déjà faits, sans une passe | avant de réordonner une file, comparer débit fourni et débit requis sur les relevés existants, et chercher du travail superflu à retirer : sans superflu, l'ordre ne peut rien ; juger un essai sur l'effet voulu (vitesse moyenne, ticks tenus), pas sur le délai intermédiaire
[2026-12-29] | Le format du paquet d'impact du CDC (21.6) ne pouvait pas porter le choc de sa propre scène de référence, ni rejouer le noyau qu'il devait nourrir : énergie en `f16` (65 504 au plus) pour 72 000 J, direction tangentielle et rayon absents, valeurs arrondies à l'envoi mais appliquées brutes au serveur | le format et le noyau ont été écrits dans deux parties différentes, et relus chacun pour soi | avant de figer un message qui fait rejouer un calcul, le confronter aux deux bouts : chaque entrée du calcul y est, chaque champ tient la plus grande valeur du scénario de référence, et l'émetteur applique lui-même la valeur arrondie qu'il envoie
[2026-12-29] | Un lot d'essais ciblés annoncé vert n'en avait joué qu'un sur sept | par le lanceur, la commande passe par `cmd /c` : `--tests '*Classe'` y garde ses guillemets simples, le filtre ne trouve rien, et Gradle reste vert dès qu'un autre filtre trouve | vers le mini PC, `--tests` se donne sans guillemets, au nom complet de la classe ; un vert ne compte qu'après avoir lu les classes jouées dans `build/test-results/test`
[2026-12-29] | Une lecture « jusqu'où » écrite à côté de la garde qu'elle doit suivre aurait pu dériver d'elle, et les premiers essais de distance, à positions entières, n'auraient pas vu que la distance se quantifiait au pas d'échantillon | une seconde copie d'un test de garde est une dérive qui attend ; les positions des essais de distance tombaient sur les points du pas, où le bord exact et le point d'échantillon se confondent | la lecture et la garde passent par une seule marche (`TerrainGuard.firstUnfollowed`), la garde d'avant est recopiée **dans le test** et comparée sur des milliers de cas tirés ; un essai de distance prend des positions non entières, et vérifie que le point juste avant le bord est hors du chunk trouvé
[2026-12-29] | `git` échoue depuis le PC fixe dans une copie de travail créée par le mini PC (« gitfile does not point to a valid repository ») | le fichier `.git` de la copie porte le chemin `C:\srv\…` du mini PC, que `M:` ne résout pas | lire et écrire les fichiers par `M:`, mais `git status`, `add` et `commit` d'une copie `-wt-*` par `ssh minipc` (PowerShell 5.1 : pas de `&&`, enchaîner par `;`)
[2026-12-29] | Un nouveau type d'`axion-api` a fait rougir la CI « Documentation » (22f147d2) | `tools/docs/api_reference.py --check` veut une phrase anglaise par type et la liste régénérée dans `API.md` et `API.en.md` ; le lot n'avait lancé que ses essais Java | Tout lot qui ajoute un type public lance `python tools/docs/api_reference.py` puis `--check` avant de commiter (script de pur Python, sans build).
[2026-12-29] | L'empreinte d'un choc carré ressortait deux fois trop grande, donc l'indentation deux fois trop faible | le rectangle était aligné sur la paire de points la plus éloignée, qui est la diagonale d'un carré | l'aire d'un nuage de contacts se prend sur le plus petit rectangle, une direction par paire de points ; l'essai a un carré, un rectangle et une barre, pas seulement des points alignés
[2026-12-29] | Une relance « Rust » notée en cours n'avait jamais démarré : son journal n'existait pas | un `cat` sans fichier laissé dans la même commande de fond attendait une entrée ; et par le lanceur, `;` est avalé (les arguments suivants vont à la première commande) | dans une commande de fond, vérifier que le journal du build existe avant de compter dessus ; enchaîner par `&&`, jamais `;`, dans `-Commande`
[2026-12-29] | La première passe de build du chantier 1 de M6 est partie en échec immédiat (code 255) après 50 minutes d'attente dans la file | `-Commande` du lanceur passe par `cmd.exe` : `Out-File` n'y existe pas, et une redirection PowerShell (`2>&1 | Out-File`) non plus | écrire la commande du lanceur en syntaxe `cmd` : `cargo … > fichier 2>&1`, enchaînée par `&`, jamais de cmdlet PowerShell ; une erreur de syntaxe coûte toute l'attente de la file
[2026-12-29] | Les vecteurs d'or du noyau 2 et un essai de non-inversion ne retournaient aucune cellule : la correction qu'ils devaient figer n'était jamais appelée | les entrées étaient tirées dans un domaine plausible, et personne ne comptait combien de fois le cas visé se présentait | un essai à entrées tirées compte ses cas intéressants et échoue s'il n'en voit pas assez ; les vecteurs d'or se gèlent après ce compte, jamais avant
[2026-12-29] | Les régions que le compilateur écrivait depuis un chantier n'étaient pas dans l'unité que le noyau attend : l'espace du node racine, échelle comprise, donc cent fois trop grandes pour un modèle en centimètres | la table avait des essais d'écriture et de relecture, aucun lecteur réel ; tous ses décors étaient à l'échelle 1 | une table écrite dans un chantier et lue dans un autre s'essaie avec un node racine tourné ET mis à l'échelle ; l'unité et le repère se disent à côté du champ, pas seulement dans l'ADR
[2026-12-29] | Un choc plus fort que la rupture ne laissait aucune bosse, et l'essai accusait la lecture des régions | le rayon d'influence est ramené à une maille quand l'empreinte est plus petite ; frappée en son centre, une cellule a ses nœuds à 0,71 rayon, où la contrainte retombe sous la limite d'élasticité, alors que la rupture se juge au point frappé | un essai qui veut une bosse frappe un nœud, ou prend une empreinte plus large que la maille ; avant d'accuser le code neuf, calculer la contrainte au nœud le plus proche
[2026-12-29] | Onze essais du refit étaient rouges d'un coup : le choc visé ne creusait que quelques millimètres, sous le seuil de 4 cm | l'essai frappait l'acier plein du catalogue (750 MPa) comme si c'était une tôle | un essai qui a besoin d'un creux se donne un matériau de tôle (dureté 3 MPa, aire large) et affirme d'abord la profondeur obtenue
[2026-12-29] | Un contact né entre deux corps endormis réveillait la pile alors que le réveil évident était retiré | Rapier réveille à deux endroits pour un même début de contact : `strong_wake_sleeping_side` et `IslandManager::interaction_changed` | avant de rendre un chemin de Rapier silencieux, chercher tous les appels à `wake_up` qui en partent, et essayer dans les deux sens (creuser, puis rendre la forme)
[2026-12-29] | Les essais du chantier 6 de M6 ont demandé un second tour de build pour trois erreurs de leur propre arithmétique (report d'un plafond, seuil d'hystérésis, résumé de capacités) | les attendus avaient été écrits de tête, sans refaire le calcul sur le code écrit ; un build par le lanceur coûte 7 minutes de file | avant de lancer, relire chaque attendu numérique contre la fonction qu'il juge, et chercher par `grep` les autres essais qui citent ce que le changement modifie (ici le résumé des capacités du backend)
[2026-12-29] | Un script de remplacement de texte a échoué net sur un fichier de test : les fichiers du dépôt mêlent fins de ligne LF et CRLF, même dans un seul dossier | l'outil d'écriture garde les fins de ligne qu'on lui donne, les anciens fichiers sont en CRLF | un script qui remplace du texte multiligne lit en `newline=''`, normalise vers `\n`, remplace, puis remet les fins de ligne d'origine ; `file` dit lesquelles
[2026-12-29] | `Float.float16ToFloat` n'existe pas sous Java 17 (JDK 20) : un premier jet ne compilait pas | la version du JDK de la chaîne n'avait pas été relue | pour le demi-flottant, écrire la conversion à la main (sous-normaux compris) et la juger par un aller-retour sur toutes les valeurs de 16 bits
[2026-12-29] | Le banc de rendu sous shaderpack de la CI a planté au premier rendu après le chantier 6 de M6 (`option non déclarée dans axion-client.toml : deformation.enabled`), alors que tous les essais sans jeu étaient verts | le rendu chargeait la configuration CLIENT mais lisait deux options déclarées côté commun ; aucun essai sans jeu ne passait par cette lecture | une option lue par le rendu doit être déclarée dans `axion-client.toml` : `RenderPassConfigKeysTest` compare chaque `config.get…("x")` d'`AxionRenderPass` à `CLIENT_OPTIONS` ; tout nouveau code qui lit la config dans un chemin que seul le jeu exécute a besoin d'un essai de ce genre
[2026-12-29] | La section des impacts de `SIM_OUT` n'était lue par personne : l'ADR-235 et Java disaient 25, le natif écrivait encore 24 | la version de schéma se dit dans trois endroits (natif `BufferKind`, ADR, Java) et aucun essai ne les rapprochait ; l'essai de pont comptait la section de fin, pas la version | quand on ajoute une section à un tampon, relire la version dans le natif (`schema_version`) ET dans Java, et faire lire la nouvelle section par un essai de bout en bout (T-1377, T-1379) ; `DamageWireTest` rapproche les trois
[2026-12-29] | `SchemaOne.rootOf(19)` retombait sans bruit sur la racine du schéma 1 : `definition-19.json` sortait faux (34 Ko), sans aucun échec de compilation | un `switch` de racines avec un `default` plutôt qu'une erreur : la version neuve n'y était pas | à chaque version de schéma, ajouter la racine ET relire le fichier publié généré (taille, présence de la section neuve) avant de le valider ; `PublishedSchemaTest` assert la section `damage` du 19
[2026-12-29] | Les essais du monde de dommage voyaient 0,9 au lieu de 0,8 point restant, puis une file jamais pleine | C-41 multiplie l'énergie d'un impact extérieur par `law.absorption` (0,5 par défaut) avant que C-35 la reçoive, et agrège les impacts d'un même point en un seul | un essai de bout en bout de deux étages écrit l'énergie en amont de TOUS les facteurs de l'étage précédent (`energy / ABSORPTION`) et place ses impacts en points distincts quand il veut les compter séparément
[2026-12-29] | Une dernière relance du lanceur a montré `-2003` (fuite) à l'arrêt de l'essai ABI du dommage | l'essai avait acquis `ImpactIn` et `SimIn` sans les relâcher avant `axion_shutdown` ; le bilan des tampons est rendu à l'arrêt (R-322) | tout essai ABI relâche chaque `BufferKind` acquis, y compris ceux qu'il n'a rempli qu'une fois, avant `axion_shutdown`
[2026-12-29] | La CI de 3ca8fbae est rouge partout (GameTests, banc de rendu, JUnit INV-03) : une définition sans damage.entities rendait null à EntityImpactEffects, qui le déréférençait au premier choc, et le hook du tick se désactivait après 5 échecs (E-1010) : plus aucun véhicule simulé ; en outre disableSeat changeait l'état de Minecraft sans garde du thread autoritatif | l'essai du chantier ne passait que des règles déclarées, et les essais Java sans jeu ne parcourent pas la boucle des chocs | un accesseur dont la javadoc promet « jamais null » le garantit lui-même (Damage.entitiesOrDefault), tout chemin qui touche à Entity appelle AuthoritativeThread.require(), et un lot qui touche au tick se juge aussi sur un cas sans règle déclarée avant d'être poussé
[2026-12-29] | Le banc de rendu natif est devenu rouge au chantier 6 : `GL_INVALID_ENUM in glTexBuffer(internalFormat GL_RGBA8_SNORM)` à chaque choix de backend (T-472, R-1503) | `RGBA8_SNORM` n'est pas un format de tampon de texels (la liste d'OpenGL 3.1 : R/RG/RGBA en 8, 16 bits entiers ou normalisés non signés, 16F, 32F, entiers I et UI ; pas de SNORM) ; le chantier n'a rien exécuté de GL et aucun essai sans jeu ne nommait la règle ; la cause se lit dans le journal de la CI (`gh run view <run> --job <job> --log`, chercher `OpenGL debug message`), pas dans le code | tout format passé à `glTexBuffer` se vérifie contre la liste de formats de TBO (`NativeDeformFormatsTest`) et le type de sampler GLSL suit la classe du format (isampler pour I, usampler pour UI) ; un signé 8 bits se lit en `RGBA8I`, pas SNORM ; devant un banc rouge dont la cause n'est pas dans le message, lire d'abord le journal complet de la CI avant de lire le code.
[2026-12-29] | Le schéma 22 des morphs a fait échouer la parité du builder (`parite_builder`) alors que le plan disait « le builder reste engendré du 18 » | le générateur de `DefinitionBuilder` lit le **dernier** `docs/schema/definition-<N>.json` : tout nouveau schéma publié le régénère, et il refuse un champ obligatoire qui n'est ni un scalaire ni une liste de scalaires (ici `map`, une liste de paires) | un schéma de definition publié se suit de `cargo run -p axion-codegen --bin gen_definition_builder` puis `python tools/docs/api_reference.py` ; pour un champ obligatoire de forme plus riche, le laisser optionnel au schéma et l'exiger dans la vérification croisée ; lancer la tâche `codegen` (ou `cargo test -p axion-codegen`) avant de dire que le builder ne change pas.
[2026-12-29] | Le GameTest `uneExplosionAbimeLAssembly` est resté à l'étape 0 sur la CI de master alors que le natif échantillonnait bien | `Level.explode(null, …)` donne une `DamageSource` sans position : `DamageIntake` prenait alors le centre de la boîte de l'assembly comme centre de l'explosion, la distance valait zéro, et la portée retrouvée des dégâts tombait à `(dégâts − 1) / 7` (1,3 bloc pour 10 points), sous la demi-longueur de l'assembly : aucun des points d'enveloppe n'était à portée, zéro impact. L'essai du natif (T-1376) n'avait que des explosions hors de l'assembly, et le chantier ne lançait pas le jeu | une valeur reconstituée d'une mesure du jeu se reconstitue de **toutes** ses entrées (centre, distance à la position de l'entité, exposition), et un centre manquant ne se remplace pas par un point de l'assembly : l'événement de Minecraft qui le donne part avant les dégâts. Un essai du natif doit aussi poser le centre d'une explosion près d'une assembly longue, pas seulement loin d'elle.
[2026-12-29] | Comparer deux champs par le seul rang du dernier impact aurait crié à la divergence après chaque réparation | une réparation change le champ sans impact : `last_seq` ne la date pas | quand deux côtés se comparent, dater ce qui est comparé par un numéro d'ENVOI acquitté, pas par un numéro du contenu, et ne juger que si rien n'est en route
[2026-12-29] | Une passe de mutation Java par Gradle prenait une à deux minutes par mutant (70 mutants : plus d'une heure) | Gradle recompile et relance tout pour quatre classes d'essai qui n'ont pas besoin du jeu | pour des classes sans Minecraft, compiler le seul fichier muté par `javac` dans un dossier à part, mis en tête du classpath, et lancer JUnit par son lanceur : 2 à 3 s par mutant, et les sources ne sont jamais touchées
[2026-12-29] | Une clé de configuration neuve (`damage.log_size`…) a fait échouer `codegen` au premier build Gradle : deux essais de conformité du registre | le registre `defaults.rs`, `CONFIGURATION.md`/`.en.md` (générés) et l'ANNEXE A.3 du CDC se tiennent à trois ; l'essai `conformite_annexe` les compare | toute option ajoutée : `cargo run -p ax-model --bin gen_config_docs` et une ligne dans l'A.3, dans le même geste que `defaults.rs`
[2026-12-29] | `javadoc -Werror` a refusé trois records de l'API : « no @param for … » sur leur constructeur compact | un constructeur compact documenté par une seule phrase ne reprend pas les `@param` du record ; la convention de l'API est d'y répéter chaque `@param` | un record public à constructeur compact : `@param` pour chaque composant sur le constructeur, et `:axion-api:javadoc` avant de dire l'API faite
[2026-12-29] | Le lanceur a rendu la main aussitôt (« exit 0 ») et le travail était perdu quand la commande de `Bash` finissait par `&` | `run_in_background` détache déjà la commande ; un `&` final fait lâcher le lanceur au shell, qui rend la main avant le build | lancer le lanceur **sans `&` final**, avec `run_in_background`, et lire `Verrou libéré (…), code N` dans sa sortie avant de croire un résultat
[2026-12-29] | Une branche `/axion sim` enregistrée dans une seconde racine `Commands.literal("axion")` aurait pu s'ouvrir à tous | Brigadier fond deux racines de même nom mais **garde l'exigence de la première enregistrée** ; une racine sans `requires` d'abord rend tout l'arbre public | toute racine d'une commande déjà enregistrée porte la même exigence, par la même porte (`CommandGate`), quel que soit l'ordre
[2026-12-29] | Avant de supprimer `VehicleKeys`, des clés de langue `key.axion.*` servaient encore ailleurs (overlay, aide des commandes de siège) | une clé de langue se cherche par son préfixe dans tout `src/main`, pas par son nom exact | avant de supprimer une clé de langue : `grep` de son préfixe dans tout `src/main` et `src/devcontent`
[2026-12-29] | Un essai ABI de sauvegarde échouait en `-1004` à `axion_init`, un autre relisait « inconnue » sans erreur | la session native est unique par processus : un binaire d'essais d'intégration ne peut appeler `axion_init` qu'une fois, et une assembly sans région ni dommage n'a rien à relire (ce n'est pas une erreur du natif mais « Unknown ») | un essai ABI neuf va dans son **propre fichier** de `tests/` (un binaire, une session) ; ne jamais ajouter un second `axion_init` à un fichier existant ; décider avant d'écrire si « rien à relire » est une erreur ou un succès nul, et le tenir par un essai
[2026-12-29] | Une mesure de taille (B-24) paniquait à `bytes[18..22]` puis à `as i16 - 32_767` | un instantané intact ne fait que 4 octets (aucune région) et une soustraction après `as i16` déborde ; la mesure se fait sur le fichier réel, pas sur une forme supposée | une mesure d'octets commence par asserter la forme du plus petit cas (taille exacte) ; générer un entier signé borné par `as i32 - c) as i16` et non l'inverse
[2026-12-29] | Deux chantiers ont ouvert chacun une « version 2 » du même instantané, en des endroits différents (masque après l'en-tête, masque dans la trame) | l'ADR de réservation partageait le numéro sans fixer la grammaire | quand deux chantiers se partagent un format, la note de partage dit la grammaire octet par octet **avant** le premier code, et la branche qui est la première à l'écrire la publie (`local/m6-snapshot-v2.md`)
[2026-12-29] | `cargo test -p a -p b -p c` s'est arrêté au premier binaire en échec (follow_abi) : les crates suivantes n'avaient rien exécuté, et le premier rapport laissait croire que le reste passait | Cargo n'enchaîne pas les binaires de test après un échec sans `--no-fail-fast` | tout lot de crates qu'on juge d'un seul passage se lance avec `cargo test --no-fail-fast`, et un rapport ne compte que les binaires dont la sortie montre « test result ».
[2026-12-29] | Un essai du chantier 9 (T-1487, « en deçà du désalignement toléré, la roue roule ») échouait : la roue était grippée quand même | un choc de contrainte 4e9 Pa dépasse la rupture de la tôle (4e8 Pa) : la région est rompue à chaque choc, quelle que soit son énergie, et R-1282 grippe la roue qu'elle porte ; le désalignement n'y était pour rien | un essai qui isole l'effet d'un décalage frappe sous la rupture du matériau (contrainte entre limite élastique et rupture) et vérifie qu'aucune rupture n'a été signalée avant de conclure ; la rupture se juge dans son propre essai.
[2026-12-29] | Les premières attentes numériques des essais physiques du chantier 9 (charge d'une roue, décalage d'un node au centre d'une caisse) étaient écrites sans mesure et ont dû être refaites | un seuil écrit avant d'avoir vu la grandeur (la charge d'une roue ne baisse pas quand son ancrage monte ; le centre d'une boîte n'est pas le point frappé) est une hypothèse, pas une exigence | mesurer la grandeur sur la base avant de fixer le seuil d'un essai, ou prendre une grandeur dont le sens est certain (inclinaison de la caisse plutôt que charge d'une roue) et la dire dans le commentaire de l'essai.
[2026-12-29] | Les trois GameTests du chantier 9 (T-950, T-961, T-963) sont sortis rouges de la CI (décalage 0 m, traînée 1,0) alors que les 20 essais natifs étaient verts | l'essai natif T-1493 passait par `DEFORM_IN`, qui nomme sa région : il sautait le collider généré (node sans région, donc `no_region` et tôle jamais creusée) ; et le coup du jeu (20 kJ, point sur le collider le plus proche du centre de la boîte) ne déplace aucun node, creux de 9 mm sous un demi-pas de 4 mm, à 30 cm de ce que la tôle porte | un essai natif qui prétend couvrir un essai en jeu emprunte la même porte que lui (`IMPACT_IN`, pas `DEFORM_IN`) sur l'asset réel compilé, jamais sur une caisse à la main ; avant d'écrire un seuil de décalage, chiffrer le creux (profondeur, rayon, pas du champ) et la distance du coup à ce qui doit bouger ; la tôle d'un asset de contrôle se sonde (régions, bords ancrés, colliders) avant d'y poser un nœud suiveur
[2026-12-29] | Un GameTest du chantier 8 (`uneEpaveRechargeeRetrouveSonEtatSansRejouerSonEtatDeDepart`) est sorti rouge de la CI (santé 90 / étape 2, puis 200 / 0) alors que les essais sans jeu de la sauvegarde étaient verts | le natif naît un tick avant de recevoir l'état gardé, et `FieldSaves.save`, qui lisait le natif dès `simulated`, écrivait l'état neuf par-dessus le NBT, que la restauration rendait ensuite au natif : l'état était perdu avant d'être rendu, sans aucune ligne d'erreur (la restauration n'a rien refusé) | une sauvegarde qui lit un état extérieur vérifie qu'il est déjà à jour avant d'écraser ce qu'elle garde (« en attente de restauration » est un état de l'entité, à tester par une fonction sans Minecraft) ; un essai sans jeu qui prétend couvrir un GameTest reproduit l'ordre des événements du jeu (naissance, sauvegarde, restauration), pas seulement le format ; un GameTest d'aller-retour attend le signal que la restauration est faite avant de comparer, sinon il relit son propre NBT.
[2026-12-29] | Deuxième passage de la CI : les mêmes cinq GameTests rouges (trois du chantier 9, deux du chantier 8) après un correctif « prouvé » sans le jeu ; deux hypothèses fausses à la suite | le correctif et l'essai natif visaient le buggy tel qu'on se le figurait, pas la definition jouée : `volant` n'est pas un node suiveur de `vehicule_tole` (siège, attelage, roues), et le `follow()` de l'essai natif lisait les ruptures du bloc comme des nodes, un décalage qui n'existait pas ; le creux d'une tôle d'acier ne fait que 4 mm sur 12 cm de rayon, un `hurt` tombe sous le véhicule (centre de la boîte posé sur le collider le plus proche), sur un bord ancré ; et un collider frère du mesh (`siege.gltf`) n'a ni pièce ni région que le repli par pièce puisse prendre | un essai natif qui prétend couvrir un GameTest charge la même definition (mêmes suiveurs, même matériau) et lit le même bloc en suivant son en-tête, pas un guess de longueur ; un assert numérique d'un essai natif se vérifie en le faisant échouer une fois (seuil, suiveur retiré) ; après deux rouges de CI pour la même cause apparente, on REPRODUIT le GameTest sur le mini PC avec des journaux provisoires dans le natif (point du coup, région, énergie, plastique, décalages) avant de toucher au code, et on ne corrige que ce que les journaux montrent ; un coup dont on attend un décalage se pose à moins d'un rayon de creux du node qui doit bouger, et ce node se place à fleur de tôle (`toit`), pas là où la scène « paraît » raisonnable ; un GameTest de recette ne se filtre pas par un `@GameTestHolder` (Forge filtre par mod) : retirer provisoirement l'annotation des autres classes (et la rétablir : `git checkout -- <fichiers>`, sans toucher à ses propres modifications)
[2026-12-29] | L'audit T-437 a fait sortir `runGameTestServer` en code 1 (journal latéral « hors des emplacements permis ») alors que les cinq GameTests passaient, et la CI ne l'a pas montré | j'avais élargi R-1711 au CDC (A404, journal dans `<monde>/axion/`) et écrit « T-437 amendé » dans l'ADR sans toucher `tools/ci/audit_ecritures.py` ; l'audit ne tourne qu'après les GameTests, qui échouaient avant | quand une règle que vérifie un outil change, l'outil change dans le même commit, avec son essai (relevé fabriqué, sans jeu) et son étape de CI ; « amendé » dans une doc ne vaut que si la grep du nom de la règle ou du test dans `tools/`, `.github/` et `build.gradle` ne trouve plus l'ancienne forme.
[2026-12-29] | Garder la composante verticale demandée par un mod aurait obligé `ImposedVelocity.linear` à rendre un tableau recomposé, alors que `TrajectoryRuntime.asked` lit « la demande a compté » par `linear != kept` (identité) : chaque demande vue comme comptée aurait rendu la course, y compris celle d'un engin que R-648 arrêtait aussi | quand l'appelant juge par identité de tableau, la fonction rend l'entrée elle-même quand rien ne change et un tableau neuf seulement quand quelque chose change, et un essai le dit (`assertSame` / `assertNotSame`) ; avant de recomposer une valeur, lire ce que l'appelant en fait
[2026-12-29] | `t975_laGrandeRoueDemarreEtSArrete` rouge une suite complète sur quatre (0,0218 rad/s pour 0,02, la même valeur à la quatrième décimale à deux CI), attribué sans mesure à « un réglage lent » ou « une dérive du moteur » | quatre itérations de solveur laissent une chaîne raide (roue de 1,5 t, quatre nacelles de 250 kg, socle de 8 t, moteur rigide qui tient la position) trembler à 0,008 rad/s efficaces sans jamais s'endormir ; ni les masses, ni les couples, ni les freins n'y changent rien (variantes), huit itérations le ramènent à 0,0017 et la roue s'endort ; la même valeur à deux CI dit un état déterministe à une place donnée du monde, pas le bruit d'une machine | un seuil qui rougit un tick sur quelques dizaines est dans le bruit du solveur : relever toute la distribution (douze copies dans un lot, chaque tick, un témoin saboté) avant de nommer une cause ; faire varier masses et couples, et si rien ne bouge ce n'est pas physique ; essayer tôt le réglage du solveur (itérations) ; ne jamais élargir le seuil
[2026-12-29] | `couplings_charge` (cinq essais natifs) rouge dès que les corps à moteur ont reçu des itérations de solveur en plus : menée à −14,85 rad pour −15, roue trop lourde qui ne calait plus | un couplage lie deux joints que rapier ne voit pas ensemble (leurs corps tiennent à un ancrage fixe) : la menante élevée, la menée restée à part, le couplage sortait de son groupe de sous-pas | ce qu'on élève pour une partie d'un ensemble se propage à tout ce que l'ensemble lie hors du graphe du solveur (couplages) ; jouer tous les essais natifs du crate avant le jeu
[2026-12-29] | Une réplique native de la roue ne tremblait pas (vitesse exactement nulle, endormie à 20 ticks) alors que le jeu tremblait | des cotes idéalisées et symétriques (poteaux au centre, nacelle centrée) ; le modèle a le poste de l'opérateur sur un bord de la dalle, et ses colliders se lisent dans les accesseurs min/max du glb | une réplique native d'un défaut de jeu reprend les cotes mesurées du modèle et se prouve en reproduisant d'abord le défaut (témoin sans le correctif, ici 0,0199 et 0,0203 rad/s de pointe) avant de servir de preuve
[2026-12-30] | `assets.max_deform_bytes` était au registre, dans le schéma Java, dans l'ADR et dans les guides, et n'atteignait pas l'import : `ImportLimits::new` posait 4 Mio quoi que dise le fichier ; le câblage avait été « laissé au chantier qui touche `abi.rs` » et noté dans un seul ADR | une clé de configuration n'est livrée que quand un essai la change par `axion_init` et voit l'effet ; un câblage d'une ligne qu'on diffère pour éviter un conflit de fichier s'écrit au `todo` avec son nom, sinon il est oublié | à chaque nouvelle clé de plafond : un essai qui la reçoit par la frontière (`apply_config`) et lit ce que l'import en fait, un témoin qui rend le défaut sans le câblage ; chercher dans `abi.rs` toute clé « non câblée » avant de clore un chantier
[2026-12-30] | Le plafond de taille sauvegardée (`persistence.max_bytes_per_assembly`) était appliqué mais sans aucun essai : la mesure vivait dans une méthode privée qui prenait une `AxionEntity`, donc impossible à jouer sans jeu, et seul le pire cas sous le plafond était vérifié | un plafond se prouve des deux côtés (au-dessous, tenu ; au-dessus, compté, dit une fois, rien de modifié) ; quand la décision tient dans une entité, en extraire la partie pure (identifiant, taille, plafond, voix) pour l'essayer | écrire l'essai du dépassement en même temps que le plafond, et vérifier que le NBT mesuré est égal avant et après
[2026-12-30] | La page d'accueil du dépôt disait « M5 en cours » et la feuille de route s'arrêtait à M4 alors que M5b était prononcé : l'audit global l'a trouvé, aucun contrôle ne pouvait | les faits qui changent sans qu'on y pense (jalon courant, version du protocole) vivent dans une source (le `todo`, `NetProtocol.VERSION`) et dans des pages qui les recopient | un contrôle de CI (`tools/ci/check_etat_docs.py`) relit la source et les pages ; à chaque prononcé de jalon, mettre à jour « Jalon courant » du `todo` et les pages, sinon la CI le dit
[2026-12-30] | Dix avions de front roulaient sur un sol absent (une roue à −0,15 m, un renversé) alors qu'un avion seul tenait à 55 m/s : huit tuiles par tick pour tous les corps | un budget de construction partagé par le monde ne croît pas avec le nombre de corps : dix avions franchissent ensemble une frontière de section, leurs sections neuves (71 d'un coup) dépassent le tick, et un seul avion à 250 m/s dépasse déjà huit | un budget qui protège le serveur d'un lot (créations, voisinage lointain) ne doit pas rationner ce dont la physique d'un corps vivant a besoin à ce tick ; une hypothèse de cause se prouve par un dénombrement déterministe (sections sans tuile par tick, sans chrono ni jeu) avant toute mesure de coût, et se confirme en sabotant le correctif
[2026-12-30] | Le buggy d'exemple, ses trois variantes et la moto avaient une suspension et des roues avant braquées sans la piste qui les montre : les guides citent le buggy, le moddeur le copie et croit que le moteur ne braque pas | un exemple qui montre le moteur montre tout ce que la fiche sait faire d'une brique ; seul un test qui balaie tous les exemples du dépôt le garde (pistes présentes, ordre braquage avant rotation, pose dessinée), pas la relecture
[2026-12-30] | La CI de 94176e32 a rougi : j'avais ajouté des pistes à buggy.json et à ses variantes, mais DefinitionBuilderTest reconstruit le même buggy avec le builder et le compare au fichier ; l'agent n'avait joué que les essais ciblés qu'il croyait concernés | un contenu d'exemple a des jumeaux (builder, schéma, empreinte, guides) qu'on ne trouve pas en jouant les essais qu'on devine | avant de modifier un fichier d'exemple, chercher tout ce qui le reconstruit ou le compare (grep du nom du fichier et d'un identifiant interne dans java/**/test), et jouer ces essais-là avant de pousser
[2026-12-30] | Un corps anguleux rapide se vissait à travers un sol d'un bloc, alors que « la CCD l'arrête » était prouvé avec une bille et une caisse de face | le balayage arrête au premier contact, un coin ; le solveur annule la vitesse de ce point en faisant tourner le corps, et le balayage ignore une paire déjà en contact : le défaut est au **deuxième** pas, pas au premier ; et parry projette le centre d'un cylindre plat sur son côté, pas sur sa face la plus proche | instruire un tunnelage pas à pas (pose, vitesse, rotation) et sur des orientations tirées au hasard, dalle seule **et** collider composé, que Rapier ne traite pas pareil ; toute voie neuve qui arrête un corps passe par le crochet des faces cachées (T-1208 l'a rappelé) ; ne pas prendre le rayon intérieur d'une projection de point sans l'essayer sur une forme symétrique
[2026-12-30] | `SIM_OUT` montait à 27 et trois essais qui recopient le numéro ont été trouvés l'un après l'autre (`sim_damage_abi`, `sim_bounds_abi`, `DamageWireTest`) | le numéro d'un schéma ou de l'ABI vit dans plusieurs essais de deux langages, et une recherche sur le nom de la constante ne les trouve pas : ils écrivent le nombre nu | avant de monter un numéro de frontière, chercher `schema_version`, l'ancien nombre et l'ancien protocole dans `crates/*/tests` et `java/**/src/test`, puis jouer les suites entières des crates `ax-model`, `ax-physics`, `ax-ffi` une fois
[2026-12-30] | Deux GameTests d'attache (`t890`, `adr171_uneAttacheSurvit…`) rouges sur le mini PC à chaque passe (« socket inconnu : avant »), verts à la CI Linux depuis des semaines | un test du **lot par défaut** (`unRechargementRebatitLeRegistreReseau`) remplaçait le registre de tout le serveur par un rechargement ; les cent tests du lot, qui tournent ensemble, trouvaient pendant ~2 s une definition non tenue (`held()` vide, donc `sockets()` vide), et un test qui lit sa definition au 20e tick tombait dans la fenêtre — la CI, plus rapide, y échappait : un défaut d'isolation que la vitesse de la machine cachait | tout GameTest qui appelle `onDefinitionReload` porte son propre `batch` (les autres le font : `rechargement_*`) ; chercher `onDefinitionReload` sans `batch` avant de conclure « dépend de la machine » ; trouvé en suivant l'état du registre à chaque tick et en le rapprochant de l'ordre des lots du journal — un échec reproduit deux fois sur une machine et jamais sur l'autre a une cause, pas un hasard
[2026-12-30] | Chaque essai à deux processus de la recette de M6 finissait en « client sorti en 1 » : NPE dans `ClientDeformation.reset` à la déconnexion, alors que 442 GameTests et la CI étaient verts | `reset()` (chantier 7) lisait `runtime.outcome().isReady()` sans garde ; `AxionRuntime` remet `outcome` à null en se fermant, donc tout client qui se déconnecte après la fermeture du runtime (fin du jeu, fin d'un essai) plante — aucun GameTest ne ferme le runtime d'un client, et la campagne de la prédiction est le seul essai qui le fait | tout accès à `runtime.outcome()` dans un abonné d'événement de déconnexion ou d'arrêt passe par `runtime == null ? null : runtime.outcome()` puis un test de nul (déjà la forme de `ClientDeformation` l.94) ; la recette à deux processus reste nécessaire même quand les GameTests sont verts
[2026-12-30] | `v350` rouge à la recette de M6 (T-416 3 sur 5) déclaré « limite connue de la machine, pas un défaut de M6 » sur le seul score, proche de celui de M5b (4 sur 5) ; c'était une régression de M6 | deux échecs du même essai peuvent avoir deux causes : en M5b, chunk absent 49 ticks et prédiction coupée 12 ticks ; en M6, ni l'un ni l'autre, et un écart de 0,73 à 8,24 m dans des passes même vertes, où M5b avait 0,0000 | avant de rattacher un rouge à une limite connue, comparer les **relevés** (écart au même pas, coupures, chunks absents) à ceux de l'échec connu, pas le nombre de passes ; et lire aussi les passes vertes : l'écart y était déjà
[2026-12-30] | Un correctif du serveur (tuiles d'un corps en mouvement non rationnées, ADR-197 D4) a cassé la prédiction du client à grande vitesse | le planificateur de tuiles est partagé par le serveur et le monde prédit, et son rationnement cachait un trou de la garde du client ; les essais du lot ne jouaient que le serveur | quand on change `WorldTilePlanner` ou `WorldTileService`, jouer l'essai du côté client aussi (source dont le chunk arrive en retard, T-1613) et une passe de `prediction.py --vitesse 350 --terrain-genere`
[2026-12-30] | `53bc2211`, poussé avec une CI verte, a cassé la prédiction de tout client distant : le client lisait `world.terrain.*`, des clés d'`axion-server.toml` qu'il n'a pas | `AxionConfig.getX` lève sur une clé d'une autre portée ; ni les essais unitaires, ni les GameTests, ni la CI n'ouvrent de client distant, et la passe à deux processus a été remise après le push | tout changement du code de `dev.axion.forge.client` se joue à deux processus **avant** le push (une passe de `prediction.py` suffit) ; une clé se vérifie dans sa portée (`ConfigSchema`), ce que T-1614 fait désormais
[2026-12-30] | M6 était codé, 442 GameTests et la CI verts, et un choc contre un mur à 20 m/s ne laissait **aucune** bosse sur le buggy d'exemple | aucun essai ne jugeait le critère de 14.14 : ceux du champ frappent par l'API à 300 kJ ou nomment une contrainte énorme, et se contentent d'un dixième de millimètre ; la calibration de la tôle était notée « à la recette » | un critère d'acceptation du CDC a son essai chiffré dès le chantier qui le rend possible (ici : lancer le vrai modèle contre un mur et lire le creux, au natif, en une seconde), pas à la recette
[2026-12-30] | Le premier banc du choc a rendu « 0 cm partout », puis encore zéro : le corps était cinématique, et sans observateur il ne bouge pas | un banc qui mesure zéro ne dit pas s'il a mesuré quelque chose | tout banc vérifie d'abord que la scène a eu lieu (ici : le nez a atteint le mur) avant de rendre un chiffre ; un zéro partout, témoin mou compris, est une panne du banc
[2026-12-30] | Le premier film d'un choc montrait des voitures intactes alors que le natif tenait leurs bosses : le rendu oubliait le champ de toute assembly hors de l'image, et le natif n'envoie que les changements | un cache nourri par différences était purgé sur la visibilité, non sur l'existence ; chaque maillon avait son essai vert, aucun n'allait du choc à l'écran en bougeant la caméra | un cache alimenté par différences ne se purge que quand sa source le rend, ou sait redemander l'état entier ; et une fonction qui se voit se filme dès le premier chantier où elle peut se voir, pas à la recette
[2026-12-30] | Aucune bosse ne s'est jamais affichée depuis le chantier 6 de M6 : `write_payload` laissait `payload_len` à 0 dans l'en-tête, `axion_buffer_acquire` l'y remettait de toute façon, et le pont Java, seul à lire la longueur là, recevait un tampon vide | l'essai Java du pont avait un faux natif qui remplissait l'en-tête comme l'auteur l'imaginait ; l'essai natif lisait les pages par leur compte, sans regarder l'en-tête ; les deux verts, la frontière fausse | un essai de frontière qui simule l'autre côté se double d'un essai qui lit les **vrais** octets écrits par lui (T-1620) ; et un pont qui jette ou reçoit du vide le compte et le dit au journal
[2026-12-31] | Des pointes de tôle partaient au hasard à l'écran, alors que le miroir Java du champ était juste | le natif n'envoie pas les pages nulles, et la place réservée au GPU n'était écrite que par ce qui arrive : le reste montrait la mémoire du pilote. Un pilote qui la met à zéro cache le défaut | une mémoire réservée au GPU s'efface avant de servir ; un faux GPU d'essai se remplit d'ordures, jamais de zéros ; un miroir CPU juste ne prouve pas une image juste (relire le GPU)
[2026-12-31] | Le film des chocs a rendu « réussi » sur des images fausses, deux fois | son juge ne regardait que le champ, pas ce qui est dessiné | un verdict automatique ne remplace jamais la vue des images ; quand l'image est fausse et le verdict vert, c'est d'abord le juge qu'on répare
[2026-12-31] | Un creux de 13 cm dans le champ, invisible à l'écran : le capot a 24 sommets, la carrosserie 102 | le champ déplace des sommets, et rien au CDC ne disait ce qui se passe quand le modèle n'en a pas ; toutes les mesures portaient sur le lattice | mesurer un effet visuel **sur ce qui se dessine** (les sommets du mesh rendu), pas sur la donnée qui le pilote (ADR-234 D11)
[2026-12-31] | La glissière d'exemple n'a jamais plié, et 86 régions sur 310 ne pouvaient garder aucune bosse | la compilation jugeait le contact de deux pièces par leurs boîtes englobantes, et ancrait la face entière ; les essais vérifiaient que les bords sont tenus, aucun que le reste est libre | une boîte englobante ne prouve pas un contact ; un essai de contrainte vérifie aussi ce qui doit rester libre ; un relevé sur **tout** le contenu (`axion-cli inspect`) vaut mieux qu'un modèle d'essai (ADR-234 D4)
[2026-12-31] | Une animation `stage:` était acceptée par le vérificateur et jamais tirée ; la qualité de la déformation se refusait encore « avec M6 », en pleine recette de M6 | chaque lot a livré sa part, personne n'a relu ce que les jalons d'avant avaient promis à celui-ci | avant de clore un jalon, chercher partout « M<n> » (code, textes de langue, CDC, ADR, guides) et vérifier que chaque promesse est tenue ou réaffectée
[2026-12-31] | Sept clés de definition étaient publiées au schéma, documentées et validées sans que rien ne les lise ; les contenus du dépôt en portaient depuis M1 | un schéma juge la forme : une clé sans lecteur se charge en silence, et chaque jalon croyait qu'un autre l'exécutait | toute clé qu'un schéma accepte a un lecteur ou se dit différée au chargement ; un essai parcourt le schéma et cherche chaque clé dans le code (T-1643)
[2026-12-31] | La CI a rougi après la poussée de la tôle découpée, sur trois jobs que rien n'avait joués ici : banc de performance, banc de rendu vanilla, empreinte macOS | l'étape de compilation agrandissait la plage de sommets de tous les meshes, même intacts, et le skinning au CPU la portait en entier ; seuls les essais unitaires et les GameTests avaient tourné, jamais `runRenderTest` | un changement du compilateur ou de la géométrie rendue passe par `runRenderTest`, `runRenderTestNative` et `bench_ci` avant d'être poussé ; ne pas prendre deux lancements d'un même job CI pour deux essais du même code : le premier est le backend vanilla, le second le natif (T-1645)
[2026-12-31] | T-1621 (« l'écrasement s'arrête ») vert à deux passes, puis 847 marques sans fin à la troisième, sans que rien n'ait changé dans ce code | l'essai jugeait une seule place, et la place dépend du nombre de GameTests ; le registre des creux, un par maille, ne perdait un appui que si deux tombaient dans la même | un essai de scène posé à un seul endroit juge cet endroit : balayer la place au natif (T-1711, vingt-quatre places), et ne pas mettre un rouge nouveau sur le compte de la charge sans avoir cherché une cause
[2026-12-31] | L'écrasement « corrigé » repartait à d'autres places ; six causes l'une derrière l'autre, dont un capot lancé à 265 m/s | chaque correction jugée sur la place qui avait échoué ; et deux passes identiques ne rendaient pas les mêmes marques, un budget de temps reportant du travail selon la machine | avant de comparer deux passes, vérifier que la scène se rejoue à l'identique (budgets de temps à 0) ; balayer les places avec la scène fidèle ; tracer la grandeur en cause avant de corriger
[2026-12-31] | Mon premier essai de la plaque éjectée passait sans le correctif, et ma règle de la pièce coincée aurait freiné une toupie | l'essai bornait l'énergie totale, bien au-dessus du défaut ; la règle ne regardait que le déplacement, pas la rotation | un essai se voit rouge avant la correction, sinon il ne juge rien ; une règle qui arrête un mouvement s'essaie aussi sur les mouvements voisins qu'elle doit laisser
[2026-12-31] | La CI a rougi sur un essai qui ne compilait pas, alors que mes passes locales étaient vertes | la passe locale ne visait que quelques paquets, et le commit portait un fichier corrigé après elle | un lot se commite dans l'état exact que la dernière passe a compilé, toutes cibles (`--all-targets`, `compileDevcontentJava`)
[2026-12-31] | Un feu posé dans le monde n'a jamais abîmé un engin, alors que l'ADR, le CDC et le guide disaient « le feu arrive par `hurt` » | Minecraft blesse par le feu et le cactus depuis `Entity.move`, où un corps que le natif pose ne passe jamais ; personne n'avait joué la scène avant T-847 | un effet de Minecraft qu'on suppose acquis se vérifie en jeu, avec le vrai bloc ; se demander par quelle méthode il passe, et si notre entité l'appelle
[2026-12-31] | Réparée sous sa charge, une tôle restait plate pour toujours | le registre des creux déjà pris ne savait rien de la réparation, et un corps endormi ne redemandait rien | tout état tenu à côté du champ (registre, cache, sommeil) se remet d'accord quand le champ change par une autre voie que la sienne
[2026-12-31] | Le pool des pages du champ prêtait la même place à deux tôles, ou la perdait, dès qu'il avait plusieurs trous | `TreeMap.remove` peut recopier l'entrée suivante dans le nœud retiré : relire l'`Entry` après le retrait donne la valeur d'une autre clé ; l'essai « dix mille cycles » n'avait que des suites d'une seule taille | lire clé et valeur d'une `Map.Entry` avant toute modification de la carte ; un allocateur s'essaie contre un modèle naïf, tailles et ordre de retour au hasard
[2026-12-31] | Le rendu relisait à vie l'élastique d'une tôle revenue au repos, et une bosse réparée de loin serait réapparue | le natif libérait son champ, mais le miroir du rendu ne savait pas que « des zéros » veut dire « plus rien » ; les essais regardaient chaque côté seul. Le banc de mesure l'a vu parce qu'il vérifie l'état de ce qu'il mesure | quand un côté libère, l'autre doit pouvoir le constater : essayer le couple émetteur + miroir, à chaque chemin de sortie (niveau, sommeil, réparation) ; un banc vérifie toujours l'état mesuré avant d'archiver
[2026-12-31] | Une passe d'essais a pris une demi-heure et retenu toute la file du mini PC | `cargo test --release -p ax-ffi` relie ses 60 fichiers d'essais un par un avec l'optimisation à l'édition de liens, cinq minutes de calcul chacun | les essais d'`ax-ffi` se jouent au profil de développement, ou en `--release --test <nom>` pour ceux qu'on vise ; la passe complète en release est celle de la CI
[2026-12-31] | Un engin cabossé dont le tronçon se déchargeait revenait lisse, ou avec l'état de la sauvegarde automatique d'avant | Minecraft cesse de suivre les entités **avant** d'écrire leur tronçon ; le corps natif était déjà rendu, et la sauvegarde ne lit plus un natif sans corps. Les essais sauvegardaient un engin encore vivant | tout état que le natif tient seul passe au NBT à la fin du suivi, pas seulement à la sauvegarde ; un essai de persistance décharge un vrai tronçon
[2026-12-31] | Trois GameTests neufs de la tôle échouaient dans leur mise en scène, pas sur leur sujet | ils frappaient de l'acier massif (`test/vehicule_tole`, `test/caisse_epave`), qui ne garde qu'un pas du champ (4 mm) : sa moitié s'arrondit à zéro, et un seuil de 5 mm n'est jamais atteint | un essai qui juge une forme prend `axion:sheet_metal` ; et le jouer une fois **sans** le correctif montre s'il échoue pour la bonne raison
[2026-12-31] | Le premier banc normatif de M6 rendait le double de sa mesure courte | Windows 11 bride la fréquence d'un processus sans fenêtre après quelques secondes (2,1 GHz au lieu de 4,6) ; la mesure courte finissait avant | comparer toujours la mesure longue à la courte, et le minimum à la médiane : un écart d'un facteur fixe et plat dans le temps vient de la machine, pas du code ; le harnais demande la pleine vitesse et l'archive (R-2285)
[2026-12-31] | Une coque qui raclait un quai était « cabossée de plusieurs décimètres » et rien ne se voyait à l'image | le relevé donnait la longueur du déplacement, pas sa direction : la tôle était poussée le long d'elle-même par des chocs sur les faces cachées entre deux colliders ; le film l'a montré, aucun essai ne le pouvait | une grandeur qui doit se voir se juge aussi dans la direction qui se voit (le long de la normale) ; et un engin de plusieurs pièces s'essaie toujours contre son témoin d'une seule pièce, même trajet exigé
[2026-12-31] | Deux engins garés revenaient d'une réouverture déplacés et cabossés, alors que T-1591, T-1749 et T-1750 (la tôle sauvegardée) étaient verts | aucun ne plaçait l'engin à cheval sur deux chunks rendus l'un après l'autre ; là, le voisin arrive après l'engin, et la section sans chunk est pleine | un essai de persistance pose l'engin à cheval sur une limite de chunk, et rend le voisin en retard : c'est le cas courant d'un joueur qui s'approche
[2026-12-31] | En solo, un engin rouvert naissait sur son propre fantôme et en était projeté, cabossé | le contexte natif vit autant que le processus, pas que le serveur : corps, terrain et champs du monde quitté restaient pour le suivant. Les essais de persistance déchargeaient un tronçon, jamais un monde | ce que le natif tient pour un serveur se vide à la fin de chaque serveur (R-2286) ; un essai qui décharge et recharge un tronçon ne prouve rien d'une réouverture de monde, il faut deux serveurs dans le même processus
[2026-12-31] | Un serveur dédié arrêté proprement perdait la tôle depuis la dernière sauvegarde automatique | le natif se fermait à `ServerStopping`, avant la dernière sauvegarde de Minecraft, qui ne pouvait plus rien lui lire | on ferme ce qui détient un état après la dernière écriture de cet état (`ServerStopped`) ; l'essai arrête un vrai serveur et relit le monde, sans aucune commande qui sauvegarde entre-temps : elle cacherait le défaut
[2026-12-31] | Une presse à charge tenue ne laissait aucune marque, puis s'arrêtait en chemin | chaque pas du creux était jugé seul contre la limite de la tôle, trop petit pour la passer ; et les corps, presque immobiles, s'endormaient | une charge découpée en petits pas se juge sur son total, pas sur son dernier pas ; ce qui avance lentement tient ses corps éveillés
[2026-12-31] | Un raclage poussait la tôle le long d'elle-même au lieu de la creuser | la part de cisaillement venait d'un rapport d'énergies, pris pour un rapport de forces : un long glissement sans appui comptait autant qu'un choc | une énergie de frottement grandit avec la distance, pas avec l'appui : la borner par ce qui appuie avant d'en tirer une direction
[2026-12-31] | `/axion damage <cible> hit` et l'exemple du guide échouaient depuis toujours | aucun essai ne tapait la commande ni ne construisait l'impact comme le guide le montre ; les essais de l'API donnaient tous les champs | toute commande a un essai qui la tape, et tout exemple de guide un essai qui le compile tel quel, champs facultatifs absents
[2026-12-31] | Une hélice, ou un engin dont la boîte dépasse de plus de deux chunks, arrêtait le serveur le temps de générer le chunk qu'il couvrait | `Level.getFluidState` et `getBlockState` chargent le chunk et l'attendent ; `hasChunk`, `isLoaded` et `hasChunksAt` ne gardent de rien : ils sont vrais dès qu'un billet demande le chunk, et `getChunk(…, false)` attend quand même | hors du chunk d'une entité, lire par `getChunkSource().getChunkNow(x, z)`, et surcharger ce que Minecraft lit sur toute la boîte ; l'essai tient les fils de fond et exige que les ticks avancent ; Minecraft ne fait tourner une entité que si ses voisins à deux chunks sont prêts : un essai qui en approche un seul chunk en route la fige et ne prouve rien
[2026-12-31] | T-1767 disait « étape 0 » au lieu de la vraie cause | `helper.fail` dans un `succeedWhen` est avalé : le bloc est rejoué au tick suivant, et seul le dernier message reste | retenir le résultat dans une variable et le revérifier à chaque passage, plutôt que d'échouer une fois
[2026-12-31] | T-1199 (un engin tenu devant un chunk en route) a figé le serveur 120 s à la CI, deux passages sur les quatre de la soirée, jamais sur le mini PC, même à quatre processeurs et sauvegarde forcée | `CatSpawner` de Minecraft, toutes les 1200 ticks, lit un bloc près d'un joueur dans un chunk demandé et pas prêt, et l'essai tenait les fils qui le génèrent (ADR-212, précision du 2026-12-31). Les apparitions avaient été écartées parce que `GameTestServer` écrit `doMobSpawning` à `false` : la règle valait `true` une fois le serveur démarré, comme celle de la météo (leçon du 2026-12-17) | une règle ou un réglage se lit à l'exécution, pas dans le code qui l'écrit ; un piège trouvé sur un réglage se cherche aussitôt sur ses voisins ; un essai qui tient une ressource du serveur porte un guet qui écrit au journal la pile du fil arrêté : c'est lui qui a donné la réponse, après une soirée d'hypothèses
[2026-12-31] | Une boîte automatique dont les roues patinent montait et redescendait sans fin, et le char du film restait accroché à une voiture | le rapport suivant se jugeait au régime des roues, qui retombe dès que le couple se coupe ; tous les essais de la boîte roulaient sur un sol qui accroche | une décision qui change ce qu'elle mesure se juge sur ce qui restera vrai après elle (ici le sol) ; tout essai de motopropulseur a son pendant sur la glace et en l'air
[2026-12-31] | Une assertion ajoutée à T-1762 était fausse, et deux sabotages « tués » ne prouvaient rien : l'essai échouait déjà sur le code sain | les sabotages ont été lancés sans avoir vu l'essai vert ; la commande enchaînait par `&&` et s'était arrêtée avant le second | voir l'essai vert sur le code sain avant tout sabotage, et lancer les suites avec `--no-fail-fast`
[2026-12-31] | Le film des chocs de M6 montrait le buggy, alors que Killian demande sa voiture locale depuis novembre | la consigne vivait dans une note, et la tâche de film ne la connaissait pas ; la fiche locale était restée au schéma d'avant M6 | une consigne qui revient se met dans l'outil (la tâche de film prend le modèle local par défaut quand il est là), et ce modèle se remet à niveau à chaque jalon
[2026-12-31] | Une vraie voiture ne pliait pas, alors que tous les essais du champ étaient verts | les essais lançaient 340 kg et une pièce par node ; un modèle réel pèse deux tonnes et nomme une pièce sur plusieurs nodes | un essai de bout en bout se joue aussi avec la masse et la structure d'un contenu réel, pas seulement l'exemple
[2026-12-31] | Plus le choc était fort, moins il restait de creux | le garde-fou contre les cellules retournées rendait l'état d'avant : il cachait le défaut au lieu de le dire | un garde-fou qui annule en silence se juge sur ce qu'il fait perdre : l'essai balaye l'énergie et exige un résultat croissant
[2026-12-31] | La cause trouvée dans le noyau n'était que la moitié : la voiture ne pliait toujours pas après le correctif | la première cause expliquait tout sur le papier, et n'avait pas été rejouée sur la voiture | rejouer le cas d'origine aussitôt après un correctif, avant d'écrire qu'il est réglé
[2027-01-01] | Un film tourné sur la voiture compilée une demi-heure avant le dernier correctif du compilateur, sans que rien le dise | `COMPILER_VERSION` monté en Rust et pas en Java : la clé de cache n'avait pas bougé, le jeu a repris l'ancien asset | changer `COMPILER_VERSION` : les deux constantes et `python tools/ci/check_compiler_version.py` dans le même geste, avant tout lancement du jeu
[2027-01-01] | Un choc de côté aplatissait de 21 cm un creux de face | la moyenne qui répartit une cellule trop pliée prenait le déplacement entier de ses nœuds, creux d'avant compris, et non ce que le choc y avait apporté | une répartition se borne à ce qu'apporte l'événement en cours ; l'essai compare l'avant et l'après nœud par nœud, pas seulement le fond du creux
[2027-01-01] | T-1616 exigeait que le fond d'un creux ne remonte jamais sous des chocs de face, et ses voitures tournoyaient dès le premier choc : aucun cas ne jouait ce qu'il annonçait | l'hypothèse de l'essai (toujours du même côté) n'était ni imposée ni vérifiée | un essai impose sa condition de départ à chaque passage, et compte les cas qui la tiennent
[2027-01-01] | Une voiture écrasée tombait dans le sol une fois sur vingt, et j'ai d'abord accusé le refit de sa tôle | l'hypothèse collait au symptôme ; une trace de six ticks a montré qu'aucun refit n'avait lieu, et que les contacts cessaient d'être résolus alors que le poids s'ajoutait toujours | devant un corps qui traverse, tracer d'abord ce que le solveur reçoit (contacts, poids, sommeil) tick par tick, et n'accuser un maillon qu'après l'avoir vu agir
[2027-01-01] | `RigidBody::sleep()` de Rapier, appelé sur un corps dont l'îlot reste éveillé, n'arrête pas le corps : il tombe à travers ce qui le porte | la bibliothèque n'endort elle-même que des îlots entiers ; la fonction est publique, sa documentation promet l'arrêt, et aucun de nos essais n'endormait un corps au milieu d'une pile agitée | une fonction publique d'une bibliothèque appelée hors du chemin qu'elle emprunte elle-même s'essaie dans ce cas-là, avant de s'y fier
[2027-01-01] | Un corps posé restait sur l'ancienne forme de sa tôle tant qu'il ne bougeait pas, alors que les essais du refit étaient verts | ils faisaient changer la forme de ce qui porte, avec une bille, ou laissaient tout dormir ; les points de contact se gardent tant que la position relative ne change pas | un changement de forme s'essaie sur un corps éveillé et immobile, et on lit où il repose, pas seulement s'il dort
[2027-01-01] | Élargie à 800 voitures pour chercher des cas rares, la scène de l'écrasement en laissait la moitié sans marque | elle dépassait `budgets.max_active_bodies`, et le moteur gelait le reste : ce n'était plus la même scène | avant d'élargir un balayage, compter les corps et les budgets ; au-delà, jouer plusieurs fois la scène d'origine avec un décalage
[2027-01-01] | Borner la poussée d'un engin sur un corps léger lui faisait gagner un élan venu de nulle part | la reprise ne touchait que le corps poussé, et les essais ne regardaient que lui | toute règle qui retire ou borne une impulsion d'un côté se juge sur la somme des deux : un essai dans le vide, sans sol, où la quantité de mouvement totale ne suit que le poids
[2027-01-01] | La première correction d'un écrasement sans fin était juste, prouvée par un essai rouge puis vert, et ne changeait presque rien au symptôme (8 cas tardifs contre 10) | j'avais trouvé un vrai défaut, pas celui qui faisait trembler la paire ; seul le rejeu de la scène d'origine l'a montré | après une correction, rejouer le symptôme d'origine en nombre avant de conclure ; s'il tient, tracer plus fin (ici, les vitesses à chaque passe du solveur)
[2027-01-01] | Une charge continue posée en impulsion au début du pas fait glisser un corps que le frottement devrait tenir | Rapier ne résout pas le frottement dans la passe qui déplace les corps, il y rejoue celui du sous-pas d'avant ; une charge qui n'est pas la même à chaque sous-pas n'y est jamais tenue | une charge qui dure se donne en force, répartie ; une impulsion est pour un choc. Un corps qui se déplace alors que sa vitesse lue est nulle bouge à l'intérieur du pas
[2027-01-02] | Un char restait posé sur une voiture, et j'ai annoncé deux causes de suite (la tôle trop dure, puis ma dernière correction de la poussée), fausses toutes les deux | je déduisais la cause d'un essai voisin, sans rejouer la scène d'origine avec le remède ; la géométrie (le ventre du char plus bas que le toit) suffisait à l'expliquer | une cause ne s'annonce qu'une fois la scène d'origine verte avec le remède seul ; avant, poser les cotes de la scène sur le papier
[2027-01-02] | J'ai failli jeter une tôle plus tendre qui multiplie le creux par trois : une prise à 45 kPa donnait moins qu'une prise à 100 | une scène filmée en jeu ne se rejoue pas au tick près : à réglage égal, le creux allait de 16 à 60 cm | deux réglages se comparent sur plusieurs prises de chacun, dans la même scène, jamais une contre une
[2027-01-02] | Une borne de matériau abaissée côté natif et dans la table Java restait à l'ancienne valeur dans le calcul qui remplace une valeur absente | la borne y était recopiée en dur | une borne s'écrit à un seul endroit par langage ; avant de la changer, chercher sa valeur en toutes lettres (`1e5`, `1.0e5`, `100000`) dans tout le dépôt
