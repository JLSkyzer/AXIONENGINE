# AXION ENGINE — instructions de travail

Framework 3D, physique, déformation continue, animation et simulation pour
Minecraft 1.20.1 + Forge 47.x. Architecture Java + Rust. Licence Apache-2.0.

## À faire en début de session

1. Lire [`tasks/lessons.md`](tasks/lessons.md) — appliquer les leçons avant de
   toucher quoi que ce soit.
2. Lire [`tasks/todo.md`](tasks/todo.md) — état d'avancement et jalon courant.
3. Lire [`docs/AGENT.md`](docs/AGENT.md) — comment travailler ici.

## La source de vérité

`docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md`, 8285 lignes, **FINAL / FROZEN**.
Tout en découle : composants, exigences, tests, budgets, critères d'acceptation.

**Ne jamais le lire en entier.** Il ne tient pas dans un contexte, et le lire en
bloc gaspille la session. Deux index générés servent à n'en lire que l'utile :

```bash
grep -n "PARTIE 14" docs/spec/INDEX.md      # trouver la plage de lignes
sed -n '3587,3966p' docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md
grep -P '^C-42\t' docs/spec/ID-MAP.tsv      # trouver un identifiant
```

Régénérer après toute modification du CDC : `python tools/spec/spec_index.py`.

## Boucle de travail

`READ SPEC -> PLAN -> IMPLEMENT -> BUILD -> TEST -> FIX -> DOCUMENT`

Lire la fiche du composant en PARTIE 5 **avant** de coder. Builder et tester
**sans le jeu** (fmt, clippy, `cargo test`, `gradlew build`, essais natifs et
unitaires) **après chaque** implémentation : c'est rapide et ça attrape les erreurs
bêtes. Ne jamais empiler plusieurs composants qui ne compilent pas ou dont les
tests sans jeu sont rouges. Un travail n'est terminé que quand sa Definition of
Done est cochée.

**Le jeu se lance à la fin du lot, pas à chaque chantier** (Killian, 2026-12-24).
Lancer Minecraft est ce qui coûte (3 places par machine, essais de prédiction
instables sous charge). Un jalon se code donc chantier après chantier, chacun
build et tests sans jeu verts, **puis une seule recette en jeu sur le jalon
entier** : clients à deux processus, GameTests complets, films. On y critique les
images, les valeurs et les journaux, on corrige tout en une vague, on rejoue
jusqu'à ce que ce soit propre. Pendant un chantier, on ne lance le jeu que pour
reproduire un défaut ou prouver un correctif précis, pas pour le recette. La CI
GitHub rejoue la suite complète : ne pas la refaire en local à chaque lot.

**DOCUMENT, c'est dans le même commit.** Chaque tranche met à jour ce qu'elle
change : le guide (`docs/guides/`, en français **et** en anglais), le CDC (règle,
schéma, A.3, registre des amendements), l'ADR et ses précisions, `index.md`.
Jamais une tranche « documentation » qui rattrape les précédentes : ADR-170 a dû
écrire en 7e le guide de quatre tranches, et ce qu'on sait au moment du code
s'y perd.

## Règles absolues

- Aucun `TODO`, `FIXME`, `todo!()`, `unimplemented!()`, stub ni implémentation
  factice dans un module déclaré `STABLE` ou `EXPERIMENTAL` (R-001).
- Aucun chiffre de performance inventé : une mesure manquante se mesure.
- Aucune fonctionnalité réduite ou retirée pour raison de coût — ajouter un
  niveau de qualité, un budget, un LOD ou un repli à la place.
- Aucune branche conditionnelle sur un nom de mod, de véhicule ou de contenu :
  le moteur est générique, le contenu est data-driven.
- Aucun test désactivé pour le faire passer, aucun invariant `INV-xx` affaibli.
- Aucune dépendance ni import de RUSTFORGE-X : le projet en est indépendant.
- Aucune classe hors de `dev.axion.forge` n'importe `net.minecraftforge.*`
  (R-401, T-020).
- Aucune capacité exigée oubliée : avant tout ADR de chantier, relire l'ANNEXE A.7
  du CDC (`CAP-xx`, [ADR-160](docs/decisions/ADR-160.md)) et dire celles que le
  chantier tient ; le fermer à la grille transversale d'ADR-160 D7, axe par axe.
  Un jalon ne se prononce pas tant qu'une capacité qui lui est affectée reste
  ouverte (R-2394), et chaque jalon s'ouvre par un audit qui rejoue les visions
  déjà prises et en ajoute une nouvelle (ADR-160 D8) ; ses trouvailles entrent en
  annexe A.7 avant le premier code. Un manque se propose, il ne se tait pas.

La liste complète des 25 interdictions et des 14 obligations est dans le CDC, au
contrat d'implémentation final, sections 3 et 4 ; leurs plages de lignes :
`grep -n 'Interdictions absolues\|4. Obligations' docs/spec/INDEX.md`.

## Choix du modèle

Aucun modèle n'est imposé. **Le modèle d'un sous-agent se choisit tâche par tâche**, au niveau qu'elle
demande, et jamais le plus fort par défaut : le quota est partagé et un agent cher sur une tâche simple
le gaspille (Killian, 2026-12-10).

- **Haiku** : recherche, inventaire, relevés, lecture.
- **Sonnet**, le cas courant : code spécifié que des tests jugent — tests, mutation, commandes de
  diagnostic, guides, tâches Gradle, essais et mesures.
- **Opus** : seulement quand **l'erreur serait silencieuse ou coûteuse à défaire** — frontière FFI, ABI
  et mémoire partagée (M0.4), noyau déterministe (C-16, bit-exactitude, FMA, ordre d'itération),
  déformation continue (M6), crash natif ou comportement indéfini, contrat `IF-xx`, `DM-xx`, `INV-xx`,
  dépendance structurante, cible Mixin — ou quand un bug a résisté à un modèle moins fort. Quand un test
  peut dire que c'est faux, Sonnet suffit.

Les tâches marquées `[EFFORT MAX]` dans `tasks/todo.md` se font en effort « extra » (Killian, 2026-10-17),
sans demander à basculer.

Quel que soit le modèle, les règles absolues ci-dessus s'appliquent : ni raccourci, ni périmètre réduit.

**Si un bug résiste après trois tentatives, ne pas monter l'effort en cours de
session.** Consigner l'état dans `tasks/todo.md` et les pistes écartées dans
`tasks/lessons.md`, fermer la session, en rouvrir une. Le contexte du projet vit
dans ces fichiers, pas dans le fil : une session neuve reprend en trois lectures,
sans traîner trois échecs derrière elle.

## Commandes

```bash
./gradlew build
```

```bash
cargo test --workspace --all-features
```

`./gradlew runClient`, `runServer`, `runData`, `runGameTestServer` lancent le jeu
en développement.

```bash
python tools/ci/local_ci.py
```

rejoue les jobs de `ci.yml` sur la machine (configuration de l'hôte seulement,
pas la matrice de plateformes) : vérification rapide avant de pousser, et secours
si GitHub Actions est indisponible — la tranche se note alors « CI locale verte »,
jamais « CI verte ».

## Montrer l'avancée

Dès qu'un rendu en jeu permet de montrer l'avancée, filmer une vidéo en 60 Hz et donner son chemin à
Killian. Recette sans téléchargement dans `D:\BDC` : le client lit son framebuffer à chaque frame, un
encodeur Windows assemble les PNG en MP4. Regarder des images extraites du MP4 avant de l'annoncer.

## Commits

Le CDC impose de citer les identifiants concernés :

```
feat(C-42): champ de déformation plastique quantifié [R-1420, T-802]
```

Le dépôt suit `origin` (`github.com/JLSkyzer/AXIONENGINE`) : pousser dans la
foulée de chaque commit.
