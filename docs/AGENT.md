# Contrat de l'agent de développement

Ce document dit **comment travailler** sur AXION ENGINE. Il ne remplace pas le
cahier des charges et n'en recopie rien : le CDC est la source de vérité unique,
et une copie divergerait dès la première modification. Ce fichier donne les
pointeurs, les commandes et les règles de conduite.

---

## 1. La source de vérité

`docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md` — 8285 lignes, révision 2.1,
**FINAL / FROZEN**.

Il est trop gros pour tenir dans un contexte : ne jamais l'ouvrir en entier.

**Trouver une section :**

```bash
grep -n "PARTIE 14" docs/spec/INDEX.md
```

`docs/spec/INDEX.md` donne, pour chacune des 452 sections, sa plage de lignes.
On lit ensuite exactement cette plage :

```bash
sed -n '3587,3966p' docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md
```

**Trouver un identifiant** (`R-1220`, `C-42`, `T-808`, `INV-11`, `ADR-011`) :

```bash
grep -P '^C-42\t' docs/spec/ID-MAP.tsv
```

`docs/spec/ID-MAP.tsv` couvre 1331 identifiants et donne pour chacun sa ligne de
définition, son nombre d'occurrences et la section qui le porte. Les colonnes
sont `id, famille, ligne_def, ligne_1re, occurrences, section`.

Les deux fichiers sont **générés**. Après toute modification du CDC :

```bash
python tools/spec/spec_index.py
```

Les familles d'identifiants sont définies en PARTIE 0.4 : `R` exigence,
`C` composant, `IF` interface, `DM` modèle de données, `SM` machine à états,
`INV` invariant, `FM` mode de défaillance, `T` test, `B` benchmark,
`ADR` décision, `E` code d'erreur, `H` hypothèse, `Q` niveau de qualité.

---

## 2. La boucle de travail

Imposée par le CDC (contrat d'implémentation, section 2 ; plage : `grep -n 'Boucle de travail' docs/spec/INDEX.md`) :

```
READ SPEC -> INSPECT REPOSITORY -> PLAN -> IMPLEMENT -> BUILD -> TEST -> FIX
          -> BENCHMARK -> DOCUMENT -> PACKAGE -> RELEASE
```

En pratique :

1. Lire la fiche du composant en PARTIE 5 **avant** d'écrire une ligne de code,
   et la partie dédiée s'il en a une.
2. Après chaque implémentation, builder **et** exécuter les tests **sans le jeu** immédiatement (formatage, lint,
   tests natifs et unitaires, build).
3. Ne jamais empiler plusieurs composants non testés.
4. Un travail n'est pas terminé tant que sa Definition of Done n'est pas cochée
   (`sed -n '7320,7366p' ...`).
5. Chaque jalon se termine par un JAR installable et jouable.
6. Le jeu se lance **une seule fois par jalon**, à sa fin : recette unique (clients à deux processus, GameTests
   complets, films), corrections en une vague (CDC 2.6, amendement A369, ADR-227 D5). Pendant un chantier, on ne
   lance le jeu que pour reproduire un défaut ou prouver un correctif précis.

L'état d'avancement vit dans [`tasks/todo.md`](../tasks/todo.md), les pièges déjà
rencontrés dans [`tasks/lessons.md`](../tasks/lessons.md).

---

## 3. Commandes

```bash
./gradlew build
```

Compile les deux modules Java et produit
`java/axion-mod/build/libs/axion-1.0.0-SNAPSHOT.jar`.

```bash
./gradlew runClient
```

Lance un client de développement. `runServer`, `runData` et `runGameTestServer`
existent aussi.

```bash
cargo test --workspace --all-features
```

Tests de la partie native.

```bash
python tools/spec/spec_index.py
```

Régénère l'index du CDC.

Le PC de développement est partagé entre plusieurs sessions. Sous un agent (`CLAUDECODE`), `local_ci.py` tourne en
priorité basse sur 8 processeurs, et un lancement du jeu borne sa JVM à 8 processeurs (ses clients d'essai, à
60 images/s) ; `-Paxion.menager=false` ou `AXION_MENAGER=0` le retirent, et une mesure de coût n'est jamais bornée.
Un `cargo` ou un `gradlew` lancé à la main se ménage de même : priorité basse, `-j 8`, `--priority low`.

```bash
cargo run -p ax-model --bin gen_config_docs
cargo run -p axion-codegen --bin gen_java_config
```

Régénèrent ce qui dérive de la source unique de configuration :
`CONFIGURATION.md`, les fichiers TOML de référence et la classe Java
`ConfigSchema`. Des tests échouent si l'un d'eux a divergé (R-430, T-005).

**Le disque (ADR-224).** Un `target` neuf de `cargo test --workspace --all-features` pèse 4,4 Go avec le profil `dev` du
dépôt (`debug = "line-tables-only"`, 11,0 Go avec les symboles complets) et se construit en 156 s sur le mini PC. Les
dossiers `target` des copies de travail finies et des projets Rust inactifs depuis 3 jours sont supprimés chaque jour par
`tools/maintenance/menage-target.ps1`, une fois sa tâche planifiée créée par Killian (PC fixe et mini PC, ADR-224 D2) ; il ne touche ni un
build en cours, ni `.cargo` ou `.gradle`, ni un dossier sans `Cargo.toml`. Pour voir ce qu'il ferait :

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\maintenance\menage-target.ps1 -DryRun
```

Une copie de travail qu'on retire se débarrasse de son `target` avec elle ; ne pas en supprimer un à la main sous un build
qu'on n'a pas lancé. `tools/maintenance/mesure-build-rust.ps1` mesure une variante de build (profil, éditeur de liens) à
froid : par le lanceur, `-Sensible` sans `-Build`, **un appel par variante**.

---

## 4. Ce qui est interdit

La liste normative complète est au contrat d'implémentation, section 3 (plage : `grep -n 'Interdictions absolues' docs/spec/INDEX.md`). Les interdictions
qui se violent le plus facilement sans y penser :

- **Aucun `TODO`, `FIXME`, `todo!()`, `unimplemented!()`, stub ni implémentation
  factice** dans un module `STABLE` ou `EXPERIMENTAL` (R-001). Un module qui
  n'est pas prêt n'est pas déclaré prêt.
- **Aucun chiffre de performance inventé.** Une mesure manquante se mesure, elle
  ne se devine pas.
- **Aucune fonctionnalité retirée ou réduite pour raison de coût.** Ajouter un
  niveau de qualité, un budget, un LOD ou un repli — jamais supprimer.
- **Aucune branche conditionnelle sur un nom de mod, de véhicule ou de contenu**
  dans le moteur. Tout est data-driven.
- **Aucun test désactivé pour le faire passer**, aucun invariant affaibli pour
  faire passer un test.
- **Aucune mutation de l'état Minecraft hors du thread autoritatif**, aucun appel
  OpenGL hors du render thread.
- **Aucune panic Rust ne traverse la frontière FFI.**
- **Aucune dépendance, import ou jar de RUSTFORGE-X.** Le projet est
  indépendant ; seule la chaîne `"rustforgex"` de C-76 et des tests de
  coexistence peut apparaître.
- **Aucune connexion réseau sortante**, aucune écriture hors du NBT AXION et de
  `<gameDir>/axion/`.

## 5. Ce qui est obligatoire

Liste complète au contrat d'implémentation, section 4 (plage : `grep -n '4. Obligations' docs/spec/INDEX.md`). En particulier :

- Tout commit cite ses identifiants : `feat(C-42): ... [R-1220, T-810]`.
- Tout composant expose ses métriques, son budget et son niveau de maturité.
- Tout chemin optimisé a un repli testé.
- Tout défaut corrigé donne lieu à un test de non-régression.
- Toute divergence volontaire avec le CDC exige un ADR daté.
- Toute structure persistée porte un magic, une version de schéma et un CRC.

---

## 6. Décider seul, ou pas

**L'agent décide seul** : structures internes non spécifiées, découpage en
modules, noms internes, style, organisation des tests, micro-optimisations sans
effet sémantique, ordre d'implémentation à l'intérieur d'un jalon, bibliothèques
Rust courantes sous réserve de licence et de SBOM.

**L'agent ne décide pas seul** : modifier un contrat `IF-xx` ou l'ABI, modifier
un `DM-xx` sans migration ni test de parité, affaiblir un `INV-xx`, ajouter une
dépendance structurante ou une bibliothèque native tierce, ajouter une cible
Mixin, **réduire le périmètre V1.0**, modifier la licence, publier une release.

Face à une ambiguïté : prendre l'option la plus conservatrice pour la
correction, et écrire un ADR. Ne jamais demander « que dois-je coder
maintenant ? » : la réponse se déduit du jalon courant et de la Definition of
Done.

---

## 7. Décisions propres au dépôt

Les ADR du CDC sont numérotés ADR-001 à ADR-026. Les décisions prises au cours
de l'implémentation sont numérotées **à partir de ADR-100** dans
`docs/decisions/`, pour qu'aucune numérotation n'entre en collision.

| ADR | Sujet |
|---|---|
| [ADR-100](decisions/ADR-100.md) | Point d'entrée Forge séparé de `AxionMod` |
| [ADR-101](decisions/ADR-101.md) | Documentation publiée comme site MkDocs Material |
| [ADR-102](decisions/ADR-102.md) | Une configuration refusée est signalée par `E-2002` |
