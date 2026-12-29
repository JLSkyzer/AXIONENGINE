# AXION ENGINE

## Cahier des charges V1.0 : framework 3D, physique, déformation, animation et simulation pour Minecraft Forge

```text
Nom du projet          : AXION ENGINE
Identifiant de mod     : axion
Version                : 1.0.0
Révision du document   : 2.1 (audit architectural complet + corrections
                         dimensionnelles et de portée ; périmètre inchangé)
Statut                 : FINAL / FROZEN
Cible                  : Minecraft 1.20.1 + Forge 47.x
Java                   : 17
Architecture           : Java + Rust
Relation avec RUSTFORGE-X : Projet indépendant, compatible optionnellement
Licence                : Apache-2.0
Public visé            : agent de développement autonome + relecteurs humains
```

> **Note de révision 2.1.** Correction ciblée, sans aucune réduction de périmètre :
> unités et formules physiques rendues dimensionnellement cohérentes (capacité de
> rupture, aire de liaison, aire de contact d'impact), portée exacte du « coût nul »
> de la déformation, portée exacte de la garantie déterministe, autorité en présence
> d'une simulation visuelle client plus fine, comportement et récupérabilité des
> données après retrait du mod, et nature de l'équivalence entre backends de rendu.
> Le registre complet figure en **38.8**. Aucun composant, aucune fonctionnalité et
> aucune ambition n'ont été retirés ni reportés.
>
> **Note de révision 2.** Cette révision ne réduit aucune fonctionnalité de la révision 1. Elle en corrige les décisions qui s'éloignaient de la vision fonctionnelle du moteur, et elle ajoute les systèmes manquants : déformation continue de géométrie, solveur d'impacts énergétique, intégrité structurelle, rupture et détachement pilotés par la physique, réparation multi-niveaux, usure de surface et décalques, rendu PBR avec environnement synthétisé, ombres propres, occlusion culling logiciel, solveur de particules unifié (tissu, cordes, câbles, filets, corps souples) avec autorité serveur optionnelle, système d'attache entre assemblies, gouverneur de qualité, et noyau déterministe partagé client/serveur. Le registre complet des changements et l'audit des limitations levées figurent en **PARTIE 38.7** et **PARTIE 36.4**.

---

# TABLE DES MATIÈRES

```text
PARTIE 0    Préambule, conventions, hypothèses
PARTIE 1    Vision, objectifs, principes directeurs
PARTIE 2    Architecture globale et inventaire des composants
PARTIE 3    Modèle de données canonique
PARTIE 4    Frontière Java/Rust, FFI et ABI
PARTIE 5    Spécifications composant par composant
PARTIE 6    Formats 3D et pipeline d'assets
PARTIE 7    Format interne A3D
PARTIE 8    Workflow Blender et outillage auteur
PARTIE 9    Scene graph, nodes, sockets, états de node
PARTIE 10   Physique générique
PARTIE 11   Matériaux physiques et modèle de matière
PARTIE 12   Véhicules
PARTIE 13   Impacts, énergie et modèle de dommage
PARTIE 14   Déformation continue de géométrie
PARTIE 15   Intégrité structurelle, rupture, détachement, débris
PARTIE 16   Réparation, restauration et remplacement
PARTIE 17   Solveur de particules : tissu, cordes, câbles, filets, corps souples
PARTIE 18   Animation et couplage animation / physique / dégâts
PARTIE 19   Rendu
PARTIE 20   Matériaux de rendu, décalques, usure et états de surface
PARTIE 21   Client / serveur et networking
PARTIE 22   Persistance
PARTIE 23   API publique et contenu data-driven
PARTIE 24   Modularité, niveaux de qualité et configuration
PARTIE 25   Performance : threading, budgets, dégradation
PARTIE 26   Compatibilité générale (Forge, vanilla, mods tiers)
PARTIE 27   Compatibilité RUSTFORGE-X
PARTIE 28   Sécurité, stabilité, confinement
PARTIE 29   Stratégie de test
PARTIE 30   Benchmarks
PARTIE 31   Profiling et debugging
PARTIE 32   Dépendances et licences
PARTIE 33   Arborescence du dépôt
PARTIE 34   Build, CI/CD, release, installation
PARTIE 35   Décisions d'architecture (ADR)
PARTIE 36   Périmètre V1.0 / V1.x / hors périmètre
PARTIE 37   Jalons et Definition of Done
PARTIE 38   Critères d'acceptation et audit final
ANNEXES     Codes d'erreur, invariants, configuration, sources, glossaire
FINAL V1.0 IMPLEMENTATION CONTRACT
```

---

# PARTIE 0 : PRÉAMBULE, CONVENTIONS, HYPOTHÈSES

## 0.1 Nature du document

Ce document est une **spécification d'implémentation gelée**. Il n'est ni une roadmap, ni une étude de faisabilité, ni un manifeste.

Il doit permettre à un agent de développement autonome de construire AXION ENGINE depuis un dépôt vide jusqu'à un artefact `axion-<version>-mc1.20.1-forge47.jar` compilable, testable, installable, jouable et publiable, sans avoir à redéfinir l'architecture, le périmètre ou les contrats fondamentaux.

Lorsque le document ne peut pas fixer une implémentation exacte (parce qu'elle dépend du code final, du matériel ou de contenus inconnus), il fournit systématiquement :

```text
1. le contrat
2. les invariants
3. les contraintes et limites dures
4. une implémentation de référence
5. les budgets et le comportement en surcharge
6. le fallback
7. les tests qui valident cette implémentation
```

## 0.2 Conventions de langage normatif

| Terme | Signification |
|---|---|
| DOIT / OBLIGATOIRE | exigence stricte, non négociable, couverte par la suite d'acceptation |
| NE DOIT PAS | interdiction stricte |
| DEVRAIT | recommandation forte ; dérogation autorisée si justifiée par un ADR daté |
| PEUT | option laissée à l'agent d'implémentation |
| N/A | non applicable au périmètre courant |

## 0.3 Niveaux de maturité

| Niveau | Signification | Activé par défaut | Doit compiler | Doit avoir un fallback |
|---|---|---|---|---|
| `STABLE` | spécifié, implémenté, testé, benchmarké, documenté | oui | oui | oui |
| `EXPERIMENTAL` | **réellement implémenté**, partiellement validé, garanties limitées | non | oui | oui |
| `FUTURE` | interfaces, modèle de données et tests de contrat présents ; implémentation absente et refusant l'activation | non | oui | sans objet |

- R-001 : une fonctionnalité `STABLE` ne contient aucun `TODO`, `FIXME`, `todo!()`, `unimplemented!()`, stub, placeholder, faux benchmark ni implémentation factice. Vérification mécanique en CI (job `lint-no-fiction`).
- R-002 : une fonctionnalité N'EST PAS classée `FUTURE` au motif qu'elle est difficile. Elle n'est classée `FUTURE` que si son implémentation est **impossible** dans le contexte Minecraft/Forge 1.20.1, ou si elle est **objectivement dangereuse** pour la stabilité. Toute classification `FUTURE` porte sa justification technique explicite (PARTIE 36).
- R-003 : `EXPERIMENTAL` implique du code réel, testé, avec budget et fallback. Une fonctionnalité `EXPERIMENTAL` non implémentée est un défaut bloquant.

## 0.4 Identifiants normatifs

```text
R-xxx     exigence (requirement)
C-xx      composant
IF-xx     interface / contrat
DM-xx     modèle de données
SM-xx     machine à états
INV-xx    invariant
FM-xx     mode de défaillance
RISK-xx   risque
T-xxx     test
S-xx      test de stress
B-xx      benchmark
ADR-xxx   décision d'architecture
M-x       jalon
E-xxxx    code d'erreur runtime
P-xx      principe directeur
H-xx      hypothèse
Q-xx      niveau de qualité
AC-xx     critère de correction (PARTIE 38)
PF-xx     critère de performance (PARTIE 38)
EX-xx     critère d'extensibilité (PARTIE 38)
CAP-xx    capacité exigée hors du texte gelé (ANNEXE A.7, ADR-160)
```

Toute implémentation DOIT citer les identifiants concernés dans l'en-tête de module et dans les messages de commit :

```text
feat(C-42): champ de déformation plastique quantifié [R-1420, T-802]
```

## 0.5 Hypothèses explicites

| ID | Hypothèse | Impact si fausse | Repli obligatoire |
|---|---|---|---|
| H-01 | Minecraft 1.20.1 + Forge 47.x tourne sur Java 17 (LTS) | pas de Panama/FFM stable | JNI + `DirectByteBuffer` uniquement (ADR-004) |
| H-02 | Le pilote OpenGL expose au minimum GL 3.2 core (exigence Minecraft) | le client ne démarre pas de toute façon | aucun, hors périmètre |
| H-03 | GL 3.3 ou `ARB_instanced_arrays` + `ARB_draw_instanced` disponibles | pas d'instancing GPU | un draw call par objet, batching CPU (C-65) |
| H-04 | `ARB_texture_buffer_object` (GL 3.1 core) disponible | pas de TBO pour palettes et lattices | repli UBO avec pagination (C-66, C-68) |
| H-05 | GL 4.3 (`ARB_compute_shader`, `ARB_multi_draw_indirect`) disponible sur une partie du parc | chemins accélérés indisponibles | chemins GL 3.3 équivalents, obligatoires et testés |
| H-06 | Le thread serveur et le thread de rendu client sont identifiables | affinité non déterminable | travail synchrone sur le thread appelant, mode `SAFE` |
| H-07 | Le coût d'un appel JNI simple est de l'ordre de 20 à 100 ns | modèle de coût FFI faux | recalibrage mesuré au démarrage, agrandissement des lots |
| H-08 | La géométrie de collision du monde est extractible via `Level.getBlockCollisions` | pas de collision monde fiable | heightfield reconstruite par échantillonnage (C-38 mode `SAMPLED`) |
| H-09 | Les mods de shaders (Iris, Oculus) prennent le contrôle du pipeline | le backend natif casse le rendu | bascule automatique sur `VANILLA_CONSUMER` (C-61) |
| H-10 | Le framebuffer principal de Minecraft est LDR (RGBA8) en 1.20.1 | pas de HDR de sortie | tone mapping local en shader, pas de pipeline HDR (ADR-008) |
| H-11 | Les textures de couleur et de profondeur du `RenderTarget` principal sont accessibles en lecture | pas de SSR ni de contact shadows écran | contact shadows géométriques et probe seule |
| H-12 | La persistance d'entité (NBT) reste accessible | pas de persistance d'entité | fichiers par dimension dans `<gameDir>/axion/world/<worldId>/` |
| H-13 | Un mod peut charger une bibliothèque native via `System.load` (chemin absolu) | pas de partie Rust | mode `DISABLED`, jeu jouable |
| H-14 | Les opérations IEEE-754 `+ - * / sqrt` en `f32` sont bit-exactes sur les configurations de la **matrice de validation déterministe** (5.12bis), et le compilateur n'y introduit ni contraction FMA ni réassociation | le noyau de déformation diverge entre client et serveur | détection par empreinte, bascule automatique en mode de réplication `SNAPSHOT` pour les assemblies concernées (5.12bis, PARTIE 21.6) |

Toute hypothèse ajoutée pendant l'implémentation DOIT être inscrite ici via un ADR.

## 0.6 Terminologie

| Terme | Définition normative |
|---|---|
| Asset | ressource 3D compilée, immuable, identifiée par un `AssetId` |
| A3D | format de conteneur binaire interne d'AXION (PARTIE 7) |
| Node | nœud du scene graph : transform local, parent, contenus optionnels |
| Socket | point d'ancrage nommé, exposé à l'API et au gameplay |
| Body | corps rigide simulé par le moteur physique |
| Assembly | instance runtime : asset + scene graph + bodies + états + déformation |
| Part | pièce : sous-arbre de nodes portant santé, intégrité et état de dommage |
| Deformation Region | volume paramétré (lattice) déformant la géométrie qu'il englobe |
| Deformation Field | champ de déplacement discret stocké aux nœuds d'un lattice |
| Élastique | déplacement temporaire qui revient vers zéro |
| Plastique | déplacement permanent, persisté |
| Structural Link | liaison entre deux parts, porteuse d'une intégrité et d'un seuil de rupture |
| Impact | événement physique enrichi : point, normale, énergie, masse effective, aire |
| Wear | état de surface cumulatif (rayures, saleté, brûlure, oxydation) |
| Décalque | projection en espace objet d'une texture d'altération de surface |
| Assembly attachment | liaison logique et physique entre deux assemblies (remorquage, montage) |
| Niveau de qualité | `Q-0` à `Q-4`, gouvernant le coût autorisé d'un sous-système |
| Gouverneur de qualité | composant qui choisit et ajuste les niveaux depuis les budgets mesurés |
| Noyau déterministe | ensemble d'opérations garanties bit-identiques entre client et serveur **sur les configurations de la matrice de validation déterministe** (5.12bis) |

## 0.7 Portée et non-portée

Dans la portée V1.0 :

```text
- mod Forge 1.20.1 chargeable, client et serveur dédié
- bibliothèque native Rust chargée par la JVM
- pipeline d'assets 3D (glTF 2.0/GLB, OBJ, STL) vers format interne A3D
- scene graph hiérarchique, sockets, LOD, états de node
- moteur physique générique : rigid bodies, colliders, joints, requêtes spatiales
- matériaux physiques avec propriétés mécaniques complètes
- véhicules à roues génériques (moteur, transmission, différentiel, direction,
  freinage, aérodynamique, surfaces portantes)
- solveur d'impacts énergétique
- DÉFORMATION CONTINUE DE GÉOMÉTRIE : élastique, plastique, structurelle,
  avec 5 niveaux de qualité, sur GPU et CPU
- intégrité structurelle, rupture, détachement, débris
- réparation et restauration multi-niveaux
- usure de surface, décalques, matériaux de dommage
- animation squelettique, de nodes, procédurale, et couplage complet avec
  la physique, la déformation et les dégâts
- solveur de particules unifié : tissu, cordes, câbles, filets, corps souples,
  avec trois modes d'autorité
- système d'attache entre assemblies
- rendu PBR avec environnement synthétisé, ombres propres, décalques,
  parallax, occlusion culling logiciel, instancing, batching, skinning et
  déformation GPU, deux backends
- synchronisation client/serveur autoritative serveur, incluant la déformation
- persistance compacte de tout état non dérivable
- API publique versionnée et contenu 100 % data-driven
- gouverneur de qualité, budgets, dégradation progressive
- outillage : commandes, debug renderer, benchmarks, CLI, addon Blender
- coexistence testée avec RUSTFORGE-X
```

Hors portée V1.0 (liste exhaustive et motivée en PARTIE 36.3) :

```text
- support Fabric / NeoForge / autres versions de Minecraft
- import FBX et Collada natif
- simulation de fluides
- pipeline HDR de sortie et post-processing plein écran
- global illumination, ray tracing
- remplacement du renderer de terrain ou de l'éclairage vanilla
- redistribution de Minecraft, Forge ou d'assets tiers
```

---

# PARTIE 1 : VISION, OBJECTIFS, PRINCIPES DIRECTEURS

## 1.1 Résumé exécutif

AXION ENGINE est un **moteur 3D, physique, de déformation et de simulation générique embarqué dans Minecraft**, exposé sous forme de framework.

Il n'est pas un mod de contenu. Il fournit **l'infrastructure** permettant à d'autres — y compris à des créateurs sans compétence Java — de définir des objets 3D animés, physiquement simulés et **réellement déformables**, très au-delà de ce que permettent les systèmes vanilla.

```text
                        Minecraft 1.20.1 + Forge 47.x
                                     |
                            +--------+--------+
                            |   AXION ENGINE  |
                            +--------+--------+
                                     |
  +-----------+-----------+----------+----------+-----------+-----------+
  |           |           |          |          |           |           |
Assets    Scene graph  Physique   Impacts   Déformation  Animation    Rendu
GLB/OBJ   nodes /      rigid      énergie   champs /     squelette   PBR /
/STL/A3D  sockets      bodies     & dommage lattices /   / procédural ombres /
                       joints               structure                décalques
  |           |           |          |          |           |           |
  +-----------+-----------+----------+----------+-----------+-----------+
                                     |
                    Particules (tissu, cordes, câbles, filets, soft)
                                     |
                        API publique + définitions JSON
                                     |
   véhicules, machines, mobs, créatures, meubles, items 3D, blocs complexes,
   vêtements, structures, objets destructibles, équipements, ...
```

## 1.2 Ce qu'AXION est et n'est pas

| AXION EST | AXION N'EST PAS |
|---|---|
| un framework générique de simulation 3D et de déformation | un mod de voitures |
| un moteur physique et de dommage intégré à Minecraft | un remplacement du moteur de Minecraft |
| un pipeline d'assets 3D | un éditeur 3D |
| un renderer PBR additif dédié aux objets AXION | un remplacement du renderer de Minecraft |
| une API publique versionnée | une bibliothèque de contenu |
| indépendant de RUSTFORGE-X | isolé de RUSTFORGE-X |
| un moteur autoritatif serveur | un moteur pair-à-pair ou lockstep |

## 1.3 Objectifs

| ID | Objectif |
|---|---|
| R-010 | Définir un objet 3D physique complet **sans écrire une ligne de Java** (asset + JSON) |
| R-011 | Permettre à un mod tiers d'étendre le moteur via une API publique stable |
| R-012 | **Produire de vrais dégâts physiques et visuels** : un choc doit cabosser réellement la géométrie, progressivement, localement, de façon permanente ou élastique selon le matériau |
| R-013 | Rendre le système de dommage **entièrement générique** : carrosseries, panneaux, structures, machines, blocs, créatures, objets souples — aucune logique par type de contenu |
| R-014 | Lier les dégâts aux **événements physiques réels** (énergie, masse effective, normale, aire), jamais à une variable abstraite isolée |
| R-015 | Simuler N objets physiques et déformables avec un coût CPU/GPU **borné et configurable**, en dégradant proprement |
| R-016 | Fournir un rendu moderne (PBR, normal/roughness/metallic/AO/emissive, décalques, ombres propres) cohérent avec Minecraft |
| R-017 | Fonctionner en serveur dédié sans aucune dépendance au code client |
| R-018 | Ne jamais corrompre un monde ; le retrait du mod laisse le monde chargeable |
| R-019 | Ne jamais faire planter l'instance à cause d'un asset, d'une définition, d'un paquet ou d'un NBT hostile |
| R-020 | Fonctionner identiquement avec et sans RUSTFORGE-X installé |
| R-021 | Rendre toute décision de dégradation et tout niveau de qualité observables et explicables |
| R-022 | Fournir des mesures reproductibles pour toute affirmation de performance |
| R-023 | Garantir que l'état de dommage et de déformation survit à la sauvegarde, au redémarrage, à la reconnexion et au changement de dimension |

## 1.4 Principes directeurs

| ID | Principe | Conséquence normative |
|---|---|---|
| P-01 | **Générique d'abord** | aucune branche conditionnelle sur un nom de contenu, de véhicule ou de mod dans le moteur (INV-01) |
| P-02 | **Additif** | AXION n'altère aucun comportement vanilla existant |
| P-03 | **Autorité serveur** | la vérité physique, structurelle et plastique est sur le serveur (INV-02) |
| P-04 | **Thread autoritatif intouchable** | aucune mutation d'état Minecraft hors du thread autoritatif (INV-03) |
| P-05 | **Frontière FFI par lot** | jamais un appel FFI par élément (INV-04) |
| P-06 | **Budget avant fonctionnalité** | tout sous-système a un budget CPU, GPU si applicable, mémoire, un comportement en surcharge et un fallback |
| P-07 | **Niveaux de qualité plutôt que suppression** | une fonctionnalité coûteuse est graduée (Q-0..Q-4), jamais retirée |
| P-08 | **Échec confiné** | un asset, un objet ou une frame défaillants ne dégradent que leur périmètre |
| P-09 | **Aucune panique traversante** | aucune panic Rust ne traverse la frontière FFI (INV-05) |
| P-10 | **Données avant code** | tout contenu est déclaratif ; le code n'est requis que pour étendre le moteur |
| P-11 | **Indépendance** | aucun système d'AXION ne nécessite RUSTFORGE-X (INV-06) |
| P-12 | **Isolation des API tierces** | toute API Forge/Minecraft passe par une couche d'abstraction unique |
| P-13 | **Mesure ou silence** | aucun chiffre de performance publié sans fichier de résultats généré |
| P-14 | **Séparation visuel / collision** | la géométrie visuelle déformée et la géométrie de collision sont deux représentations distinctes, couplées par une politique explicite et budgétée (INV-13) |
| P-15 | **Reconstruction plutôt que réplication** | ce que le client peut recalculer de façon déterministe n'est pas transmis (INV-15) |

## 1.5 Limite fondamentale assumée

AXION s'exécute **à l'intérieur** de Minecraft :

```text
- le tick serveur est à 20 Hz et son état est mono-thread autoritatif
- le rendu passe par un contexte OpenGL détenu par Minecraft, framebuffer LDR
- les mods de shaders peuvent prendre le contrôle du pipeline
- le réseau passe par le protocole Minecraft/Forge
- la mémoire Java est gérée par la JVM
```

Conséquence normative : AXION borne son coût, gradue sa qualité, dégrade proprement et mesure tout ce qu'il fait. Il ne promet aucune performance non mesurée.

## 1.6 Règle d'or

```text
Si AXION ne peut pas prouver qu'une opération est sûre, il ne l'effectue pas.
Si AXION ne peut pas tenir son budget, il baisse son niveau de qualité de façon
visible et réversible, plutôt que de faire chuter le TPS ou le framerate.
Si une fonctionnalité est difficile, AXION la gradue ; il ne la supprime pas.
Si AXION échoue, il échoue localement, bruyamment dans les logs, et
silencieusement pour le reste du jeu.
```

---
# PARTIE 2 : ARCHITECTURE GLOBALE ET INVENTAIRE DES COMPOSANTS

## 2.1 Vue en couches

```text
+---------------------------------------------------------------------------+
| L6  OUTILS, GOUVERNANCE ET SURFACES                                       |
|     API publique (C-70)   Commandes (C-71)   Bench (C-72)                 |
|     Overlay diagnostics (C-73)  CLI (C-74)  Addon Blender (C-75)          |
|     Bridge RUSTFORGE-X optionnel (C-76)   Gouverneur de qualité (C-77)    |
+---------------------------------------------------------------------------+
| L5  RENDU (CLIENT UNIQUEMENT)                                             |
|     Backend NATIVE_GL (C-60)      Backend VANILLA_CONSUMER (C-61)         |
|     GPU Resources (C-62)          Matériaux & Shaders (C-63)              |
|     Culling & LOD (C-64)          Instancing & Batching (C-65)            |
|     Skinning GPU (C-66)           Debug Renderer (C-67)                   |
|     Déformation GPU (C-68)        Décalques & surfaces (C-69)             |
|     Ombres AXION (C-80)           Sonde d'environnement / IBL (C-81)      |
|     Occlusion logicielle (C-82)   Effets intégrés & SSR (C-83)            |
+---------------------------------------------------------------------------+
| L4  INTÉGRATION MINECRAFT                                                 |
|     AxionEntity (C-50)   Network Sync (C-51)   Persistance (C-52)         |
|     Interaction & sièges (C-53)  Bloc & BlockEntity (C-54)  Item 3D (C-55)|
+---------------------------------------------------------------------------+
| L3  SIMULATION (RUST)                                                     |
|     Scene Graph (C-30)      Physics World (C-31)   Collider Builder (C-32)|
|     Vehicles (C-33)         Joints (C-34)          Damage Model (C-35)    |
|     Particle Solver (C-36)  Animation (C-37)       World Collision (C-38) |
|     Spatial Queries (C-39)  Simulation Scheduler (C-40)                   |
|     Impact Solver (C-41)    Deformation Engine (C-42)                     |
|     Structural Integrity (C-43)  Fracture & Detachment (C-44)             |
|     Collider Refit (C-45)   Repair (C-46)                                 |
|     Surface State & Wear (C-47)  Attachment System (C-48)                 |
+---------------------------------------------------------------------------+
| L2  ASSETS                                                                |
|     Orchestrateur (C-20)   Importers (C-21)   Validator (C-22)            |
|     Optimizer (C-23)       Conteneur A3D (C-24)   Cache (C-25)            |
|     Textures & matériaux (C-26)  Definitions (C-27)                       |
|     Compilateur de déformation & structure (C-28)                         |
+---------------------------------------------------------------------------+
| L1  RUNTIME NATIF                                                         |
|     Core & handles (C-10)  Math (C-11)   Job System (C-12)                |
|     Mémoire & arènes (C-13)  Pont FFI (C-14)  Télémétrie (C-15)           |
|     Noyau déterministe (C-16)                                             |
+---------------------------------------------------------------------------+
| L0  ANCRAGE JVM                                                           |
|     Forge Integration (C-01)  Bootstrap (C-02)  Native Loader (C-03)      |
|     Configuration (C-04)      Diagnostics (C-05)                          |
+---------------------------------------------------------------------------+
```

## 2.2 Inventaire normatif des composants

| ID | Composant | Langage | Couche | Côté | Maturité V1.0 | Jalon |
|---|---|---|---|---|---|---|
| C-01 | Forge Integration | Java | L0 | both | STABLE | M0 |
| C-02 | Bootstrap | Java | L0 | both | STABLE | M0 |
| C-03 | Native Loader | Java | L0 | both | STABLE | M0 |
| C-04 | Configuration | Java + Rust | L0 | both | STABLE | M0 |
| C-05 | Diagnostics & Logging | Java + Rust | L0 | both | STABLE | M0 |
| C-10 | Native Core (handles, erreurs) | Rust | L1 | both | STABLE | M0 |
| C-11 | Math | Rust | L1 | both | STABLE | M0 |
| C-12 | Job System | Rust | L1 | both | STABLE | M1 |
| C-13 | Memory / Arenas | Rust | L1 | both | STABLE | M0 |
| C-14 | FFI Bridge | Java + Rust | L1 | both | STABLE | M0 |
| C-15 | Telemetry natif | Rust | L1 | both | STABLE | M1 |
| C-16 | Noyau déterministe | Rust | L1 | both | STABLE | M1 |
| C-20 | Asset Orchestrator | Java | L2 | both | STABLE | M1 |
| C-21 | Importers (glTF/GLB, OBJ, STL) | Rust | L2 | both | STABLE | M1 |
| C-22 | Asset Validator | Rust | L2 | both | STABLE | M1 |
| C-23 | Asset Optimizer (LOD, tangentes, cache) | Rust | L2 | both | STABLE | M2 |
| C-24 | Conteneur A3D | Rust + Java | L2 | both | STABLE | M1 |
| C-25 | Asset Cache | Rust + Java | L2 | both | STABLE | M2 |
| C-26 | Textures & Matériaux | Java | L2 | client | STABLE | M3 |
| C-27 | Definitions data-driven | Java | L2 | both | STABLE | M2 |
| C-28 | Compilateur de déformation & structure | Rust | L2 | both | STABLE | M6 |
| C-30 | Scene Graph | Rust | L3 | both | STABLE | M2 |
| C-31 | Physics World | Rust | L3 | server | STABLE | M3 |
| C-32 | Collider Builder | Rust | L3 | both | STABLE | M3 |
| C-33 | Vehicle System | Rust | L3 | server | STABLE | M5 |
| C-34 | Joints & Constraints | Rust | L3 | server | STABLE | M4 |
| C-35 | Damage Model | Rust | L3 | server | STABLE | M6 |
| C-36 | Particle Solver (tissu, cordes, câbles, filets, soft) | Rust | L3 | both | STABLE (VISUAL, SERVER_SIMPLE) / EXPERIMENTAL (SERVER_FULL, auto-collision, déchirure) | M8 |
| C-37 | Animation System | Rust | L3 | both | STABLE | M4 |
| C-38 | World Collision Provider | Java + Rust | L3 | server | STABLE | M3 |
| C-39 | Spatial Queries | Rust | L3 | both | STABLE | M3 |
| C-40 | Simulation Scheduler | Rust | L3 | both | STABLE | M3 |
| C-41 | Impact Solver | Rust | L3 | server | STABLE | M6 |
| C-42 | Deformation Engine | Rust | L3 | both (autorité serveur) | STABLE | M6 |
| C-43 | Structural Integrity | Rust | L3 | server | STABLE | M7 |
| C-44 | Fracture & Detachment | Rust | L3 | server | STABLE | M7 |
| C-45 | Collider Refit | Rust | L3 | server | STABLE | M6 |
| C-46 | Repair System | Rust + Java | L3 | server | STABLE | M7 |
| C-47 | Surface State & Wear | Rust | L3 | both | STABLE | M9 |
| C-48 | Attachment System | Rust + Java | L3 | server | STABLE | M5 |
| C-50 | Axion Entity | Java | L4 | both | STABLE | M2 |
| C-51 | Network Sync | Java + Rust | L4 | both | STABLE | M4 |
| C-52 | Persistance | Java + Rust | L4 | server | STABLE | M4 |
| C-53 | Interaction & Sièges | Java | L4 | both | STABLE | M5 |
| C-54 | Bloc & BlockEntity 3D | Java | L4 | both | STABLE | M10 |
| C-55 | Item 3D | Java | L4 | client | STABLE | M10 |
| C-60 | Backend NATIVE_GL | Java | L5 | client | STABLE | M3 |
| C-61 | Backend VANILLA_CONSUMER | Java | L5 | client | STABLE | M3 |
| C-62 | GPU Resource Manager | Java | L5 | client | STABLE | M3 |
| C-63 | Matériaux & Shaders | Java | L5 | client | STABLE | M3 |
| C-64 | Culling & LOD | Rust + Java | L5 | client | STABLE | M4 |
| C-65 | Instancing & Batching | Java | L5 | client | STABLE | M4 |
| C-66 | Skinning GPU | Java + Rust | L5 | client | STABLE | M4 |
| C-67 | Debug Renderer | Java | L5 | client | STABLE | M3 |
| C-68 | Déformation GPU | Java + Rust | L5 | client | STABLE | M6 |
| C-69 | Décalques & états de surface (rendu) | Java + Rust | L5 | client | STABLE | M9 |
| C-70 | API publique `axion-api` | Java | L6 | both | STABLE | M2 |
| C-71 | Commandes `/axion` | Java | L6 | both | STABLE | M1 |
| C-72 | Benchmark Harness | Java + Rust + scripts | L6 | both | STABLE | M2 |
| C-73 | Overlay diagnostics | Java | L6 | client | STABLE | M5 |
| C-74 | CLI `axion-cli` | Rust | L6 | outil | STABLE | M2 |
| C-75 | Addon Blender | Python | L6 | outil | STABLE | M9 |
| C-76 | Bridge RUSTFORGE-X | Java | L6 | both | STABLE | M11 |
| C-77 | Gouverneur de qualité | Rust + Java | L6 | both | STABLE | M5 |
| C-80 | Ombres AXION | Java + Rust | L5 | client | STABLE | M9 |
| C-81 | Sonde d'environnement & IBL synthétique | Java + Rust | L5 | client | STABLE | M9 |
| C-82 | Occlusion culling logiciel | Rust | L5 | client | STABLE | M9 |
| C-83 | Effets intégrés (tone mapping, SSR) | Java | L5 | client | STABLE (tone mapping) / EXPERIMENTAL (SSR) | M9 |

## 2.3 Graphe de dépendances

```text
C-01 Forge Integration
 └─> C-02 Bootstrap
      ├─> C-04 Configuration ──> C-77 Gouverneur de qualité
      ├─> C-03 Native Loader ──> C-14 FFI ──> C-10 Core
      │                                        ├─> C-11 Math ──> C-16 Noyau déterministe
      │                                        ├─> C-13 Memory
      │                                        ├─> C-12 Jobs
      │                                        └─> C-15 Telemetry
      ├─> C-05 Diagnostics
      └─> C-76 Bridge RUSTFORGE-X (optionnel, jamais requis)

C-20 Asset Orchestrator
 ├─> C-21 Importers ─> C-22 Validator ─> C-23 Optimizer ─> C-28 Deformation Compiler ─> C-24 A3D
 ├─> C-25 Cache
 ├─> C-26 Textures & matériaux        (client)
 └─> C-27 Definitions

C-40 Simulation Scheduler
 ├─> C-30 Scene Graph
 ├─> C-31 Physics World ─> C-32 Collider Builder ─> C-24 A3D
 │        ├─> C-34 Joints
 │        ├─> C-33 Vehicles
 │        ├─> C-38 World Collision
 │        ├─> C-39 Queries
 │        └─> C-48 Attachment
 ├─> C-41 Impact Solver ─> C-35 Damage Model
 │                          ├─> C-42 Deformation Engine ─> C-16 Noyau déterministe
 │                          │        └─> C-45 Collider Refit ─> C-31
 │                          ├─> C-43 Structural Integrity ─> C-44 Fracture & Detachment
 │                          └─> C-47 Surface State & Wear
 ├─> C-46 Repair (inverse de C-42, C-43, C-35, C-47)
 ├─> C-36 Particle Solver
 └─> C-37 Animation

C-50 Axion Entity ─> C-51 Network ─> C-52 Persistance
                 └─> C-53 Interaction

Rendu (client) : C-60 | C-61
   ├─> C-62 GPU Resources    ├─> C-63 Shaders     ├─> C-64 Culling/LOD ─> C-82 Occlusion
   ├─> C-65 Instancing       ├─> C-66 Skinning    ├─> C-68 Déformation GPU
   ├─> C-69 Décalques        ├─> C-80 Ombres      ├─> C-81 Sonde/IBL
   ├─> C-83 Effets           └─> C-67 Debug
```

Aucune dépendance cyclique n'est autorisée. Le graphe est vérifié mécaniquement (T-004 : ArchUnit côté Java, test de graphe de modules côté Rust).

## 2.4 Modèle de threads

```text
+---------------------------------------------------------------------+
| THREAD AUTORITATIF (Server thread | Client main/render thread)       |
|  - exécute Minecraft, Forge, les autres mods                         |
|  - exécute les hooks AXION (submit / collect / apply)                |
|  - SEUL autorisé à muter l'état Minecraft (INV-03)                   |
|  - SEUL autorisé à émettre des commandes OpenGL (INV-12)             |
+---------------------------------------------------------------------+
        | submit (buffer direct + 1 appel FFI)   ^ résultats (buffer direct)
        v                                        |
+---------------------------------------------------------------------+
| AXION WORKER POOL (Rust, N = clamp(cores-2, 1, config.max_workers))  |
|  - "axion-worker-<i>", daemon, priorité NORM-1                       |
|  - physique, impacts, déformation, structure, animation, particules, |
|    culling, occlusion, préparation de rendu                          |
|  - NE DOIT PAS appeler la JVM (aucune JNIEnv attachée) (INV-07)      |
+---------------------------------------------------------------------+
+---------------------------------------------------------------------+
| AXION ASSET THREAD (1, priorité MIN, "axion-assets")                 |
|  - import, validation, optimisation, compilation de déformation,     |
|    écriture de cache ; ne rappelle jamais Java                       |
+---------------------------------------------------------------------+
+---------------------------------------------------------------------+
| AXION WATCHDOG (1, priorité MAX, "axion-watchdog")                   |
|  - budgets, blocages, fuites ; déclenche dégradation et mode SAFE    |
+---------------------------------------------------------------------+
```

- R-030 : aucun thread AXION créé avant `FMLCommonSetupEvent` ; tous daemon, préfixe `axion-`.
- R-031 : à l'arrêt, jointure avec timeout de 5 s puis abandon journalisé (`E-1050`).
- R-032 : le pool de workers NE DOIT PAS attacher de `JNIEnv` ; communication exclusivement par mémoire partagée et sondage depuis Java (INV-07).

## 2.5 Cycle de vie d'un tick serveur

```text
TICK_BEGIN  (ServerTickEvent PRE, priorité HIGHEST)
  | C-01 ouvre la fenêtre de tick, incrémente l'epoch
  | C-38 publie les deltas de collision monde (blocs modifiés)
  | C-50 publie les entrées de contrôle validées, les commandes d'API,
  |      les dégâts d'origine Minecraft (explosions, projectiles, feu)
  | C-40 axion_sim_submit(...)                       -> 1 appel FFI
  v
PHASE_VANILLA (tick Minecraft + autres mods)
  | workers Rust : 1..N sous-pas de simulation, puis chaîne de dommage
  v
TICK_COLLECT  (ServerTickEvent POST, priorité LOWEST)
  | C-40 axion_sim_collect(deadline_ns)              -> 1 appel FFI
  |   -> états de bodies, événements, deltas de déformation, ruptures,
  |      détachements, refits de collider, états de surface
  | C-50 applique transforms, sockets, événements (thread autoritatif)
  | C-44 crée/supprime les entités de débris via l'API Minecraft
  | C-51 émet les snapshots et les événements réseau dus à ce tick
  | C-15 collecte les métriques du tick ; C-77 met à jour les niveaux de qualité
  v
TICK_END
```

## 2.6 Cycle de vie d'une frame client

```text
FRAME_BEGIN (RenderLevelStageEvent.Stage.AFTER_SKY)
  | C-40 interpolation (alpha = partialTick) ; C-36 pas de particules visuelles
  | C-81 met à jour la sonde d'environnement si due
  | C-82 rastérise le tampon d'occlusion logiciel (si Q >= MEDIUM)
  | C-64 axion_render_prepare(camera, frustum, budget)  -> 1 appel FFI
  |     -> instances visibles triées, LOD, matrices de nodes, palettes de
  |        skinning, pages de champs de déformation, listes de décalques
  v
STAGE AFTER_SKY (juste après)      -> C-80 passe d'ombre AXION (depth only)
STAGE AFTER_ENTITIES               -> C-60/C-61 passes opaque, cutout, émissive
STAGE AFTER_TRANSLUCENT_BLOCKS     -> C-60/C-61 passe translucide triée
STAGE AFTER_PARTICLES              -> C-67 overlays de debug si activés
  v
FRAME_END
  | C-15 métriques de frame ; C-62 recyclage GPU ; C-77 ajustement de qualité
```

## 2.7 Séparation client / serveur

| Sous-système | Serveur dédié | Client |
|---|---|---|
| Physique rigid body | autoritative | non simulée ; interpolation des snapshots |
| Physique véhicule | autoritative | prédiction du seul véhicule piloté |
| Impacts et calcul de dommage | **autoritatif exclusif** | jamais |
| Champ de déformation plastique | **autoritatif** | reconstruit par le noyau déterministe (C-16) depuis les impacts reçus |
| Champ de déformation élastique | calculé si un collider ou un socket en dépend | calculé intégralement (visuel) |
| Intégrité structurelle, rupture, détachement | **autoritatif exclusif** | reçoit les événements |
| Refit de collider | oui | seulement pour le véhicule prédit |
| Usure de surface (rayures, saleté, brûlure) | autoritative, quantifiée | reconstruite depuis les événements |
| Décalques | jamais | oui |
| Particules (tissu/corde) mode VISUAL | jamais | oui |
| Particules mode SERVER_SIMPLE / SERVER_FULL | autoritative | interpolée |
| Animation squelettique | échantillonnée si un socket, un collider ou une déformation en dépend | complète |
| Culling, occlusion, LOD, ombres, IBL | jamais | oui |
| Rendu, textures, shaders | jamais chargés | oui |
| Sections A3D chargées | `HEAD NODE GEOM PHYS SKEL ANIM PART DEFM STRC SOCK META` | toutes |

- R-040 : aucune classe de `dev.axion.client.**` référencée depuis du code exécuté sur serveur dédié (T-010).
- R-041 : le serveur ignore les sections purement visuelles (`MATL TEXR LODM DECL`).
- R-042 : le serveur charge la section `DEFM` (régions de déformation) car la déformation plastique est autoritative et pilote le refit de collider.

## 2.8 Chaîne de dommage — vue d'ensemble

Cette chaîne est le cœur fonctionnel ajouté par la révision 2. Elle est **entièrement générique** et ne connaît aucun type de contenu.

```text
 (1) CONTACT PHYSIQUE                      C-31
     point, normale, impulsion, vitesses relatives, masses, matériaux
        |
        v
 (2) SOLVEUR D'IMPACT                      C-41
     énergie absorbée, masse effective, aire de contact, direction,
     composantes normale et tangentielle, part et zone touchées
        |
        +---------------------------------------------------+
        v                                                   v
 (3) MODÈLE DE DOMMAGE                     C-35        (3') USURE DE SURFACE   C-47
     dommage structurel + dommage visuel                rayure, éraflure,
     par part, par zone, avec multiplicateurs           saleté, brûlure
        |                                                   |
        +----------------------+                            v
        v                      v                       décalques (C-69)
 (4) DÉFORMATION               (5) INTÉGRITÉ STRUCTURELLE   C-43
     C-42                          intégrité des liaisons, propagation
     champ élastique + plastique   |
     par région, quantifié         v
        |                      (6) RUPTURE / DÉTACHEMENT    C-44
        |                          nouvelle assembly, débris, joints cassés
        v                          |
 (7) REFIT DE COLLIDER   C-45 <----+
     déformation des points d'enveloppe, re-hull budgété
        |
        v
 (8) RENDU                C-68 / C-69 / C-60
     déplacement en vertex shader, normales par gradient analytique,
     décalques, matériaux de dommage
        |
        v
 (9) RÉSEAU               C-51        (10) PERSISTANCE     C-52
     événements d'impact + empreinte      champ quantifié compressé,
     de champ ; instantané si divergence   intégrité, états de part
```

Chaque étape est spécifiée en PARTIE 13 à 16, avec son budget, son niveau de qualité, son fallback et ses tests.

---
# PARTIE 3 : MODÈLE DE DONNÉES CANONIQUE

Toutes les structures sont définies **une seule fois**, dans le crate `ax-model`, et projetées vers Java par génération de code (`tools/codegen/gen-java-model`). Toute divergence est une erreur de build (T-005).

Règles générales :

- R-100 : toute structure traversant la frontière FFI est `#[repr(C)]`, sans pointeur brut, sans champ de taille variable.
- R-101 : toute structure persistée ou transmise est sérialisée en format binaire explicite documenté, jamais par un format implicite.
- R-102 : unités SI, espace Minecraft : 1 unité = 1 bloc = 1 mètre pour les longueurs, les tailles, les contacts et tout ce qui est proche, Y vers le haut, repère main droite, radians, kilogrammes, secondes, joules, pascals ; le déplacement d'un ensemble éloigné de tout se divise par l'échelle des distances de sa dimension (CAP-113, 1 par défaut ; ADR-207 D5, amendement A110). « Éloigné de tout » se juge sur **tout voisin de la dimension**, quelle que soit la grappe qui le porte, et sur le **relief des chunks chargés** : pour chaque chunk chargé d'une dimension à l'échelle, Java donne une colonne prudente, la boîte du chunk du bas du monde au-dessus de son plus haut bloc qui arrête le mouvement, fluides exclus (opcode `SET_TERRAIN_COLUMNS`, 71, ABI 64) ; un chunk non chargé n'a pas de colonne. Le monde prédit d'un client juge de même ce que le client connaît : ses chunks, et les autres assemblies posées en proxies jusqu'à `far` (amendement A178). Une assembly peut porter **sa propre échelle** (CAP-117, `Assembly.setDistanceScale`, opcode `SET_ASSEMBLY_DISTANCE_SCALE` 72, ABI 65) : mêmes bornes, axes et bande, elle **remplace** pour elle celle de sa dimension (1 l'en exempte) ; plusieurs causes, la plus petite échelle l'emporte ; un ensemble attaché prend la plus petite des échelles de ses membres à la distance de son plus proche voisin, si bien qu'un membre sans échelle le tient à 1 ; elle suit l'assembly d'une grappe à l'autre, se garde dans `axion:dscale`, s'annonce aux clients dans les données d'entité (protocole 35) et fait compter le relief de sa dimension (amendement A181). Un réglage qui laisse un ensemble **sans échelle** — le retrait de la dernière échelle propre dans une dimension qui n'en a pas, ou l'exemption (échelle de 1) — rend 1 au rapport (`Assembly.distanceScale()`, l'échelle du snapshot) dès le tick suivant, même quand plus rien ne se juge dans le monde ou que l'ensemble dort (amendement A392).
- R-103 : `f32` pour tout ce qui traverse la frontière, sauf les positions monde en `f64`.

## 3.1 DM-01 : identifiants

```rust
#[repr(C)] pub struct AssetId(pub u64);   // FNV-1a 64 de "namespace:path"

#[repr(C)]
#[derive(Copy, Clone, PartialEq, Eq)]
pub struct Handle { pub index: u32, pub generation: u32 }   // generation 0 = invalide

pub type BodyHandle = Handle;      pub type AssemblyHandle = Handle;
pub type AssetHandle = Handle;     pub type ColliderHandle = Handle;
pub type JointHandle = Handle;     pub type ParticleSetHandle = Handle;
pub type RegionHandle = Handle;    pub type AttachmentHandle = Handle;
```

- R-110 : invalidation par incrément de `generation` à la libération ; accès périmé = `E-2001`, sans effet de bord.
- R-111 : `AssetId(0)` et `Handle{0,0}` sont réservés à « absent ».
- R-112 : les collisions de hash sont détectées à la compilation (`E-3010`).

## 3.2 DM-02 : Transform

```rust
#[repr(C)] pub struct Transform { pub translation: [f32;3], pub rotation: [f32;4], pub scale: [f32;3] }
#[repr(C)] pub struct WorldTransform { pub position: [f64;3], pub rotation: [f32;4] }
```

- R-120 : le scale non uniforme est autorisé sur les nodes de rendu, **interdit** sur un node portant un collider (`E-3020`).
- R-121 : tout quaternion externe est renormalisé ; norme hors `[0.9, 1.1]` = `E-2010`.

## 3.3 DM-03 : Node

```rust
#[repr(C)]
pub struct NodeDesc {
    pub name_hash: u64,
    pub parent:    u32,          // u32::MAX = racine
    pub local:     Transform,
    pub flags:     u32,          // NodeFlags
    pub mesh:      u32,          // u32::MAX = aucun
    pub collider:  u32,
    pub bone:      u32,
    pub part:      u16,          // u16::MAX = aucune
    pub region:    u16,          // région de déformation, u16::MAX = aucune
    pub lod_mask:  u8,
    pub state:     u8,           // NodeStateSource (voir 9.2)
    pub _pad:      [u8;2],
}

bitflags! { pub struct NodeFlags: u32 {
    const VISIBLE = 1<<0;  const SOCKET = 1<<1;  const WHEEL = 1<<2;   const SEAT = 1<<3;
    const LIGHT   = 1<<4;  const DETACHABLE = 1<<5;  const ANIMATED = 1<<6;
    const PHYSICS_DRIVEN = 1<<7;  const HIDDEN_IN_FIRST_PERSON = 1<<8;  const NO_CULL = 1<<9;
    const EMISSIVE = 1<<10; const DEFORMABLE = 1<<11; const INTERNAL = 1<<12;
    const REVEALED_ON_DAMAGE = 1<<13; const CLOTH_ANCHOR = 1<<14; const DECAL_TARGET = 1<<15;
    const SHADOW_CASTER = 1<<16; const NO_DEFORM_NORMALS = 1<<17;
}}
```

`INTERNAL` + `REVEALED_ON_DAMAGE` permettent de modéliser les éléments internes (moteur, structure, câblage) apparaissant lorsque la pièce qui les couvre est déformée ou détruite (exigence 3 de la révision).

- R-130 : hiérarchie stockée en ordre topologique (parent avant enfant), vérifié à la compilation (`E-3021`).
- R-131 : profondeur maximale 32 (`E-3022`) ; R-132 : 4096 nodes par asset (`E-3023`).

## 3.4 DM-04 : Mesh et vertex

```rust
#[repr(C)]
pub struct MeshDesc {
    pub vertex_offset: u32, pub vertex_count: u32,
    pub index_offset:  u32, pub index_count:  u32,
    pub material: u16, pub lod: u8, pub flags: u8,     // SKINNED, DOUBLE_SIDED, TRANSPARENT, DEFORMABLE
    pub aabb_min: [f32;3], pub aabb_max: [f32;3],
    pub region:   u16,                                  // région de déformation dominante
    pub _pad:     u16,
}

/// Format de vertex canonique, entrelacé, 48 octets, aligné 4. FIGÉ EN V1.0.
#[repr(C)]
pub struct Vertex {
    pub position: [f32;3],   // 12
    pub normal:   [i8;4],    // 4
    pub tangent:  [i8;4],    // 4  (w = signe du bitangent)
    pub uv0:      [u16;2],   // 4  UNORM16
    pub uv1:      [u16;2],   // 4  UNORM16 (lightmap / AO / second jeu)
    pub color:    [u8;4],    // 4
    pub bones:    [u8;4],    // 4
    pub weights:  [u8;4],    // 4  UNORM8, somme = 255
    pub region:   u8,        // 1  index de région de déformation (255 = aucune)
    pub def_w:    u8,        // 1  poids de déformation UNORM8 (rigidité locale)
    pub _pad:     [u8;6],    // 6  réservé, à zéro
}                            // total 48
```

- R-140 : format de vertex **unique et figé**. `region` et `def_w` remplacent 2 octets de la zone réservée de la révision 1 : la taille et l'alignement sont inchangés.
- R-141 : `def_w` encode le poids de déformation par sommet (0 = totalement rigide, 255 = pleinement déformable). Il provient des vertex groups Blender (PARTIE 8) ou d'un calcul par défaut.
- R-142 : UV ramenés dans `[0,1]` par l'optimizer. Un triangle hors `[-8,9]` avant normalisation est repris à l'import par un décalage entier pair, sans effet à l'écran, et l'auteur en est averti (ADR-159) ; seule une valeur non finie reste `E-3030`.
- R-143 : plafonds par asset : 2 000 000 vertices, 6 000 000 indices (`E-3031`).

## 3.5 DM-05 : MaterialDesc (rendu)

```rust
#[repr(C)]
pub struct MaterialDesc {
    pub name_hash:       u64,
    pub albedo_tex:      u16, pub normal_tex: u16, pub orm_tex: u16, pub emissive_tex: u16,
    pub height_tex:      u16,      // parallax, u16::MAX = aucune
    pub damage_tex:      u16,      // masque de dommage (R = éraflure, G = déformation, B = brûlure, A = saleté)
    pub albedo_factor:   [f32;4],
    pub emissive_factor: [f32;3],
    pub metallic:        f32,
    pub roughness:       f32,
    pub occlusion_strength: f32,
    pub normal_scale:    f32,
    pub alpha_cutoff:    f32,
    pub parallax_scale:  f32,
    pub clearcoat:       f32,      // couche de vernis (carrosserie)
    pub clearcoat_roughness: f32,
    pub sheen:           f32,      // tissus
    pub anisotropy:      f32,      // métal brossé
    pub blend_mode:      u8,       // OPAQUE | CUTOUT | TRANSLUCENT
    pub cull_mode:       u8,       // BACK | NONE
    pub shading_model:   u8,       // PBR | PBR_CLEARCOAT | PBR_SHEEN | UNLIT | VANILLA_COMPAT
    pub _pad:            u8,
    pub flags:           u16,      // VERTEX_COLOR, TINTABLE, FULLBRIGHT, WEAR_ENABLED, DECAL_RECEIVER
    pub wear_profile:    u16,      // index de profil d'usure (C-47), u16::MAX = aucun
}
```

- R-150 : `TRANSLUCENT` implique tri par distance et exclusion du regroupement d'instances se recouvrant.
- R-151 : le modèle d'éclairage V1.0 est un **PBR metallic-roughness avec environnement synthétisé** (PARTIE 19.5, ADR-008).

## 3.6 DM-06 : Collider

```rust
#[repr(C)]
pub struct ColliderDesc {
    pub shape: ColliderShape,
    pub local: Transform,
    pub material: u16, pub group: u32, pub mask: u32,
    pub flags: u32,          // SENSOR, CCD_ENABLED, DAMAGE_ZONE, REFITTABLE, NO_REFIT
    pub density: f32,
    pub damage_zone: u16, pub part: u16,
    pub region: u16,         // région de déformation appliquée au refit
    pub hull_points_offset: u32, pub hull_points_count: u32,   // points sources pour le refit
}

#[repr(C, u32)]
pub enum ColliderShape {
    Sphere { radius: f32 },
    Box { half_extents: [f32;3] },
    Capsule { half_height: f32, radius: f32 },
    Cylinder { half_height: f32, radius: f32 },
    Cone { half_height: f32, radius: f32 },
    ConvexHull { points_offset: u32, points_count: u32 },
    TriMesh { vertices_offset: u32, vertices_count: u32, indices_offset: u32, indices_count: u32 },
    Heightfield { rows: u32, cols: u32, data_offset: u32, scale: [f32;3] },
    Compound { children_offset: u32, children_count: u32 },
}
```

- R-160 : `TriMesh` et `Heightfield` sont **interdits sur un body dynamique** (`E-2020`), y compris après déformation (INV-13).
- R-161 : un `ConvexHull` a entre 4 et 256 points après réduction (`E-3040`).
- R-162 : la décomposition convexe automatique est faite **à la compilation d'asset**, jamais au runtime.
- R-163 : `hull_points` est l'ensemble des points sources conservés pour permettre le refit après déformation (PARTIE 14.9). Il est plafonné à 256 points par collider.

## 3.7 DM-07 : PhysicsMaterial — modèle de matière étendu

```rust
#[repr(C)]
pub struct PhysicsMaterial {
    pub name_hash:           u64,
    // contact
    pub friction:            f32,   // [0, 2]
    pub restitution:         f32,   // [0, 1]
    pub rolling_friction:    f32,
    pub friction_combine:    u8, pub restitution_combine: u8,
    pub wet:                 u16,   // facteur du frottement mouillé, au millième, [50, 1000] ; 0 : non déclaré (= 1)
    // matière
    pub density:             f32,   // kg/m3
    pub hardness:            f32,   // [0,1] résistance à la rayure/éraflure
    pub stiffness:           f32,   // Pa (module apparent), pilote le rayon de déformation
    pub elasticity:          f32,   // [0,1] part du déplacement qui revient
    pub plasticity:          f32,   // [0,1] part du dépassement qui devient permanent
    pub yield_strength:      f32,   // Pa, seuil au-delà duquel la déformation devient plastique
    pub fracture_strength:   f32,   // Pa, seuil de rupture locale
    pub deformation_resistance: f32,// multiplicateur global [0.01, 100]
    pub max_strain:          f32,   // déformation relative maximale avant rupture [0,1]
    pub damping:             f32,   // amortissement du retour élastique
    pub fracture_energy:     f32,   // J/m², énergie spécifique de rupture (travail
                                    // de rupture par unité d'aire de liaison, Gc)
    pub hardness_pressure:   f32,   // Pa, dureté dynamique d'indentation
                                    // (Tabor : 3 x yield_strength si non déclarée)
    pub indenter_radius_ref: f32,   // m, rayon d'indenteur de référence (contact BLUNT)
    pub spread_factor:       f32,   // sans dimension [0.5, 8]
    pub thickness_spread:    f32,   // sans dimension [0, 20]
    pub damage_multiplier:   f32,   // multiplicateur de dommage reçu
    pub energy_absorption:   f32,   // [0,1] part de l'énergie convertie en dommage
    // surface
    pub scratch_resistance:  f32,   // [0,1]
    pub burn_threshold:      f32,   // J, énergie thermique avant marquage
    pub soil_rate:           f32,   // vitesse d'encrassement
    // audio / effets
    pub sound_group:         u32,
    pub particle_group:      u32,
    pub flags:               u32,   // BRITTLE, DUCTILE, SOFT, RIGID, FLAMMABLE, NON_DEFORMABLE
}
```

- R-170 : `BRITTLE` (fragile) désactive la plasticité et transforme tout dépassement en rupture ; `DUCTILE` privilégie la plasticité ; `SOFT` autorise de grandes déformations élastiques ; `NON_DEFORMABLE` exclut la matière du système de déformation (verre, chrome fin, pierre).
- R-171 : les matériaux physiques sont data-driven (`axion/physics_materials/*.json`, qu'un mod enregistre par l'API, ADR-162), avec héritage par `parent`, et une bibliothèque de base fournie (`axion:steel`, `axion:aluminium`, `axion:plastic`, `axion:glass`, `axion:rubber`, `axion:wood`, `axion:fabric`, `axion:stone`, `axion:flesh`). Cette bibliothèque est du **contenu de référence**, pas une exception codée en dur : AXION l'enregistre comme un addon enregistre son contenu (amendement A8).

## 3.8 DM-08 : BodyDesc et BodyState

```rust
#[repr(C)]
pub struct BodyDesc {
    pub body_type: u8, pub ccd: u8, pub can_sleep: u8, pub _pad: u8,
    pub mass: f32, pub center_of_mass: [f32;3], pub inertia: [f32;3],
    pub linear_damping: f32, pub angular_damping: f32, pub gravity_scale: f32,
    pub max_linear_vel: f32, pub max_angular_vel: f32,
}

#[repr(C)]
pub struct BodyState {
    pub handle: BodyHandle,
    pub position: [f64;3], pub rotation: [f32;4],
    pub lin_vel: [f32;3],  pub ang_vel: [f32;3],
    pub flags: u32,        // SLEEPING, TOUCHING_GROUND, IN_FLUID, CLAMPED, DEFORMED, DAMAGED,
                           // SUSPENDED : vitesses gelées, rendues au réveil (ADR-153 D4, R-1893)
}
```

- R-180 : `max_linear_vel` défaut 300 m/s, `max_angular_vel` 100 rad/s ; dépassement clampé, flag `CLAMPED`, journalisé au plus une fois par body et par minute. **La borne linéaire se règle** (ADR-211, amendement A125, CAP-107) : elle vaut la vitesse maximale effective de l'assembly, `min(plafond de sa dimension, la première présente de : vitesse forcée par l'API ; ligne de son sous-type puis de son type dans [vehicle_speeds] d'axion-server-overrides.toml ; physics.max_speed de sa definition ; 300 m/s)`, dans ]0 ; 299 792 458] m/s et positive en `f32` (amendement A127), la vitesse réelle et non celle en blocs (R-102) ; plusieurs causes de l'API : la plus petite ; le plafond d'une dimension vaut 680 m/s sans réglage, et se règle par le fichier de surcharges du serveur, puis l'API du mod de la dimension, puis son fichier de données. `SET_SPEED_LIMIT` la porte au natif (ABI 62), à chaque corps de l'assembly ; la borne angulaire ne change pas ; le plafond interne du solveur de `rapier` (400 m/s par défaut) vaut la plus grande borne des corps présents d'un monde, au moins 400 m/s, recalculée avant chaque pas (amendement A127) : il redescend quand l'engin rapide s'en va, et le monde prédit garde le même que le serveur pour leurs corps communs.
- R-181 : position NaN ou hors limites du monde → sommeil forcé, `E-2030`, retour au dernier état valide.

## 3.9 DM-09 : Assembly

```rust
#[repr(C)]
pub struct AssemblyDesc {
    pub asset: AssetId, pub kind: u16, pub flags: u32,
    pub spawn: WorldTransform, pub dimension: u64,
    pub owner_entity: i32, pub definition: u64,
    pub quality_hint: u8, pub _pad: [u8;3],
}

#[repr(u16)]
pub enum AssemblyKind {
    Static = 0, RigidObject = 1, Vehicle = 2, Articulated = 3,
    Character = 4, Visual = 5, Structure = 6, Machine = 7, SoftObject = 8,
}
```

- R-190 : plafonds par assembly : 64 bodies, 128 joints, 64 parts, 32 régions de déformation, 16 sièges, 8 ensembles de particules, 64 décalques. Dépassement = `E-3050` à la compilation. Ces plafonds se relèvent sur mesure en M12 (CAP-72, amendement A22).
- R-191 : `Structure` et `Machine` sont des variantes de `Articulated` avec des défauts différents (sommeil agressif, pas de sommeil) ; elles n'introduisent **aucune** logique spécifique.

## 3.10 DM-10 : Skeleton et Animation

```rust
#[repr(C)] pub struct BoneDesc { pub name_hash: u64, pub parent: u16, pub _pad: u16,
                                 pub node: u32, pub inverse_bind: [f32;16] }
#[repr(C)] pub struct AnimationDesc { pub name_hash: u64, pub duration: f32,
                                      pub track_offset: u32, pub track_count: u32, pub flags: u32 }
#[repr(C)] pub struct TrackDesc { pub target_node: u32, pub channel: u8, pub interp: u8,
                                  pub _pad: [u8;2], pub key_offset: u32, pub key_count: u32 }
```

- R-200 : 128 bones maximum par squelette (`E-3060`) ; 256 pistes actives par assembly.

## 3.11 DM-11 : Part, zone de dommage et état

```rust
#[repr(C)]
pub struct PartDesc {
    pub name_hash:        u64,
    pub root_node:        u32,
    pub parent_part:      u16,     // u16::MAX = racine
    pub flags:            u32,     // DETACHABLE, CRITICAL, HIDE_WHEN_DESTROYED, STRUCTURAL,
                                   // INTERNAL, NO_DEFORM, REPAIRABLE, SPAWNS_DEBRIS
    pub max_health:       f32,     // dommage visuel/fonctionnel
    pub structural_capacity: f32,  // J, énergie structurelle absorbable avant rupture
    pub detach_threshold: f32,     // [0,1] fraction d'intégrité déclenchant le détachement
    pub propagation:      f32,     // [0,1] fraction transmise au parent
    pub mass:             f32,
    pub material:         u16,     // PhysicsMaterial dominant
    pub region_first:     u16, pub region_count: u16,   // régions de déformation
    pub mesh_intact:      u32, pub mesh_damaged: u32, pub mesh_destroyed: u32,
    pub debris_definition: u64,    // definition à instancier au détachement, 0 = auto
    pub _pad:             u16,
}

#[repr(C)]
pub struct DamageZoneDesc {
    pub name_hash: u64, pub part: u16, pub region: u16,
    pub shape: ColliderShape,      // volume de la zone, en espace de part
    pub multiplier: f32,           // multiplicateur de dommage
    pub deform_multiplier: f32,    // multiplicateur de déformation
    pub parent_zone: u16, pub _pad: u16,
}

#[repr(C)]
pub struct PartState {
    pub health:     f32,           // [0,1]
    pub integrity:  f32,           // [0,1] intégrité structurelle
    pub absorbed:   f32,           // J cumulés
    pub deform_max: f32,           // m, déplacement plastique maximal observé
    pub stage:      u8,            // INTACT | SCRATCHED | DAMAGED | HEAVY | DESTROYED | DETACHED
    pub flags:      u8,            // JAMMED, BURNING, DISABLED, REVEALED
    pub _pad:       [u8;2],
}
```

Les **sous-zones** sont obtenues par `parent_zone` : une zone peut affiner une zone parente (exigence « zones et sous-zones »).

## 3.12 DM-12 : Régions de déformation et champ

```rust
/// Région de déformation : lattice de contrôle attaché à un sous-arbre de nodes.
#[repr(C)]
pub struct DeformRegionDesc {
    pub name_hash:   u64,
    pub part:        u16,
    pub root_node:   u32,
    pub res:         [u8;3],       // résolution du lattice, chaque axe dans [2, 16]
    pub flags:       u8,           // SHELL, VOLUME, ANCHORED_BORDER, ALLOW_TEAR
    pub obb_center:  [f32;3],      // OBB en espace de part
    pub obb_half:    [f32;3],
    pub obb_rot:     [f32;4],
    pub material:    u16,          // PhysicsMaterial de la région (peut différer de la part)
    pub thickness:   f32,          // m, épaisseur de tôle apparente (pilote le rayon)
    pub max_disp:    f32,          // m, déplacement maximal admissible par nœud
    pub anchor_mask_offset: u32,   // bitset des nœuds ancrés (non déformables)
    pub node_count:  u32,          // res.x*res.y*res.z
    pub hull_binding_offset: u32,  // liaison vers les points d'enveloppe de collider
    pub hull_binding_count:  u32,
    pub _pad:        u16,
}

/// État runtime du champ. Plastique = persistant, élastique = transitoire.
/// Stockage : i8 quantifié sur une grille de pas quant_step = max_disp / 127.
#[repr(C)]
pub struct DeformFieldHeader {
    pub region:      RegionHandle,
    pub node_count:  u32,
    pub quant_step:  f32,
    pub plastic_offset: u32,       // i8[node_count*3] dans l'arène de déformation
    pub elastic_offset: u32,       // f16[node_count*3], 0 si Q < MEDIUM
    pub velocity_offset: u32,      // f16[node_count*3], 0 sauf Q = ULTRA
    pub dirty_slabs: u32,          // bitset de tranches modifiées (max 32 tranches)
    pub version:     u32,          // incrémenté à chaque modification plastique
    pub energy:      f32,          // J cumulés dans la région ; jamais en demi-précision (A395)
    pub max_strain:  f32,          // déformation relative maximale atteinte
    pub flags:       u32,          // HAS_RESIDUAL, TORN, SATURATED
    pub residual_offset: u32,      // liste éparse (vertex_index u32, disp i8[3], _pad u8)
    pub residual_count:  u32,
    pub last_seq:    u32,          // seq du dernier impact appliqué, 0 avant le premier (R-1676, A395)
}
```

- R-210 : le champ plastique est **quantifié `i8`** et constitue la représentation autoritative, réseau et persistée. Tout calcul produit un champ quantifié par arrondi déterministe (C-16).
- R-211 : la mémoire d'un champ est allouée **à la première déformation**, jamais au spawn. Une assembly intacte ne consomme aucune mémoire de champ (exigence de performance 7).
- R-212 : taille maximale d'un lattice : 16×16×16 = 4096 nœuds ; taille maximale cumulée des champs d'une assembly : `deformation.max_field_bytes_per_assembly` (défaut 256 KiB).
- R-213 : les résidus par sommet (`HAS_RESIDUAL`) n'existent qu'aux niveaux `Q-3` et `Q-4`, sont plafonnés par assembly (`deformation.max_residual_vertices`, défaut 4096) et ne sont **jamais** transmis sur le réseau (INV-15) : ils sont reconstruits localement à partir du champ et des impacts.

## 3.13 DM-13 : Impact

```rust
#[repr(C)]
pub struct ImpactDesc {
    pub assembly:      AssemblyHandle,
    pub other:         AssemblyHandle,   // {0,0} si monde ou entité vanilla
    pub part:          u16, pub zone: u16, pub region: u16, pub _pad: u16,
    pub point_local:   [f32;3],   // espace de part, quantifié 1/1024 m
    pub normal_local:  [f32;3],   // octaèdre 2 x i16 à l'arrondi (R-1675)
    pub tangent_local: [f32;3],   // direction du glissement, lue si shear_energy > 0 (A395)
    pub energy:        f32,       // J effectivement absorbés
    pub normal_energy: f32,       // J composante normale
    pub shear_energy:  f32,       // J composante tangentielle
    pub deform_energy: f32,       // J, E_def de 14.4 (A395)
    pub stress:        f32,       // Pa, sigma de 14.4 (A395)
    pub indenter_radius: f32,     // m, R_eff de 13.3bis (A395)
    pub effective_mass:f32,       // kg
    pub contact_area:  f32,       // m²
    pub rel_speed:     f32,       // m/s
    pub material_self: u16, pub material_other: u16,
    pub source:        u8,        // CONTACT | EXPLOSION | PROJECTILE | FIRE | API | FALL | CRUSH
    pub flags:         u8,        // SHARP, BLUNT, THERMAL, CONTINUOUS
    pub _pad2:         u16,
    pub seq:           u32,       // numéro de séquence déterministe par assembly
    pub author:        u32,       // identifiant d'entité de l'auteur, 0 : personne (A395)
}
```

- R-220 : l'`ImpactDesc` est l'**unique** entrée du système de dommage. Les dégâts d'origine Minecraft (explosion, projectile, feu, chute) sont convertis en `ImpactDesc` par C-50 avant d'atteindre C-35 (exigence 10).
- R-221 : `seq` est monotone par assembly, à partir de 1, et sert à l'ordre déterministe de reconstruction côté client. Il est attribué **après** le tri et l'agrégation : l'ordre des `seq` est l'ordre d'application (R-1676, ADR-232, amendement A395). `author` nomme qui conduisait, tirait ou a poussé en dernier ; il voyage avec l'impact et n'entre pas dans le calcul du champ.

## 3.14 DM-14 : Intégrité structurelle

```rust
/// Graphe structurel : les sommets sont des parts, les arêtes des liaisons.
#[repr(C)]
pub struct StructuralLinkDesc {
    pub name_hash:  u64,
    pub part_a:     u16, pub part_b: u16,
    pub kind:       u8,        // WELD | BOLT | HINGE | GLUE | ORGANIC | SNAP
    pub flags:      u8,        // LOAD_BEARING, SEVERABLE, REFORMABLE
    pub _pad:       u16,
    pub capacity:   f32,       // J avant rupture
    pub tensile:    f32,       // N avant rupture en traction
    pub shear:      f32,       // N avant rupture en cisaillement
    pub torque:     f32,       // N.m avant rupture en torsion
    pub anchor_local: [f32;3], // point d'application
    pub joint:      u32,       // joint physique associé, u32::MAX = aucun
    pub propagation: f32,      // [0,1] fraction d'énergie transmise à travers la liaison
}

#[repr(C)]
pub struct StructuralLinkState { pub integrity: f32, pub absorbed: f32, pub flags: u32 }
```

## 3.15 DM-15 : Surface, usure et décalques

```rust
#[repr(C)]
pub struct WearProfileDesc {
    pub name_hash: u64,
    pub scratch_gain: f32, pub soil_gain: f32, pub burn_gain: f32, pub rust_gain: f32,
    pub scratch_decay: f32, pub soil_decay: f32,     // par minute de jeu
    pub decal_atlas: u16, pub _pad: u16,
}

/// État d'usure : 4 canaux quantifiés par zone de surface (au plus 32 zones par part).
#[repr(C)]
pub struct WearState { pub scratch: u8, pub soil: u8, pub burn: u8, pub rust: u8 }

#[repr(C)]
pub struct DecalInstance {
    pub center_local: [f32;3], pub radius: f32,
    pub rotation:  f32,          // rotation autour de la normale
    pub normal:    [i8;4],
    pub atlas_index: u16,        // index dans l'atlas de décalques
    pub part:      u16,
    pub intensity: u8, pub kind: u8,   // SCRATCH | DENT_RING | BURN | DIRT | CRACK | PAINT
    pub _pad:      u16,
}
```

- R-230 : le nombre de décalques par assembly est plafonné (`render.max_decals_per_assembly`, défaut 64) avec éviction du plus ancien et du moins intense.
- R-231 : l'usure est **quantifiée sur 8 bits par canal** et n'est resynchronisée qu'au franchissement d'un seuil de 1/16, ce qui borne son coût réseau.

## 3.16 DM-16 : Particules (tissu, cordes, câbles, filets, corps souples)

```rust
#[repr(C)]
pub struct ParticleSetDesc {
    pub name_hash:  u64,
    pub kind:       u8,      // CLOTH | ROPE | CABLE | NET | SOFT
    pub authority:  u8,      // VISUAL | SERVER_SIMPLE | SERVER_FULL
    pub quality:    u8,      // niveau minimal requis
    pub flags:      u8,      // SELF_COLLIDE, TEARABLE, TWO_SIDED, WIND_AFFECTED
    pub particle_count: u32,
    pub constraint_offset: u32, pub constraint_count: u32,
    pub anchor_offset: u32,  pub anchor_count: u32,
    pub mass_per_particle: f32,
    pub stiffness: f32, pub bending: f32, pub damping: f32,
    pub tear_threshold: f32, pub wind_influence: f32,
    pub max_distance: f32,
    pub collision_proxy_offset: u32, pub collision_proxy_count: u32,
    pub render_mesh: u32,    // mesh piloté, u32::MAX = géométrie générée (corde)
}
```

## 3.17 DM-17 : Attache entre assemblies

```rust
// Payload de la commande ATTACH (ADR-171 D6, amendement A21) : 152 octets. Java tient le graphe, les
// sockets, les transferts et les identifiants ; le natif reçoit le corps et le repère de chaque socket.
#[repr(C)]
pub struct Attach {
    pub id: u32, pub kind: u8,            // RIGID | HITCH | ROPE | WINCH | MAGNET (SEATED retiré, Q1)
    pub _pad0: [u8; 3],
    pub a: Handle, pub a_node: u32,       // node racine du corps qui porte le socket
    pub b_node: u32, pub b: Handle,       // b absent : ancrage au monde
    pub a_frame: [f32; 7], pub _pad1: u32, // repère du socket dans son corps
    pub b_frame: [f32; 7], pub _pad2: u32,
    pub world: [f64; 3],                  // point d'ancrage au monde, absolu
    pub max_force: f32, pub max_torque: f32, pub cone: f32, pub length: f32,
    pub min_length: f32, pub max_length: f32, pub speed: f32, pub _pad3: u32,
}
// SET_ATTACHMENT_FEEDS { id, count, limits_a: [f32; 4], limits_b: [f32; 4] } : 40 octets, puis count (8 au plus)
// AttachmentFeed { from: u8, store: u8, targets: u8, _pad: u8, rate: f32 } : 8 octets (R-1079, ADR-229).
// DETACH { id } et SET_ATTACHMENT_LENGTH { id, target } : 8 octets. AttachmentReport (24 octets) en
// section de SIM_OUT (schéma 7) ; ATTACH et DETACH_ATTACHMENT (cause dans node_a) en événements.
```

## 3.18 DM-18 : Niveaux de qualité et budgets

```rust
#[repr(u8)]
pub enum QualityLevel { Off = 0, Low = 1, Medium = 2, High = 3, Ultra = 4 }

#[repr(C)]
pub struct QualityProfile {
    pub deformation: u8, pub particles: u8, pub shadows: u8, pub decals: u8,
    pub occlusion:   u8, pub lighting:  u8, pub skinning: u8, pub collider_refit: u8,
    pub reflections: u8, pub parallax:  u8, pub _pad: [u8;6],
}

#[repr(C)]
pub struct Budgets {
    pub sim_ns_per_tick:        u64,
    pub damage_ns_per_tick:     u64,
    pub deformation_ns_per_tick:u64,
    pub particles_ns_per_tick:  u64,
    pub render_prep_ns:         u64,
    pub occlusion_ns:           u64,
    pub asset_ns_per_tick:      u64,
    pub native_mem_bytes:       u64,
    pub deform_mem_bytes:       u64,
    pub gpu_mem_bytes:          u64,
    pub max_active_bodies:      u32,
    pub max_deformed_assemblies:u32,
    pub max_visible_instances:  u32,
    pub max_triangles_frame:    u32,
    pub max_collider_refits_per_tick: u32,
    pub max_decals_frame:       u32,
    pub max_shadow_instances:   u32,
}
```

- R-240 : ces valeurs sont des **budgets de conception configurables**, jamais présentés comme des mesures.
- R-241 : chaque budget a une stratégie de dégradation (PARTIE 25.6), une métrique de dépassement et un niveau de qualité associé.

## 3.19 DM-19 : codes d'erreur

```text
-1000..-1099   bootstrap, natif, ABI
-2000..-2099   runtime, handles, simulation
-3000..-3099   assets, validation, compilation
-4000..-4099   rendu, GPU
-5000..-5099   réseau
-6000..-6099   persistance
-7000..-7099   API publique / definitions
-8000..-8099   déformation, structure, dommage
```

## 3.20 Invariants globaux

| ID | Invariant | Vérification |
|---|---|---|
| INV-01 | Aucun littéral de nom de mod, de véhicule ou de contenu dans le moteur | T-006 |
| INV-02 | Le client ne modifie jamais l'état autoritatif (physique, plastique, structurel) | T-417, T-442, T-826 |
| INV-03 | Aucune API Minecraft mutante hors du thread autoritatif | T-011 |
| INV-04 | Moins de 32 traversées FFI par tick en régime établi | T-012 |
| INV-05 | Aucune panic Rust ne traverse la frontière | T-013 |
| INV-06 | Aucun système d'AXION ne référence RUSTFORGE-X hors de C-76 | T-014 |
| INV-07 | Aucun thread worker Rust n'attache de JNIEnv | T-015 |
| INV-08 | Toute allocation native est comptée dans un budget | T-016 |
| INV-09 | Tout handle libéré est invalidé | T-017 |
| INV-10 | Aucune donnée AXION dans les fichiers de région du monde | T-018 |
| INV-11 | Le retrait du mod laisse le monde chargeable | T-435, T-713 |
| INV-12 | Aucun appel OpenGL hors du render thread | T-019 |
| INV-13 | Aucun collider de body dynamique n'est un trimesh, y compris après déformation | T-855 |
| INV-14 | Le noyau déterministe produit un résultat bit-identique client/serveur **sur toute configuration appartenant à la matrice de validation déterministe** (5.12bis) ; hors matrice, le mode de réplication bascule sur `SNAPSHOT` | T-820, T-820b |
| INV-15 | Aucune donnée de déformation par sommet n'est transmise sur le réseau | T-825 |
| INV-16 | Une assembly intacte n'alloue aucune mémoire de champ, n'exécute aucun pas de simulation de déformation et n'emprunte aucune variante de shader déformée (voir 14.11bis pour la portée exacte) | T-808 |
| INV-17 | Le client ne crée jamais de déformation plastique de sa propre initiative | T-826 |
| INV-18 | Toute déformation appliquée est bornée par `max_disp` et par le budget mémoire | T-809 |
| INV-19 | Aucun sous-système n'existe sans budget déclaré et mesuré | T-007 (audit statique du registre de budgets) |

---

# PARTIE 4 : FRONTIÈRE JAVA/RUST, FFI ET ABI

## 4.1 Répartition des responsabilités

| Domaine | Java | Rust | Justification |
|---|---|---|---|
| Cycle de vie Forge, registries, events | ✔ | ✘ | API Forge accessible depuis la JVM seulement |
| Entités, blocs, items, capabilities | ✔ | ✘ | idem |
| Networking (canaux, paquets) | transport | sérialisation dense des payloads | Netty est Java ; l'encodage compact est mieux en Rust |
| Persistance NBT | conteneur | sérialisation des blobs (champ, structure, usure) | idem |
| Commandes, permissions, chat | ✔ | ✘ | API Minecraft |
| Appels OpenGL, contexte GL | ✔ | ✘ | contexte détenu par la JVM (ADR-006) |
| Chargement de ressources | ✔ | ✘ | `ResourceManager` est Java |
| Import et compilation d'assets | ✘ | ✔ | parsing et géométrie lourds |
| LOD, tangentes, cache de sommets, décomposition convexe | ✘ | ✔ | calcul massif |
| Compilation des régions de déformation et du graphe structurel | ✘ | ✔ | géométrie et graphes |
| Scene graph, transforms | ✘ | ✔ | SoA, SIMD |
| Physique, collisions, joints, véhicules | ✘ | ✔ | cœur du besoin |
| Solveur d'impacts, dommage, déformation, structure, rupture | ✘ | ✔ | cœur du besoin, calcul intensif |
| Refit de collider | ✘ | ✔ | géométrie |
| Particules (tissu, cordes, soft) | ✘ | ✔ | itératif, parallélisable |
| Animation, blending, palettes | ✘ | ✔ | calcul massif |
| Culling, occlusion logicielle, LOD, tri | ✘ | ✔ | calcul massif par frame |
| Construction des buffers de rendu (contenu) | ✘ | ✔ | remplissage direct de mémoire mappée |
| Soumission des draw calls, gestion des ressources GL | ✔ | ✘ | contexte GL |
| Décision de dégradation et niveaux de qualité | ✘ | ✔ (décision) / ✔ Java (application côté rendu) | à côté des mesures |

Règle de frontière (R-250) : **la donnée traverse au plus une fois par tick et par direction, sous forme de lot.**

## 4.2 ADR-004 : mécanisme d'interopérabilité

| Option | Avantages | Inconvénients | Verdict |
|---|---|---|---|
| JNI + `DirectByteBuffer` | disponible sur Java 17, zéro copie côté natif, un appel par lot | durée de vie manuelle | **retenu** |
| JNI paramètres primitifs | simple | un appel par élément | retenu pour le contrôle seulement |
| Panama / FFM | ergonomie | preview sur Java 17 (H-01) | `FUTURE`, derrière `NativeBridge` |
| JNA / JNR | simplicité | surcoût par appel | rejeté |
| Processus séparé + IPC | isolation | latence incompatible | rejeté pour le runtime, retenu pour `axion-cli` |

```text
INTERDIT                                IMPOSÉ
1 appel FFI par body                    1 appel avec un buffer de N bodies
1 appel FFI par impact                  1 appel avec un buffer de N impacts
1 appel FFI par nœud de lattice         1 appel avec les pages de champ modifiées
1 appel FFI par instance rendue         1 appel avec un buffer d'instances
```

## 4.3 IF-01 : ABI, versionnement, contrôle

```c
#define AXION_ABI_VERSION 1u

int32_t axion_abi_version(void);
int32_t axion_init(const uint8_t* config_cbor, size_t len, uint64_t* out_ctx);
int32_t axion_shutdown(uint64_t ctx);
int32_t axion_last_error(uint64_t ctx, uint8_t* out_utf8, size_t cap, size_t* out_len);
int32_t axion_set_quality(uint64_t ctx, const AxionQualityProfile* q);
```

- R-260 : `axion_abi_version()` appelée avant toute autre fonction ; écart = `DISABLED` (`E-1002`).
- R-261 : ABI versionnée indépendamment du produit ; toute rupture incrémente `AXION_ABI_VERSION`.
- R-262 : aucune structure `repr(Rust)` ne traverse ; uniquement `repr(C)`, entiers, ou tampons à schéma versionné.
- R-263 : chaînes UTF-8 avec longueur explicite ; aucun `char*` terminé par zéro.
- R-264 : aucune fonction ne renvoie de pointeur brut sans code d'état.
- R-265 : tous les symboles exportés portent le préfixe `axion_` (PARTIE 27.3).

## 4.4 IF-02 : mémoire partagée et anneaux de transfert

```c
typedef struct { void* ptr; uint64_t capacity; uint32_t kind; uint32_t generation; } AxionBufferInfo;

int32_t axion_buffer_acquire(uint64_t ctx, uint32_t kind, uint64_t min_capacity, AxionBufferInfo* out);
int32_t axion_buffer_release(uint64_t ctx, uint32_t kind, uint32_t generation);
```

```text
AXION_BUF_SIM_IN         commandes de simulation Java -> Rust
AXION_BUF_SIM_OUT        états de bodies Rust -> Java
AXION_BUF_EVENTS         événements physiques, dommage, rupture, détachement
AXION_BUF_IMPACT_IN      impacts d'origine Minecraft (explosion, projectile, feu, API)
AXION_BUF_DEFORM_OUT     pages de champ de déformation modifiées (client : upload GPU)
AXION_BUF_DEFORM_NET     paquets de déformation sérialisés (serveur -> réseau)
AXION_BUF_DEFORM_IN      les mêmes, reçus du réseau (client -> Rust) ; kind 16, réservé au chantier 4 de M6 (A395)
AXION_BUF_RENDER_OUT     instances visibles, matrices, palettes, décalques, LOD
AXION_BUF_SHADOW_OUT     instances de la passe d'ombre
AXION_BUF_ASSET_IN/OUT   compilation d'assets
AXION_BUF_NET_OUT        payloads réseau sérialisés
AXION_BUF_PERSIST        blobs de persistance sérialisés
AXION_BUF_DEBUG          géométrie de debug
```

- R-270 : un tampon peut être réalloué entre deux ticks ; Java re-acquiert quand `generation` change ; usage d'une vue périmée = `E-2002`.
- R-271 : little-endian imposé ; en-tête de 32 octets (magic `AXNB`, kind, generation, schema_version, payload_len, element_count, crc32c optionnel).
- R-272 : charge des tampons de déformation, au schéma 1 (ADR-232, amendement A395). `IMPACT_IN` : des `ExternalImpact` de 64 octets, en coordonnées du monde. `DEFORM_OUT` : des `DeformPage`, en-tête de 32 octets puis une page **entière** de 256 éléments, inutilisés à zéro. `DEFORM_NET` et `DEFORM_IN` : des `DeformBlock`, en-tête de 16 octets puis le bloc de R-1675, complété à 8 octets ; Java n'en lit que l'en-tête. Aucun ne fixe le nombre de régions d'une assembly.

## 4.5 IF-03 : cycle de simulation

```c
int32_t axion_sim_submit(uint64_t ctx, uint64_t tick, uint32_t command_count, uint32_t impact_count);
int32_t axion_sim_collect(uint64_t ctx, uint64_t deadline_ns,
                          AxionCollectResult* out);
int32_t axion_sim_cancel(uint64_t ctx);
/* Lecture seule (ADR-207 D6, ABI 57) : les grappes d'une dimension et la grappe de chaque assembly,
   longueur complète toujours rendue, rien d'écrit si `cap` ne suffit pas. */
int32_t axion_sim_clusters(uint64_t ctx, uint64_t dimension, uint8_t* out, size_t cap, size_t* out_len);
```

```c
typedef struct {
    uint32_t state_count;      /* BodyState[] */
    uint32_t event_count;      /* PhysicsEvent[] + DamageEvent[] */
    uint32_t deform_page_count;/* pages de champ modifiées */
    uint32_t refit_count;      /* colliders refités ce tick */
    uint32_t detach_count;     /* détachements décidés */
    uint32_t net_bytes;        /* octets prêts à émettre */
    uint32_t flags;            /* AXION_SIM_INCOMPLETE, AXION_SIM_DEGRADED */
} AxionCollectResult;
```

- R-280 : `submit` ne bloque pas au-delà de `budgets.submit_ns` (défaut 200 µs). La file des créations d'assemblies s'étale pour le tenir — au-delà de son plancher de quatre créations par tick (R-1730), sa part native, estimée à la soumission mesurée, ne le dépasse pas ; les autres commandes, qu'on ne différerait qu'en faussant la physique, partent toujours (ADR-192 D9, amendement A44). `0` : sans limite.
- R-281 : `collect` incomplet → Java conserve l'état précédent, extrapole, et le travail continue au tick suivant. Jamais d'abandon silencieux.
- R-282 : `submit` sans `collect` (crash tiers) → le prochain `submit` clôt implicitement le cycle, incrémente `axion.sim.unbalanced`.
- R-283 : pas fixe `sim.fixed_dt` (défaut 1/60 s), `sim.max_substeps` (défaut 4), accumulateur clampé, aucune spirale de rattrapage.

## 4.6 IF-04 : déformation

```c
/* Applique un lot d'impacts et renvoie les pages de champ modifiées.
   apply et replay lisent des DeformBlock de DEFORM_IN : des impacts déjà arrondis (R-292). */
int32_t axion_deform_apply(uint64_t ctx, uint32_t impact_count, uint32_t* out_page_count);

/* Reconstruction client : rejoue des impacts reçus du serveur, dans l'ordre de seq. */
int32_t axion_deform_replay(uint64_t ctx, uint32_t impact_count, uint32_t* out_page_count);

/* Empreintes datées des régions déformées, au format de R-1677 (A395). */
int32_t axion_deform_digest(uint64_t ctx, uint64_t assembly, uint8_t* out, size_t capacity, size_t* out_len);

/* Application d'un instantané autoritatif (resynchronisation). */
int32_t axion_deform_snapshot_apply(uint64_t ctx, uint64_t assembly, const uint8_t* blob, size_t len);

/* Extraction d'un instantané compact (réseau ou persistance). */
int32_t axion_deform_snapshot_write(uint64_t ctx, uint64_t assembly, uint32_t* out_len);

/* Réparation : restaure progressivement le champ vers zéro. */
int32_t axion_deform_repair(uint64_t ctx, uint64_t assembly, uint32_t part, float amount);
```

- R-290 : `axion_deform_apply` et `axion_deform_replay` utilisent **le même noyau** (C-16) et produisent des champs bit-identiques pour la même séquence d'impacts, dans la portée définie en 5.12bis. Hors de cette portée, le mode de réplication `SNAPSHOT` s'applique et la correction est préservée (INV-14).
- R-291 : `axion_deform_digest` renvoie, pour **chaque** région déformée, un hachage 64 bits de son champ plastique quantifié, calculé dans l'ordre des nœuds, et le `seq` du dernier impact qu'il compte (ADR-232, amendement A395 : une empreinte par assembly ne disait pas quelle région renvoyer).
- R-292 : **seul un impact arrondi au format du réseau entre dans le noyau.** Le serveur arrondit l'impact, applique les valeurs relues, et envoie ces mêmes entiers ; le client relit les mêmes valeurs, bit à bit. Le type que le noyau prend (`KernelImpact`) ne se construit que d'un impact arrondi. Un impact hors bornes est refusé et nommé (`E-8020`), jamais ramené en silence (ADR-232, amendement A395).

## 4.7 IF-05 : cycle de rendu

```c
int32_t axion_render_prepare(uint64_t ctx, const AxionCameraDesc* cam, float partial_tick,
                             uint64_t budget_ns, AxionRenderResult* out);
int32_t axion_render_release(uint64_t ctx, uint32_t frame_id);
int32_t axion_occlusion_build(uint64_t ctx, const AxionOccluderBatch* occluders, uint64_t budget_ns);
int32_t axion_shadow_prepare(uint64_t ctx, const AxionShadowDesc* d, AxionRenderResult* out);
```

```c
typedef struct {
    uint32_t instance_count; uint32_t draw_group_count;
    uint32_t palette_bytes;  uint32_t deform_page_count;
    uint32_t decal_count;    uint32_t triangle_estimate;
    uint32_t frame_id;       uint32_t flags;   /* AXION_RENDER_DEGRADED */
} AxionRenderResult;
```

- R-300 : `axion_render_prepare` ne bloque pas au-delà de `budgets.render_prep_ns` ; au-delà elle renvoie un résultat partiel avec `AXION_RENDER_DEGRADED`. `budgets.render_prep_ns` nul veut dire sans limite : Java passe alors au natif une échéance qu'il n'atteint pas (ADR-192 D9, amendement A44).
- R-301 : le contenu des tampons de rendu est valide jusqu'à `axion_render_release(frame_id)`.

## 4.8 IF-06 : assets, particules, structure

```c
int32_t axion_asset_compile(uint64_t ctx, uint64_t asset_id, uint32_t source_format,
                            uint64_t source_len, const uint8_t* options_cbor, size_t options_len,
                            uint32_t* out_job_id);
int32_t axion_asset_poll(uint64_t ctx, uint32_t job_id, uint32_t* out_status,
                         uint64_t* out_size, int32_t* out_error);
int32_t axion_asset_load(uint64_t ctx, uint64_t asset_id, uint32_t sections_mask, AssetHandle* out);
int32_t axion_asset_unload(uint64_t ctx, AssetHandle h);

int32_t axion_particles_step(uint64_t ctx, float dt, uint64_t budget_ns, uint32_t* out_updated);
int32_t axion_structure_query(uint64_t ctx, uint64_t assembly, uint32_t* out_link_count);
int32_t axion_persist_write(uint64_t ctx, uint64_t assembly, uint32_t* out_len);
int32_t axion_persist_read(uint64_t ctx, uint64_t assembly, const uint8_t* blob, size_t len);
```

La compilation est asynchrone sur `axion-assets` ; Java sonde. Aucun rappel Rust → Java (INV-07).

## 4.9 IF-07 : erreurs et panics

- R-310 : chaque fonction exportée est enveloppée dans `catch_unwind`. Une panic capturée : journalisée avec backtrace, renvoie `E-2000`, incrémente `axion.native.panics`, et met le contexte en `POISONED` si l'invariant interne n'est pas restaurable.
- R-311 : un contexte `POISONED` refuse tout appel sauf `axion_shutdown` et `axion_last_error` ; Java bascule en `DISABLED`.
- R-312 : `ax-ffi` est compilé avec `panic = "unwind"` ; `panic = "abort"` est interdit.
- R-313 : aucune fonction FFI n'alloue côté Java ni n'appelle une méthode Java.

## 4.10 Propriété et durée de vie

```text
Rust possède : tampons de transfert, assets compilés, monde physique, scene graphs,
               squelettes, champs de déformation, graphes structurels, ensembles
               de particules, états d'usure
Java possède : objets Minecraft, ressources GPU, entités ; il ne détient que des
               vues (DirectByteBuffer) sur la mémoire native
```

- R-320 : Java ne libère jamais la mémoire d'un tampon direct fourni par Rust.
- R-321 : toute ressource native créée par Java est libérée explicitement ; un `Cleaner` de secours journalise `E-2003` et compte la fuite.
- R-322 : à `axion_shutdown`, bilan allocations/libérations journalisé ; un bilan non nul fait échouer T-016.

## 4.11 Calibration FFI

- R-330 : au démarrage, C-15 mesure l'aller-retour FFI vide sur 10 000 itérations et enregistre la médiane dans `axion.ffi.roundtrip_ns`. Cette valeur dimensionne les lots et est **mesurée**, jamais supposée (H-07).

---
# PARTIE 5 : SPÉCIFICATIONS COMPOSANT PAR COMPOSANT

Format de fiche : **Purpose / Inputs / Outputs / State / Dependencies / API / Algorithm / Failure modes / Fallback / Budget / Metrics / Tests / Acceptance**. Les fiches courtes omettent les rubriques sans objet. Les composants dont la spécification complète occupe une partie dédiée renvoient à celle-ci.

## 5.1 C-01 : Forge Integration

**Purpose.** Unique point d'ancrage entre Forge et AXION ; isole tout le reste des API Forge (P-12).

**Inputs.** `FMLConstructModEvent`, `FMLCommonSetupEvent`, `FMLClientSetupEvent`, `FMLLoadCompleteEvent`, `AddReloadListenerEvent`, `RegisterCommandsEvent`, `ServerStarting/Stopping/StoppedEvent`, `TickEvent.Server/ClientTickEvent`, `LevelEvent.Load/Unload`, `EntityJoinLevelEvent`, `RenderLevelStageEvent`, `LivingDamageEvent`, `ExplosionEvent`, `BlockEvent`, `RegisterClientReloadListenersEvent`.

**State.** `UNLOADED -> CONSTRUCTED -> SETUP -> LOAD_COMPLETE -> RUNNING_(CLIENT|SERVER) -> STOPPING -> UNLOADED`

**API.**

```java
public interface PlatformAdapter {                    // IF-10
    String  platformName();          // "forge-47"
    String  minecraftVersion();
    boolean isModLoaded(String modid);
    boolean isAuthoritativeThread();
    boolean isClient();
    long    currentTick();
    void    runOnAuthoritativeThread(Runnable r);
    Path    gameDir(); Path configDir();
}
```

**Algorithm.** Abonnement `HIGHEST` sur PRE, `LOWEST` sur POST ; chaque hook enveloppé d'un `try/catch` qui ne relance jamais ; désactivation d'un hook après 5 échecs consécutifs (`E-1010`, mode `SAFE`).

- R-400 : AXION n'annule aucun événement Forge et ne modifie le résultat d'aucun événement d'un autre mod.
- R-401 : aucune classe hors de `dev.axion.forge` n'importe `net.minecraftforge.*` (T-020).
- R-402 : les événements de dommage vanilla (`LivingDamageEvent`, `ExplosionEvent.Detonate`, dégâts de projectile, feu, chute) sont **observés** et convertis en `ImpactDesc` par C-50 lorsqu'ils concernent une `AxionEntity`. Cette conversion est déclarative (PARTIE 13.4) et n'altère jamais le comportement vanilla pour les autres entités.

- R-403 : **un tick sans rien à simuler ne traverse pas la frontière** (ADR-192 D9, amendement A44). Quand la récolte précédente était vide et que rien n'est à porter au natif ni à en suivre — assembly, commande, attache, tuile du monde, asset en compilation, table des matériaux changée, trace, dégradation —, ni les fournisseurs de commandes ni le natif ne sont appelés ; la première assembly rend le cycle entier au tick même.

**Budget.** `budgets.idle_hook_ns` (défaut 50 µs par tick, aucune assembly présente) ; au-delà au p95 trois fenêtres de 100 ticks de suite, le journal le dit une fois (R-1870).

**Failure modes.** FM-01 Forge hors plage → `DISABLED` (`E-1001`) ; FM-02 exception dans un hook → compteur puis désactivation ; FM-03 PRE sans POST → fermeture forcée de la fenêtre.

**Tests.** T-100..T-103, T-020.

**Acceptance.** JAR chargé sur Forge 47.x client et serveur ; surcoût des hooks à vide sous budget.

## 5.2 C-02 : Bootstrap

**State.** `INIT -> CONFIG -> LOAD_NATIVE -> HANDSHAKE -> PROBE -> READY | DEGRADED | DISABLED`

**Algorithm.**

```text
1. configuration (fichier + -Daxion.*)          2. enabled == false -> DISABLED
3. détection de plateforme                       4. extraction du natif (C-03)
5. chargement                                    6. handshake ABI, sinon DISABLED
7. axion_init(config_cbor) -> ctx                8. calibration FFI + capacités GPU (client)
9. acquisition des tampons                       10. profil de qualité initial (C-77) -> READY
échec 3..9 : journaliser, DISABLED, jamais d'exception non capturée
```

- R-410 : en `DISABLED`, les entités AXION sont chargées **inertes** : aucune physique, aucun rendu, **aucune modification de leur NBT**. Elles retrouvent leur état exact au prochain démarrage réussi (INV-11).

**Tests.** T-110..T-114.

## 5.3 C-03 : Native Loader

```text
resource = "/natives/<os>-<arch>/<libname>"
expected = SHA-256 lu depuis "/natives/<os>-<arch>/<libname>.sha256"
target   = <gameDir>/axion/native/<expected>/<libname>
extraction atomique si absent ; System.load(target)
```

- R-420 : vérification SHA-256 obligatoire (`E-1003`) ; chemin versionné par hash ; `libname` unique au projet (`axion_native`) ; `System.load` sur chemin absolu, jamais `System.loadLibrary` (isolation vis-à-vis de `java.library.path` et des autres mods natifs).
- R-421 : système de fichiers `noexec` ou en lecture seule → tentative dans `java.io.tmpdir`, puis `DISABLED` propre.

**Tests.** T-120..T-124.

## 5.4 C-04 : Configuration

```text
défauts compilés (ax-model/config_defaults.rs)
  -> <configDir>/axion-common.toml
  -> <configDir>/axion-client.toml | axion-server.toml
  -> propriétés -Daxion.<chemin>=<valeur>
  -> validation (type, plage, défaut) -> CBOR -> axion_init
```

- R-430 : toute option a défaut, plage, description, et est documentée dans `CONFIGURATION.md` **généré** depuis la source unique ; une option non documentée casse le build (T-021).
- R-431 : les options `hot = true` sont rechargeables par `/axion config reload`.
- R-432 : les options de simulation devant être cohérentes sont **imposées par le serveur** au handshake.

**Tests.** T-130..T-133, T-021.

## 5.5 C-05 : Diagnostics & Logging

- R-440 : AXION n'ouvre **jamais** de connexion réseau sortante et ne transmet aucune télémétrie (T-022).
- R-441 : journal natif dans `<gameDir>/axion/logs/`, rotation 10 × 8 MiB.
- R-442 : `/axion diag dump` produit une archive locale : configuration effective, capacités matérielles et GPU, versions, métriques, 500 dernières erreurs, assets chargés, niveaux de qualité actifs et leurs causes, mods installés (identifiants et versions). Aucune donnée de monde, de chat ou de joueur. Au serveur (opérateur) ; chez un joueur, `/axion diag dump client` y ajoute le rendu, la qualité et sa configuration. Le zip s'écrit dans `<gameDir>/axion/diag/` ; les UUID, les noms des joueurs connus et le dossier personnel y sont masqués (ADR-192 D8, amendement A44).
- R-443 : tout `E-xxxx` est documenté en ANNEXE A.1 (T-023).

**Tests.** T-140, T-141, T-022, T-023.

## 5.6 C-10 : Native Core

```rust
pub struct Context {
    pub config: Config, pub quality: QualityProfile, pub state: RuntimeState,
    pub assets: HandleTable<Asset>, pub assemblies: HandleTable<Assembly>,
    pub bodies: HandleTable<BodyRef>, pub regions: HandleTable<DeformRegion>,
    pub particles: HandleTable<ParticleSet>, pub attachments: HandleTable<Attachment>,
    pub buffers: BufferPool, pub telemetry: Telemetry, pub jobs: JobSystem,
    pub deform_arena: DeformArena,
}
```

- R-450 : slots réutilisés avec incrément de génération ; contexte unique par processus (`E-1004` sur double init) ; aucun pointeur brut exposé.

**Tests.** T-150..T-152.

## 5.7 C-11 : Math

**Décision.** `glam` (MIT/Apache-2.0) : `Vec3`, `Vec3A`, `Quat`, `Mat4`, `Affine3A`, SIMD.

- R-460 : aucun crate d'AXION ne définit son propre type vecteur ou matrice.
- R-461 : main droite, Y haut, matrices colonne-major, quaternions `(x,y,z,w)`.
- R-462 : positions monde en `DVec3` ; simulation locale d'une assembly en `f32` **relativement à l'origine flottante de sa grappe** (R-610), rebasée entre deux ticks — au serveur et dans le monde prédit d'un client, une grappe autour du joueur local —, jamais pendant un pas ni un rejeu de prédiction, quand le centre de la zone de la grappe s'en écarte de plus de 1024 blocs : la nouvelle origine est le coin de la section 16³ qui contient ce centre, et tout l'état local se translate d'un même vecteur, sans rien réveiller ni endormir. Une grappe vide prend pour origine la section de son premier contenu s'il est au-delà de 1024 blocs. Ce qui se lit en altitude se compare au monde, jamais en local (ADR-207 D1, D2, amendement A110).

**Tests.** T-160..T-162.

## 5.8 C-12 : Job System

**Décision.** Pool dédié au-dessus de `rayon`, jamais le pool global.

- R-470 : `ThreadPoolBuilder::build_global()` est **interdit** (PARTIE 27.4).
- R-471 : `n = clamp(available_parallelism() - 2, 1, config.max_workers)` ; défaut `min(4, cores-2)` client, `min(8, cores-2)` serveur.
- R-472 : tout job est annulable et porte une deadline ; un job en dépassement est marqué, jamais tué ; son résultat est utilisé au cycle suivant.
- R-473 : granularité adaptative visant 100 µs par tâche, mesurée.
- R-474 : les jobs sont typés (`PHYSICS`, `DAMAGE`, `DEFORM`, `PARTICLES`, `ANIM`, `CULL`, `OCCLUSION`, `ASSET`) et chaque type porte son propre budget et sa propre métrique (INV-19).

**Tests.** T-170..T-173.

## 5.9 C-13 : Memory / Arenas

```text
PERSISTENT   assets, monde physique, graphes structurels
DEFORM       champs de déformation (arène dédiée, budget propre, défragmentable)
FRAME        rendu, remis à zéro par frame
SCRATCH      par job, remis à zéro en fin de job
```

- R-480 : aucune allocation native n'échappe au comptage (INV-08).
- R-481 : l'arène `DEFORM` est un allocateur de blocs de taille fixe (pages de 1 KiB) avec liste libre ; le dépassement de `budgets.deform_mem_bytes` déclenche : (1) compactage des champs saturés vers une résolution inférieure, (2) éviction des champs des assemblies les plus éloignées et les moins récemment vues, (3) refus de nouvelles déformations avec `E-8001` et métrique.
- R-482 : bilan non nul à l'arrêt = échec de test (T-016).

**Tests.** T-180, T-181, T-016, T-809.

## 5.10 C-14 : FFI Bridge

- R-490 : chaque fonction exportée : `#[no_mangle] extern "C"`, `catch_unwind`, validation de tous les arguments, exécution, conversion `Result -> i32`. Moins de 50 lignes ; la logique est dans les crates métier.
- R-491 : toute lecture d'un tampon fourni par Java valide `magic`, `generation`, `schema_version`, `payload_len` (`E-2002`).
- R-492 : côté Java, une classe unique `NativeBridge` déclare toutes les méthodes `native`.

**Tests.** T-012, T-013, T-190, T-191.

## 5.11 C-15 : Telemetry natif

- R-500 : chaque composant expose durée, opérations, erreurs, mémoire. Chaque **budget** de DM-18 a une métrique de consommation et une métrique de dépassement (INV-19).
- R-501 : le coût de la télémétrie reste sous 1 % du composant mesuré (B-08).
- R-502 : export JSON par `/axion metrics export`, inclus au dump de diagnostic.

**Tests.** T-200, T-201, T-007, B-08.

## 5.12 C-16 : Noyau déterministe

**Purpose.** Fournir l'ensemble des opérations **garanties bit-identiques** entre client et serveur **sur les configurations de la matrice de validation déterministe** (5.12bis). C'est la brique qui permet de répliquer la déformation par événements plutôt que par données (P-15, INV-14). Hors matrice, la réplication bascule sur `SNAPSHOT` : la correction est préservée, seul le mécanisme change.

**Contenu.**

```rust
pub mod det {
    /// Opérations autorisées : + - * / sqrt (IEEE-754, exactes et spécifiées).
    /// Toute autre fonction est fournie ici sous forme d'approximation
    /// polynomiale déterministe, compilée sans fast-math ni FMA implicite.
    pub fn falloff(x: f32) -> f32;           // (1-x²)², polynôme exact
    pub fn smooth01(x: f32) -> f32;          // 3x²-2x³
    pub fn inv_sqrt(x: f32) -> f32;          // 1.0 / sqrt(x), pas d'approximation rapide
    pub fn quantize_i8(v: f32, step: f32) -> i8;  // arrondi demi-loin-de-zéro
    pub fn clamp(v: f32, lo: f32, hi: f32) -> f32;
    pub fn digest64(bytes: &[u8]) -> u64;    // xxHash64, implémentation figée
    pub struct DetRng(u64);                  // PCG32, graine explicite
}
```

- R-510 : les crates utilisant `det` sont compilés sans `fast-math`, avec contraction FMA désactivée (`-C llvm-args=-fp-contract=off` et `-C target-feature=-fma` sur les cibles concernées). Aucune fonction transcendante de la bibliothèque standard (`sin`, `cos`, `exp`, `powf`, `cbrt`) n'est utilisée dans un chemin déterministe ; seules `+ - * / sqrt` et les fonctions de `det` sont autorisées.
- R-511 : les opérations SIMD dans un chemin déterministe utilisent des largeurs de vecteur **fixées à la compilation** (aucun dispatch runtime sur les capacités du CPU) et un ordre de réduction fixé.
- R-512 : `DetRng` est une PCG32 à graine explicite dérivée de `(assembly_uuid, impact.seq)` ; aucun appel à un générateur global.
- R-513 : le noyau est couvert par des **vecteurs d'or** : 10 000 cas d'entrée/sortie versionnés, rejoués sur chaque configuration de la matrice de validation (T-820). Une divergence sur une configuration de la matrice est un défaut **bloquant**.

### 5.12bis Portée de la garantie déterministe

**Énoncé normatif.** Le noyau `det` produit un résultat **bit-identique** entre
client et serveur **pour les triplets cible, chaînes de compilation et jeux
d'instructions figurant dans la matrice de validation déterministe et validés
par les vecteurs d'or de la version courante**. Aucune garantie bit-identique
n'est donnée hors de cette matrice.

**Matrice de validation déterministe (V1.0).**

```text
| cible                  | chaîne          | jeu d'instructions imposé |
|------------------------|-----------------|---------------------------|
| x86_64-pc-windows-msvc | rustc épinglé   | SSE2 (baseline), FMA off  |
| x86_64-unknown-linux-gnu | rustc épinglé | SSE2 (baseline), FMA off  |
| aarch64-apple-darwin   | rustc épinglé   | NEON baseline, FMA off    |
| x86_64-apple-darwin    | rustc épinglé   | SSE2 (baseline), FMA off  |
| aarch64-unknown-linux-gnu | rustc épinglé| NEON baseline, FMA off    |
La version exacte de rustc est celle de rust-toolchain.toml. Un changement de
version majeure de rustc exige de rejouer et, si nécessaire, de régénérer les
vecteurs d'or, avec incrément de DET_KERNEL_VERSION.
```

**Identification à l'exécution.** Le natif expose une **empreinte de
configuration déterministe** `det_profile` = hash de (triplet cible,
`DET_KERNEL_VERSION`, jeu d'instructions effectivement compilé, drapeaux de
virgule flottante). Elle est échangée au handshake (PARTIE 21.3).

**Comportement hors matrice (normatif).**

```text
1. si det_profile du client == det_profile du serveur
      -> mode de réplication RECONSTRUCT (défaut) : impacts rejoués localement
2. si det_profile diffère, ou si l'une des deux extrémités signale une
   configuration absente de la matrice
      -> mode de réplication SNAPSHOT pour toutes les assemblies concernées :
         le serveur envoie des instantanés de champ quantifiés au lieu de
         s'appuyer sur la reconstruction
      -> axion.det.mode = "snapshot", journalisé une fois par session avec la
         cause, et affiché par /axion status et /axion compat
      -> le budget réseau de déformation est relevé au plafond
         net.max_deform_snapshots_per_second_fallback (défaut 16)
3. dans les deux modes, l'empreinte de champ reste vérifiée périodiquement :
   le mode SNAPSHOT n'est pas une renonciation à la correction, seulement un
   changement de mécanisme de réplication
```

- R-514 : le mode `SNAPSHOT` **ne dégrade aucune fonctionnalité** : la
  déformation, la structure, la persistance et le rendu sont identiques ; seul
  le coût réseau augmente, ce qui est mesuré (B-23) et budgété.
- R-515 : AXION ne **refuse jamais** de fonctionner sur une plateforme hors
  matrice. Il bascule en `SNAPSHOT` et le signale. Le refus de support est
  réservé à l'absence de binaire natif (mode `DISABLED`, R-410).
- R-516 : l'ajout d'une configuration à la matrice exige : compilation, exécution
  complète des vecteurs d'or, et archivage du résultat. Une configuration non
  validée n'est jamais déclarée déterministe, même si elle passe en pratique.
- R-517 : les termes « déterministe » et « bit-identique » employés dans ce
  document renvoient **toujours** à cette portée. Aucun passage ne DOIT affirmer
  une garantie universelle.

**Fallback (deux niveaux).**
1. *Préventif* : si les `det_profile` des deux extrémités diffèrent, ou si l'une
   est hors matrice, le mode de réplication est `SNAPSHOT` dès le handshake
   (5.12bis). Aucune divergence n'a alors l'occasion de se produire.
2. *Curatif* : si, en mode `RECONSTRUCT`, une empreinte de champ diverge malgré
   tout, le serveur envoie un instantané autoritatif de la région concernée,
   incrémente `axion.det.divergences`, et bascule l'assembly en `SNAPSHOT` après
   `net.divergence_tolerance` divergences (défaut 3). Le jeu continue ; la cause
   est journalisée avec l'assembly, la région et les deux `det_profile`.

**Budget.** Aucun budget propre ; son coût est comptabilisé dans le sous-système appelant.

**Tests.** T-820 (vecteurs d'or sur **chaque** configuration de la matrice), T-820b (configuration hors matrice simulée → bascule `SNAPSHOT`, signalée, jeu correct), T-820c (`det_profile` différents entre client et serveur → `SNAPSHOT` dès le handshake, aucune divergence observée), T-820d (divergence injectée en mode `RECONSTRUCT` → instantané, puis bascule après le seuil), T-821 (même séquence d'impacts → même empreinte sur les configurations de la matrice), T-822 (résultat indépendant du nombre de workers).

**Acceptance.** Sur **chaque configuration de la matrice de validation**, la reconstruction client d'une séquence de 1000 impacts produit exactement le champ du serveur, sans instantané de resynchronisation. Sur une configuration hors matrice simulée, le mode `SNAPSHOT` s'active automatiquement, est signalé à l'utilisateur, et l'état final du champ est identique à celui du serveur.

## 5.13 C-20 : Asset Orchestrator

**State (SM-01, par asset).** `DISCOVERED -> QUEUED -> COMPILING -> COMPILED -> LOADED -> UNLOADED`, plus `CACHED` et `FAILED`.

```text
1. à AddReloadListenerEvent, énumérer :
     assets/<ns>/axion/models/**.{a3d,glb,gltf,obj,stl}
     data/<ns>/axion/definitions/**.json
     data/<ns>/axion/physics_materials/**.json
     data/<ns>/axion/collision_groups/**.json
     data/<ns>/axion/block_materials/**.json
     data/<ns>/axion/wear_profiles/**.json
     data/<ns>/axion/repair_rules/**.json
2. clé = sha256(contenu || options || COMPILER_VERSION)
3. cache présent et valide -> CACHED, sinon axion_asset_compile (asynchrone)
4. sondage à chaque tick, budget budgets.asset_ns_per_tick
5. un asset FAILED est journalisé une fois, remplacé par axion:builtin/missing,
   et n'empêche jamais le chargement du monde
```

- R-520 : rechargement de ressources → recompilation des seuls assets dont la clé a changé.
- R-521 : la compilation ne bloque jamais le thread autoritatif. Sur serveur dédié, barrière au `ServerStartingEvent` limitée à `assets.startup_timeout_s` (défaut 120 s) ; au-delà, les definitions concernées sont désactivées (`E-3001`).
- R-522 : un asset de secours `axion:builtin/missing` est embarqué et toujours disponible.

**Tests.** T-210..T-214.

## 5.14 C-21 : Importers

| Format | Extension | Statut | Données importées |
|---|---|---|---|
| glTF 2.0 binaire | `.glb` | **recommandé, complet** | meshes, matériaux, textures, hiérarchie, skins, animations, `extras` |
| glTF 2.0 JSON | `.gltf` | supporté, complet | idem |
| Wavefront OBJ | `.obj` (+ `.mtl`) | supporté, statique | meshes, UV, normales, matériaux basiques |
| STL | `.stl` | supporté, géométrie seule | triangles (colliders, formes simples) |

```text
glTF : parsing strict ; aucune extension inconnue interprétée ; aucun URI externe
       ni chemin remontant ; Y-up main droite conservé ; 1 unité glTF = 1 bloc ;
       une primitive = un mesh ; lecture des extras AXION (PARTIE 8) : colliders,
       sockets, roues, sièges, parts, régions de déformation, vertex groups de
       déformation, liaisons structurelles, matériaux physiques, LOD ; skins et
       animations (128 bones max)
```

- R-530 : extensions glTF supportées : `KHR_materials_emissive_strength`, `KHR_texture_transform`, `KHR_materials_unlit`, `KHR_materials_clearcoat`, `KHR_materials_sheen`, `KHR_materials_anisotropy`, `KHR_materials_ior`, `KHR_materials_specular`. Une extension listée dans `extensionsRequired` et non supportée provoque `E-3003` ; listée dans `extensionsUsed` seulement, elle est ignorée avec avertissement.
- R-531 : aucun chemin absolu, aucune sortie du répertoire de l'asset (`E-3002`).
- R-532 : images extraites mais **non décodées** par l'importer ; décodage par le `ResourceManager` (PNG uniquement, `E-3004` sinon).
- R-533 : fichier source au-delà de `assets.max_source_bytes` (défaut 128 MiB) refusé sans lecture complète (`E-3005`).

**Tests.** T-220..T-226.

## 5.15 C-22 : Asset Validator

```text
STRUCTURE   acyclique, ordre topologique, profondeur <= 32
LIMITES     nodes <= 4096, vertices <= 2e6, indices <= 6e6, bones <= 128,
            matériaux <= 256, textures <= 256, animations <= 128, parts <= 64,
            colliders <= 256, régions <= 32, liaisons structurelles <= 256
GÉOMÉTRIE   indices dans les bornes, pas de NaN/Inf, aire de triangle > 1e-9,
            AABB finie et <= 512 blocs
UV          finis ; NORMALES normalisables ; SKIN indices valides, poids normalisables
PHYSIQUE    densité > 0, masse dans [0.001, 1e6] kg, convexes 4..256 points,
            pas de trimesh sur body dynamique
DÉFORMATION résolution de lattice dans [2,16]³, OBB non dégénérée, épaisseur > 0,
            max_disp > 0 et <= 0.5 × plus petite dimension de l'OBB (celle du
            panneau pour une coque : la deuxième de l'OBB, A397),
            chaque node DEFORMABLE appartient à exactement une région,
            poids de déformation dans [0,1], au moins un nœud ancré par région
            si le drapeau ANCHORED_BORDER est posé
STRUCTURE   hiérarchie de parts acyclique (le réseau des liaisons peut boucler, A397),
            chaque liaison référence deux parts existantes,
            capacités > 0, aucune part orpheline non racine
NOMS        uniques par catégorie, ASCII imprimable, <= 64 octets
```

- R-540 : validation **stricte à la compilation** et **re-vérifiée au chargement** (défense en profondeur contre un cache altéré).
- R-541 : violation → erreur nommée et localisée (node, mesh, région, index).
- R-542 : réparations autorisées (liste fermée) : normale nulle recalculée, poids non normalisés renormalisés, triangle dégénéré supprimé, région sans ancrage → ancrage de la face la plus rigide, poids de déformation manquant → calculé par distance au bord de la région.

**Tests.** T-230..T-233, T-800 (validation de région), T-850 (validation de graphe structurel).

## 5.16 C-23 : Asset Optimizer

```text
1. fusion des vertices identiques (tolérances déclarées)
2. génération des normales manquantes (angle-weighted)
3. génération des tangentes (MikkTSpace) si normal map ou parallax
4. quantification vers le format Vertex canonique
5. optimisation du cache de sommets et de la localité (Forsyth)
6. génération de LOD (contraction d'arêtes, métrique quadrique, bords et coutures
   préservés) : LOD0 source, LOD1 ~50 %, LOD2 ~25 %, LOD3 ~10 %
7. AABB par mesh et par asset
8. décomposition convexe des colliders `auto_convex` (V-HACD), bornée
9. extraction des points d'enveloppe conservés pour le refit (<= 256 par collider)
10. remise à C-28 pour la compilation de déformation et de structure
11. sections A3D et compression zstd
```

- R-550 : la génération de LOD préserve la topologie de bord, ne produit jamais de mesh vide, et **conserve la correspondance sommet → région de déformation** : chaque sommet d'un LOD reçoit la région et le poids du sommet source le plus proche. Un LOD fourni par l'auteur remplace le LOD généré, mais doit alors porter ses propres attributs de région (sinon ils sont recalculés).
- R-551 : décomposition convexe bornée (`max_hulls` 32, `max_vertices_per_hull` 64, `max_decomp_ms` 5000) ; dépassement → enveloppe convexe globale, avertissement.
- R-552 : compression `zstd` niveau 9, sections décompressables indépendamment.
- R-553 : l'optimizer est **déterministe** : mêmes entrées et même version → même sortie bit à bit (T-243).

**Tests.** T-240..T-244, T-801 (LOD conserve les régions).

## 5.17 C-24 : Conteneur A3D

Spécifié en **PARTIE 7**.

**Tests.** T-250..T-253, T-590, T-591.

## 5.18 C-25 : Asset Cache

```text
clé = sha256(source || options || COMPILER_VERSION || ABI)
<gameDir>/axion/cache/<2 hex>/<clé>.a3d ; index.bin (magic, version, CRC, LRU)
```

- R-560 : magic, version de schéma et CRC32C sur chaque entrée ; entrée invalide supprimée et recompilée.
- R-561 : `assets.cache_max_bytes` (défaut 2 GiB), éviction LRU.
- R-562 : `COMPILER_VERSION` incrémentée à toute modification de C-21, C-22, C-23 ou C-28 affectant la sortie ; vérifié en CI.
- R-563 : le cache est hors du monde (INV-10).

**Tests.** T-260..T-263.

## 5.19 C-26 : Textures & Matériaux (client)

```text
- textures = ResourceLocation classiques chargées par le TextureManager (PNG)
- textures embarquées d'un GLB extraites à la compilation vers le cache et
  enregistrées comme DynamicTexture
- atlas AXION dédié pour les textures <= 256x256 ; au-delà, texture individuelle
- slots par matériau : albedo, normal, ORM, emissive, height, damage
- absent -> texture neutre 1x1 (albedo blanc, normal plat, ORM = (1, 1, 0),
  emissive noir, height 0.5, damage 0)
- atlas de décalques séparé, 2048x2048, 16x16 tuiles
```

- R-570 : taille maximale 4096×4096 (`E-3006`) ; mipmapping activé ; filtrage anisotrope selon `render.anisotropy` (16 par défaut, 1 l'éteint), borné par le maximum du GPU, sur les textures d'AXION seulement (ADR-164 ; le texte gelé disait « selon le réglage vanilla », que Minecraft n'offre pas).
- R-571 : AXION ne modifie ni n'enrichit l'atlas de blocs vanilla.

**Tests.** T-270..T-273, T-870 (atlas de décalques).

## 5.20 C-27 : Definitions data-driven

Le contenu vient des mods, qui l'enregistrent par l'API (ADR-162, amendement A8) : en Java, ou en JSON dans un dossier
de leur JAR qu'ils déclarent (`registerFolder`), dans l'espace de noms de leur modId. Aucun datapack n'est lu.

```text
axion/definitions/<name>.json         objets, véhicules, personnages, machines
axion/physics_materials/<name>.json   matériaux physiques
axion/collision_groups/<name>.json    groupes et masques
axion/block_materials/<name>.json     mappage bloc -> matériau physique
axion/tires/<name>.json               profils de pneu (ADR-159)
axion/wear_profiles/<name>.json       profils d'usure
axion/repair_rules/<name>.json        règles de réparation
```

```text
1. JSON strict          2. validation de schéma versionné ("schema": 1 obligatoire)
3. résolution des références (asset, matériaux, nodes, sockets, parts, régions)
4. compilation en CompiledDefinition, transfert au natif
5. enregistrement dans la registry, synchronisée serveur -> client au login
```

- R-580 : une definition invalide est refusée **individuellement** (`E-7001`).
- R-581 : une definition NE PEUT PAS déclencher d'exécution de code arbitraire : aucun script, aucune expression évaluée, aucune référence de classe (ADR-009).

**Tests.** T-280..T-284.

## 5.21 C-28 : Compilateur de déformation et de structure

**Purpose.** Transformer les annotations d'auteur et la géométrie en données de déformation et de structure prêtes pour le runtime. C'est le composant qui rend la déformation continue **gratuite au runtime en préparation** : tout ce qui peut être précalculé l'est.

**Inputs.** IR validé et optimisé (nodes, meshes, colliders, parts, extras), options de compilation.

**Outputs.** Sections A3D `DEFM` (régions, liaisons sommet → lattice, poids, ancrages, liaisons de points d'enveloppe) et `STRC` (graphe structurel).

**Algorithm (normatif).**

```text
A. RÉGIONS
 1. collecter les régions déclarées (extras "deform_region" ou definition)
 2. pour chaque part DEFORMABLE sans région déclarée : générer une région
    englobante automatique (OBB ajustée par analyse en composantes principales
    des sommets de la part), résolution choisie par :
        res_axe = clamp(round(longueur_axe / target_cell_size), 2, 16)
        target_cell_size = max(thickness * 4, 0.10 m), ajustable par options
 3. refuser toute région dont le volume est nul ou dont un axe dépasse 16
 3b. une part dont un axe demanderait plus de 16 nœuds à la maille cible est
    PAVÉE (CAP-128, A397) : plusieurs régions voisines, drapeau TILED, dans le
    repère de la part et sur une grille globale (mailles multiples de 2^-10 m),
    de sorte que les nœuds de deux tuiles voisines se placent aux MÊMES BITS ;
    la table de coutures liste chaque nœud qui en recouvre un autre, avec son
    propriétaire (région puis nœud de plus petit rang) ; toutes les tuiles de la
    grille sont écrites ; une résolution déclarée n'est jamais pavée

B. LIAISON SOMMET -> LATTICE
 4. pour chaque sommet appartenant à une région : calculer ses coordonnées
    normalisées dans l'OBB ; la déformation sera une interpolation trilinéaire
    des 8 nœuds de la cellule contenante -> AUCUNE donnée par sommet n'est
    stockée en dehors de (region: u8, def_w: u8) déjà présents dans Vertex
 5. les sommets hors de toute région ont region = 255 et ne sont jamais déformés

C. POIDS DE DÉFORMATION
 6. def_w par sommet = produit de :
       - le vertex group Blender "axion_deform" s'il existe (valeur 0..1)
       - un facteur de rigidité de bord : smoothstep(d_bord / rigid_margin)
         où d_bord est la distance au plus proche bord ANCRÉ de la région
         (précisé par A397 : la formule `1 - smoothstep` rendait les bords plus
         souples que le centre ; une face de couture n'est pas un bord ; une
         région sans face ancrée a un facteur de 1)
       - 0 si le sommet appartient à un node NO_DEFORM (extras `no_deform`) ou
         à un matériau NON_DEFORMABLE (jugé par la definition, qui connaît le
         registre ; la compilation d'asset ne le voit pas)
 7. quantifier en u8

D. ANCRAGES
 8. les nœuds de lattice situés hors de l'enveloppe de la part, ou marqués par
    l'auteur, ou appartenant à une face déclarée ANCHORED_BORDER, sont ancrés :
    leur déplacement est forcé à zéro (les bords soudés ne bougent pas)

E. LIAISON POINTS D'ENVELOPPE -> LATTICE
 9. pour chaque collider REFITTABLE de la part : ses points d'enveloppe reçoivent
    la même liaison trilinéaire, permettant le refit (PARTIE 14.9)

F. GRAPHE STRUCTUREL
10. les liaisons déclarées (extras "structural_links" ou definition) sont compilées
11. les liaisons non déclarées entre une part et sa part parente sont générées
    automatiquement, de type WELD, avec des capacités dérivées d'une AIRE DE
    LIAISON A_link [m²] estimée par la méthode de 15.1bis :

        capacity [J]    = material.fracture_energy   [J/m²] * A_link [m²]
        tensile  [N]    = material.fracture_strength [Pa]   * A_link [m²]
        shear    [N]    = tensile * material_shear_ratio    (— , défaut 0.6)
        torque   [N.m]  = shear * r_link                    (r_link en m, 15.1bis)

    Chaque produit est dimensionnellement vérifié par T-806b. Aucune grandeur
    n'est obtenue en multipliant une énergie par une aire ni en assimilant un
    volume à une aire.
12. vérifier que la HIÉRARCHIE de parts est acyclique et qu'aucune part n'est
    orpheline ; le réseau des liaisons n'est pas un arbre et peut boucler
    (une porte tenue par une charnière et un loquet, A397)

G. VALIDATION FINALE
13. taille totale des données de déformation par asset (octets compilés de
    DEFM et STRC) <= assets.max_deform_bytes (défaut 4 MiB) et nombre de régions
    <= deformation.max_regions (défaut 32, R-190, jusqu'à 254 : borne du format) ;
    sinon agrandissement uniforme de la maille par pas de 1,25 (réduction des
    résolutions de lattice), avec avertissement, jusqu'à respecter les limites ;
    si même la maille la plus grossière ne tient pas, les groupes les moins
    prioritaires restent rigides, un avertissement chacun
```

- R-590 : la compilation de déformation est **entièrement hors ligne** (compilation d'asset). Aucun calcul de liaison n'a lieu au runtime.
- R-591 : la génération automatique de région et de liaison structurelle rend le système utilisable **sans aucune annotation d'auteur** : un GLB brut d'une carrosserie devient déformable avec des défauts raisonnables. Les annotations servent à contrôler, pas à activer.
- R-592 : le compilateur est déterministe (même entrée, même sortie bit à bit), table de coutures comprise : `f64` pour la géométrie, rien d'autre que `+ − × ÷ √`, aucun FMA, aucune itération sur une table de hachage, ordres fixes. Les deux nœuds d'une couture se placent aux mêmes bits (`DeformRegionDesc::node_position` est la formule normative), et la validation le rejoue (A397).

**Budget.** Compilation : `assets.max_compile_ms` partagé avec le reste du pipeline.

**Failure modes.** FM-10 région dégénérée → refus nommé (`E-8010`) ; FM-11 dépassement de taille → réduction automatique + avertissement ; FM-12 hiérarchie de parts cyclique → refus (`E-8011` ; une boucle de liaisons n'en est pas une, A397).

**Metrics.** `axion.deform.regions_compiled`, `axion.deform.lattice_nodes`, `axion.deform.compile_ms`, `axion.struct.links_generated`.

**Tests (suite, A397).** T-1330 à T-1339 (compilateur 17, `deform_compile.rs` : T-1330 régions automatiques et déclarées, panneau mince qui plie plus que son épaisseur ; T-1331 LOD ; T-1332 poids ; T-1333 ancrages ; T-1334 liaisons d'enveloppe ; T-1335 réseau et boucles ; T-1336 limites de taille et de régions ; T-1337 déterminisme sur plusieurs fils ; T-1338 capacités par l'aire ; T-1339 pavage, coutures au bit, validation d'une couture altérée).

**Tests.** T-800 (région auto sur une carrosserie de référence), T-801 (LOD conserve les régions), T-802 (poids de déformation cohérents avec les vertex groups), T-803 (ancrages générés sur les bords soudés), T-804 (liaisons de points d'enveloppe complètes), T-805 (graphe structurel auto acyclique), T-806 (réduction automatique sous la limite de taille), T-807 (déterminisme de compilation).

**Acceptance.** Un GLB de véhicule de référence **sans aucune annotation** produit des régions de déformation, des poids, des ancrages et un graphe structurel valides ; le même GLB annoté produit exactement les régions déclarées par l'auteur.

---
## 5.22 C-30 : Scene Graph

```rust
pub struct SceneGraph {
    pub parent: Vec<u32>, pub local: Vec<Affine3A>, pub world: Vec<Affine3A>,
    pub flags: Vec<u32>, pub dirty: BitSet, pub mesh: Vec<u32>, pub bone: Vec<u32>,
    pub part: Vec<u16>, pub region: Vec<u16>, pub visible: BitSet, pub state: Vec<u8>,
}
```

Propagation linéaire grâce à l'ordre topologique, sans récursion ; parallélisable **entre** assemblies, jamais à l'intérieur.

- R-600 : les nodes `PHYSICS_DRIVEN` reçoivent leur transform de C-31 avant propagation.
- R-601 : la déformation **n'affecte pas** les transforms de nodes : elle agit sur les sommets et sur les points d'enveloppe. Un node dont la géométrie est déformée conserve sa transform. Les effets de désalignement (une porte tordue) sont modélisés par le **décalage du repère de joint** (PARTIE 18.5), pas par une transform de node arbitraire. Cette séparation évite toute rétroaction déformation → hiérarchie.

**Budget.** `axion.scene.propagate_ns` inclus dans `budgets.sim_ns_per_tick`.

**Tests.** T-290..T-292, T-612.

## 5.23 C-31 : Physics World

**Décision (ADR-002).** `rapier3d` + `parry3d` (Apache-2.0).

```text
- un IslandManager, une BroadPhase, une NarrowPhase, un PhysicsPipeline par dimension
- pas fixe sim.fixed_dt, sim.max_substeps
- solveur : physics.velocity_iterations (4), physics.position_iterations (1)
- sleeping (seuils 0.05 m/s, 0.05 rad/s, 0.5 s)
- CCD sur déclaration, ou automatique si |v| * dt > 0.5 * plus petite dimension
- contacts persistants avec conservation de l'impulsion maximale par paire et
  par tick, exposés à C-41
```

- R-610 : une ou plusieurs grappes de simulation par dimension, chacune un monde physique avec son origine flottante, réunissant ce qui peut interagir ; créées au premier besoin, détruites quand elles n'ont plus ni assembly ni joueur. Les plafonds de R-613 et le gouverneur se jugent sur la dimension entière (ADR-207 D1, amendement A110).
- R-611 : gravité par dimension (`physics.gravity`, défaut −9.81), jamais déduite de la gravité vanilla des entités. Depuis ADR-214 D1 (amendement A120), `physics.gravity` est la gravité des dimensions que personne ne règle ; chacune peut déclarer la sienne (R-1001).
- R-612 : au-delà de `physics.simulation_radius` (défaut 128 blocs) de tout observateur, sommeil forcé, jamais suppression. Les observateurs d'une dimension sont ses joueurs non spectateurs, puis les engins dont un mod fait charger la trajectoire et à qui le serveur l'accorde (R-646) : un tel engin est son propre observateur tant que sa demande court (amendement A378, CAP-97).
- R-613 : plafond `budgets.max_active_bodies` ; au-delà, endormissement des bodies les plus éloignés et les plus anciens, déterministe et journalisé ; l'ancienneté se compte sur la dimension entière, toutes grappes comprises (ADR-207, tranche 2). Un ensemble attaché (ADR-171 D7) se relève, s'endort, se réveille et se compte sous le plafond comme un tout : à portée dès qu'un de ses membres l'est, entier ou pas du tout (CAP-37).
- R-614 : les entités vanilla sont représentées par des **colliders temporaires** (capsule pour les êtres vivants, AABB sinon) reconstruits chaque tick dans le rayon d'influence. L'effet d'une collision sur une entité vanilla est appliqué côté Java via les API standard, sur le thread autoritatif, et est configurable. **Un être vivant a une masse finie tirée de son volume** (ADR-210, amendement A119) : son collider est alors dynamique sans rotation, de `volume de la boîte × physics.entity_density` (125 kg/m³ ; 0 : un mur), bornée à [1, 6000] kg ; l'assembly n'est déviée qu'à proportion des masses et l'entité reçoit `Σ J·n / m`. Restent des **murs** (collider cinématique) : ce qui n'est pas vivant, ce que le jeu tient pour solide (`canBeCollidedWith`), un mob à la fois sans IA et sans gravité, les types du tag `axion:immovable` (les boss, `#forge:bosses`), et tout quand `physics.entity_push` est faux. Un être vivant poussé garde son élan jusqu'à ce que le frottement du sol (`μ·g`) l'arrête, au lieu de le perdre au frottement de vanilla ; un mob sans IA, dont le jeu n'applique pas la vitesse, est alors déplacé par le moteur, blocs compris. Pour la collision continue, une cible qui se déplace n'arrête que ce qui s'en rapproche de plus de 1/64 de bloc dans le pas, son propre mouvement compris : le joueur debout sur un véhicule rapide n'en bride pas la course (ADR-202 D5, amendement A371).
- R-615 : la narrow phase publie pour chaque paire de contact : point, normale, impulsion normale et tangentielle, vitesse relative au point, masses et matériaux — données requises par C-41 (exigence 10). L'impulsion d'une paire et son point sont lus sur les seuls points de contact que le solveur a vus au sous-pas ; un point qu'il n'a pas vu garde l'impulsion d'un sous-pas passé, qui n'est pas celle-ci (ADR-202, amendement A75).

**Failure modes.** FM-20 NaN → restauration du dernier état valide (`E-2030`) ; FM-21 budget dépassé → réduction des sous-pas puis sommeil ; FM-22 empilement instable → amortissement local puis sommeil, jugé sur les seuls corps que la simulation meut : un proxy (R-614), reposé à chaque pas, n'est ni jugé ni amorti (ADR-123 §10, amendement A290).

**Tests.** T-300..T-307.

## 5.24 C-32 : Collider Builder

Sources de collider par priorité : extras du node → definition → génération automatique (`auto_box`, `auto_sphere`, `auto_capsule`, `auto_convex`, `auto_compound`) → aucun.

- R-620 : génération à la **compilation**, jamais au runtime.
- R-621 : `auto_compound` regroupe les colliders des enfants — mode recommandé pour les carrosseries.
- R-622 : masse déclarée prioritaire, sinon calculée depuis les densités ; centre de masse calculable ou déclarable.
- R-623 : tout collider de body dynamique est marqué `REFITTABLE` par défaut si sa part porte au moins une région de déformation ; l'auteur peut poser `NO_REFIT` (collider structurel figé, par exemple un châssis).

**Tests.** T-310..T-312.

## 5.25 C-33 : Vehicle System

Spécifié en **PARTIE 12** ; ses vues et son tableau de bord en 12.10 (ADR-170, amendement A20).

**Tests.** T-320..T-329.

## 5.26 C-34 : Joints & Constraints

Types V1.0 : `FIXED`, `REVOLUTE`, `PRISMATIC`, `SPHERICAL`, `GENERIC` (6 DOF configurables), `ROPE` (distance maximale), `SPRING`.

Chaque joint supporte limites, moteur (vitesse cible + force max), amortissement, raideur, **friction interne**, et seuils de rupture (force, couple, énergie).

- R-630 : la rupture d'un joint est un événement synchronisé, jamais un effet client.
- R-631 : un joint dont les deux bodies dorment n'est pas résolu.
- R-633 : **un couplage lie deux joints** (ADR-188, amendement A40, schéma de definition 9). `couplings[]` : `name`, `type` — `gear`, deux `revolute`, `ω_b = −rapport × ω_a` ; `rack`, un `revolute` puis un `prismatic`, `v_b = rapport × ω_a`, le rapport étant le rayon du pignon en blocs —, `joints` (deux noms de joints distincts) et `ratio` (de 0,001 à 1000 en valeur absolue ; le signe dit le sens). Seize couplages au plus par assembly. Le natif l'impose dans le solveur de `rapier` (ADR-203, amendement A78, correctif P5 du paquet vendorisé) : une ligne de vitesse au rapport, avec la correction de dérive de son écart de position, résolue à chaque passe de chaque sous-pas interne en bloc avec toutes les lignes de ses deux joints — égalités exactes, moteurs, butées et frictions bornés —, si bien qu'une charge sur la pièce menée (frein, ressort, poids désaxé) passe à la menante quelle que soit sa masse ; aucune impulsion hors du solveur, ordre de création, nombre de balayages fixe. Ce que les deux joints déclarent — limites, moteur, friction — vaut ; un joint rompu rompt le couplage. `DEFN` 7, `CouplingDesc` de 16 octets, ABI 45. Depuis ADR-201 (amendement A65) : la liste des types est **fermée** (`gear`, `rack` ; une transmission entre deux translations n'existe pas, un type de plus serait une contrainte native, D4) ; le bloc d'état d'ADR-168 (version 7) porte l'écart de position de chaque couplage, que le client qui restaure reprend aux poses posées et rejoue comme le serveur (D1) ; `SIM_OUT` (schéma 11) porte, après les attaches, l'état de chaque couplage éveillé (un corps dynamique de ses joints ne dort pas) — `CouplingState`, 24 octets : handle, rang, drapeau rompu, rapport tenu, écart de vitesse, écart de position — que `/axion couplings` montre (D2) ; ABI 51. Le rapport réglé se sauve par `axion:params` ; l'écart de position ne se sauve pas : relu, le couplage tient la position qu'il trouve.
- R-634 : **une definition a une échelle** (ADR-188 D6, amendement A40, schéma de definition 9). `scale`, de 0,1 à 10, 1 par défaut : le compilateur d'assets cuit le facteur dans l'asset (option `definition_scale`, qui se compose par produit avec `scale` de l'asset — sommets, nodes, translations des clips, liaison des os), et la definition acceptée voit ses longueurs multipliées (le reste du document intact, ce que `DefinitionScale` classe champ par champ) ; une surface suit le carré, le rayon du pignon d'une crémaillère et la plage de son rapport suivent. Ni masse, ni couple, ni raideur, ni rapport d'engrenage, ni force de rupture, ni vitesse : une masse déclarée reste, une masse calculée suit le cube. L'empreinte est celle du texte de l'auteur. Un asset à l'échelle 1 garde ses octets ; `COMPILER_VERSION` 16.
- R-635 : **une instance a une échelle** (ADR-189, amendement A41). `Assembly.scale()` / `Assembly.setScale(double)` : un facteur de 0,1 à 10 (arrondi au millième) qui multiplie celui de la definition, l'échelle effective tenant elle aussi de 0,1 à 10. Le moteur compile une variante de definition par échelle (`<id>#scale=<échelle>`, `content.max_scale_variants`, 64 par défaut, refus nommé au-delà) ; changer d'échelle relie l'instance à sa variante (ADR-175 D5) : longueurs de l'état × `f_nouveau / f_ancien`, origine du corps racine en place, vitesses, angles et masses gardés, occupants gardés par siège. Le facteur se sauve (`axion:scale`, clé optionnelle du schéma 6, 22.2) et se réplique (donnée d'entité) ; le client garde l'ancienne variante jusqu'à ce que la nouvelle soit prête. Depuis ADR-201 D3 (amendement A65) : `Assembly.setScale(double, String cause)` nomme qui demande (`espace:chemin`, comme le gel), `setScale(double)` vaut `axion:api` et `/axion scale` `axion:admin` ; `Assembly.scaleCause()` la relit, `/axion scale <cible>` la dit, `axion:scale_cause` la sauve (22.2).
- R-632 : un joint peut être **grippé** (`JAMMED`) : sa friction interne et ses limites sont modifiées par la déformation de la région qui porte son ancrage (PARTIE 18.5). Le grippage est un état déclaratif et réversible par réparation.

- R-636 : **un moteur de joint se commande** (ADR-216 D1 à D4, amendement A122, CAP-77, schéma de definition 15). Un moteur est commandable quand il déclare `max_force` et `max_speed` (bloc par seconde, ou radian par seconde) ; son mode reste celui de sa déclaration, `speed` (vitesse, |`speed`| ≤ `max_speed`) ou `target` (servo, dans les `limits` ; sans elles, ]−π ; π] pour une rotation), la valeur déclarée étant la consigne de départ. `speed` et `target` ensemble se refusent. `motor.command: { target?, speed?, max_force? }`, chacun `{ source, scale?, offset? }`, commande une grandeur par une source (A.4, d'addon, une variable ou `input.<nom>`), bornée à ce que la definition déclare ; une valeur illisible ou non finie est ignorée et la consigne précédente tient (R-1110). Sans `max_force` et `max_speed`, `command` se refuse ; un `command.target` sur un moteur en vitesse, une variable `replicate: none` comme source et la commande du joint mené d'un couplage aussi, chacun à son chemin. Le serveur calcule la consigne une fois par tick et l'envoie au natif (`SET_JOINT_MOTORS`) quand elle change. Le natif la tient au joint : un servo suit une rampe à la vitesse commandée, qui reste à moins d'un demi-tour de l'angle d'une rotation ; une rotation sans limites prend le plus court chemin ; un moteur en vitesse arrêté sous 0,05 rad/s ou bloc/s saisit la position et la tient par un servo rigide, sous la même force. Une consigne changée réveille l'assembly ; une vitesse non nulle ou une rampe en cours la tient éveillée ; R-612 reste applicable. Un joint rompu refuse la commande ; un joint grippé garde limites et friction du grippage. La rampe ou la position tenue voyage dans l'état (bloc d'état 10, `JointState` de `SIM_OUT`) et se sauve par nom de joint (`axion:joint_motors`, 22.2). `animations.<nom>.drives_joint` n'est pas exécuté et l'avertissement du chargement le nomme (R-932).
- R-637 : **un moteur de joint se commande aussi par l'API et par un contrôleur, et le conducteur le prédit** (ADR-216 D2 à D4, amendement A166, CAP-77). `Assembly.joints()` (thread serveur, R-1755) rend les noms, une `JointView` (type, position, vitesse, force, couple, rompu, grippé, consigne appliquée) et `drive(nom, commande)` / `release(nom)` au résultat nommé ; la commande porte une cible, une vitesse ou une force maximale et remplace la précédente ; hors des bornes de l'instance elle est refusée, jamais tronquée ; un joint inconnu, sans moteur commandable, mené par un couplage ou rompu, une cible sur un moteur en vitesse et une valeur non finie aussi. `ControllerOutput.joint(nom, commande)` vaut pour le tick ; `VehicleView.joint(nom)` lit le joint. Priorité, grandeur par grandeur : contrôleur, API, source déclarée, valeur déclarée ; les signaux continus se bornent. `joint.<nom>.max_force` et `joint.<nom>.max_speed` sont des paramètres de l'instance (R-1084), à la base déclarée, que `rename.joints` porte ; la commande de l'API se sauve par nom (`axion:joint_commands`, 22.2). La consigne appliquée est la source `joint.<nom>.command` (A.4). Le client qui conduit calcule la même consigne — contrôleurs prédits, commandes de l'API annoncées par une donnée synchronisée de l'entité, sources et paramètres prédits — et ne l'envoie à son monde prédit que lorsqu'elle change ; les contrôleurs des autres membres de son ensemble ne se prédisent pas.
- R-638 : **une surface mobile entraîne ce qui la touche** (ADR-216 D5, D6, amendement A167, CAP-78, schéma de definition 18). `moving_surfaces` déclare au plus seize surfaces aux noms uniques : `node` (un node du modèle, qui porte au moins un collider de son corps, lui ou un descendant), `velocity` `[x, y, z]` en blocs par seconde au repère du node pour une commande de 1, de norme au plus 40 blocs/s, `max_angle` dans ]0 ; π/2] (les faces dont la normale est à moins de cet angle du +Y du node entraînent ; le dessous et les flancs d'un tapis, non), et `command` `{ source, scale?, offset? }` facultatif, lu au début du tick et borné à [−1 ; 1] (sans lui, 1 ; une variable `replicate: none` est refusée, une variable par siège se nomme avec son siège) ; chaque écart est refusé en nommant son chemin. Le corps qui porte la surface ne bouge pas pour convoyer : le crochet de contact du monde écrit, sur chaque point d'une paire dont un collider porte une surface de commande non nulle et dont la face entraîne, `tangent_velocity = s₁ − s₂` (vitesse de la surface du premier collider moins celle du second, au monde, projetée sur le plan de contact) ; les impulsions vont aux deux corps, un convoyeur libre et léger recule sous sa charge. Il n'écrit rien sur une paire dont un collider est le proxy d'une entité (R-614) : les entités ne passent pas par le solveur, une surface les entraîne par le portage (R-639) et leur proxy ne suit que leur point d'appui ; une entité que la surface n'entraîne pas (`carry: false`, limite, palier du gouverneur) ne glisse donc pas contre la bande, ni n'en est poussée. Un rayon de roue qui touche une face entraînante ajoute la vitesse de la surface à celle du corps touché. Une commande qui change réveille les corps au contact de la surface, celui qui la porte et les véhicules à portée de ses roues. Java envoie la commande quand elle change (`SET_MOVING_SURFACES`, opcode 63 : 12 octets puis une commande `f32` par surface) ; le natif la garde, la suit au rebasage et au changement de grappe (ADR-207) et l'inscrit au bloc d'état natif 12 (le nombre de surfaces mobiles au `u16` de l'octet 24 de l'en-tête, porté à 32 octets, puis 8 octets par surface mobile en fin de bloc, après les bogies : commande `f32`, 4 octets à zéro). `DEFN` 11 : drapeau `MOVING_SURFACES` (bit 3), section en fin de `DEFN`, après la section chenilles (en-tête de 4 octets : nombre `u16`, 2 octets à zéro ; 24 octets par surface : référence du node `u32`, vitesse `f32×3`, angle `f32`, mot de drapeaux `u32` : bit 0 `GROUND_FREE`, les autres refusés en `moving_surfaces.flags`). ABI 67 (agencement commun avec l'air : amendement A167). La commande est annoncée aux clients par une donnée synchronisée de l'entité : le monde prédit pose la même sur le véhicule, les membres de son ensemble et ses proxies d'assemblies. Sources `surface.<nom>.speed` (vitesse commandée, blocs/s, signée) et `surface.<nom>.travel` (distance parcourue, blocs, intégrée au tick sur la commande annoncée, comme l'angle d'une roue au rendu), et `joint.<nom>.command` (R-637), au schéma 18 (A.4). Le portage des joueurs, des mobs et des items par la surface est à ADR-216 D7. **`ground_contact`** (booléen, vrai par défaut ; amendement A202, ADR-217 D5) : à `false`, les colliders de la surface **ne touchent pas le sol** — le crochet de contact retire d'une paire les points dont l'autre collider est celui du monde (sans corps, ou d'un corps fixe) et dont la normale sortante du collider est à moins de 60° du bas du corps, ou de son axe avant-arrière sans regarder vers le haut (amendement A370, T-1207) ; les flancs, le dessus et ce que la surface porte restent solides. Les bouts d'une bande sont ceux que les rampes de R-1103 abordent : tenus aussi par le collider, ils arrêtaient l'engin devant une marche de 0,25 bloc. La bande d'une chenille est cette surface : le sol la tient par les rayons des galets, non par son collider, et ce qui est posé dessus la voit défiler. Refusé (`$.moving_surfaces[i].ground_contact`) sans `vehicle.tracks`. Une surface de bande de chenille se lit `track.<nom>.speed` ; avec `velocity` `[0, 0, −40]` (le maximum) et `scale` 0,025, la vitesse de la surface est la vitesse de la bande, bornée à ±40 blocs/s.
- R-639 : **une surface mobile entraîne aussi les joueurs, les mobs et les items qu'une assembly porte** (ADR-216 D7, amendement A168, CAP-78, CAP-14). Le balayage de collision rend, avec le corps, le rang du collider touché et la normale de la face (déjà dans sa réponse, ADR-191 D5) ; le support (ADR-178 D2) les retient, et le portage les relit à chaque tick sur la face où l'entité s'appuie. Sur un collider qu'une surface couvre — la dernière déclarée dont la commande annoncée n'est pas nulle, comme au crochet natif — et sur une face que `max_angle` admet, le portage ajoute `vitesse × 1/20 s` : la vitesse au monde, rotation du corps · rotation de repos du node dans le corps · `velocity` · commande annoncée, projetée sur le plan de la face. Au serveur, pour les mobs et les items, ce pas est un déplacement de l'entité que les blocs et les assemblies arrêtent (un tapis ne pousse personne dans un mur), sans faire naître ni mourir son support, l'entité restant au sol ; chez le client pour son joueur, de même, et le serveur ajoute le même pas, au retard où il porte le joueur, à sa position et à ses références de déplacement (ADR-178 D4) : marcher à contresens s'en déduit. Le proxy d'une entité portée ne suit que son point d'appui, au serveur comme dans le monde prédit : le solveur ne l'entraîne pas (R-638), il ne glisse donc pas sur la bande, et ne tire ni ne retient un convoyeur libre. Le balayage de collision des entités ne bute pas sur un contact déjà là que le pas n'enfonce pas de plus de 10⁻⁴ bloc (le jeu laissé au contact) : une boîte posée sur une face qui bouge d'un rien glisse le long d'elle sans perdre son pas. Sur la face d'un collider convexe, la normale qu'il rend est celle de la face, lue au point de contact, et non celle du calcul en simple précision, qui en penche de quelques millièmes de radian à quelques degrés entre deux faces presque confondues ; un tel contact que le pas longe sans y entrer de plus de 10⁻⁴ bloc n'arrête pas non plus le pas, que la boîte touche déjà la face ou en soit à un rien (ADR-216, point ouvert 10, amendement A183). Un joueur qui quitte son support en l'air garde l'horizontale du portage du tick, corps et surface. `carry: false` arrête et n'entraîne rien ; au-delà de `physics.carry_max_entities` pour son assembly, une entité n'est ni portée ni entraînée ; au deuxième palier du gouverneur, le transport des entités autres que les joueurs est coupé, surfaces comprises (ADR-216 Q4) : elles s'arrêtent, et la coupe se dit une fois au journal, sa fin aussi. `/axion carry` dit, pour chaque entité portée au-dessus d'une surface, ce qu'elle a parcouru, ou pourquoi elle n'est pas entraînée (surface arrêtée, face non admise par `max_angle`, limite, palier). Ni format, ni ABI, ni protocole, ni schéma ne changent.

**Tests.** T-330..T-334, T-950..T-953 ; R-636 : T-964 (natif : rampe, vitesse, plafond de force, maintien sous chocs, rotation sans limites, grippage, sommeil, instantané), T-965 (schéma 15, refus nommés, consigne d'une source, `JointMotorsTest`, `DefinitionJointMotorsTest`), T-966 (frontière : `SET_JOINT_MOTORS` et `JointState` au bit près) ; R-637 : T-967 (priorité, bornes et paramètres, refus nommés, sauvegarde par nom et renommage, envois au monde, source et vue, contrôleurs), T-972 (GameTest : l'API puis un contrôleur commandent un bras, puis le rendent) ; R-638 : T-968 (natif : caisse entraînée dans le sens et à la vitesse commandés, repère du node, dessous et flancs sans effet, proxy d'une entité jamais entraîné par le solveur, commande 0 et bornes, convoyeur libre qui recule, véhicule à roues entraîné, réveil d'une caisse endormie, bloc d'état 12, refus, coût du crochet mesuré), T-973 (schéma 18, refus nommés, commande d'une source, section du `DEFN` 11 et `SET_MOVING_SURFACES` au bit près, sources) ; R-639 : T-969 (la surface du collider touché, la vitesse au monde depuis la pose du corps et celle du node, les faces admises, le pas d'un tick, l'horizontale qu'un saut garde, les raisons de ne pas entraîner ; natif : une boîte qui frôle une face à peine penchée vers son pas glisse, une boîte qui touche un mur n'y entre pas), T-974 (GameTest : un mob et un item suivent un tapis dans le sens de sa vitesse puis butent contre un mur sans le traverser ; commande 0 et `carry: false`, ils ne bougent pas). T-1034 (GameTest, amendement A260 : une plateforme monte puis redescend un mob et une caisse ; un portillon emporte celui qui tient sur son marchepied ; une rampe garde ce qu'elle incline et relève ; un tapis `static` d'un seul corps porte sur toute sa longueur).

## 5.27 C-35 : Damage Model

Spécifié en **PARTIE 13**.

**Tests.** T-836..T-849 (amendement A394).

## 5.28 C-36 : Particle Solver

Spécifié en **PARTIE 17**.

**Tests.** T-350..T-357, T-930..T-945.

## 5.29 C-37 : Animation System

Spécifié en **PARTIE 18**.

**Tests.** T-360..T-368, T-950..T-959.

## 5.30 C-38 : World Collision Provider

```text
1. Java maintient un cache de tuiles de collision (sections 16³ alignées)
2. une tuile est produite en itérant les VoxelShapes via Level.getBlockCollisions
   sur l'AABB de la section -> liste compacte de boîtes quantifiées en 1/16 bloc
3. les tuiles sont envoyées par lot et converties en compounds statiques
4. un BlockEvent ou un LevelChunkEvent invalide la tuile ; reconstruction amortie
   à world.tiles_per_tick (défaut 8) par tick
5. les tuiles sans assembly proche (world.tile_radius, défaut 3) sont libérées
```

- R-640 : la construction ne charge **jamais** de chunk ; une section non chargée est traitée comme **pleine et solide** (choix conservateur, empêche toute traversée), hors les trois cas du vol sans terrain où elle est vide (R-647). « Chargée » veut dire que le chunk est là, complet : un ticket posé qui le fait arriver ne suffit pas (`hasChunk` de Minecraft répond vrai dès le ticket, et y lire un bloc attendrait sa génération), et un corps à créer sur un chunk qui arrive attend qu'il soit là (R-644). À part de la construction, le serveur demande les chunks de la course des véhicules qu'un joueur pilote (R-646, amendements A5 et A128, CAP-35).
- R-641 : au-delà de 4096 boîtes, la tuile est représentée par une heightfield conservative, avec avertissement.
- R-642 : les fluides sont des **volumes de flottabilité** (capteurs), chacun avec la masse volumique de son fluide ; poussée d'Archimède et traînée appliquées selon le volume immergé. **Immersion continue** (ADR-213 D1, amendement A124) : le volume du corps (celui de ses colliders) se partage en huit cellules, les octants de son emprise locale ; l'immersion d'une cellule est la part de son étendue verticale, à la pose du sous-pas, couverte par les boîtes de fluide puis par la surface plate de la dimension, et sa poussée `ρ·V/8·part·g` s'applique au milieu de sa part immergée. La part d'une cellule prise dans un solide fixe sous la plus haute eau du corps compte comme immergée. Dans le fluide, au point de chaque cellule et selon sa part, une traînée quadratique sur les axes du corps (faces de l'emprise, `Cd` 1) et un amortissement linéaire (0,5 s⁻¹, choix de modèle) sur la vitesse relative à l'eau immobile ; leur impulsion d'un sous-pas est bornée pour ne jamais inverser cette vitesse ; l'air ne traîne que la part sèche. Un volume de fluide qui change réveille les corps endormis qu'il touche. **Densité par fluide** (ADR-213 D3) : de la plus forte à la plus faible, le fichier du serveur (`[fluids."<ns>:<chemin>"]`), l'API (`PhysicsService.setFluidDensity`), le contenu d'un mod (`axion/fluids/<chemin>.json`), sinon celle du type du fluide ; nulle ou négative, elle ne porte pas ; la fusion des boîtes ne mêle pas deux densités ; le client qui prédit reçoit les densités en vigueur (`S2C_FluidDensities`). **Coque déclarée** (ADR-213 D2, amendement A152) : le bloc `water` d'une definition (schéma 18) déclare jusqu'à 64 flotteurs, chacun une boîte de côtés `size` centrée à un node et tournée comme lui, de volume celui de sa boîte ou `volume` ; un corps qui en a perd ses octants, ses cellules sont ses flotteurs. `drag` déclare les surfaces `Cd·A` de la traînée dans l'eau sur les axes x (`side`), y (`vertical`) et z (`forward`) du corps, partagées entre les corps de l'assembly selon le volume de leurs cellules ; `damping` l'amortissement linéaire de chaque corps (0,5 s⁻¹ sans). Tous deux se partagent entre les cellules d'un corps selon leur part du volume, et sont des paramètres d'instance (`water.drag.side`, `water.drag.vertical`, `water.drag.forward`, `water.damping`, R-1084). Java les envoie au natif par `SET_WATER`, au serveur comme au monde prédit, à la création d'un corps et à chaque réglage. `physics.gravity_scale` et `bodies[].gravity_scale` (de −10 à 10) ne règlent que le poids. **Ballasts** (ADR-213 D6, amendement A154) : `water.ballasts`, seize au plus, noms uniques (catégorie `ballast`, renommable par `rename.ballasts`), chacun `{ name, node, capacity, rate, size?, command }` — `capacity` dans ]0 ; 1 000] m³, `rate` dans ]0 ; 100] parts par seconde, `size` les côtés de sa caisse (un cube de sa capacité sans), `command` une source (`source`, `scale`, `offset`), une variable répliquée. À chaque tick du serveur, le niveau suit sa commande, bornée à [0 ; 1], au plus à `rate`, et l'eau embarquée, niveau × `capacity` × masse volumique du fluide à l'origine de l'assembly (celle de l'eau hors de tout fluide), bornée à 10⁶ kg, s'ajoute à la masse du corps du node comme une charge portée (R-1102) : un pavé plein de côtés `size` centré au node, par `SET_LOADS` (seize charges et seize ballasts, 32 entrées). La masse de référence des suspensions ne la compte pas (R-1060). Le serveur annonce le niveau et la masse de chaque ballast (donnée synchronisée de l'entité) ; le monde prédit pèse la même eau. Plonger, remonter et l'assiette en viennent ; la tenue de profondeur n'est pas un automatisme du moteur (un contrôleur lit `body.depth`). Sauvegarde : `axion:ballasts` (22.2). **Surface tenue à l'épaisseur que le pas résout** (ADR-213 tranche 6, amendement A245) : une cellule dont la raideur `ρ·g·V/(2h)` rapportée à la masse, par le carré du pas (`ω_c²·dt²`), dépasse 2 voit son segment prolongé vers le haut, depuis son bas, jusqu'à `g·dt²/(2·ρ_rel)` de long, à volume égal ; le corps se pose à un tirant qui s'écarte du vrai de `g·dt²/2` au plus, au lieu de sauter hors de l'eau ou de diverger (une plaque de 3 × 0,1 × 3 m à 20 ou 50 kg/m³ à 1/30 s) ; un corps dont le tirant est résolu garde ses bits ; la part immergée rapportée reste la part géométrique. Modèle explicitement approximatif, documenté.
- R-643 : chaque bloc d'une tuile garde le **matériau physique** que résout le mappage data-driven `block_materials` (héritage par tag, défaut générique). Aucun nom de bloc n'est codé en dur. Une tuile porte une palette d'au plus 16 matériaux — au-delà, les moins nombreux prennent le dominant —, ses blocs pleins se fusionnant matériau par matériau ; trop découpée ainsi mais pas sans matériau, elle porte son seul dominant. La roue lit le matériau qu'elle touche, champ de hauteurs compris. Le contact d'un corps avec un champ de hauteurs prend la cellule touchée — frottement et rebond en moyenne sur les points d'une variété, le roulement et l'événement au point retenu ; la fin d'un contact garde le dominant (ADR-180, amendement A31).
- R-644 : un corps ne naît que sur un sol **bâti et à jour** : l'abri de son assembly et tout ce qu'il occupe en tête ont leur tuile au natif, hors de la file des invalidations. Sinon sa création attend son tour, l'assembly remise en file (ADR-197, amendement A51).
- R-645 : la face commune de deux boîtes du monde — de deux tuiles voisines, ou de deux colliders d'une même tuile — n'est pas une surface. Un point de contact posé sur une face de boîte qu'une autre boîte de tuile cache, ou sur une arête dont une face est cachée, et dont la normale penche vers cette face cachée, est écarté avant le solveur ; l'arête d'un sol plat ne pousse donc pas de côté. Le contact d'un corps avec le monde ne dépend ainsi ni de l'ordre de pose des tuiles ni du groupement de leurs boîtes en colliders. Un champ de hauteurs (R-641) ne cache rien et n'est pas jugé. Restent dans l'ordre de leurs paires les contacts réels d'un corps posé sur plusieurs tuiles à la fois, que le solveur résout l'un après l'autre (ADR-202, amendement A74). La collision continue suit la même règle (ADR-202 D4, amendement A371) : une face cachée n'arrête pas un corps rapide qui passe d'une boîte à l'autre du même sol ; un impact n'est écarté que si toute la part de la face que le corps peut atteindre pendant le pas est cachée, si l'arête n'est pas le creux d'un mur et si le corps ne s'enfonce pas dans le sol — un mur au ras d'une section, une dalle mince et une chute sur la jointure arrêtent toujours.
- R-646 : **la trajectoire d'un véhicule piloté se charge** (ADR-212 D1 à D5, amendement A128, CAP-35). Chaque tick, pour chaque véhicule (`kind: vehicle`) dont un joueur tient le siège `driver`, le serveur extrapole sa course — un arc à taux de lacet constant depuis sa pose et ses vitesses — sur `world.trajectory.horizon_s` secondes, et demande les colonnes du couloir (l'emprise de son ensemble attaché, plus 8 blocs), par temps d'arrivée, par un ticket `axion_trajectoire` de niveau complet (33 : ni entités ni blocs ne tournent ; depuis l'amendement A384, un joueur à bord : 32, où Minecraft peut envoyer le chunk, et 29 — 31 avant l'amendement A388 — pour les colonnes où l'engin passera lui-même, où il peut y tourner et où leurs voisines sont complètes à temps, sans qu'aucune entité ni aucun bloc n'y tourne de plus ; depuis l'amendement A389, ces deux niveaux ne se demandent d'avance que pour un engin à plus de 100 m/s à l'horizontale : jusque-là, 33 tant que le chunk n'est pas là, 32 ensuite, jamais 29, car un niveau plus bas fait générer aussi les voisins, au même rang que les chunks des autres engins, et un engin sans joueur attendait sans fin derrière eux), renouvelé à chaque tick et qui expire seul en 40 ticks. Bornes : `world.trajectory.chunks_per_vehicle`, `chunks_per_dimension` et `requests_per_tick`, les colonnes les plus lointaines étant toujours les premières laissées ; depuis l'amendement A184, `world.trajectory.pending_per_dimension` (16 par défaut, mesuré) borne aussi les colonnes demandées dont le chunk n'est pas encore là, par dimension, les plus proches gardées ; depuis A388, une colonne qu'un joueur attend y compte tant qu'elle n'est pas prête à partir, ou à faire tourner l'engin là où il passe, et non dès que son chunk est là : le couloir ne court pas au loin devant une rangée proche inachevée ; et une dimension dont la file de tâches de chunks passe 64 tâches ne reçoit plus qu'une colonne neuve par tick. Minecraft génère au même rang tout ce qu'un ticket de même niveau demande, et une longue file retarde celles que le véhicule va atteindre ; au-delà de 100 m/s, `requests_per_tick` et `pending_per_dimension` croissent en proportion de la vitesse de l'engin le plus rapide (A384), les colonnes tenues gardant leurs bornes ; `0` à l'une d'elles ou à l'horizon coupe le chargement. Aux paliers de FM-21 (25.6), l'horizon et les demandes passent à 3/4, 1/2, 3/8 puis 1/4 (`SAFE`), les demandes jamais sous 1. Métriques `axion.world.trajectory.*`. Un véhicule qui devance la génération trouve la section pleine de R-640, et s'arrête devant elle (R-648). Depuis la tranche 3 (amendement A173, CAP-97), une assembly dont un mod demande le chargement par `Assembly.requestTrajectoryLoading(ticks)` (1 à 1 200 ticks, renouvelable, non sauvé ; `cancelTrajectoryLoading` le retire) y a droit aussi, sous les mêmes bornes, et reste simulée où qu'elle aille (R-612, amendement A378). Un engin sans joueur au volant demande, même au-dessus du vide de R-647, les colonnes où il sera, lui et son ensemble : Minecraft ne le suivrait pas sans elles (R-649) ; la marge du couloir y reste laissée. Le serveur le refuse quand le chargement est coupé ou que `world.trajectory.allow_api` vaut `false`. Un siège `driver` quitté sans demande d'un mod laisse les tickets expirer (Q4). `/axion info <assembly>` dit l'horizon appliqué, le palier et les colonnes tenues, prêtes et laissées vides ; l'overlay `trajectory` (§31.4) trace les colonnes du couloir. Une assembly qui porte un joueur — à quelque siège que ce soit — tient aussi son propre chunk par un ticket de rayon 2 renouvelé à chaque tick (`axion_conducteur`, ADR-183, précision du 2026-12-26, amendement A379) : Minecraft décharge une entité avec son chunk, et le ticket de chunks du joueur peut arriver après les cinq ticks du ticket de téléportation ; le ticket expire 3 ticks après le départ du dernier joueur. La vue de ce joueur suit l'engin même quand son client n'envoie plus de mouvement (A384).
- R-647 : **le vol sans terrain** (ADR-212 D6, amendement A172, CAP-112). Une section dont le chunk n'est pas là est **vide**, au lieu de pleine, dans trois cas : (1) elle est hors de la hauteur de construction de sa dimension ; (2) sa dimension est déclarée sans terrain (`terrain = "none"`), par `[dimensions."<ns>:<chemin>"]` d'`axion-server-overrides.toml`, puis `PhysicsService.setDimensionTerrain`, puis le fichier `axion/dimensions/<chemin>.json` d'un mod au schéma 3, dans cet ordre ; (3) au serveur seul, elle est au-dessus du sol que le générateur de la dimension estime sans rien générer (`ChunkGenerator.getBaseHeight`, au plus haut de neuf points de la colonne, gardé par colonne) plus `world.terrain.ground_margin` blocs (96 par défaut), quand `world.terrain.ground_estimate` est vrai ; un générateur qui lève ou rend un sol hors de la hauteur de construction perd le cas 3, dit une fois au journal. Le planificateur de R-646, pour un engin sans joueur à bord, ne demande pas une colonne dont tout le couloir — l'emprise de l'ensemble, plus 8 blocs, sur sa course verticale — traverse des sections ainsi vides, et ces colonnes ne comptent pas dans ses bornes ; les demandes reprennent à la descente ; un joueur à bord, Minecraft génère de toute façon sa distance d'affichage (Q5), et le couloir se demande entier pour qu'elle soit prête. Le client applique les cas 1 et 2 à son monde prédit, le terrain voyageant dans `S2C_DimensionScale` (protocole 34) ; il n'applique pas le cas 3. Limites : une construction plus haute que le sol estimé plus la marge, dans un chunk non chargé, n'est pas vue ; un joueur à bord fait charger et générer par Minecraft sa distance d'affichage à toute altitude, ce qu'AXION ne retient pas (Q5). Métrique `axion.world.sections_unloaded_void`, jauge `axion.world.trajectory.chunks_void`.
- R-648 : **le véhicule qui devance le terrain s'arrête sans choc** (ADR-212 Q2, amendement A173). Chaque tick, une assembly à plus de 0,5 m/s dont l'emprise atteindrait d'ici 0,1 s, plus un bloc dans le sens de sa vitesse, une section pleine faute de chunk (R-640, hors R-647) devant elle et qu'elle n'occupe pas déjà reçoit des vitesses linéaire et angulaire nulles pour le pas suivant, son ensemble attaché avec elle : elle ne heurte pas le mur, ni impact, ni événement de contact, ni rupture. Son conducteur en est prévenu (`axion.trajectory.terrain_not_ready`), le journal le dit au plus une fois par minute et par assembly, la métrique `axion.world.trajectory.unready_stops` le compte. L'arrêt ne retient pas la vitesse perdue (précision A350) : un conducteur qui garde la pédale repart dès que le chunk est là, un engin lancé d'un seul coup reste à l'arrêt. Côté Java seul : ni l'ABI ni le protocole ne changent ; le monde prédit d'un client ne sait pas ce que le serveur a prêt, et l'arrêt lui arrive comme une correction.
- R-649 : **le véhicule que le monde ne suit plus** (ADR-212, amendement A367, CAP-35). Minecraft ne fait le tick d'une entité, et donc n'emmène ses passagers, que là où les chunks voisins sont complets aussi ; dans un chunk qui n'est pas complet, ou dont les entités ne sont pas encore chargées, il ne la suit plus du tout. (1) *Passagers* : au serveur, une assembly dont une pose du natif arrive sans que Minecraft ait fait son tick depuis la précédente pose elle-même ses passagers ; la zone chargée autour du joueur avance donc avec elle ; un joueur que le monde ne compte pas parmi les siens (un `FakePlayer` de mod) suit son siège sans que les chunks le suivent (A370, T-1205). La métrique `axion.entity.carried_without_tick` compte ces poses. (2) *Attente* : une assembly qui a droit à sa trajectoire (R-646) et dont la place, ou celle d'un membre de son ensemble, entrerait d'ici 0,1 s plus un bloc dans un tel chunk est tenue, vitesses nulles, avec son ensemble, jusqu'à ce que le chunk la suive ; la course demandée reste celle d'avant l'attente. Une vitesse qu'un mod impose pendant l'attente (ADR-211 D10) ne la rompt pas (amendement A391) : la dernière qui avance, ou qui tourne, devient la course à demander et à rendre ; un arrêt demandé n'y change rien. Ses vitesses lui sont alors rendues, sauf si R-648 l'arrêtait au même tick, qui ne les rend pas. Le chunk où elle est déjà ne compte pas. Son conducteur lit `axion.trajectory.terrain_not_ready`, le journal le dit comme pour R-648, la métrique `axion.world.trajectory.follow_hold_ticks` compte les ticks d'attente. L'attente vaut aussi là où une section sans chunk est vide (R-647) : la physique y passerait, l'entité non. (3) *Lecture* (ADR-233, amendement A396, CAP-130) : `Assembly.terrainAhead(horizon)` rend la distance, en blocs le long de la vitesse horizontale, où la place de l'engin, ou celle d'un membre de son ensemble, entre dans le premier chunk que le monde ne suivrait pas, et si tout est prêt jusqu'à l'horizon (]0 ; 1024] blocs) ; c'est la marche même de l'attente (`TerrainGuard.firstUnfollowed`, que `leavesFollowed` interroge), le même prédicat de chunk, le même seuil de 0,5 m/s, le même chunk exclu ; un engin tenu se lit à la vitesse d'avant l'attente. Elle ne retient ni ne ralentit rien : le mod ralentit lui-même par `forceMaxSpeed`. Au serveur seul ; le client la refuse. Côté Java seul : ni l'ABI ni le protocole ne changent.
- R-2412 : **l'horloge du serveur ne prend pas de retard sur les chunks tant qu'un joueur conduit** (ADR-212, amendement A388, CAP-107). Après chaque tick, Minecraft donne à ses tâches de chunks 50 ms de plus, même si l'heure du tick suivant est passée : tant que leur file n'est pas vide, un tick dure son travail plus 50 ms, et le serveur perd ce travail à chaque tick. Dès qu'un joueur tient le siège `driver` d'une assembly, cette échéance est ramenée à l'heure du tick suivant ; déjà en retard, le serveur partage ce qui reste des 50 ms, moitié aux chunks, avec 10 ms au moins, moitié à son rattrapage. Un tick dont le travail prend à lui seul 50 ms ou plus garde l'échéance de Minecraft. Sans conducteur, rien ne change. Aucun chunk n'est refusé ni retiré : ils arrivent dans le temps que le tick laisse.

**Tests.** T-370..T-376, T-378, T-379, T-385..T-387 (eau continue, densité par fluide, ADR-213), T-504..T-508 (coque déclarée, ADR-213 D2). R-646 : T-463 (le planificateur), T-464 (un ticket ne fait pas un chunk, GameTest), T-465 (un véhicule piloté, pédale tenue, vers un terrain neuf, GameTest), T-1106 (un chunk qui tarde arrête le véhicule, qui repart quand il arrive, GameTest ; A350), T-488 (un mod demande le chargement d'un engin sans pilote, GameTest), T-1277 à T-1279 (un engin lent conduit ne prend pas la génération aux autres, A389). R-647 : T-467 (les trois cas et le planificateur, purs), T-468 (hors de la hauteur, sans terrain, sol estimé sans génération, GameTest), T-469 (les trois sources, le message). R-648 : T-486 (la garde, pure), T-487 (l'arrêt devant un chunk absent, GameTest). R-649 : T-486 étendu (le chunk qui ne suit pas, pur), T-1198 (le conducteur emmené hors de la zone qui tourne), T-1199 (lancé, il attend et reprend sa vitesse), T-1200 (pédale tenue, il n'y entre pas), T-1291 (une vitesse redite par un mod à chaque tick ne rompt pas l'attente, A391), GameTests ; T-1290 (la même règle, pure), T-1310 (la lecture `terrainAhead`, pure : distance, bords, vitesse nulle, horizon, groupe, garde inchangée), T-1311 (la lecture en jeu, GameTest, A396).

## 5.31 C-39 : Spatial Queries

`raycast`, `sweep`, `overlap`, versions par lot ; filtres par groupe, masque, exclusion d'assembly, capteurs.

- R-650 : les requêtes ne mutent jamais le monde physique et sont parallélisables.
- R-651 : une requête depuis Java pendant la fenêtre de simulation renvoie l'état du **début du tick**.
- R-652 : les requêtes utilisent la géométrie de collision **courante**, c'est-à-dire refitée après déformation. La divergence tolérée entre géométrie visuelle et géométrie de collision est bornée par `deformation.collider_refit_threshold` et documentée (PARTIE 14.9).

**Tests.** T-380..T-384, T-856.

## 5.32 C-40 : Simulation Scheduler

**Ordre normatif d'un pas de simulation (figé ; toute variation exige un ADR) :**

```text
 1. application des commandes (spawn, despawn, forces, inputs, tuiles monde,
    impacts externes, réparations, attaches)
 2. animation procédurale et échantillonnage des pistes pilotant des nodes
    physiques, des sockets ou des repères de joint
 3. véhicules : entrées, raycasts de roues, forces de suspension et de pneu
 4. intégration physique (Rapier) : forces -> vitesses -> positions -> contacts
 5. joints, ruptures de joints
 6. collecte des contacts et des événements
 7. SOLVEUR D'IMPACTS (C-41) : contacts -> ImpactDesc enrichis
 8. MODÈLE DE DOMMAGE (C-35) : dommage visuel, structurel, usure
 9. DÉFORMATION (C-42) : champ élastique et plastique, par région
10. INTÉGRITÉ STRUCTURELLE (C-43) : propagation, seuils
11. RUPTURE ET DÉTACHEMENT (C-44) : création de débris, coupure de liaisons
12. REFIT DE COLLIDER (C-45), budgété, au plus N par tick
13. particules (C-36)
14. propagation du scene graph (C-30)
15. sérialisation des états, événements, pages de champ et paquets réseau
```

- R-660 : cet ordre est fixe. Les étapes 7 à 12 forment la **chaîne de dommage** et s'exécutent après l'intégration physique du dernier sous-pas du tick, une seule fois par tick (pas par sous-pas), afin de rendre le coût du dommage indépendant du nombre de sous-pas.
- R-661 : chaque étape a un budget et une métrique ; le dépassement cumulé déclenche la dégradation (PARTIE 25.6).
- R-662 : côté client, s'exécutent : 2, 9 (élastique et rejeu déterministe du plastique), 13, 14, plus l'interpolation ; les étapes 3 à 12 ne s'exécutent que pour le véhicule sous prédiction locale, et **jamais** pour produire du plastique autoritatif (INV-17).

**Tests.** T-390..T-392, T-827.

## 5.33 C-41 : Impact Solver

**Purpose.** Convertir un contact physique brut en une description d'impact exploitable par le dommage, la déformation et l'usure. C'est le point unique où la physique devient du dégât (exigence 10).

**Inputs.** Manifolds de contact de C-31 (point, normale, impulsions normale et tangentielle, vitesse relative, handles, matériaux), impacts externes convertis (explosions, projectiles, feu, chute, API).

**Outputs.** `ImpactDesc[]` triés de façon déterministe.

**Algorithm (normatif).**

```text
Pour chaque manifold retenu (impulsion normale > physics.contact_event_threshold) :

 1. masse effective de la paire au point de contact, bras de levier compris (A398) :
        m_eff = 1 / (Σ 1/m + (r×n)·I⁻¹·(r×n))   (m = INF pour statique ; donnée du rapport,
                                                 elle n'entre pas dans l'énergie)
 2. vitesse relative au point, avant (u⁻) et après (u⁺) chaque sous-pas
 3. énergie dissipée par le contact = travail de ses impulsions, sommé avec son signe sur les
    points et les sous-pas du tick, puis borné à zéro (A398, ADR-235 D1) :
        E_n = Σ - J_n * (u⁻ + u⁺)·n / 2
        E_t = Σ - J_t · (u⁻ + u⁺) / 2
    partage entre les deux côtés (D2), dont la somme ne dépasse jamais E :
        part_a = H_b / (H_a + H_b) , part_b = 1 - part_a
        E_a    = (E_n + E_t) * part_a * material_a.energy_absorption
 4. géométrie de contact par MODÈLE D'INDENTATION PLASTIQUE (13.3bis) :
        R_eff [m]  = rayon d'indenteur effectif (courbure relative du contact si
                     exploitable, sinon material.indenter_radius_ref), divisé par
                     sharp_factor si SHARP, multiplié par blunt_factor si BLUNT,
                     borné à [R_min, R_max]
        H_eff [Pa] = material_self.hardness_pressure
        V_ind [m³] = E / H_eff                       (travail = pression x volume)
        d_ind [m]  = sqrt( V_ind / (PI * R_eff) )    (calotte sphérique, d << R)
        A     [m²] = 2 * sqrt( PI * R_eff * V_ind )  (= 2 * PI * R_eff * d_ind)
        A          = clamp(A, A_min, A_max)
    A_min et A_max sont dérivés de l'épaisseur de la région. Toutes les
    dimensions sont vérifiées par T-830b. Le calcul n'emploie que + - * / sqrt,
    donc il reste utilisable par le noyau déterministe (R-510).
 5. localisation : point converti en espace de part ; part, zone et région
    déterminées par le collider touché (chaque collider porte part/zone/region)
 6. sous-zone : la zone la plus profonde contenant le point (parent_zone)
 7. construction de l'ImpactDesc, sans seq ; tri de R-670
 8. agrégation : deux impacts sur la même part, dans la même cellule de lattice,
    au cours du même tick, sont fusionnés (somme des énergies, normale pondérée)
 9. seq attribué par un compteur par assembly, dans l'ordre obtenu (A395)
```

- R-670 : les impacts sont **triés** par `(assembly, part, region, cell_index, rang de collecte)`, agrégés, puis numérotés, afin de garantir la reproductibilité et la reconstruction client (INV-14 ; amendement A395 : `seq` suit le tri au lieu d'y entrer).
- R-671 : le nombre d'impacts traités par tick est plafonné (`damage.max_impacts_per_tick`, défaut 512). Au-delà, les impacts sont agrégés par cellule de lattice (jamais perdus silencieusement) et un compteur d'agrégation est incrémenté.
- R-672 : les impacts d'énergie inférieure à `damage.min_impact_energy` (défaut 5 J) ne produisent ni dommage ni déformation, mais peuvent produire de l'usure (rayure) si `SHARP`.
- R-673 : l'énergie d'un impact est plafonnée par `damage.max_impact_energy` (défaut 1 GJ depuis l'amendement A398 ; 5 MJ, l'ancien, sont atteints par 50 t à 14 m/s) pour empêcher toute explosion numérique depuis une valeur aberrante. Toute coupe est comptée (`axion.impact.clipped`).
- **Appuis sans collider** (ADR-235 D5, CAP-125, A398) : une roue, un échantillon de chenille ou un pied porte par un rayon. Ce qui est sous lui, s'il est une autre assembly, reçoit toute sa force par la loi de R-1180 ; l'engin reçoit, au collider porteur le plus proche, ce qui dépasse **trois fois** sa charge de repos. Un engin arrêté sur un autre l'enfonce jusqu'à l'équilibre, puis plus. L'effet de ce creux sur l'ancrage d'une roue (R-1053) reste à trancher avec CAP-124.
- **Auteur** (ADR-235 D8, A398) : `SET_IMPACT_AUTHOR` (`SIM_IN` 137) dit quelle entité mène une assembly. L'auteur d'un impact est le conducteur de l'autre côté, sinon qui l'a poussé, sinon qui a poussé l'assembly frappée, sinon son conducteur, sinon les conducteurs descendus depuis moins de `damage.author_memory_s`, sinon l'entité heurtée.

**Budget.** `budgets.damage_ns_per_tick` (défaut 1 ms), partagé avec C-35, C-43, C-47.

**Failure modes.** FM-30 masse effective infinie des deux côtés → impact ignoré ; FM-31 énergie non finie → impact rejeté et journalisé (`E-8020`) ; FM-32 collider sans part → impact attribué à la part racine.

**Metrics.** `axion.impact.count`, `axion.impact.energy_sum`, `axion.impact.aggregated`, `axion.impact.rejected`, `axion.impact.clipped`, `axion.impact.deep_clamped` ; la durée est celle de l'étape 7 du pas (R-661).

**Tests.** T-830 (masse effective correcte pour dynamique/statique), T-831 (énergie cohérente avec la variation d'énergie cinétique, à 5 % près), T-832 (agrégation par cellule), T-833 (SHARP produit une aire plus petite et une pénétration plus profonde), T-834 (plafond d'impacts respecté sans perte silencieuse), T-835 (impacts triés de façon déterministe). Essais écrits : T-1340 à T-1359 (21.11, amendement A398).

**Acceptance.** Sur le scénario de référence « collision frontale à 10 m/s contre un mur », l'énergie totale rapportée par C-41 est cohérente avec la perte d'énergie cinétique mesurée du body, à 10 % près, et la répartition entre parts correspond à la géométrie touchée.

## 5.34 C-42 : Deformation Engine

Spécifié intégralement en **PARTIE 14**.

**Budget.** `budgets.deformation_ns_per_tick` (défaut 1,5 ms), `budgets.deform_mem_bytes` (défaut 128 MiB).

**Tests.** T-808..T-828.

## 5.35 C-43 : Structural Integrity

Spécifié intégralement en **PARTIE 15**.

**Tests.** T-850..T-859.

## 5.36 C-44 : Fracture & Detachment

Spécifié intégralement en **PARTIE 15**.

**Tests.** T-860..T-869.

## 5.37 C-45 : Collider Refit

Spécifié intégralement en **PARTIE 14.9**.

**Budget.** `budgets.max_collider_refits_per_tick` (défaut 8).

**Tests.** T-855..T-858.

## 5.38 C-46 : Repair System

Spécifié intégralement en **PARTIE 16**.

**Tests.** T-880..T-889.

## 5.39 C-47 : Surface State & Wear

**Purpose.** Accumuler les altérations de surface qui ne relèvent pas de la géométrie : rayures, éraflures, saleté, brûlure, oxydation. Génère les décalques et pilote les paramètres de matériau de dommage.

**Modèle.**

```text
- chaque part est découpée en au plus 32 zones de surface (dérivées des zones de
  dommage, ou d'une subdivision automatique de l'OBB de la part)
- chaque zone porte un WearState (4 canaux u8)
- un impact incrémente les canaux selon :
      scratch += (E_t / A) * (1 - material.scratch_resistance) * profile.scratch_gain
      burn    += E_thermal * profile.burn_gain
      soil    += profile.soil_gain * exposition (pluie, boue, temps)
      rust    += profile.rust_gain * humidité * (1 - intégrité de la peinture)
- décroissance : scratch et soil décroissent selon profile.*_decay (lavage, pluie)
- au franchissement d'un multiple de 1/16 sur un canal, un événement est émis
- les impacts SHARP produisent en plus un décalque ponctuel (DecalInstance)
```

- R-680 : l'usure est autoritative serveur, quantifiée u8, et n'est resynchronisée qu'au franchissement de seuil (R-231).
- R-681 : les décalques sont générés **sur le client** à partir des événements d'impact (position, normale, type, intensité) ; leur liste n'est pas persistée intégralement, seulement les canaux d'usure et au plus `persistence.max_persisted_decals` (défaut 16) décalques marquants par assembly.
- R-682 : la brûlure n'implique aucun système de feu propre : elle est alimentée par les `ImpactDesc` de source `FIRE` produits par C-50 depuis les mécanismes vanilla.

**Budget.** Partagé avec `budgets.damage_ns_per_tick`.

**Metrics.** `axion.wear.zones`, `axion.wear.events`, `axion.decal.spawned`, `axion.decal.evicted`.

**Tests.** T-870 (rayure produite par un impact tangentiel), T-871 (décroissance sous la pluie), T-872 (seuils réseau respectés), T-873 (décalques plafonnés et évincés), T-874 (persistance des canaux d'usure), T-875 (brûlure depuis un dégât de feu vanilla).

**Acceptance.** Un objet frotté contre un mur présente des rayures visibles cohérentes avec la trajectoire, synchronisées, persistées, et son coût réseau reste sous le seuil mesuré.

## 5.40 C-48 : Attachment System

**Purpose.** Lier deux assemblies entre elles de façon générique : remorquage, attelage, treuil, montage d'un module sur une machine, objet posé et fixé, personnage portant un équipement physique.

**Modèle.** `AttachmentDesc` (DM-17) reliant deux sockets. Types : `RIGID` (joint fixe), `HITCH` (rotule limitée, attelage), `ROPE` (contrainte de distance), `WINCH` (corde à longueur variable pilotée), `MAGNET` (contrainte activable). `SEATED` est retiré : une entité monte par les sièges (C-33), une assembly portée s'attache en `RIGID` (ADR-171 Q1, amendement A21).

```text
- création : API publique ou interaction déclarative ; la definition déclare ses sockets (schéma 6 : types
  acceptés, forme et formes épousées, seuils de rupture, paramètres de chaque type, prise de force, ancrage au
  monde ; ADR-171 D2, amendement A21)
- le joint physique correspondant est créé par C-34
- la rupture du joint détruit l'attache et émet un événement
- TRANSFER_DAMAGE : une fraction déclarée de l'énergie d'impact traverse l'attache
- TRANSFER_POWER  : un couple peut être transmis (treuil, prise de force)
- une attache dont un socket devient invalide (pièce détruite) est rompue
```

- R-690 : le graphe d'attaches est acyclique ; une tentative de cycle est refusée (`E-8030`).
- R-691 : profondeur maximale de chaîne d'attaches `attachment.max_chain` (défaut 8) ; au-delà, refus. Elle se compte sur le plus long chemin d'un ensemble, en attaches ; le monde n'est pas un nœud (ADR-171 D3, amendement A21).
- R-692 : les attaches sont persistées par identifiant d'assembly ; une attache dont l'autre extrémité n'est pas chargée est **suspendue**, pas supprimée, et rétablie au chargement. L'assembly d'où part l'attache la garde (`axion:atts`) et la rétablit dès que les deux extrémités sont là ; une suspension n'est pas un détachement (ADR-171 D7, amendement A21). Le nom gardé du socket de l'autre suit les migrations de sa definition depuis la révision où il a été écrit (ADR-179, amendement A30). Un ensemble attaché dont un membre est à portée de simulation d'un joueur garde chargés les chunks de tous ses membres, par un ticket renouvelé à chaque tick, et se décharge entier quand plus aucun ne l'est (ADR-171 Q9, CAP-37).

**Budget.** Négligeable ; comptabilisé dans la physique.

**Tests.** T-890 (remorquage : la remorque suit), T-891 (rupture au-delà de la force maximale), T-892 (cycle refusé), T-893 (chaîne de 8, stable), T-894 (persistance et rétablissement), T-895 (transfert de dommage à travers une attache, en M6 avec l'énergie d'impact de C-41 : ADR-171 Q3, amendement A21).

## 5.41 C-50 : Axion Entity

**Décision (ADR-010).** Une classe d'entité unique `AxionEntity`, un `EntityType` unique `axion:assembly`, contenu déterminé par la definition.

- R-700 : n'hérite ni de `LivingEntity` ni de `VehicleEntity` ; implémente elle-même montée, sièges et dégâts.
- R-701 : `tick()` n'exécute aucune physique ; la simulation est pilotée par C-40 en un lot.
- R-702 : l'AABB vanilla est mise à jour depuis l'AABB physique **courante** (déformation incluse), afin que la visée et la sélection restent cohérentes. **Tout corps identifié est rapporté, statique seul compris** (ADR-120, précision du 2026-12-23, amendement A260) : il est dit endormi (`SLEEPING`) quand tous les autres corps de son assembly dorment, donc toujours s'il est seul ; une assembly `static` d'un seul corps a ainsi son emprise réelle, se vise et porte sur toute sa longueur (T-1034).
- R-703 : implémente `IEntityAdditionalSpawnData` : definition, état complet, états de parts, empreinte de champ de déformation et instantané compressé si l'assembly est déformée.
- R-704 : une definition inconnue au chargement laisse l'entité **inerte et intacte**, jamais supprimée.
- R-705 : C-50 est le point de conversion des dégâts Minecraft en `ImpactDesc` (R-402), selon un mappage déclaratif (PARTIE 13.4).
- R-706 : **un seul objet**, `axion:vehicle`, porte l'identifiant de la definition d'un véhicule, et **un seul onglet créatif**, `axion:vehicles`, montre chaque véhicule chargé ; aucune definition n'a d'entrée de registre (ADR-162 D2). Le client montre les definitions qu'il a, celles que son serveur lui a envoyées, et reconstruit ses onglets quand leur liste change. L'API rend la pile d'un véhicule (`AxionApi.vehicleItem`) (ADR-206).
- R-707 : au schéma 13, la section `item` d'un véhicule donne la **clé de traduction** du nom de son objet et le modèle de son icône (`assets/<ns>/models/axion_icon/`) ; sans elle, clé et nom se tirent de l'identifiant et l'icône est celle d'AXION. Elle est refusée sur un autre genre (ADR-206).
- R-708 : un clic droit avec l'objet pose le véhicule, **décidé par le serveur** : droit de construire exigé, objet consommé en survie et non en créatif, lacet du joueur ; la boîte du modèle en pose de repos doit être libre de blocs à collision, de vivants, d'assemblies et d'entités solides, dans des chunks chargés, dans la bordure et sous `limits.max_assemblies_per_dimension` ; si elle couvrait le joueur, le véhicule avance devant lui (ADR-206).
- R-709 : **un refus ne consomme rien** et dit sa raison au joueur ; une definition disparue laisse l'objet, nommé comme indisponible (ADR-206).

**Tests.** T-400..T-404, T-836 ; et l'objet des véhicules (ADR-206) : **T-405** — onglet, catalogue, API et section `item` ; **T-406** — boîte du modèle et pose, en logique pure ; **T-407** — en jeu : pose, survie, créatif, chaque refus ; **T-408** — en client : onglet rempli, icônes, noms, pose au clic ; **T-409** — en jeu et en logique pure : le plafond par dimension borne la commande, l'API et l'objet, à une assembly près (R-2132).

## 5.42 C-51 : Network Sync

Spécifié intégralement en **PARTIE 21**.

**Tests.** T-410..T-425, T-823..T-828.

## 5.43 C-52 : Persistance

Spécifiée intégralement en **PARTIE 22**.

**Tests.** T-430..T-437, T-884.

## 5.44 C-53 : Interaction & Sièges

```text
- un siège est un node SEAT : nom, rôle (driver | passenger), offsets de sortie,
  contrôles autorisés
- montée par clic droit sur un collider du sous-arbre du siège ou une zone déclarée
- position imposée chaque tick depuis le socket du siège
- sortie : premier emplacement libre parmi les candidats, sinon position du siège
- interactions déclaratives sur node : sit, toggle_animation, play_animation,
  open_container, emit_event, set_variable, repair, attach, detach
```

- R-710 : les entrées client sont bornées en fréquence (≤ 1 paquet par tick client) et **validées** côté serveur ; une entrée invalide est ignorée et journalisée (INV-02).
- R-711 : la collision joueur/assembly n'éjecte jamais dans un bloc solide.
- R-712 : un siège dont la part est `DESTROYED` ou `DETACHED` éjecte son occupant avec un événement, à la position sûre la plus proche.
- R-714 : **une entité est arrêtée par les colliders d'une assembly** (ADR-178 D1, amendement A29, CAP-14). `Entity.collide`, client et serveur, rend le déplacement que vanilla a laissé, **raccourci** par le balayage de sa boîte contre les colliders de chaque assembly voisine, posée à la pose de son dernier tick au serveur, à celle que le tick du client a prise de l'interpolation au client : la boîte glisse le long de la surface heurtée (quatre fois au plus), sans qu'une surface qui se marche (normale à moins de 45°) la fasse glisser sous son poids, monte une marche de `maxUpStep` depuis le sol, laisse un jeu de 0,1 mm. Jamais plus long que celui de vanilla (R-1921) ; sans assembly au monde, le coût est celui d'un compteur ; une faute rend le déplacement de vanilla, et trois éteignent la fonction pour la session (R-1912). `physics.player_carry` (vrai par défaut, A.3) la coupe. Le balayage est `axion_collide_box_definition` (ABI 34 ; ABI 49 depuis le rang du collider touché dans sa réponse, ADR-191 D5), sans état et sans monde physique ; les assemblies ne s'arrêtent pas entre elles, les spectateurs et les passagers ne sont pas arrêtés.
- R-715 : **un joueur debout sur une assembly est porté** (ADR-178 D2, D3, amendement A29, CAP-14). Un **support** — l'assembly, le corps, la place du joueur dans le repère de ce corps — naît quand la collision de R-714 arrête une chute sur une surface qu'on marche (normale à moins de 45° de la verticale), et meurt quand le joueur quitte le sol, se pose sur un bloc ou s'éloigne ; une entité n'en a qu'un. Chez le client, le joueur local est reposé à sa place dans le corps **au début de son tick**, à la pose du tick, avant son mouvement ; sa place se recalcule à la fin du tick ; **à chaque image** il est posé à la pose dessinée, entre ses deux dernières places, et tourne avec elle, comme un passager assis (ADR-159). Celui qui quitte le support en l'air garde la vitesse horizontale que le corps lui donnait au tick. Le transport au serveur et sa validation (D4) suivent.
- R-716 : **le serveur porte un joueur sans le corriger** (ADR-178 D4, amendement A29, CAP-14). Le serveur garde les poses de chaque assembly sur une seconde (21 ticks) ; à la fin de chaque tick, avant le pas de la simulation, pour chaque joueur (ni spectateur, ni passager, ni en vol créatif ou en élytres), il cherche son support à la pose que son client dessine — le retard estimé de l'aller-retour mesuré sur ses snapshots acquittés (la latence de vanilla avant le premier) et du délai d'interpolation, puis ceux d'à côté, par une sonde sous ses pieds de `net.carry_tolerance` (0,25 bloc) — ; trouvé, il déplace le joueur **et ses références de position** (`firstGood*`, `lastGood*`, ouvertes par un access transformer) de ce que le corps a bougé à ce retard, juge sa collision contre l'assembly à la même pose, même loin de sa boîte d'aujourd'hui, et ne le compte pas comme volant ; seul ce transport efface le support d'un joueur au serveur. Sans support, rien ne change : la détection de vol reste entière. Les autres entités, que le serveur déplace, suivent leur corps **dès le pas de la simulation fait**, avant leur propre tick, `physics.carry_max_entities` (64) au plus par assembly : leur collision se juge contre la pose où le corps est, si bien que la vitesse du corps, quelle qu'elle soit, ne fait jamais perdre un support (amendement A373, T-1211), et les blocs arrêtent ce pas, qui ne met personne dans un mur ; seul le font ce que l'entité fait sur le corps, une face qui ne se marche plus, une téléportation de l'une ou de l'autre, une reliure, la sortie du monde.
- R-717 : **la poussée et la masse** (ADR-178 D5 à D7, amendement A29, CAP-14). Une assembly qui avance dans le joueur local le repousse, chez son client, de la plus courte sortie — vers le haut sur une surface qui se marche —, à `physics.push_speed_max` (10 m/s) au plus ; les autres entités sont poussées par le contact de R-614, sauf celles que cette assembly porte, qu'elle transporte sans les pousser (amendement A119). Le proxy d'un joueur pèse `physics.player_proxy_mass` (80 kg ; 0 : masse infinie) : il pèse sur ce qu'il touche et ralentit ce qui le heurte ; celui d'un être vivant porté, hors joueurs, pèse son volume (R-614, amendement A119), celui d'une autre entité portée autant qu'un joueur, posé à sa place actuelle sur son support, au serveur comme dans le monde prédit du conducteur (R-1680, précision du 2026-12-10), et lancé à la vitesse du **point où sa boîte s'appuie** — son coin d'amont sur un corps penché —, non à celle de ses pieds (amendement A108) ; ce proxy a la forme de **la boîte** de l'entité, celle sur laquelle elle se tient (R-714), et sa place est **posée sur le corps qui la porte**, quel qu'il soit, corps racine ou non : le serveur la fait descendre jusqu'à lui, de la portée de la sonde du support au plus, sans déplacer l'entité, et c'est elle que les snapshots envoient (amendement A107) ; une entité, hors joueurs, que le portage laisse enfoncée dans ce corps de plus d'un millimètre remonte à cette place : sur un corps qui descend puis s'arrête, elle y restait (amendement A260 ; le retard d'un tick qui l'y mettait est retiré par A373, reste le corps qui penche) ; dans le monde prédit, une correction qui rend l'état du serveur rend aussi ses deux dernières poses à ce qui est porté : la vitesse d'un proxy n'est jamais l'écart corrigé divisé par un tick (amendement A370, T-1206) ; à masse nulle, une entité portée n'a pas de proxy ; les autres proxies restent des murs. Au deuxième palier du gouverneur, le transport des entités autres que les joueurs s'arrête ; ni la collision ni le transport d'un joueur. `/axion carry` dit qui porte qui.
- R-718 : **ce qui est porté se lit et se règle** (ADR-178 grille D7, amendement A29, CAP-14). `"carry": false` (schéma 7) : une assembly qui arrête ce qui la heurte sans rien porter. L'API dit au serveur ce qu'elle porte (`Assembly.carried()`) et prévient les mods de chaque montée et descente (`registerCarryListener`, `CarryListener.carried` / `dropped`). `/axion carry` et l'overlay `supports` le montrent. La poussée de D5 s'arrête aux blocs (R-711) ; un support meurt quand son assembly est reliée à une autre compilation de sa definition. Le guide « Plateaux, ponts et ascenseurs » est en français et en anglais.
- R-713 : **l'occupant d'un siège se règle** (ADR-177 D1, amendement A28, schéma 7) : `seats[].occupant { pose, scale, eye }`. `pose` vaut `sit` (la pose de Minecraft, par défaut) ou `stand` (les pieds du joueur au node du siège, sans le décalage de monture) ; `scale`, de 0,25 à 4 (1 par défaut), met le **dessin** de l'occupant à l'échelle, autour du point du siège, par `RenderLivingEvent` côté client, sans Mixin ; `eye`, dans le repère du siège (à 8 m au plus), est l'œil de la première personne — sans lui, l'œil de Minecraft dont l'écart au point du siège est multiplié par `scale`, et une vue de caméra qui déclare son `eye` le garde. La boîte de collision du joueur, la sortie sûre (R-711) et tout ce que le serveur lit ne changent pas ; tous les clients lisent la même definition, donc tous voient l'occupant à la même échelle. Un siège sans `occupant` est celui d'avant. Le builder d'API en est généré, comme du reste du schéma 7.

- R-719 : **les axes d'un siège** (ADR-208 D1, D2, amendement A111, CAP-60, schéma 14). `seats[].axes[]`, seize au plus : `name` (unique dans la definition), `target` (`throttle`, `brake`, `steer`, `clutch`, `handbrake`, et `pitch`, `roll`, `yaw` depuis la tranche 2, amendement A112) **ou** `variable` (un `float` que le siège peut écrire), `mode` (`direct`, `progressive`, `return`, et `trim` au schéma 18), `min` et `max` dans [−1, 1] (sans eux, `[0, 1]`, `[-1, 1]` pour `steer`, `pitch`, `roll` et `yaw`, les bornes de la variable), `neutral` (0 ramené dans les bornes), `rate` (unités par seconde, sauf `direct`), `return_rate` (`return`), `detents` (`progressive` et `trim`, seize au plus), `up` et `down` (une commande générique de 1 à 16, au moins l'une), ou une `source` à la souris qui les remplace (R-1117, amendement A114). Une commande ne sert qu'une fois par siège ; un contrôle mené par un axe n'est pas dans `controls`, sauf celui qu'un `trim` compense. **La position est toujours une variable** : la variable menée, ou, avec `target`, une variable `float` du nom de l'axe que le moteur ajoute après les déclarées (bornes et neutre de l'axe, `replicate` `all`, `write` `none`, `persist` sauf `direct`), comptée dans les 64 ; deux axes ne partagent une variable de l'assembly que s'ils sont tous deux `progressive`. Le serveur avance un axe d'**un pas de 1/20 s par entrée appliquée**, les entrées sautées pour rattraper comprises ; un tick sur une file vide, avant le silence, n'avance rien. Siège libre ou muet : `progressive` reste, `return` fait un pas vers le neutre par tick, `direct` retombe. Une commande tenue s'arrête sur le cran qu'elle atteint ; il faut la relâcher et la reprendre pour le quitter. Un pas commandé passe par le garde des paramètres (ADR-167 D4), un retour passe toujours. Le contrôle mené vaut la position de l'axe dans l'entrée du siège, y compris siège muet ou quitté ; sans conducteur, le véhicule ne reçoit aucune entrée (ADR-158 D8, frein de stationnement serré), le levier gardant sa position ; l'entrée qu'un mod pose pour conduire (ADR-167 D9) n'est pas recouverte. La position se lit par `input.<nom>` (A.4) et se pose par l'API comme une variable. **Le client du conducteur les prédit** (amendement A113) : un pas par entrée envoyée, les contrôles menés pris dans l'entrée prédite, rejoués après une correction depuis l'état gardé à la séquence acquittée ; une variable par siège et les axes d'un passager ne se prédisent pas. Les touches d'un axe s'annoncent à la montée. L'annonce porte le nom de l'axe, ou la traduction de sa clé de langue `label`, facultative (amendement A115) ; une commande de propulseur qui lit le regard d'un siège le fait répliquer, et l'entrée prédite du conducteur porte les regards. Exemple livré : `axion:example/control_post` (T-637). **La compensation** (`trim`, ADR-223 D1, amendement A360, schéma 18) : l'axe avance et reste comme un `progressive`, et sa position **s'ajoute** à l'entrée du siège, après tous les autres axes, bornée à [−1, 1] ; `target` est `steer`, `pitch`, `roll` ou `yaw`, que le siège mène par `controls` ou par un autre axe, une compensation par entrée ; `reset`, facultatif et réservé à ce mode, est la commande générique qui la ramène au neutre d'un pas. Elle vaut siège muet ou quitté, se sauve avec les variables, se prédit et se rejoue ; le client du siège affiche sa valeur quand elle bouge.
- R-793 : **un joueur dans un véhicule fermé n'en sort que par une ouverture libre** (ADR-222, amendement A182, CAP-118). Debout : les parois, le toit, le plancher et les vitres d'un habitacle sont des colliders pleins que la collision de R-714 lit, qu'un node transparent à l'image arrête comme les autres ; un vantail est un corps à collider que déplace un joint commandé par une variable (`command.target { source: "var.<nom>" }`), et la collision le lit à sa pose du tick : fermé, il fait corps avec la paroi, ouvert, l'ouverture est libre ; le joueur porté (R-715) passe d'un corps à l'autre de la même assembly sans quitter son support. Assis (schéma 18) : `seats[].exit_when { variable, min?, max?, message? }` — une variable de l'assembly (pas une variable par siège), au moins une borne, `min` ≤ `max` — ne laisse accepter la **descente voulue** que si la variable, lue à cet instant, est dans `[min, max]` ; sinon le joueur reste assis, le refus est dit par `message` (clé de langue, `axion.seat.exit_blocked` par défaut) et la descente n'est pas retentée avant `EXIT_RETRY_TICKS`. **Jamais enfermé** : une éjection (`Assembly.eject`), la mort, une téléportation, un siège détruit ou détaché (R-712) ne se refusent jamais. Hors de ce chantier, faute de la surface mobile (CAP-78, ADR-216) : un joueur debout sur un vantail qui glisse n'est pas emporté par lui ; un joueur pris dans l'ouverture d'un vantail qui se ferme n'est pas éprouvé.
- R-794 : **un occupant actionne de sa place les boutons que son siège déclare** (ADR-218, amendement A297, CAP-120). Au schéma 18, `seats[].buttons` nomme des nodes du modèle (32 au plus, uniques), chacun porteur d'une `interaction` ou d'un siège ; un nom inconnu, en double ou qui ne porte rien refuse la definition par son chemin. **Clé absente** : rien ne change, l'occupant actionne ce que la visée de Minecraft lui laisse atteindre. **Clé présente, même vide** : il n'actionne de cette assembly que ces nodes. Au client, la touche d'utilisation d'un occupant dont le regard rencontre un de ces boutons avant ce que le jeu vise part vers son véhicule, par le message d'interaction de Minecraft, que l'exclusion de l'entité chevauchée joue ou non ; tout autre clic reste au jeu. Le serveur ne croit rien de cette visée (R-1620) : il relance son rayon, à la portée du joueur, contre les colliders de l'assembly, et refuse un node hors de la liste du siège que ce joueur occupe. **La visée du serveur** (amendement A296), assis comme debout, se fait dans le monde que le joueur voit : les poses gardées d'il y a son retard (ADR-178 D4), l'œil d'un passager avancé de ce que son siège a parcouru depuis que Minecraft l'y a posé, celui d'un joueur porté à sa place dans le repère de son support ; le conducteur, qui voit son véhicule à l'heure du serveur, sans retard. Le retard d'un passager est estimé : quand son regard ne vise rien à ce retard, les poses voisines, à deux ticks près et la plus proche d'abord, décident. Sans virage, elles disent toutes la même chose.

**Tests.** T-440..T-444, T-957, T-985..T-988 ; R-713 : `SeatingTest` (schéma, bornes, compilation), `OccupantRenderTest` (l'échelle autour du point du siège et son inverse), le GameTest de l'occupant (pose, échelle, œil, boîte). R-719 : T-445 (schéma 14 et table compilée) et T-446 (refus nommés), `SeatAxesTest` ; T-447 (les trois modes, bornes, crans, retour) et T-448 (entrées sautées et rejeu : la même position au bit près), `SeatAxisIntegrationTest` ; au serveur, `SeatAxesGameTests`. T-449 (prédiction et rejeu des axes du conducteur : la position du serveur au bit près, entrées sautées et correction au milieu comprises), `PredictedAxesTest` ; à deux processus, `prediction.py --levier`. R-793 : T-985 (schéma, lecture, refus nommés), `SeatGatesTest` ; T-986 (debout : parois, toit, plancher et porte fermée arrêtent), T-987 (la porte ouverte laisse sortir, refermée enferme), T-988 (assis : la descente voulue refusée porte fermée, permise porte ouverte, l'éjection jamais refusée), `HabitacleGameTests` sur `axion:test/habitacle/cabine` ; en jeu, une passe sur la rame, un joueur réel debout puis assis. La compensation (A360) : T-1180 et T-1182 (`TrimAndDeviceAxisTest`), T-1185 (`SeatAxesTest`), T-1188 au serveur (`SeatAxesGameTests`). R-794 : T-1045 (schéma, lecture, refus nommés), `SeatButtonsTest` ; T-1046 (boutons du siège, liste vide, clic forgé), T-1047 (clic en roulant), `VoitureHabiteeGameTests` ; à deux processus, `portage.py --rame`, `--rame-assis`, `--rame-vigie`.

## 5.45 C-54 : Bloc & BlockEntity 3D

- R-720 : un `BlockEntity` `axion:model` porte un `AssetId` et une definition légère ; le rendu passe par le renderer AXION.
- R-721 : la collision du bloc reste une `VoxelShape` **déclarée obligatoirement** dans la definition. AXION ne remplace jamais la collision de blocs vanilla (P-02, pathfinding préservé).
- R-722 : un bloc AXION **peut être déformable et destructible** : sa géométrie visuelle utilise le même système de régions et de parts que les assemblies, son état de dommage est persisté dans le `BlockEntity`, et sa `VoxelShape` peut basculer sur une variante déclarée à chaque changement d'étape de dommage (jamais en continu). Cela couvre l'exigence « blocs complexes » sans casser la collision vanilla.

**Tests.** T-450..T-452, T-876 (bloc déformable).

## 5.46 C-55 : Item 3D

- R-730 : `BakedModel` personnalisé + `BlockEntityWithoutLevelRenderer` (mécanisme standard Forge).
- R-731 : plafond `render.item_max_triangles` (défaut 20 000) en GUI ; au-delà, LOD le plus bas.
- R-732 : un item peut afficher l'état de dommage et de déformation de l'objet qu'il représente (par exemple une pièce détachée ramassée), via le même champ de déformation compact stocké dans son NBT.

**Tests.** T-460..T-462, T-877.

## 5.47 C-60 : Backend NATIVE_GL

Spécifié intégralement en **PARTIE 19**.

**Tests.** T-470..T-485, T-900..T-919.

## 5.48 C-61 : Backend VANILLA_CONSUMER

**Activation.** Mod de shaders actif (obligatoire), `render.backend = vanilla`, échec d'initialisation du backend natif, ou pilote insuffisant.

- R-740 : l'équivalence entre backends est **fonctionnelle et géométrique**, pas
  pixellaire. Elle est définie et bornée en 19.2bis. Les capacités visuelles
  diffèrent, et ces différences sont déclarées, signalées et testées.
- R-741 : le backend vanilla n'émet aucun appel OpenGL direct.
- R-742 : le skinning **et la déformation** y sont appliqués sur **CPU** pendant l'émission des sommets, avec plafonds `render.vanilla_max_skinned_vertices` (défaut 50 000/frame) et `render.vanilla_max_deformed_vertices` (défaut 100 000/frame) ; au-delà, pose de repos et géométrie non déformée pour les instances excédentaires, avec métrique.
- R-743 : les décalques y sont rendus comme des quads additionnels en `RenderType` translucide, plafonnés à `render.vanilla_max_decals` (défaut 64/frame).
- R-744 : bascule à chaud possible, libérant proprement les ressources de l'autre backend.

**Budget.** Le backend vanilla porte les mêmes budgets de frame, avec des plafonds spécifiques plus bas, déclarés ci-dessus.

**Tests.** T-490 (Iris détecté → bascule automatique), T-491 (invariants géométriques : mêmes instances, mêmes transforms, mêmes LOD, même géométrie déformée entre backends), T-491b (le basculement ne modifie ni simulation, ni persistance, ni réseau, ni gameplay : états comparés bit à bit avant/après), T-491c (silhouette : couverture en pixels comparée sous tolérance déclarée), T-491d (matrice de capacités : chaque capacité indisponible est désactivée sans artefact et signalée dans le log, `/axion status` et l'overlay), T-492 (bascule à chaud sans fuite), T-493 (skinning et déformation CPU plafonnés, métriques incrémentées), T-901, T-902 (plafonds respectés).

## 5.49 C-62 : GPU Resource Manager

```text
- meshes GPU sous-alloués dans des arènes de 16 MiB (VBO/EBO partagés)
- textures = ressources Minecraft ou DynamicTexture, référencées, jamais possédées
- TBO de palettes de bones (triple buffering)
- TBO/texture de champs de déformation (pages de 1 KiB, pool)
- buffer d'instances, buffer de décalques
- libération différée : 3 frames sans usage
```

- R-750 : toute allocation GPU est comptée ; dépassement de `budgets.gpu_mem_bytes` → déchargement LRU des assets non visibles, puis réduction forcée de LOD, puis réduction du niveau de qualité de déformation.
- R-751 : toute ressource GL est libérée sur le render thread (INV-12).
- R-752 : changement de resource pack → libération et reconstruction complètes.

**Tests.** T-500..T-503, T-903 (pool de pages de déformation).

## 5.50 C-63 : Matériaux & Shaders

Voir **PARTIE 19.4 et 19.5**.

- R-760 : les shaders sont des ressources du JAR (`assets/axion/shaders/`), rechargeables, compilés au démarrage du backend, avec un **cache binaire** (`GL_ARB_get_program_binary` si disponible) dans `<gameDir>/axion/cache/shaders/`, invalidé par le hash des sources et la chaîne du pilote.
- R-761 : un échec de compilation bascule sur le backend vanilla (`E-4001`), jamais un crash.
- R-762 : les variantes sont générées par permutation de `#define` : `SKINNED`, `DEFORMED`, `DEFORMED_RESIDUAL`, `PARALLAX`, `CLEARCOAT`, `SHEEN`, `ANISO`, `DECALS`, `CUTOUT`, `SHADOW_RECV`, `SSR`. Le nombre de variantes réellement compilées est borné (`render.max_shader_variants`, défaut 64) et les variantes sont compilées **à la demande**, en arrière-plan, avec une variante de secours immédiate.

**Tests.** T-510..T-512, T-904 (compilation à la demande sans à-coup), T-905 (cache binaire).

## 5.51 C-64 : Culling & LOD

```text
1. culling de distance (render.max_distance)
2. frustum culling par AABB monde (6 plans, SIMD, par lot)
3. culling d'occlusion (C-82) si Q >= MEDIUM
4. sélection de LOD par taille apparente en pixels, avec hystérésis de 10 %
5. tri : opaques par (programme, matériau, mesh) ; translucides par distance
6. plafonnement : au-delà de budgets.max_visible_instances, dégradation d'un LOD
   puis rejet des plus lointaines
7. sélection du LOD de déformation (PARTIE 14.7) et du LOD de particules
```

- R-770 : la liste produite est **stable** entre frames (hystérésis) pour éviter tout scintillement.
- R-771 : le culling s'exécute en natif, sur le pool de workers, avec deadline.
- R-772 : une assembly **déformée** ne peut pas être dégradée au point de perdre visuellement sa déformation à courte distance : la sélection de LOD de déformation est plafonnée par la distance (PARTIE 14.7).

**Tests.** T-520..T-524, T-906.

## 5.52 C-65 : Instancing & Batching

```text
clé = (programme, matériau, mesh, LOD, blend, variante de déformation)
 - count >= render.instancing_threshold (défaut 4) et instancing disponible :
      VBO d'instances (mat4x3, tint, lightmap, offsets de palette / champ / décalques)
      glDrawElementsInstancedBaseVertex
 - GL 4.3 disponible et render.indirect = true : glMultiDrawElementsIndirect
 - sinon : un draw call par instance
```

- R-780 : format d'instance figé : `mat4x3 model` (48 o), `vec4 tint` (16 o), `ivec2 lightmap` (8 o), `uint palette_offset`, `uint deform_offset`, `uint decal_offset_count`, `uint flags` (16 o) = **88 octets**.
- R-781 : le chemin non instancié reste fonctionnel et testé (H-03).
- R-782 : le chemin indirect (H-05) est optionnel, activé seulement si détecté, et produit une image identique au chemin instancié (test de comparaison d'images).

**Tests.** T-530..T-533, T-907 (chemin indirect équivalent).

## 5.53 C-66 : Skinning GPU

```text
- palettes mat4x3 dans un TBO (chemin par défaut) ou un UBO paginé (repli)
- 128 bones max par palette ; offset de palette par instance
- vertex shader : 4 bones/poids
```

- R-790 : le chemin TBO est le chemin par défaut ; l'UBO paginé est le repli (H-04).
- R-791 : plafond `render.max_skinned_instances` (défaut 128, porté de 64 par ADR-192 Q3, amendement A44 : Q-4 y tient) ; au-delà, pose de repos, avec métrique.
- R-792 : **ordre d'application** : skinning **puis** déformation. Le sommet est d'abord transformé par la palette de bones, puis déplacé par le champ de déformation exprimé dans l'espace de la région. Cet ordre est figé et documenté (PARTIE 14.6) ; il permet à une créature animée d'être cabossée sans que la déformation ne suive les os.

**Tests.** T-540..T-542, T-908 (skinning + déformation combinés).

## 5.54 C-67 : Debug Renderer

Overlays : colliders, AABB, bodies, contacts et normales, joints et limites, raycasts, roues et suspension, bones, nodes, pivots, sockets, zones et sous-zones de dommage, **lattices de déformation** (nœuds, déplacements, ancrages), **graphe structurel** (liaisons colorées par intégrité), points d'impact et énergies, décalques, LOD, culling, occluders, tuiles monde, centre de masse, réseau (interpolé vs autoritatif), budgets.

- R-800 : client-only, désactivé par défaut ; **quand un overlay est éteint, aucune donnée de debug n'est produite en natif, aucun tampon n'est rempli et aucun draw call n'est émis pour lui** — le coût résiduel est celui d'un test de drapeau par frame, mesuré (T-551).

**Tests.** T-550, T-551, T-909 (overlay de lattice).

## 5.55 C-68 : Déformation GPU

Spécifié intégralement en **PARTIE 14.6 et 19.6**.

**Tests.** T-810..T-816, T-910..T-913.

## 5.56 C-69 : Décalques & états de surface (rendu)

Spécifié intégralement en **PARTIE 20**.

**Tests.** T-870..T-879, T-914..T-916.

## 5.57 C-70 : API publique

Spécifiée intégralement en **PARTIE 23**.

## 5.58 C-71 : Commandes

```text
/axion status | metrics [export] | diag dump | compat
/axion registry materials|tires|groups [id]   (les registres résolus, R-1773, amendement A45)
/axion registry sources|channels|actions|interactions [id] | sections | data
                                     (ce que les mods ont enregistré, et qui ; ADR-190, R-1773, A61)
/axion nodes <selector> | data <selector>
                                     (l'état des nodes, les données des mods ; ADR-190, R-1773, A61)
/axion nodes <selector> show <node> <cause>
                                     (retire une cause qui cache un node, CAP-39 ; mutante, amendement A62)
/axion raycast [<de> <à>]            (ce que touche un rayon, et ce que chaque mod a pris du budget ; ADR-193, A63)
/axion assets list | info <id> | reload
/axion defs list | info <id>
/axion spawn <definition> [pos] [nbt] | remove <selector>
/axion rename <selector> <nom>       (le nom d'entité de Minecraft, ADR-183 D5, amendement A34)
/axion tp <selector> <x y z> [lacet] (l'ensemble attaché, même monde, ancres aux blocs défaites ; ADR-183 D2, A34)
/axion scale <selector> [facteur]    (l'échelle de l'instance, de 0,1 à 10 ; sans facteur, lecture ; ADR-189 D3, D5, A41)
/axion view <selector> [distance <blocs> | lod <biais> | reset]
                                     (distance de dessin et biais de LOD de l'instance ; ADR-194 D6, R-1786, A48)
/axion freeze <selector> [on|off]    (figer par la cause `axion:admin`, ou la retirer ; ADR-183 D3, A34, K, A38)
/axion freeze <selector> off <cause> (retirer une cause nommée, celle d'un mod absent comprise ; ADR-183, A64)
/axion freeze <selector> causes      (qui tient le gel, lecture seule ; ADR-183, K, A38)
/axion freeze list                   (toutes les figées des mondes chargés et leurs causes, lecture seule ; ADR-183, A66)
/axion couplings <selector>          (rapport tenu et écarts de chaque couplage, lecture seule ; ADR-201 D2, A65)
/axion variables <selector>          (amendement A10 ; par siège, amendement A25)
/axion events [selector]             (les derniers événements de contenu, amendement A25)
/axion dev reload                    (amendement A13 ; seulement si content.dev_reload)
/axion sim pause|resume|step <n> | budget <ns>
/axion damage <selector> <part> <energy> [--point x y z] [--normal x y z]
/axion deform show <selector> | reset <selector> [part] | quality <level>
/axion repair <selector> [part] [--level visual|deform|part|structural|full]
/axion attach <a> <socket> <b> <socket> | anchor <a> <socket> <bloc> | detach <a> <socket> | attaches <a>
                                     (ADR-171 D4, amendement A21)
/axion debug <overlay> on|off
/axion render backend <native|vanilla|auto> | quality <subsystem> <level>
/axion bench <scenario> [--json <f>]
/axion config reload | get <k> | set <k> <v>
```

- R-1773 : **les registres résolus se montrent** (ADR-193 D1, amendement A45). `/axion registry materials`, `tires` et `groups` écrivent une ligne par entrée telle que `ContentQuery` la rend (R-1766) — identifiant et valeurs, ou ce que le groupe heurte par défaut — ; un identifiant ne montre que son entrée, et au-delà de 50 entrées le reste se compte. Depuis A61 (ADR-190, axe Diagnostic) : `/axion registry sources`, `channels`, `actions` et `interactions` montrent chaque extension enregistrée et le mod qui l'a posée ; `sections` et `data` les mods qui valident leurs sections et ceux qui envoient leurs données ; `/axion nodes` les nodes changés d'une assembly (caché et par quelles causes, remplacé, émission, teinte, et qui l'a changé en dernier, amendement A63) et, `show <node> <cause>`, retire une cause (opérateur, journalisée, CAP-39, amendement A62), `/axion data` les données qu'y gardent les mods, leur taille et si elles partent aux clients.
- R-810 : toute commande mutante est journalisée avec auteur et paramètres ; `/axion damage` et `/axion deform` sont des outils de test soumis à permission 2.
- R-811 : `/axion spawn` refuse au-delà de `limits.max_spawn_per_command` (défaut 64), et au-delà de `limits.max_assemblies_per_dimension` (R-2132).

**Tests.** T-560..T-562, T-878.

## 5.59 C-72 : Benchmark Harness

Spécifié en **PARTIE 30**.

## 5.60 C-73 : Overlay diagnostics

Affiche FPS, TPS, budgets consommés par sous-système, **niveaux de qualité actifs et leur cause**, bodies actifs/endormis, assemblies déformées, mémoire de déformation, instances visibles, draw calls, triangles, mémoire native et GPU, backend, dégradations actives.

- R-820 : l'overlay indique **pourquoi** chaque dégradation et chaque baisse de qualité sont actives, en une ligne lisible (R-021).
- R-1776 : **l'overlay se montre à la demande** (ADR-192 D8, amendement A44). `overlay.enabled` le montre ; la touche « Overlay de diagnostic » des Contrôles du jeu, sans touche au départ, le bascule hors de tout écran (ADR-192 D11, amendement A47) ; une option changée reprend la main. Ses lignes et les réponses de `/axion render quality` suivent la langue du jeu, en français ou en anglais ; les journaux, `/axion status`, l'API et l'archive de diagnostic restent en français. Il écrit, dans cet ordre, l'image et le TPS (mesuré en solo, estimé sur un serveur distant), le backend, une ligne par dégradation active avec sa cause, la qualité, les assemblies et les corps, le dessin, la mémoire, chaque budget consommé avec sa limite et ses dépassements, les autres nommés sur une ligne, et les capacités du backend nommées par état — leur détail reste à `/axion status` ; ce qu'un jalon ne livre pas encore — la déformation avant M6 — se dit tel. Trop long pour l'écran, il s'écrit plus petit, jusqu'à un pixel d'écran par point de police, et compte ce qui déborde encore ; aucun de ses textes ne porte le signe de section, que Minecraft lirait comme un code de couleur. Ses lignes se relèvent deux fois par seconde, seulement quand il se montre ; F1 et F3 le masquent.

**Tests.** T-570, T-980.

## 5.61 C-74 : CLI `axion-cli`

```text
axion-cli compile <src> -o <out.a3d> [--options options.json]
axion-cli inspect <file.a3d>          structure, sections, régions, graphe structurel
axion-cli validate <file.a3d|json>
axion-cli lod <file.a3d> --ratios ...
axion-cli deform <file.a3d> --impact x,y,z --energy J --normal x,y,z -o out.obj
          (applique une séquence d'impacts hors jeu et exporte le résultat)
axion-cli diff <a.a3d> <b.a3d>
axion-cli replay <incident.json>
axion-cli bench-asset <src>
axion-cli mannequin [<dossier>] [--force]   (le mannequin du joueur, en GLB : ADR-177 D2, CAP-56)
```

- R-830 : `axion-cli` partage **exactement** le code de C-21, C-22, C-23, C-24, C-28, C-41, C-42, C-43. Une divergence de comportement entre le jeu et le CLI est un défaut bloquant. `axion-cli deform` est l'outil de référence pour valider visuellement une déformation sans lancer Minecraft.

- R-831 : `axion-cli mannequin` écrit le mannequin du joueur de Minecraft (ADR-177 D2, amendement A28, CAP-56) : `joueur_large.glb` et `joueur_fin.glb`, aux vraies cotes, douze parties articulées aux pivots du jeu, les clips `stand`, `sneak` et `sit`, une texture neutre de 64 × 64 (jamais celle de Mojang). Les fichiers sont **écrits par le jeu** (`./gradlew genMannequin`, depuis son modèle) et **jugés par lui** : le banc de rendu compare chaque sommet, à chaque pose, à 1 mm, et le joueur assis à l'origine que le mannequin assis pose sous le node `SEAT` ; la CLI les embarque et les copie, sans écraser sans `--force`.

**Tests.** T-580, T-817 (déformation CLI identique à la déformation en jeu), `t_mannequin_compile_et_se_charge` et le jugement `ADR-177 D2` du banc de rendu (R-831).

## 5.62 C-75 : Addon Blender

Spécifié en **PARTIE 8**.

## 5.63 C-76 : Bridge RUSTFORGE-X

Spécifié en **PARTIE 27**.

## 5.64 C-77 : Gouverneur de qualité

**Purpose.** Choisir et ajuster en continu les niveaux de qualité de chaque sous-système à partir des budgets mesurés, de la configuration et des capacités matérielles. C'est le composant qui remplace la suppression de fonctionnalités par leur graduation (P-07).

**Inputs.** Métriques de C-15, capacités GPU détectées, configuration utilisateur, mode (client/serveur).

**Outputs.** `QualityProfile` (DM-18) publié au natif et au renderer, avec la cause de chaque changement.

**Algorithm.**

```text
1. profil initial : déduit des capacités (GL version, extensions, VRAM, cœurs)
   et de la configuration ; l'utilisateur peut forcer un niveau par sous-système
2. à chaque seconde, pour chaque sous-système :
      consommation = p95 du budget sur la fenêtre glissante
      si consommation > 100 % du budget pendant 3 fenêtres  -> niveau - 1
      si consommation < 60 % du budget pendant 30 s          -> niveau + 1
   avec un plancher et un plafond par sous-système, et au plus un changement
   toutes les 10 s par sous-système (hystérésis)
3. tout changement est journalisé : sous-système, ancien niveau, nouveau niveau,
   métrique déclenchante, valeur, budget
4. un niveau forcé par l'utilisateur n'est jamais modifié automatiquement ;
   si son budget est dépassé, la dégradation générale (PARTIE 25.6) s'applique
```

- R-840 : un niveau forcé par l'utilisateur est respecté ; le gouverneur ne le contourne jamais silencieusement.
- R-841 : le gouverneur n'affecte **jamais** la simulation autoritative serveur d'une façon qui changerait le résultat du jeu : côté serveur, il n'agit que sur des paramètres explicitement déclarés comme sans effet sur la correction (résolution de refit de collider, fréquence d'usure, LOD de particules serveur). La liste de ces paramètres est fermée et documentée ; elle est vide en M5 (ADR-192 D4) : aucun profil ne change la simulation, T-983 et T-984 comparant ses états au bit près sous chaque niveau de chaque champ de DM-18.
- R-842 : `/axion render quality <subsystem> <level>` et `/axion deform quality <level>` permettent le pilotage manuel.
- R-843 : **le profil traverse par `axion_set_quality`** (ADR-192 D6, amendement A44). La logique du gouverneur est en Java (`dev.axion.quality`) ; le natif reçoit le `QualityProfile` de DM-18, seize octets, au changement. Un niveau au-delà de Q-4 ou un octet réservé non nul se refuse (`E-2002`) ; le profil vaut jusqu'au suivant, et borne les palettes d'os d'une frame au nombre de la table 24.2 sous `render.max_skinned_instances` — au skinning CPU (Q-0), à ce seul plafond.
- R-844 : **ce que M5 gouverne** (ADR-192 D1, D3, amendement A44). `skinning` : Q-0 au CPU sous `render.vanilla_max_skinned_vertices`, **dans les deux backends**, Q-1 à Q-4 à 16, 32, 64, 128 instances en palettes GPU sous `render.max_skinned_instances` ; le gouverneur ne descend jamais à Q-0 sous le backend natif. `lighting` : Q-0 vanilla-compat, Q-1 PBR sans sonde ; le forcer choisit le backend, un `render.backend` explicite l'emporte, et le gouverneur n'en change pas en route. Un sous-système pas encore livré n'a aucun niveau, et le demander se refuse en nommant son jalon (R-1810).
- R-845 : **la machine du rendu** (ADR-192 D2, D9) : fenêtres de 100 images, de leur préparation de rendu et des triangles qu'elles dessinent, décision au p95 ; trois fenêtres au-dessus de `budgets.render_prep_ns` ou de `budgets.max_triangles_frame` font prendre un cran de la chaîne de R-847, 30 s sous 60 % des deux budgets rendent le dernier pris puis, sans cran, montent `skinning`, au plus un changement toutes les 10 s ; un budget nul ne limite rien. Les triangles comptés sont ceux des dessins montrés, au niveau de détail choisi. Chaque changement est journalisé avec sa cause ; `axion.quality.skinning_level`, `axion.quality.lighting_level`, `axion.quality.render_depth` et `axion.quality.changes` le mesurent.
- R-846 : **le profil initial et le pilotage** (ADR-192 D7, D8) : `skinning` part de Q-2, `lighting` est celui du backend ; le journal dit le profil, les cœurs et la mémoire vidéo (`GL_NVX_gpu_memory_info` ou `GL_ATI_meminfo`, sinon inconnue). La commande de R-842 est propre au client et vaut pour la session ; l'option `quality.<sous-système>` la rend durable ; `/axion deform quality` arrive avec la déformation (M6).
- R-847 : **la chaîne de dégradation du rendu** (ADR-192 D3, amendement A44) : les étapes 8 à 12 du §19.12, dans cet ordre et un cran à la fois — biais de LOD +1 puis +2 (le plus sévère avec la mémoire GPU) ; `render.max_distance` réduite de 16 blocs en 16 jusqu'à 32 ; nodes de détail et d'intérieur masqués — au schéma 11, ceux que `render.detail_nodes` nomme, avec leurs descendants ; l'assembly où le joueur est monté garde les siens — ; `skinning` descendu jusqu'à Q-1 ; `budgets.max_visible_instances` divisé par deux jusqu'à 64 —, rendus dans l'ordre inverse. Un levier qui ne peut rien est passé, comme `skinning` contre le budget de triangles, qu'il ne réduit pas. Les étapes 1 à 7 s'insèrent devant avec M6 et M9.
- R-848 : **un mod peut forcer un niveau** (ADR-192 D10, amendement A46). `AxionApi.forceQuality(modId, sous-système, niveau)`, sur le thread principal du client, ne tient que ce que le joueur laisse en automatique : un sous-système qu'une option `quality.*`, la commande de R-842 ou, pour `lighting`, un `render.backend` explicite fixent se refuse en le disant, comme un sous-système qu'un mod tient déjà. Le niveau tenu vaut comme un niveau forcé (R-840) ; le joueur qui force pendant la prise passe devant, et elle reprend quand il revient à l'automatique. La prise se rend par le mod ou au départ du monde ; chaque prise et chaque retour sont journalisés en nommant le mod.

**Budget.** Coût propre négligeable, mesuré, sous 0,1 % d'un cœur.

**Metrics.** `axion.quality.level{subsystem}`, `axion.quality.changes`, `axion.quality.cause{subsystem}`.

**Tests.** T-980 (baisse sur surcharge), T-981 (remontée avec hystérésis), T-982 (niveau forcé respecté), T-983 (aucun effet serveur sur la correction : simulation identique à tous les niveaux, T-984 comparaison d'états).

**Acceptance.** Sous surcharge artificielle, les niveaux baissent dans l'ordre déclaré, la cause est affichée, le jeu reste jouable, et la simulation serveur produit le même résultat qu'à qualité maximale.

## 5.65 C-80 : Ombres AXION

Spécifié en **PARTIE 19.8**.

**Tests.** T-917..T-919.

## 5.66 C-81 : Sonde d'environnement & IBL synthétique

Spécifié en **PARTIE 19.5**.

**Tests.** T-920..T-922.

## 5.67 C-82 : Occlusion culling logiciel

Spécifié en **PARTIE 19.7**.

**Tests.** T-923..T-926.

## 5.68 C-83 : Effets intégrés (tone mapping, SSR)

Spécifié en **PARTIE 19.9**.

**Tests.** T-927..T-929.

---
# PARTIE 6 : FORMATS 3D ET PIPELINE D'ASSETS

## 6.1 Évaluation des formats

| Format | Géométrie | UV | Normales | Tangentes | Matériaux | Textures embarquées | Hiérarchie | Squelette | Animations | Vertex groups | Métadonnées custom | Licence | Verdict V1.0 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| **glTF 2.0 / GLB** | ✔ | ✔ multi | ✔ | ✔ | PBR metallic-roughness + extensions | ✔ (GLB) | ✔ | ✔ | ✔ | via `WEIGHTS`/attributs custom | ✔ (`extras`) | spec Khronos ouverte | **format principal recommandé** |
| **OBJ + MTL** | ✔ | ✔ | ✔ | ✘ (générées) | basiques | ✘ | groupes seulement | ✘ | ✘ | ✘ | ✘ | libre | **supporté** (statique) |
| **STL** | ✔ | ✘ | par face | ✘ | ✘ | ✘ | ✘ | ✘ | ✘ | ✘ | ✘ | libre | **supporté** (collision / forme) |
| PLY | ✔ | partiel | ✔ | ✘ | ✘ | ✘ | ✘ | ✘ | ✘ | propriétés | propriétés | libre | hors périmètre |
| Collada / DAE | ✔ | ✔ | ✔ | partiel | ✔ | ✘ | ✔ | ✔ | ✔ | ✔ | ✔ | ouverte, XML verbeux | hors périmètre (conversion Blender) |
| FBX | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | **propriétaire Autodesk** | **exclu** |
| USD / USDZ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ouverte, implémentation C++ lourde | hors périmètre |

## 6.2 Décisions figées

- **ADR-001 : glTF 2.0 / GLB est le format d'échange principal.** Spécification ouverte, export Blender natif, couverture complète, conteneur binaire autonome, bibliothèque Rust mature, et surtout **support des `extras` par node, mesh, primitive et matériau**, ce qui permet de transporter toute la métadonnée AXION (déformation, structure, dommage) sans format parallèle.
- **OBJ** est un format d'import de première classe pour la géométrie statique. Limites documentées : pas de hiérarchie, pas d'animation, pas de tangentes, matériaux approximés, **pas de métadonnée** — un OBJ reçoit donc des régions de déformation et un graphe structurel **générés automatiquement** (C-28), ce qui le rend malgré tout déformable.
- **STL** est supporté pour les colliders et les objets sans texture.
- **FBX est exclu** : le SDK est propriétaire et sa licence est incompatible avec une distribution Apache-2.0 ; les réimplémentations libres sont incomplètes. Contournement documenté : Blender importe FBX et exporte GLB.
- **Collada, USD, PLY sont hors périmètre**, même contournement.

- R-850 : la documentation `ASSETS.md` contient le tableau 6.1 et la liste explicite de ce que chaque format **ne peut pas** transporter, avec la conséquence sur la déformation et la structure.

## 6.3 Pipeline complet

```text
   Source 3D (Blender, autre DCC, scanner, marketplace)
        |  export
        v
   .glb / .gltf / .obj / .stl     -> assets/<ns>/axion/models/
        |
        v
   [C-21 IMPORTER]    parsing strict, refus des extensions inconnues,
        |             aucun accès hors du répertoire, lecture des extras AXION
        v
   IR (nodes, meshes, matériaux, skins, animations, annotations)
        |
        v
   [C-22 VALIDATOR]   structure, limites, géométrie, physique, déformation,
        |             graphe structurel, noms ; refus nommé ou réparations
        v
   [C-23 OPTIMIZER]   fusion, normales, tangentes, quantification, cache de
        |             sommets, LOD (régions conservées), décomposition convexe,
        |             extraction des points d'enveloppe
        v
   [C-28 DEFORM/STRUCT COMPILER]   régions, liaisons trilinéaires implicites,
        |             poids de déformation, ancrages, liaisons de points
        |             d'enveloppe, graphe structurel
        v
   [C-24 A3D WRITER]  sections, compression zstd, CRC, index
        v
   <gameDir>/axion/cache/<clé>.a3d          [C-25 CACHE]
        v
   [C-24 A3D READER]  chargement partiel par masque de sections
        |
        +--> natif : NODE GEOM PHYS SKEL ANIM PART DEFM STRC SOCK META  (serveur + client)
        +--> GPU   : VBO/EBO/textures/atlas de décalques                (client)
```

- R-860 : le pipeline est **identique** en jeu et dans `axion-cli` (R-830).
- R-861 : un asset peut être livré **déjà compilé** en `.a3d` ; il saute l'import et l'optimisation mais **jamais la validation**.
- R-862 : la documentation recommande la livraison de `.a3d` précompilés pour les modpacks de production, ce qui supprime tout coût de compilation au premier chargement.

## 6.4 Options de compilation

`<model>.axion.json` à côté de la source, ou bloc `axion` dans les `extras` racine :

```json
{
  "schema": 1,
  "scale": 1.0, "up_axis": "y",
  "generate_tangents": true, "generate_normals": "if_missing",
  "lod": { "enabled": true, "ratios": [1.0, 0.5, 0.25, 0.1], "error_target": 0.02 },
  "collision": { "mode": "auto_convex", "max_hulls": 24, "resolution": 100000 },
  "deformation": {
    "enabled": true,
    "auto_regions": true,
    "target_cell_size": 0.12,
    "max_resolution": [12, 8, 12],
    "default_material": "axion:steel",
    "rigid_margin": 0.05,
    "anchor_borders": true,
    "max_regions": 32,
    "sheet_thickness": 0.002
  },
  "structure": { "auto_links": true, "default_link": "weld",
                 "max_gap": 0.05, "max_link_area": 4.0 },
  "materials": { "default_roughness": 0.6, "default_metallic": 0.0 },
  "compress": true, "max_texture_size": 2048
}
```

- R-870 : toute option a un défaut ; le fichier est facultatif.
- R-871 : `up_axis: "z"` applique une rotation de −90° autour de X (exports Blender en Z-up).
- Options de déformation et de structure effectives depuis le compilateur 17 (A397) : `deformation.max_regions` (de 1 à 254, défaut 32 = R-190 : une règle de compilation, non un format), `deformation.sheet_thickness` (m, épaisseur d'une pièce pleine), `structure.max_gap` (m) et `structure.max_link_area` (m²) ; `deformation.default_material` se lit mais est sans effet à la compilation d'asset (la definition en dispose) et le dit. La clé de configuration `assets.max_deform_bytes` se règle par `ImportLimits::with_max_deform_bytes` ; son câblage jusqu'à l'ABI relève du chantier qui touche `abi.rs`.
- R-872 : `deformation.enabled: false` produit un asset sans section `DEFM` : l'objet reste rendu et simulé, mais n'est pas déformable. C'est un choix d'auteur explicite, pas un défaut.
- R-873 : `definition_scale` (de 0,1 à 10, 1 par défaut) est posé par le moteur d'après le champ `scale` d'une definition (R-634), jamais par l'auteur d'un asset. Il se compose par produit avec `scale` ; un texte qui ne porte que `schema` et lui laisse la parole au bloc `axion` des `extras` glTF. Le compilateur cuit aussi l'échelle dans les translations des clips et la liaison des os (`COMPILER_VERSION` 16).

## 6.5 Contraintes d'auteur (documentées dans `ASSETS.md`)

```text
- 1 unité = 1 bloc = 1 mètre
- origine au centre de gravité approximatif ; pour un véhicule, Y=0 au contact
  des roues au repos ; -Z = avant, +X = droite, +Y = haut
- noms de nodes ASCII, sans espace, snake_case
- un matériau par primitive ; éviter les matériaux à usage unique
- textures PNG, puissance de deux, <= 2048x2048 recommandé
- trianguler à l'export, appliquer les modificateurs, appliquer les échelles
- pour la déformation : une part = un ensemble cohérent de matière ; découper
  la carrosserie en panneaux (aile, porte, capot) plutôt qu'un mesh unique
- les bords soudés doivent être marqués ancrés (ou laissés à la détection auto)
```

---

# PARTIE 7 : FORMAT INTERNE A3D

## 7.1 Objectifs

```text
- chargement partiel par masque de sections
- validation bon marché avant lecture (en-tête, tailles, CRC)
- versionnement et migration
- détection de corruption
- little-endian imposé, structures utilisables en place
- extensibilité vers l'avant : toute section inconnue est ignorée proprement
```

## 7.2 Structure du fichier

```text
+-------------------------------------------------------------+
| HEADER (64 octets, non compressé)                           |
|   0   u32  magic         = 0x41_33_44_00  ("A3D\0")         |
|   4   u16  version_major = 1                                |
|   6   u16  version_minor = 2                                |
|   8   u32  flags                                            |
|  12   u32  section_count                                    |
|  16   u64  asset_id                                         |
|  24   u64  source_hash                                      |
|  32   u32  compiler_version                                 |
|  36   u32  header_crc32c                                    |
|  40   u64  total_size                                       |
|  48   u8[16] reserved (zéro)                                |
+-------------------------------------------------------------+
| SECTION TABLE (section_count * 32 octets)                   |
|   0 u32 tag | 4 u32 flags | 8 u64 offset                    |
|  16 u64 size_compressed | 24 u32 size_uncompressed          |
|  28 u32 crc32c                                              |
+-------------------------------------------------------------+
| SECTIONS (alignées sur 16 octets)                           |
+-------------------------------------------------------------+
```

## 7.3 Sections normatives

| Tag | Contenu | Serveur | Client |
|---|---|---|---|
| `NODE` | `NodeDesc[]` + table des noms | ✔ | ✔ |
| `GEOM` | `MeshDesc[]`, `Vertex[]`, `u32 indices[]` | ✔ | ✔ |
| `MATL` | `MaterialDesc[]` | ✘ | ✔ |
| `TEXR` | table de `ResourceLocation` + textures extraites | ✘ | ✔ |
| `PHYS` | `ColliderDesc[]`, points de convexes, heightfields, **points d'enveloppe** | ✔ | ✔ |
| `SKEL` | `BoneDesc[]` | ✔ | ✔ |
| `ANIM` | `AnimationDesc[]`, `TrackDesc[]`, clés | ✔ | ✔ |
| `PART` | `PartDesc[]`, `DamageZoneDesc[]` (avec sous-zones) | ✔ | ✔ |
| **`DEFM`** | `DeformRegionDesc[]`, bitsets d'ancrage, liaisons de points d'enveloppe, table de coutures, noms (disposition 1, A397) | ✔ | ✔ |
| **`STRC`** | parts, `StructuralLinkDesc[]`, ordre topologique du réseau de parts (disposition 1, A397) | ✔ | ✔ |
| **`WEAR`** | zones de surface, `WearProfileDesc` référencés | ✔ | ✔ |
| **`PART_SET`** | `ParticleSetDesc[]`, contraintes, ancrages, proxies | ✔ (si autorité serveur) | ✔ |
| `LODM` | table LOD → meshes | ✘ | ✔ |
| `SOCK` | sockets nommés (node + offset) | ✔ | ✔ |
| `DECL` | ensembles de décalques prédéfinis par l'auteur | ✘ | ✔ |
| `META` | noms complets, unités, auteur, licence, options de compilation | ✔ | ✔ |
| `EXTR` | extras auteur non interprétés, exposés à l'API | ✔ | ✔ |

- `DEFM` et `STRC`, disposition 1 (A397, ADR-234 D9), petit-boutiste, chaque tableau annoncé dans un en-tête borné avant toute allocation (R-901). `DEFM` : en-tête de 32 octets (`layout`, `region_count`, `anchor_bytes`, `binding_count`, `seam_count`, `names_bytes`, 8 octets nuls), `DeformRegionDesc[]` (88 octets), bitsets d'ancrage (un bit par nœud, complétés à 4 octets), `HullBindingDesc[]` (20 octets : collider, point, cellule, position dans la cellule), `SeamNodeDesc[]` (8 octets : région, nœud, région propriétaire, nœud propriétaire), noms (un octet de longueur puis les octets). `STRC` : en-tête de 16 octets, `StructuralPartDesc[]` (24 octets : empreinte du nom, node racine, parent, plage de régions), `StructuralLinkDesc[]` (56 octets), `order: u16[]`. Le conteneur passe en 1.2 : un fichier 1.1, qui n'a pas ces sections, se relit tel quel (R-880, R-891).
- R-880 : tout lecteur ignore proprement une section de tag inconnu.
- R-881 : sections alignées sur 16 octets pour l'accès direct aux structures `repr(C)`.
- R-882 : CRC32C vérifié au chargement ; une section corrompue invalide l'asset (`E-3007`) et déclenche la recompilation si la source est disponible.
- R-883 : les liaisons sommet → lattice **ne sont pas stockées** : elles sont implicites (coordonnées normalisées dans l'OBB de la région, calculées dans le vertex shader et dans le solveur). Seuls `region` et `def_w`, déjà dans `Vertex`, sont nécessaires. Ce choix supprime toute donnée par sommet supplémentaire (exigence de stockage compact).

## 7.4 Versionnement et migration

- R-890 : `version_major` différent → refus explicite (`E-3008`), recompilation si possible.
- R-891 : `version_minor` supérieur → lecture des sections connues, avertissement.
- R-892 : `compiler_version` différent → entrée de cache invalidée.
- R-893 : toute évolution du format est accompagnée d'un test de migration et d'un fichier d'exemple de l'ancienne version dans `tests/fixtures/a3d/`.

## 7.5 Sécurité de lecture

- R-900 : avant toute allocation, vérification de `offset + size <= total_size <= taille réelle`.
- R-901 : toute taille annoncée est plafonnée par les limites de C-22 **avant** allocation.
- R-902 : décompression zstd avec taille de sortie connue à l'avance, jamais en flux non borné.
- R-903 : fuzzing continu en CI (`cargo-fuzz`, cible `a3d_reader`), corpus versionné, tolérance zéro.

**Tests.** T-250..T-253, T-590, T-591.

---

# PARTIE 8 : WORKFLOW BLENDER ET OUTILLAGE AUTEUR

## 8.1 Flux nominal

```text
Blender (modélisation, matériaux, rig, animations, annotations AXION)
   |  [Addon AXION : panneau "Axion Engine"]
   |     - rôles de nodes, colliders, sockets, roues, sièges
   |     - parts, zones et sous-zones de dommage
   |     - régions de déformation, vertex groups de déformation
   |     - matériaux physiques, liaisons structurelles, points de rupture
   |     - LOD, profils d'usure
   |     - visualisation et validation locales
   v
export GLB avec extras AXION
   v
resource pack / mod  ->  compilation (jeu ou axion-cli)  ->  runtime
```

## 8.2 Convention par les `extras` glTF

Toutes les annotations vivent sous une clé unique `axion` dans les `extras` du node, du mesh ou du matériau. Cette convention est **le seul mécanisme d'annotation** et fonctionne sans l'addon, en éditant les propriétés personnalisées de Blender.

```json
// extras d'un node
{
  "axion": {
    "role": "mesh",
    "part": "fender_fl",
    "material": "axion:steel",
    "deform_region": {
      "name": "fender_fl",
      "resolution": [8, 6, 8],
      "thickness": 0.0012,
      "max_disp": 0.18,
      "anchor_faces": ["-x", "+z"],
      "mode": "shell"
    },
    "deform_weight_group": "axion_deform",
    "structural_links": [
      { "to": "body", "kind": "weld", "capacity": 9000.0, "tensile": 22000.0 }
    ],
    "damage_zones": [
      { "name": "fender_fl_edge", "multiplier": 1.4, "deform_multiplier": 1.6,
        "parent": "fender_fl" }
    ],
    "wear_profile": "axion:painted_steel",
    "lod": [0, 1, 2]
  }
}
```

**Rôles reconnus** (`role`) :

```text
mesh (défaut) | collider | wheel | seat | socket | light | part_root |
damage_zone | deform_region | cloth_anchor | particle_set | internal | hidden
```

- R-910 : un node de rôle `collider`, `socket`, `damage_zone`, `deform_region`, `cloth_anchor` ou `camera` n'est jamais rendu ; un node `camera` n'a pas non plus de collision (ADR-170 D3, amendement A20).
- R-911 : un extras inconnu est **conservé** en section `EXTR` et exposé à l'API, jamais interprété.
- R-912 : un extras invalide produit un avertissement et le défaut, sauf s'il rend l'asset incohérent (`E-3009`).
- Annotations de déformation lues par C-28 (A397) : `part` (le node qui la porte en est la racine, ses descendants la portent jusqu'à une autre part), `deform_region` (`name`, `resolution`, `thickness`, `max_disp`, `anchor_faces`, `mode`), `deform_weight_group` (l'attribut de sommet glTF du même nom, en majuscules et préfixé d'un tiret bas : `_AXION_DEFORM` pour `axion_deform`, un flottant par sommet dans `[0, 1]`), `structural_links` et **`no_deform`** (booléen : la part reste rigide, sans région ni poids). Une liaison déclarée n'est jamais recalculée ; ce qui manque s'estime (15.1bis).
- R-913 : **aucune annotation n'est obligatoire.** Un GLB brut produit un asset complet grâce aux générations automatiques de C-28. Les annotations contrôlent, elles n'activent pas.

## 8.3 Addon Blender (C-75)

**Périmètre V1.0 (STABLE).**

```text
PANNEAUX
  - Objet : rôle, part, matériau physique, profil d'usure, LOD, drapeaux
  - Déformation : région (résolution, épaisseur, déplacement max, mode, ancrages),
    vertex group de poids, aperçu du lattice
  - Structure : liaisons vers d'autres parts, type, capacités, points de rupture
  - Dommage : zones et sous-zones, multiplicateurs
  - Véhicule : roues, suspension, sièges, sockets

OPÉRATEURS
  - Générer collider (box / sphere / capsule / convex / compound)
  - Générer région de déformation depuis la sélection (OBB par ACP)
  - Peindre le poids de déformation (accès au weight paint sur "axion_deform")
  - Créer socket, marquer roue (côté détecté), créer siège
  - Générer les liaisons structurelles par proximité de parts
  - Créer une hiérarchie de véhicule conventionnelle
  - Générer les variantes de mesh de dommage (duplication + sculpt de base)

VISUALISATION (viewport overlay)
  - colliders, sockets, zones et sous-zones de dommage
  - lattices de déformation (grille, nœuds ancrés en rouge)
  - poids de déformation (dégradé)
  - graphe structurel (liens entre parts, épaisseur = capacité)
  - parts (couleur par part), LOD

VALIDATION
  - exécute les mêmes règles que C-22 et C-28 (fichier de règles généré)
  - liste les erreurs et avertissements avec sélection de l'objet fautif
  - simulation d'impact locale : applique le noyau de déformation (via axion-cli)
    et affiche le résultat dans Blender, sans lancer Minecraft

EXPORT
  - export GLB avec les réglages corrects, puis compilation optionnelle en .a3d
IMPORT
  - lecture d'un .a3d et reconstruction d'une scène d'inspection
```

- R-920 : compatible Blender 3.6 LTS et 4.x ; distribué séparément (`tools/blender/axion_blender_addon.zip`), Apache-2.0, sans dépendance à Minecraft.
- R-921 : l'addon n'est **pas requis** ; la documentation décrit le workflow manuel équivalent.
- R-922 : le validateur de l'addon utilise les **mêmes règles** que C-22/C-28, via `tools/blender/rules.json` **généré** depuis la source Rust. Une divergence est un défaut.
- R-923 : l'aperçu d'impact appelle `axion-cli deform`, donc le **même code** que le jeu (R-830). L'auteur voit exactement ce que produira le moteur.

**Tests.** T-600..T-602, T-940 (aperçu d'impact identique au jeu), T-941 (validateur identique à C-22/C-28 sur un corpus commun).

## 8.4 Hiérarchie conventionnelle recommandée

```text
vehicle_root
├── body                       part=body, material=axion:steel
│   ├── body_collider          role=collider, shape=auto_convex
│   ├── fender_fl              part=fender_fl, deform_region auto, link->body (weld)
│   ├── fender_fr              part=fender_fr
│   ├── door_l                 part=door_l, link->body (hinge), joint=revolute
│   ├── door_r                 part=door_r
│   ├── hood                   part=hood, link->body (hinge)
│   ├── trunk                  part=trunk
│   ├── bumper_front           part=bumper_front, material=axion:plastic
│   ├── glass_windshield       part=glass_ws, material=axion:glass (BRITTLE)
│   ├── headlight_l            role=light, part=headlight_l, material=axion:glass
│   └── engine_bay             role=internal, flags=REVEALED_ON_DAMAGE
│       ├── engine_block       part=engine, material=axion:steel, NO_DEFORM
│       └── radiator           part=radiator, material=axion:aluminium
├── wheel_fl .. wheel_rr       role=wheel
├── steering_wheel             animé par la direction
├── seat_driver / seat_passenger_*   role=seat
├── socket_towbar / socket_exhaust   role=socket
└── interior                   lod=[0]
```

Cette hiérarchie est une **convention documentée**, pas une contrainte : le moteur ne connaît que des rôles, des parts, des régions, des matériaux et des liaisons (P-01).

---

# PARTIE 9 : SCENE GRAPH, NODES, SOCKETS, ÉTATS DE NODE

## 9.1 Modèle

Une assembly runtime possède :

```text
- un scene graph (nodes en ordre topologique, transforms locales et monde)
- 1..N bodies physiques, chacun associé à un node racine de body
- 0..N joints entre bodies, avec repères d'ancrage éventuellement décalés
- 0..1 squelette et ses poses courantes
- 0..N parts avec santé, intégrité, étape et état
- 0..N régions de déformation, avec champ élastique et plastique
- un graphe structurel de liaisons entre parts
- 0..N ensembles de particules
- 0..N attaches vers d'autres assemblies
- des états d'usure par zone de surface et une liste de décalques
- un état de LOD, de visibilité et de qualité par node
```

## 9.2 États de node (SM-03)

```text
STATIC             transform locale constante depuis l'asset
ANIMATION_DRIVEN   transform locale issue d'une piste d'animation
PROCEDURAL         transform locale calculée par un système (roue, direction,
                   compression de suspension, aiguille)
JOINT_DRIVEN       transform locale issue de l'état d'un joint physique
                   (porte sur charnière, capot, bras de machine)
PHYSICS_DRIVEN     transform monde issue d'un body ; la locale est recalculée
DETACHED           le node appartient désormais à une autre assembly (débris)
```

- R-930 : priorité en cas de sources multiples : `DETACHED` > `PHYSICS_DRIVEN` > `JOINT_DRIVEN` > `PROCEDURAL` > `ANIMATION_DRIVEN` > `STATIC`. Un conflit déclaré est un avertissement de compilation, la priorité s'applique.
- R-931 : un node `PHYSICS_DRIVEN` ne peut pas avoir de parent `ANIMATION_DRIVEN` ou `PROCEDURAL` (`E-7002`).
- R-932 : `JOINT_DRIVEN` est le mécanisme par lequel une porte animée peut devenir physique : l'animation pilote le **moteur** du joint plutôt que la transform, ce qui permet à la physique de reprendre la main à tout moment (PARTIE 18.5).
- R-933 : la **déformation ne change jamais l'état d'un node** ni sa transform (R-601).

## 9.3 Sockets

```java
public interface Socket {
    String name();
    Matrix4f worldTransform();     // interpolé sur client, autoritatif sur serveur
    Vector3d worldPosition();
    boolean  isValid();            // false si la part porteuse est détruite ou détachée
    float    misalignment();       // m, écart dû à la déformation locale
}
```

- R-940 : un socket dont la part porteuse est détruite devient invalide ; toute attache est libérée avec un événement.
- R-941 : la position d'un socket **tient compte de la déformation** : elle est calculée en appliquant le champ de la région englobante au point d'ancrage. `misalignment()` expose l'écart par rapport à la position nominale, ce qui permet à une definition de déclarer qu'au-delà d'un seuil un mécanisme se grippe ou une attache se rompt.

`Assembly.socket(nom)` et `socketNames()` les rendent (R-1768, ADR-191 D6). La destruction d'une part porteuse (R-940) et l'écart de déformation (R-941) arrivent avec M6.

## 9.4 Visibilité, LOD et révélation

- R-950 : chaque node porte un `lod_mask` ; l'intérieur d'un véhicule est typiquement `lod=[0]`.
- R-951 : le LOD visuel ne modifie **jamais** les colliders.
- R-952 : un node `INTERNAL` est invisible tant que la part qui le couvre est `INTACT` ; il devient visible dès que cette part atteint l'étape déclarée (`REVEALED_ON_DAMAGE`, seuil déclaratif). C'est le mécanisme générique « laisser apparaître les éléments internes ».

## 9.5 Instanciation et partage

- R-960 : plusieurs assemblies partageant le même asset partagent la **même mémoire de géométrie** (natif et GPU). Seuls l'état, les transforms, les palettes, **les champs de déformation** et les listes de décalques sont par instance.
- R-961 : compte de références explicite ; déchargement à zéro référence après `assets.unload_delay_s` (défaut 60 s).
- R-962 : une assembly intacte ne possède **aucun** champ de déformation alloué (INV-16). L'allocation est paresseuse, au premier impact dépassant le seuil.

**Tests.** T-610..T-613, T-808, T-954.

---
# PARTIE 10 : PHYSIQUE GÉNÉRIQUE

## 10.1 Principe

Le moteur physique est **générique** : il connaît des bodies, des colliders, des matériaux, des contraintes et des forces. Tout comportement spécifique est le produit d'une **composition de données** (P-01, INV-01).

## 10.2 Types de corps

| Type | Intégré | Déplaçable | Masse | Usage |
|---|---|---|---|---|
| `STATIC` | non | non | infinie | décor, tuiles de collision monde |
| `KINEMATIC` | non | par transform imposée | infinie | plateformes, proxies d'entités vanilla, objets scriptés |
| `DYNAMIC` | oui | par forces | finie | objets, véhicules, pièces détachées, débris |

## 10.3 Formes de collision

```text
PRIMITIVES  Sphere, Box, Capsule, Cylinder, Cone
CONVEXE     ConvexHull (4..256 points)              <- seule forme refitable
COMPOSÉ     Compound (jusqu'à 64 enfants)
CONCAVE     TriMesh   (statique et kinematic uniquement)
TERRAIN     Heightfield (statique uniquement)
```

- R-970 : `TriMesh` et `Heightfield` sont interdits sur un body dynamique (INV-13), **y compris comme résultat d'une déformation**. Le refit produit toujours des convexes.
- R-971 : `Cylinder` et `Cone` sont supportés mais documentés comme plus coûteux et moins stables ; le générateur automatique ne les produit jamais et le refit les convertit en `ConvexHull` avant déformation.

## 10.4 Broad phase / narrow phase

```text
BROAD  grille SAP multi-résolution (Rapier), physics.broadphase_cell_size (2.0)
NARROW algorithmes de Parry (GJK/EPA convexes, tests spécialisés primitives)
FILTRE (group & other.mask) != 0 && (other.group & mask) != 0
       + exclusion intra-assembly sauf déclaration explicite
```

- R-980 : les groupes de collision sont data-driven, attribués par nom. Groupes réservés : `world`, `assembly`, `part`, `debris`, `entity_proxy`, `sensor`, `particle`, `debug`.

## 10.5 Intégration et solveur

```text
Chaque sous-pas dt = sim.fixed_dt :
  1. forces externes (gravité, flottabilité, traînée, portance, vent, API)
  2. intégration des vitesses
  3. broad puis narrow phase
  4. résolution des contacts et des joints (solveur itératif à impulsions)
  5. intégration des positions
  6. CCD pour les bodies concernés
  7. mise à jour du sommeil
```

- R-990 : `sim.fixed_dt` ∈ {1/30, 1/60, 1/120}, défaut 1/60 ; `sim.max_substeps` défaut 4 ; accumulateur clampé, aucune spirale de rattrapage.
- R-991 : itérations du solveur configurables et **réductibles automatiquement** par le gouverneur de qualité côté client uniquement ; côté serveur, elles ne sont réduites que par la dégradation générale, ce qui est journalisé.

## 10.6 Forces environnementales

| Force | Modèle | Paramètres |
|---|---|---|
| Gravité | `F = m·g·gravity_scale` | par dimension (R-1001) |
| Flottabilité | `F = ρ_fluide·V_immergé·g`, V somme de huit cellules (octants de l'emprise locale), chacune selon la part de sa hauteur couverte de fluide (ADR-213 D1, amendement A124) ; les flotteurs déclarés d'un corps remplacent ses octants (ADR-213 D2, amendement A152) | densité de chaque fluide (ADR-213 D3) ; `water.floats` |
| Traînée fluide/air | `F = −0.5·ρ·Cd·A·v·|v|` ; dans un fluide, au point de chaque cellule immergée, relative à l'eau, sur les trois axes du corps, plus un amortissement linéaire (ADR-213 D2) ; l'air sur la part sèche seule, ρ de l'air à l'altitude du centre de masse (R-1001) | `Cd`, `A` déclarés ; dans l'eau, `water.drag` et `water.damping`, sinon faces de l'emprise, `Cd` 1 et 0,5 s⁻¹ |
| Portance | `F = 0.5·ρ·Cl·A·|v|²` sur surfaces déclarées ; au schéma 18, la loi à incidence : `0.5·ρ·q²·A·cl(α)` perpendiculaire à l'écoulement et `0.5·ρ·q²·A·cd(α)` le long de lui, au point de la surface (R-1004) | surfaces portantes déclaratives ; ρ de l'air au point de la surface, ou du fluide qui le couvre (R-1004) |
| Poussée d'une enveloppe | `F = (ρ_air − ρ_gaz)·V·|g|` opposée à la gravité, au node de l'enveloppe ; air chaud : `ρ_gaz = ρ_air·T_air/T` (R-1005) | `envelopes[]` d'un véhicule : volume, gaz porteur ou air chaud ; ρ et T de l'air au node, zones comprises (R-1005) |
| Vent | champ configurable par dimension | `environment.wind` d'une dimension (R-1001), ses rafales (R-1002) et les zones des mods (R-1003) |

- R-1000 : les surfaces portantes déclaratives rendent possibles avions et bateaux **sans aucun système dédié**. Il n'existe ni système « avion » ni système « bateau » : ce sont des compositions de masse, de surfaces, de moteurs et de contraintes.
- R-1001 : **l'environnement d'une dimension** (ADR-214 D1, CAP-83, amendement A120). Une dimension déclare sa gravité (vecteur, norme ≤ 50 m/s²), son vent (≤ 10⁴ m/s) et son air, `ρ(y) = density · exp(−(y − reference_y) / scale_height)` (`density` dans [0 ; 10⁴] kg/m³, `scale_height` > 0 blocs, `temperature` dans ]0 ; 10⁴] K ; un `air` vide vaut 1,225 kg/m³ à `y = 63`, 8 500 blocs, 288,15 K). Trois sources, champ par champ, la plus forte d'abord : le fichier du serveur (`[dimensions."<ns>:<chemin>".environment]` d'`axion-server-overrides.toml`), l'API (`PhysicsService.setEnvironment`), le contenu d'un mod (`environment` d'`axion/dimensions/<chemin>.json`). Ce qu'aucune ne dit vaut `physics.gravity`, aucun vent, et l'air **standard**, 1,225 kg/m³ à toute altitude : un monde sans réglage garde au bit près la physique d'avant. La traînée lit ρ à l'altitude du centre de masse du corps, la portance au point de sa surface, l'appui d'un essieu au centre de masse du corps racine ; `exp` y est une approximation propre au crate (`det_exp`, opérations exactes seules, R-510). Le natif reçoit l'environnement résolu par `SET_DIMENSION_ENV` (64 octets, drapeau `AIR_PRESENT`, ABI 59) ; le client, par `S2C_DimensionScale` (protocole 29), et son monde prédit l'applique avant son premier pas ; sans annonce, il prend la gravité du handshake (21.3), sans vent, dans l'air standard. La gravité du client ne coupe plus la prédiction. Les joueurs n'en sont pas touchés (CAP-66). `/axion dimension` montre chaque champ et sa source. Tests : `EnvironmentTableTest`, `DimensionEnvironmentSpecTest`, `AirSourcesTest`, `SimCommandStreamTest` ; au natif, `adr214_*` de `forces.rs`, `commands.rs`, `sim.rs` et `tests/world.rs`.
- R-1002 : **les rafales** (ADR-214 D2, CAP-89, amendement A129). Une dimension, ou une zone (R-1003), déclare `gusts` : `amplitude` (m/s, de 0 à 10⁴), `length` (blocs) et `period` (s) dans ]0 ; 10⁴], `vertical` dans [0 ; 1] (0 sans), `seed` entier de 32 bits (0 sans). Le vent d'un point est le vent de la dimension plus la rafale en ce point : un bruit de valeurs sur un réseau entier, chaque sommet `(i, j, k, n)` tirant un vecteur de SplitMix64 de la graine et de ses coordonnées, interpolé entre les seize sommets voisins par `3t² − 2t³`, mis à l'échelle (composante verticale × `vertical`) et borné en norme à `amplitude` ; opérations exactes seules (R-510). Le temps est le **tick du serveur** × 1/20 s plus les sous-pas faits depuis : le serveur l'envoie à chaque tick par `SET_ENV_CLOCK` (16 octets) pour chaque dimension qui a des rafales, et le monde prédit d'un client, à chaque pas, en direct comme au rejeu, le tick du serveur qu'il représente, `tick acquitté + (séquence − séquence acquittée)` (une entrée par tick, ADR-168 D3) : le rejeu retrouve la rafale. La traînée lit le vent au centre de masse, la portance au point de sa surface, l'appui au corps racine. Les sources `env.wind_*` et `body.airspeed` la comptent au tick du serveur de la trame ; `Gusts.sample` de l'API est le même calcul en `double`. Tests : `adr214_rafales_*` (`forces.rs`, référence partagée avec `EnvironmentTableTest`), `adr214_les_rafales_poussent_et_se_rejouent_au_meme_tick`.
- R-1003 : **les zones d'environnement d'un mod** (ADR-214 D3, ADR-220 D1, CAP-95, amendement A129). Un mod déclare par `PhysicsService.environmentZones(dimension)` des zones — boîte, sphère ou toute la dimension, d'identifiant `<ns>:<chemin>` (le mod est son espace de noms), avec un fondu (blocs) et une priorité — qui changent le vent, la gravité (ADR-220 D1), la densité et la température de l'air, l'adhérence du sol (facteur dans [0 ; 4]), chacun par une opération (remplacer, ajouter, multiplier), les rafales (qui remplacent celles de la dimension), et la pluie et le mouillé (dans [0 ; 1]). Au point, les zones s'appliquent par priorité croissante puis par identifiant, chacune pondérée par son poids (0 dehors, 1 au-delà du fondu, linéaire entre) ; la pluie et le mouillé sont le plus fort que les zones donnent, pondéré. Bornes de R-1001, gravité ≤ 50 m/s² ; une zone hors bornes est refusée en nommant son mod ; au-delà de `physics.environment_max_zones` zones par dimension (64 par défaut, valeur de départ non mesurée), la suivante est refusée et nommée. Le natif les reçoit par `SET_ENV_ZONES` (en-tête de 16 octets, 128 par zone, au plus 4 096), les échantillonne au point de chaque force (traînée, portance, appui), pose la gravité d'une zone comme une force `m · s · (g_zone − g)` au centre de masse, et multiplie l'adhérence d'une roue par celle du point de contact. Java tire de la pluie et du mouillé des zones la règle d'ADR-176 D5 : la pluie la plus forte du ciel et des zones fait monter le mouillé, celui des zones en est un plancher. Le client reçoit les zones de sa dimension par `S2C_EnvironmentZones` (genre 14, protocole 32) et son monde prédit les applique, même sans le mod qui les déclare. Un contrôleur les lit par `VehicleView.environment()` ; `PhysicsService.environmentAt` et `/axion env [<position>]` montrent l'environnement au point et ce que chaque zone y fait. Les joueurs n'en sont pas touchés (CAP-66). Une zone est à son mod : AXION ne la sauvegarde pas. Tests : `EnvironmentZonesTest`, `zones.rs`, `adr214_set_env_zones_*`, `adr214_une_zone_change_la_gravite_et_le_vent_de_ce_qui_la_traverse`.
- R-1004 : **les surfaces portantes à incidence et leurs gouvernes** (ADR-214 D4, CAP-17, CAP-96, amendement A158). Au schéma de definition 18, chaque `aero.surfaces[]` est nommée (catégorie `surface`, renommable par `rename.surfaces`), trente-deux au plus, et suit la loi à incidence : `{ name, node, area, foil, control? }`. Son repère est celui de son node : normale +Y, corde −Z, envergure `corde × normale`. L'écoulement est la vitesse du point relative au milieu — un fluide qui couvre le point (immobile, à sa densité), sinon l'air (vent, rafales, zones, à la densité de son altitude) — privée de sa part d'envergure ; l'incidence `α = atan2(−v·n, v·c)` (positive quand l'air vient du côté opposé à la normale) est décalée de `effectiveness · δ`. Portance `½·ρ·q²·A·cl(α)·lift` perpendiculaire à l'écoulement, du côté de la normale pour `cl > 0` ; traînée `½·ρ·q²·A·cd(α)·drag` le long de lui ; toutes deux au point de la surface, d'où leur moment ; la traînée propre d'une surface n'entre plus dans la traînée centrale du véhicule. `foil` est soit une table `[[α°, cl, cd], …]` (2 à 64 points, α strictement croissante dans [−180 ; 180], `cd ≥ 0`), soit ses paramètres `cl_alpha` (par radian, ]0 ; 20]), `stall_angle` (degrés, [1 ; 60]), `cd0` ([0 ; 2]), `alpha_zero` (degrés, [−30 ; 30], 0 sans : une surface symétrique ne porte rien à incidence nulle) et `induced_drag` (k, `cd = cd0 + k·cl²`, 0 sans), que Java compile en une table : linéaire de `α₀ − stall` à `α₀ + stall`, puis la plaque plane (`cl = sin 2α`, `cd = cd0 + 2 sin²α`) au-delà de 2° de plus et tous les 15°, par `StrictMath` ; le natif n'a qu'une loi. Le décrochage est hors de `[α₀ − stall ; α₀ + stall]`, ou pour une table hors des incidences de ses `cl` extrêmes. `control` braque la surface : `input` (`pitch`, `roll` ou `yaw` de l'entrée du conducteur, R-1116) ou `source` (une source de l'ANNEXE A.4 lue au début du tick, au serveur et chez le client qui prédit, par `SET_SURFACES`), l'un des deux ; `gain` dans [−1 ; 1] (1 sans), `rate` en °/s (]0 ; 3600]), `max_deflection` en degrés ([0 ; 90]), `effectiveness` dans [0 ; 1] (1 sans) ; le braquage suit `gain × commande × max_deflection` au plus à `rate`, au natif à chaque sous-pas. `surface.<nom>.lift` et `surface.<nom>.drag` sont des paramètres de l'instance (R-1084), facteurs dans [0 ; 4], 1 à la fiche. `atan2` y est une approximation propre au crate (`det_atan2`, opérations exactes seules, R-510). Sources `surface.<n>.deflection` (rad), `alpha` (rad), `lift` (N, signée selon la normale) et `stalled` (0 ou 1) (A.4), répliquées quand la definition les affiche. Au natif : `DEFN` 11 (le profil de chaque surface en fin de section véhicule), opcode `SET_SURFACES` (59), le braquage au bloc d'état 12, `SurfaceReport` dans `SIM_OUT` 18, ABI 66. Le braquage n'est pas sauvegardé : il rejoint sa commande à `rate`. Aux schémas 1 à 17, la loi d'avant reste, `Cl` constant et traînée propre au centre (ADR-214 Q2). **Dans l'eau** (ADR-213 tranche 6, amendement A246) : la surface suit la même loi, avec l'écoulement relatif au fluide qui couvre son point et la masse volumique de ce fluide ; un safran, une barre de plongée ou une dérive de quille se déclare donc comme une aile ; tests natifs `adr213_d5_*` de `tests/eau_safran.rs`. Tests : T-501, T-502 ; `FoilsTest`, `SurfacesWireTest` ; au natif, `adr214_*` de `forces.rs`, `world.rs` et `tests/air.rs`.
- R-1005 : **les enveloppes plus légères que l'air** (ADR-214 D7, CAP-63, amendement A159). Au schéma de definition 18, un véhicule (`kind: vehicle`, sans siège exigé) déclare jusqu'à seize `envelopes[]`, nommées (catégorie `envelope`, renommables par `rename.envelopes`) : `{ name, node, volume, gas_density | hot_air }`, `volume` en m³ dans ]0 ; 10⁶], soit un gaz porteur (`gas_density`, kg/m³ dans [0 ; 10⁴]), soit de l'air chaud (`hot_air` : `command`, une source de l'ANNEXE A.4 qui commande le brûleur, bornée à [0 ; 1] ; `heat` en K/s, `cooling` en s et `max_temperature` en K, chacun dans ]0 ; 10⁴]), l'un des deux ; une enveloppe hors d'un véhicule est refusée et nommée. Chaque enveloppe pousse de `(ρ_air − ρ_gaz)·V·|g|` à l'opposé de la gravité, au point de son node, avec la densité, la température et la gravité de l'air **à ce point** (l'altitude de R-1001 et les zones de R-1003 comprises) ; une enveloppe plus dense que l'air pèse. L'air chaud a `ρ_gaz = ρ_air·T_air/T` ; sa température `T` monte de `heat·commande` K/s, revient vers celle de l'air au premier ordre (`(T_air − T)·min(dt/cooling ; 1)` par sous-pas), ne passe pas `max_temperature` ; un air chaud à moins de 10⁻³ K de l'air, brûleur éteint, l'a rejoint. Un brûleur qui chauffe, un air chaud qui n'a pas rejoint l'air, ou des enveloppes qui portent un véhicule sans aucun contact actif le tiennent éveillé : `rapier` n'endort pas un ballon en l'air. Un node dans un fluide ne porte plus dans l'air : la flottaison des cellules du corps (R-642, ADR-213 D1, dont les volumes sont ceux des colliders et des flotteurs, jamais celui d'une enveloppe) en tient lieu, sans double compte. `envelope.<nom>.volume` est un paramètre de l'instance (R-1084), en m³ dans [0 ; 10⁶], celui de la fiche par défaut ; le volume suit l'échelle de la definition au cube. Sources `envelope.<n>.temperature` (K) et `lift` (N, positive vers le haut) (A.4), répliquées quand la definition les affiche. Au natif, aux numéros de la tranche 3 prolongés : `DEFN` 11 (les enveloppes après les profils, en fin de section véhicule, 4 octets puis 28 par enveloppe), opcode `SET_ENVELOPES` (60 : 12 octets puis commande et volume en `f32`), la température au bloc d'état 12 (le dernier `u16` de l'en-tête, jusque-là à zéro, compte les enveloppes ; 4 octets chacune après les surfaces), `EnvelopeReport` (20 octets) dans `SIM_OUT` 18 après les surfaces, ABI 66. La température n'est pas sauvegardée : une montgolfière relue a l'air de dehors dans son enveloppe. Tests : T-514 ; `EnvelopesTest`, `EnvelopesWireTest` ; au natif, `tests/envelopes.rs` et `adr214_les_enveloppes_se_relisent_et_refusent_leurs_bornes`.
- R-1006 : **l'hélice d'air et le rotor** (ADR-214 D5, CAP-17, CAP-91, amendement A185). Au schéma de definition 18, un propulseur `medium: air` pousse `max_thrust · ρ / 1,225` (et un propulseur d'arbre prend la même part de charge), `ρ` étant la densité de l'air **au point de son node** (R-1001 : altitude et zones) ; `advance_speed` s'y applique comme à l'eau (R-1097), relativement à l'air, vent compris. `inlet_curve` (six points `[vitesse, facteur]` au plus, vitesses strictement croissantes, facteurs dans [0 ; 4]) multiplie la poussée selon la vitesse de l'air à l'entrée, le long de l'axe, linéaire par morceaux et plate au-delà de ses extrémités : un statoréacteur ne pousse pas à l'arrêt. Un bloc `rotor` (qui exige `diameter` > 0) ajoute : `max_tilt` (degrés, ]0 ; 45], exigé par un `cyclic`) et `cyclic.pitch` et `cyclic.roll`, chacun un `gain` dans [−8 ; 8] (la commande est alors le `pitch` ou le `roll` de l'entrée du conducteur, 1 sans) **ou** une `source` de l'ANNEXE A.4 (lue au début du tick, au serveur et chez le client qui prédit, bornée à [−1 ; 1], 0 si illisible), pas les deux ; l'axe de poussée s'incline vers l'arrière (tangage positif, +Z du véhicule) et vers la droite (roulis positif, +X) d'une pente `tan(max_tilt) · commande` chacune, puis l'axe est renormé ; un rotor au-dessus du centre de masse penche ainsi la cabine par le moment de sa poussée. `ground_effect` (six points `[hauteur, facteur]` au plus, hauteurs positives croissantes, facteurs dans [0 ; 4]) : la hauteur est mesurée par un rayon le long de l'axe vers les seuls colliders fixes (tuiles du monde, comme `apply_aero_forces`), de longueur le dernier point de la table, et la poussée est multipliée par le facteur ; sans solide à portée, par celui du dernier point. `autorotation` (]0 ; 10⁶], propulseur `drive: shaft` seulement) : un rotor mené par l'arbre que l'air traverse vers le haut reçoit un couple `autorotation · ρ/ρ₀ · vitesse de descente` (le long de l'axe, relativement à l'air, au point du node) qui le fait tourner moteur coupé ; ce couple est ôté de la charge de l'arbre. Le collectif est la commande du propulseur (R-1097), le couple de réaction celui de l'hélice (`reaction_torque`) : sans rotor de queue (un propulseur de plus, `command: vehicle.yaw`) l'hélicoptère tourne sur lui-même. Au natif : opcode `SET_ROTORS` (73, 12 octets, puis 128 par rotor : rang, longueurs des deux tables, drapeaux de source, pente, `autorotation`, gains, commandes, puis les deux tables de six couples), le rotor et ses commandes ne sont pas sauvegardés (la commande se relit à sa source, la table vient de la definition), ABI 71. Java le renvoie quand il change (`PropellerSync`), au serveur comme au monde prédit. Aux schémas 1 à 17, `rotor` et `inlet_curve` sont des clés inconnues. Non livrés : la source `thruster.<n>.rpm` (aucun rapport du natif ne porte le régime d'un arbre), et le film de l'autorotation d'un véhicule qui descend. Trois sources disent ce rotor (schéma 18, ADR-223 D5, amendement A364) : `thruster.<n>.collective`, `.tilt_pitch`, `.tilt_roll` ; un cyclique ne peut pas lire l'inclinaison d'un propulseur. Tests : T-1030 ; `RotorsTest`, `ExampleDefinitionsTest.adr214Helicoptere` ; au natif, `tests/rotors.rs`, `thruster.rs`.
- R-1007 : **la température du moteur et des propulseurs, et l'aspiration** (ADR-214 D6, D9, CAP-92, CAP-93, amendement A186). Au schéma de definition 18, `powertrain.engine` et chaque propulseur portent un bloc `thermal` : `cooling` (s, ]0 ; 10⁴], exigé : le temps de retour vers la température de l'air du corps racine), `airflow_cooling` (par m/s, [0 ; 10], il raccourcit ce temps de `1 + airflow_cooling · v_air`), `heat` (six points `[charge, K/s]` au plus, charge dans [0 ; 1], chauffe dans [0 ; 10³]), `power` (six points `[K, facteur]`, facteur dans [0 ; 4] : il multiplie le couple du moteur ou la poussée du propulseur, jamais le frein moteur) et, au moteur seul, `crank` (six points `[K, s]`, [0 ; 120] : le temps du démarreur à cette température, plancher 1 ms ; un moteur froid est plus long à partir). Abscisses strictement croissantes, tables plates au-delà des extrémités. La température monte de la chauffe à la charge (celle du moteur, **tournant seulement** ; `|poussée| / max_thrust` pour un propulseur) et redescend à chaque sous-pas ; un véhicule endormi se refroidit d'un coup au réveil, par `det_exp`, sans fonction transcendante au pas (R-510). Elle se lit par `engine.temperature`, `thruster.<n>.temperature` et `VehicleView.engineTemperature()`, en K ; elle est **sauvegardée par nom** (`engine`, `thruster.<nom>`, `envelope.<nom>`, clé NBT `axion:temperatures`) et rendue au natif par `SET_TEMPERATURES` ; la température d'une enveloppe d'air chaud l'est avec elle (une montgolfière ne repart plus froide). Un propulseur déclare aussi `intake { node?, length, half_angle, pull, radius, exhaust_speed? }` (`length` ]0 ; 32] blocs, `half_angle` ]0 ; 80[°, `pull` [0 ; 200] blocs/s², `radius` ]0 ; 8] blocs et plus court que `length`, `exhaust_speed` [0 ; 200] blocs/s, 20 par défaut) : au serveur, à chaque tick, les entités du cône de sommet le node et d'axe le propulseur sont tirées vers l'entrée de `pull · |niveau| · (1 − d / length)` ; celles qui atteignent le disque d'entrée sont avalées si aucun `ThrusterIngestListener` (`ContentRegistrar.registerThrusterIngestListener`, annulable, isolé comme les autres écouteurs, R-1770) ne refuse. Un item avalé réapparaît derrière le node à `exhaust_speed` ; un être vivant est retenu à l'entrée, sans dommage (les dégâts d'ingestion sont CAP-94, M7). La source `thruster.<n>.ingested` compte ce qu'il a avalé au dernier tick. Au plus `physics.intake_max_entities` (64, [1 ; 1024]) entités sont examinées par tick et par assembly ; le surplus est dit au journal. Ce n'est pas prédit : ce sont des entités de Minecraft. Au natif : `DEFN` 13 (section des températures après les enveloppes : 4 octets puis 160 par température), opcode `SET_TEMPERATURES` (74, 12 octets puis des `f32`), bloc d'état 14, `SIM_OUT` 21 (`ThermalReport`, 20 octets), ABI 72. Aux schémas 1 à 17, `thermal` et `intake` sont des clés inconnues. Non livrés : un film ; aucun essai à client. Tests : T-1031 ; `ThermalsTest`, `AssemblyTagsTest`, `AspirationGameTests` ; au natif, `thermal.rs`, `tests/vehicles.rs` (`adr214_d6_*`).
- R-1008 : **le sillage des corps qui traînent** (ADR-214 D8, CAP-90, amendement A187). Tout véhicule qui traîne (`aero.drag_coefficient × aero.frontal_area` > 0) laisse derrière son corps racine un sillage : un cylindre qui part de son centre de masse, le long de sa vitesse relative à l'air (vent compris), à l'opposé d'elle, de `length` blocs et de rayon `radius`. Un corps — le racine d'un autre véhicule, éveillé — qui s'y trouve voit sa traînée multipliée par `1 − r`, où `r = reduction · (1 − d / length)` (`d`, sa distance le long du sillage, de 0 à `length`) ; si plusieurs s'y recouvrent, les `physics.wake_max_per_body` plus proches de leur départ comptent (4 par défaut, [1 ; 64], valeur de départ non mesurée) et se composent en `1 − Π(1 − rᵢ)`, dans l'ordre de leur éloignement. Un véhicule ne subit pas le sillage de sa propre assembly. Sous 1 m/s relativement à l'air, un corps ne laisse pas de sillage : sa direction n'est plus définie. Au schéma de definition 18, `aero.wake { length?, radius?, reduction?, downforce? }` : `length` ([0 ; 64] blocs) et `radius` ([0 ; 16] blocs) à zéro, ou absents, sont **tirés de l'emprise du corps racine** — le rayon est celui du disque de l'aire de ses deux plus petites étendues (plancher 0,25 bloc), la longueur trois fois la plus grande (plancher 1 bloc) —, `reduction` ([0 ; 1]) est 0,3 sans valeur (valeur de départ, non mesurée en vol) et 0 coupe le sillage, `downforce` ([0 ; 1], 0 sans) est la part de la réduction que subit aussi l'appui (`downforce_front`, `downforce_rear`) d'un véhicule qui s'y trouve. Le calcul est celui de la passe de lecture de `apply_aero_forces`, sur les états du début du sous-pas, dans l'ordre des corps de `rapier` — il ne dépend ni de l'ordre des véhicules ni d'une table de hachage parcourue (R-1020) — et les sillages se cherchent par une grille spatiale de 16 blocs. La source `body.wake` (de 0 à 1, répliquée) lit la réduction que le corps racine a subie. Au natif : `DEFN` 14 (la section du sillage après les températures : 4 octets d'en-tête, puis 16 octets s'il y en a un), `SIM_OUT` 22 (`WakeReport`, 16 octets, après les températures), ABI 73 ; aucun opcode ni bloc d'état nouveau (le sillage se déduit des états). Aux schémas 1 à 17, `wake` est une clé inconnue (les véhicules de ces schémas laissent le sillage par défaut). Dans le monde prédit d'un client, un véhicule voisin n'est qu'un proxy : son sillage n'y est pas rejoué (point 2 d'« À vérifier » d'ADR-214 : non vérifié). Non livrés : l'overlay `forces`, un film, aucun chiffre de vol. Tests : T-1032 ; `WakesTest`, `AirSourcesTest` ; au natif, `wake.rs` et `tests/wake.rs` (`adr214_d8_*`).
- R-1009 : **larguer et lancer depuis un porteur** (ADR-214 D10, CAP-98, amendement A188). `Attachments.detach(socket, Release)` défait une attache et dit comment la charge s'en va ; `AssemblyService.spawn(level, def, pos, rot, Launch)` fait apparaître une assembly depuis un porteur. Une charge libérée, un engin lancé, **gardent la vitesse de leur porteur au point** : `v + ω × r`, `r` partant du repère du corps racine du porteur (l'écart avec son centre de masse n'est pas compté) ; la charge d'un largage la garde sans rien faire — le natif ne défait que le joint, chaque corps garde la sienne —, un lancer l'impose (`Launch.impulse` y ajoute une vitesse, en m/s) et reprend aussi la vitesse angulaire. `Release.noCollisionUntilClear()` écarte la collision entre les deux assemblies : l'opcode `SET_PAIR_EXCLUSION` (75, 24 octets : les deux handles, `margin`, `clear_ticks`, `max_ticks`) pose une paire que le crochet de contact de `rapier` écarte ; **le natif la lève lui-même**, quand les boîtes englobantes des deux — la première élargie de `margin` blocs, [0 ; 64], 0,5 sans valeur — sont disjointes pendant `clear_ticks` ticks consécutifs (5 sans valeur), ou `max_ticks` ticks après la commande (200 sans valeur) ; ces trois valeurs sont de départ, non mesurées. Un tick est un `PhysicsWorld::advance` qui a fait au moins un sous-pas. Une marge qui n'est pas un nombre refuse la commande ; une paire d'assemblies de deux dimensions, ou dont l'une est inconnue, est sans effet ; une paire déjà écartée est remplacée ; au plus 1024 paires à la fois, une nouvelle au-delà est refusée (un plafond de protection : chaque paire se lève au plus au bout de `max_ticks`). La paire est dans l'état d'assembly de chacune de ses extrémités (bloc d'état 15, 24 octets chacune) : un client qui rejoue depuis un état la retrouve, et celle que le serveur a levée est levée chez lui. Elle part avec l'assembly qui s'en va. Côté Java, la demande attend que les deux assemblies aient un corps ; au plus 64 en attente par assembly. Seul le serveur la pose ; la trajectoire d'un largage et les manœuvres d'un engin lancé restent au mod. Ordre des paires par leurs clés d'assembly : aucun résultat ne dépend d'une table de hachage (R-1020).

## 10.7 Événements physiques

```rust
#[repr(C)]
pub struct PhysicsEvent {
    pub kind: u32,   // CONTACT_START | CONTACT_END | CONTACT_IMPULSE | SENSOR_ENTER |
                     // SENSOR_EXIT | JOINT_BROKEN | JOINT_JAMMED | SLEEP | WAKE |
                     // CLAMPED | RECOVERED | ATTACH | DETACH_ATTACHMENT
    pub assembly_a: AssemblyHandle, pub assembly_b: AssemblyHandle,
    pub node_a: u32, pub node_b: u32,
    pub data: u32,
    pub point: [f64;3],  // du monde (R-103), recomposé par l'origine de la grappe qui l'émet ; zéro sans point
    pub normal: [f32;3],
    pub impulse: f32, pub tangent_impulse: f32, pub relative_velocity: f32,
    pub effective_mass: f32,
    pub material_a: u16, pub material_b: u16,
}
```

Disposition : 88 octets, alignement 8, sans remplissage ; `data` précède le point pour aligner ses `f64` (ADR-207 D3, amendement A110 ; 76 octets et point local en `f32` avant).

- R-1010 : les événements sont produits en natif, transmis par lot, appliqués côté Java sur le thread autoritatif.
- R-1011 : plafond `physics.max_events_per_tick` (défaut 4096) ; au-delà, agrégation par paire (impulsion maximale conservée) et compteur de perte. Aucune perte silencieuse.
- R-1012 : les contacts sous `physics.contact_event_threshold` (défaut 0.5 N·s) ne remontent pas à Java, mais **sont tout de même transmis à C-41** si leur impulsion dépasse le seuil d'usure, afin de permettre les rayures d'un frottement léger.

## 10.8 Ce que la physique AXION ne fait pas

```text
- elle ne remplace pas la physique des entités vanilla
- elle ne modifie pas le mouvement des joueurs, sauf assis, arrêtés par ses colliders (R-714, amendement A29) ou portés debout par une assembly (amendement A5, CAP-14)
- elle ne pousse pas les blocs
- elle ne casse pas de blocs par défaut ; si une definition l'active, cela passe
  par les API vanilla, sur le thread autoritatif, avec les événements Forge
  correspondants, et respecte les protections de zone
- elle ne simule pas les fluides
- elle n'est pas déterministe entre machines (voir 10.9)
```

## 10.9 Déterminisme

- **Décision (ADR-005)** : AXION n'exige pas de déterminisme bit-à-bit **de la physique** entre machines. L'autorité serveur rend le lockstep inutile, et l'exiger interdirait la parallélisation et le SIMD.
- **Décision complémentaire (ADR-018)** : la **chaîne de dommage** (impacts → dommage → déformation) est, elle, **déterministe** et calculée par le noyau C-16, afin que le client puisse la reconstruire depuis les événements plutôt que de recevoir des données (P-15, INV-14). Cette exigence est locale à une fonction pure : elle n'impose rien à la physique.
- R-1020 : la simulation est **reproductible sur une même machine et un même binaire** pour une même séquence d'entrées : ordre d'itération stable (jamais de `HashMap` non ordonnée dans un chemin de simulation), fusion des résultats parallèles dans un ordre fixe, PRNG à graine explicite.

**Tests.** T-620..T-622, T-820..T-822.

---

# PARTIE 11 : MATÉRIAUX PHYSIQUES ET MODÈLE DE MATIÈRE

## 11.1 Rôle

Le `PhysicsMaterial` (DM-07) est le **seul** point où sont déclarées les propriétés de matière. Il gouverne : le contact, la déformation, la rupture, l'usure, le son et les particules d'impact. Aucun comportement de matière n'est codé en dur (P-01).

## 11.2 Groupes de propriétés

```text
CONTACT       friction, restitution, rolling_friction, modes de combinaison
MASSE         density
RIGIDITÉ      stiffness (Pa), hardness_pressure (Pa), deformation_resistance (—)
SEUILS        yield_strength (Pa), fracture_strength (Pa), max_strain (—),
              fracture_energy (J/m²)
GÉOMÉTRIE     indenter_radius_ref (m), spread_factor (—), thickness_spread (—)
COMPORTEMENT  elasticity, plasticity, damping
DOMMAGE       damage_multiplier, energy_absorption
SURFACE       hardness, scratch_resistance, burn_threshold, soil_rate
DRAPEAUX      BRITTLE, DUCTILE, SOFT, RIGID, FLAMMABLE, NON_DEFORMABLE
EFFETS        sound_group, particle_group
```

## 11.3 Sémantique normative des paramètres de déformation

```text
stiffness             module apparent, en Pa. Détermine le RAYON de déformation :
                      un matériau rigide concentre l'enfoncement, un matériau
                      souple le répartit.
yield_strength        contrainte au-delà de laquelle une part du déplacement
                      devient permanente. En dessous, tout est élastique.
fracture_strength     contrainte au-delà de laquelle la matière rompt localement
                      (déchirure si ALLOW_TEAR, sinon plafonnement + dommage
                      structurel accru).
elasticity  [0,1]     fraction du déplacement élastique restituée.
plasticity  [0,1]     fraction du dépassement de yield convertie en permanent.
max_strain  [0,1]     déformation relative maximale avant rupture obligatoire.
damping               amortissement du retour élastique (oscillation de tôle).
hardness_pressure (Pa) dureté dynamique d'indentation : pression moyenne sous
                      l'indenteur pendant l'enfoncement plastique. C'est elle qui
                      convertit une ÉNERGIE en un VOLUME enfoncé (13.3bis).
                      Valeur par défaut si non déclarée : 3 x yield_strength
                      (relation de Tabor), bornée à [1e5, 1e11] Pa.
indenter_radius_ref (m) rayon d'indenteur de référence utilisé lorsque la courbure
                      réelle du contact n'est pas exploitable. Modulé par les
                      drapeaux SHARP et BLUNT.
spread_factor     (—) étalement latéral du champ, appliqué au rayon de contact.
thickness_spread  (—) étalement supplémentaire proportionnel à l'épaisseur de la
                      région (une tôle mince répartit l'enfoncement plus loin).
deformation_resistance (—) DIVISEUR sans dimension appliqué à la profondeur
                      obtenue. Une valeur > 1 rend la matière plus difficile à
                      enfoncer, une valeur < 1 plus facile. Plage [0.01, 100].
fracture_energy (J/m²) énergie spécifique de rupture (travail de rupture par
                      unité d'aire de liaison rompue, analogue au taux de
                      restitution d'énergie critique Gc). Multipliée par une AIRE
                      elle produit une capacité en joules (15.1bis).
energy_absorption[0,1] fraction de l'énergie d'impact convertie en travail de
                      déformation et de dommage (le reste part en restitution,
                      en son et en mouvement).
```

**Comportements typiques obtenus par composition, sans code dédié :**

| Matière | Réglage caractéristique | Résultat observé |
|---|---|---|
| Acier de carrosserie | `DUCTILE`, yield modéré, plasticity élevée, fracture élevé | se cabosse, garde la forme, ne casse pas |
| Aluminium | idem, stiffness plus faible | s'enfonce plus largement |
| Plastique de pare-chocs | `SOFT`, elasticity élevée, yield haut | absorbe et revient, marque peu |
| Verre | `BRITTLE`, `NON_DEFORMABLE`, fracture bas | ne se déforme pas, casse net |
| Caoutchouc | `SOFT`, elasticity ≈ 1, plasticity ≈ 0 | rebondit, ne garde rien |
| Bois | `BRITTLE` modéré, plasticity faible | fend et se rompt |
| Pierre | `RIGID`, `NON_DEFORMABLE`, fracture élevé | ne bouge pas, casse par blocs |
| Tissu | `SOFT`, géré par le solveur de particules | drapé |
| Chair | `SOFT`, plasticity faible, elasticity moyenne | s'enfonce et revient |

- R-1030 : la bibliothèque de matériaux de base (`axion:steel`, `aluminium`, `plastic`, `glass`, `rubber`, `wood`, `stone`, `fabric`, `flesh`, `concrete`, `carbon_fiber`) est fournie comme **contenu** qu'AXION enregistre par l'API, comme un addon : un autre mod l'étend, ou la remplace explicitement (`replace`), et un administrateur la règle dans des bornes (ADR-162 D8, amendement A8). Le moteur n'a aucune connaissance de ces noms.
- R-1031 : l'héritage est supporté (`"parent": "axion:steel"`), avec surcharge champ par champ.
- R-1032 : les valeurs par défaut d'un matériau non déclaré sont celles d'un acier générique, avec avertissement à la compilation de la definition.

## 11.4 Mappage bloc → matériau

```text
data/<ns>/axion/block_materials/<name>.json
{
  "schema": 1,
  "default": "axion:stone",
  "by_tag":   { "minecraft:ice": "axion:ice", "minecraft:logs": "axion:wood" },
  "by_block": { "minecraft:sand": "axion:sand" }
}
```

- R-1040 : la résolution suit l'ordre `by_block` → `by_tag` → `default`. Aucun nom de bloc n'apparaît dans le moteur : ce fichier est du contenu. Au schéma 2, `cover` liste les blocs sans collision dont le matériau couvre le bloc qu'ils surmontent (ADR-180 D3, amendement A31) ; les listes des fichiers se réunissent.
- R-1041 : ce mappage alimente la friction des roues, l'énergie des impacts contre le monde, le son et les particules.

**Tests.** T-840 (héritage de matériaux), T-841 (mappage par tag), T-842 (chaque comportement typique du tableau 11.3 est reproduit par un scénario de référence).

---

## 11.5 Cohérence dimensionnelle (référence normative)

Toutes les grandeurs du moteur sont en unités SI (R-102). Le tableau suivant est
la référence unique ; il est vérifié mécaniquement par la suite de tests
dimensionnels `T-xxxb`, qui recalcule chaque formule avec des unités symboliques.

| Grandeur | Symbole | Unité SI | Origine |
|---|---|---|---|
| Masse | m, m_eff | kg | `BodyDesc.mass`, masse réduite du contact |
| Vitesse relative | v_n, v_t | m/s | narrow phase |
| Impulsion | J | N·s | narrow phase |
| Énergie d'impact | E, E_n, E_t | J | `0.5·m_eff·v²` |
| Densité | density | kg/m³ | matériau |
| Module apparent | stiffness | Pa | matériau |
| Dureté d'indentation | hardness_pressure | Pa | matériau |
| Limite d'élasticité | yield_strength | Pa | matériau |
| Résistance à la rupture | fracture_strength | Pa | matériau |
| **Énergie spécifique de rupture** | fracture_energy | **J/m²** | matériau |
| Rayon d'indenteur | R_eff, indenter_radius_ref | m | contact / matériau |
| Volume indenté | V_ind, V_def | m³ | `E / hardness_pressure` |
| Profondeur d'indentation | d_ind, depth | m | `sqrt(V/(pi·R))` |
| Aire de contact | A | m² | `2·sqrt(pi·R·V)` |
| Aire de liaison | A_link | m² | estimation géométrique 15.1bis |
| Bras de levier de liaison | r_link | m | estimation géométrique 15.1bis |
| Contrainte apparente | sigma | Pa | `E / (A · thickness)` |
| Capacité de liaison | capacity | J | `fracture_energy · A_link` |
| Effort de rupture | tensile, shear | N | `fracture_strength · A_link` |
| Couple de rupture | torque | N·m | `shear · r_link` |
| Épaisseur | thickness | m | région |
| Déplacement de nœud | d_i | m | champ, quantifié i8 |
| Déformation relative | strain, max_strain | sans dimension | norme de `F − I` |
| Facteurs d'étalement | spread_factor, thickness_spread | sans dimension | matériau |
| Résistance à la déformation | deformation_resistance | sans dimension (diviseur) | matériau |
| Fractions | elasticity, plasticity, energy_absorption | sans dimension, dans [0,1] | matériau |

**Règles normatives.**

- R-1035 : aucune formule du moteur ne DOIT combiner des grandeurs d'unités
  incompatibles. Toute nouvelle formule est accompagnée de sa vérification
  dimensionnelle dans le commentaire de tête du module et d'un test `T-xxxb`.
- R-1036 : une énergie n'est **jamais** multipliée par une aire. Une énergie
  divisée par une pression donne un volume ; une énergie **spécifique** (J/m²)
  multipliée par une aire donne une énergie.
- R-1037 : l'intersection de deux volumes est un **volume** (m³). Toute grandeur
  surfacique dérivée d'une intersection de boîtes DOIT être obtenue par une
  projection ou une section explicitement définie (15.1bis), jamais par
  assimilation d'un volume à une aire.
- R-1038 : lorsqu'un matériau ne déclare pas `hardness_pressure`, la valeur
  `3 × yield_strength` est utilisée et journalisée une fois par matériau
  (relation de Tabor, approximation documentée).

**Tests dimensionnels associés.** T-830b, T-806b, T-810b, T-840b.

# PARTIE 12 : VÉHICULES

## 12.1 Positionnement

Le système de véhicules est une **application** du moteur générique : un châssis (body dynamique) + N roues (raycasts + forces) + un groupe motopropulseur + des entrées. Il n'introduit aucun collider spécial ni aucune règle réservée, et il subit la chaîne de dommage exactement comme n'importe quelle assembly.

- R-1096 : **ce qui fait un véhicule, et les blocs non exécutés** (ADR-204 D1, amendement A89). Au schéma de definition 12, une definition est un véhicule quand, et seulement quand, `kind` vaut `vehicle` ; aux schémas 1 à 11, quand elle déclare au moins une roue, et rien n'y change de sens (R-1970). Au schéma 12, un bloc que le moteur n'exécute pas est refusé en nommant son chemin : `powertrain`, `energy`, `aero` et `vehicle.controllers` hors d'un véhicule ; `steering` et `brakes` sans roue ; `powertrain.differential`, `.drive_wheels` et `.traction_control` sur un véhicule sans roue ; `powertrain` qui n'entraîne ni roue ni propulseur mené par l'arbre (R-1097) ; `propulsion` hors d'un véhicule. Aux schémas 1 à 11, une definition sans roue qui déclare `powertrain`, `steering`, `brakes`, `aero` ou `energy` charge comme avant, et chaque bloc ignoré est nommé par un avertissement au journal et une ligne de `/axion defs` (CAP-42). Depuis la tranche 2 d'ADR-204 (amendement A90), un `kind: vehicle` sans roue est simulé, conduit, prédit, corrigé et sauvegardé comme un véhicule à roues : `drivenBy`, la correction, `Assembly.vehicle()`, les contrôleurs et `Tuning` demandent un véhicule, plus des roues ; ce qui ne vaut que pour des roues (mouillé, usure, `wheelTorque`) le reste. Sans roue, `powertrain.electric_motors` est refusé : un moteur électrique ne mène pas encore de propulseur.
- R-1097 : **les propulseurs** (ADR-204 D2, D3, amendement A90, CAP-17). Au schéma de definition 12, un véhicule déclare `propulsion.thrusters`, **seize au plus**, noms uniques (catégorie `thruster`, renommable par `rename.thrusters`) : `{ name, node, drive, axis?, max_thrust, reverse?, response?, store?, consumption?, max_torque?, shaft_rpm?, command? }`. La poussée s'exerce au node, le long de `axis` dans son repère (−Z par défaut ; norme d'au moins 10⁻³, normé au montage), sur le corps qui le porte, à chaque sous-pas. `drive: direct` : poussée = niveau × `max_thrust` (× `reverse` en arrière), le niveau suivant la commande au premier ordre de constante `response` (posé dessus à 10⁻⁴ près) ; avec `store` et `consumption` (ensemble), la réserve se vide à la charge `|commande|` en unités par heure, et vide, la poussée tombe à zéro. `drive: shaft` (exige `powertrain`, `max_torque` et `shaft_rpm`, interdit `store`) : une charge sur l'arbre de sortie, après la boîte et `final_drive`, en parallèle des roues motrices ; avec `s = ω / shaft_rpm`, il prend `max_torque · s·|s|` et pousse `max_thrust · s·|s|` (× `reverse` si `s < 0`), au pas près ; sans roue motrice, l'arbre a sa propre inertie, 0,5 kg·m² (choix d'ADR-204, tranche 2). Sans `command`, la commande est `throttle − brake` du conducteur (rien sans conducteur) pour un direct, un pas de 1 pour un mené par l'arbre ; avec `command`, une source de l'ANNEXE A.4 lue au début du tick, au serveur et chez le client qui prédit, bornée à [-1, 1] (le pas à [0, 1]). Ordre du pas : roues, arbre, propulseurs directs dans l'ordre de déclaration (C-16). Bornes : `max_thrust` ]0 ; 10⁷] N, `reverse` [0 ; 1], `response` [0 ; 10] s, `max_torque` ]0 ; 10⁶] N·m, `shaft_rpm` ]0 ; 10⁵] tr/min. `thruster.<nom>.max_thrust` est un paramètre de l'instance (R-1084). Au natif : `DEFN` 8 (`ThrusterDesc`, 48 octets), `SET_THRUSTERS`, `ThrusterReport` dans `SIM_OUT` 12, le niveau, la commande et l'arbre dans le bloc d'état 8, ABI 52 ; le niveau signé de chaque propulseur dans l'état du véhicule (21.5, protocole AXION-24) ; sauvegarde `axion:thrusters` (22.2, NBT 7) ; sources `thruster.<n>.thrust` et `ratio` (A.4). `migrations[].rename.thrusters` porte le niveau sauvegardé **et** le réglage `thruster.<nom>.max_thrust` d'une instance, sans le redire dans `rename.parameters`, où un renommage déclaré l'emporte (précision de la tranche 5 d'ADR-204, amendement A109, CAP-38). **L'hélice** (ADR-213 D4, amendement A153) : au schéma 18, un propulseur déclare `medium` (`any`, le défaut, ADR-204 à l'identique ; `water` ; `air`), `diameter`, `advance_speed`, `reaction_torque` et `inertia`. À l'eau, sa poussée — et pour un propulseur d'arbre la charge qu'il prend — est multipliée par la part immergée de son disque (le segment vertical de `diameter` à son node) et par `ρ/1000` ; dans l'air, par la part sèche. Sa poussée est multipliée par `1 − avance/(advance_speed·|s|)`, bornée à [0, 1], où `avance` est la vitesse du node le long de la poussée relative au fluide et `s` la commande ou le régime rapporté au nominal. Le couple de réaction, `reaction_torque · poussée / max_thrust`, s'applique autour de l'axe. Les inerties déclarées des propulseurs d'arbre s'additionnent en celle de l'arbre sans roue. Java l'envoie par `SET_PROPELLERS`, au serveur comme au monde prédit. Au schéma 18, sur un véhicule sans roue qui a un propulseur d'arbre, un moteur électrique sans `coupling` (couplé à la boîte, ADR-182 D3) mène l'arbre comme le moteur à combustion, sans y récupérer d'énergie ; couplé à des roues, ou avant le schéma 18, il y est refusé (ADR-213 D4, amendement A154). Source `thruster.<n>.immersion` : la part immergée de son disque, lue des blocs du niveau à la pose de son node (A.4). **Poussée vectorielle** (ADR-213 tranche 6, amendement A247, CAP-119) : au schéma 18, un propulseur déclare `gimbal` — `{ input, axis?, gain?, max_angle }`, `input` parmi `steer`, `yaw`, `pitch`, `roll` de l'entrée du conducteur (R-1116), `axis` l'axe d'inclinaison au repère du node (+Y sans, de norme au moins 10⁻³), `gain` dans [−1 ; 1] (1 sans), `max_angle` dans ]0 ; π/2] radians — et sa poussée tourne, à chaque sous-pas, de `clamp(entrée, −1, 1)·gain·max_angle` autour de cet axe avant l'impulsion, le facteur d'avance et le couple de réaction. Sans `gimbal` ou à angle nul, le calcul d'avant, au bit près. Java l'envoie par `SET_GIMBALS` (opcode 97, ABI 70), au serveur comme au monde prédit ; sans bloc d'état ni changement de `SIM_OUT`. Tests : T-1021.
- R-1098 : **les sources d'attitude et de joint** (ADR-204 D5, D6, amendement A103, CAP-79). Les sources `body.*` et `joint.*` de l'ANNEXE A.4 sont produites pour toutes les versions du schéma de definition, par un seul code, au serveur (`Assembly.source`, les pistes), au client qui prédit (`VehicleView.source`) et chez un passager, égales à la quantification près ; `VehicleView.body()` et `body(<corps>)` en donnent la vue typée (`BodyView`). Le natif pose `TOUCHING_GROUND` (DM-08) sur un contact actif avec une collision du monde au dernier sous-pas, rapporte la part immergée de chaque corps et la position et la vitesse de chaque joint. Un client qui ne simule pas l'assembly calcule l'attitude et les vitesses du corps racine sur ce que les snapshots portent ; le reste — contact, immersion, vitesse d'un autre corps, position, vitesse, force et couple d'un joint — ne lui est envoyé que pour les sources que les pistes, leurs portes, les poids pilotés et les jauges de la definition lisent, 255 au plus.
- R-1099 : **pousser, tourner et mener un corps nommé** (ADR-204 D7, amendement A106, CAP-11). Un corps se vise par son nom dans `bodies` ; le premier de `bodies`, ou aucun nom, est le corps racine ; un nom inconnu lève `IllegalArgumentException` en citant les noms admis. Par l'API, au serveur, non prédits : `Assembly.bodies()`, `applyImpulse`, `applyForce` et `applyTorque` sous une forme nommée, et `setKinematicTransform(corps, pose)` sur une assembly **figée** seulement (le corps racine y mène l'assembly entière, un autre corps va seul à sa pose, les autres restent). Par un contrôleur, prédits : `ControllerOutput.force(corps, force, point, repère)` et `torque(corps, couple, repère)`, `LOCAL` (le repère du corps, tourné avec lui à chaque sous-pas) ou `WORLD` (fixe pendant le tick, le point un point du monde au début du tick) ; tenus pendant les sous-pas du tick puis oubliés, additionnés sur un même corps ; une valeur non finie ou hors d'un `float` lève ; au-delà de **64** par véhicule et par tick, tous contrôleurs confondus, le surplus est écarté et le journal le dit, au plus une fois par seconde, en nommant le contrôleur et son mod. Au natif : le rang du corps dans `ApplyForce` (40 octets) et `SetKinematic` (56 octets), l'opcode `SET_BODY_FORCES` (au plus 64 entrées de 40 octets), au monde du serveur et au monde prédit ; ABI 54. L'overlay `forces` (31.4) les dessine.
- R-1104 : **la voie d'un véhicule sur rails** (ADR-218 D1, amendement A140, CAP-19). Une voie est une suite de segments raccordés bout à bout, ouverte ou fermée, **4096 au plus**. Un segment va d'un bout (position, tangente, haut) à un autre : une cubique d'Hermite dont les poignées font d'un virage plan symétrique un arc de cercle, paramétrée par sa longueur (table de 32 intervalles), son haut transporté sans rotation propre puis tourné peu à peu vers le haut déclaré du bout d'arrivée — dévers, boucle et vrille en naissent. Un segment tourne de 135° au plus et se vrille de 120° au plus ; deux segments se raccordent à 10⁻³ bloc près, tangentes et hauts à un cosinus de 0,999. Refus nommés : valeur non finie, tangente ou haut dégénéré, segment trop court, trop serré, trop vrillé, voie vide, trop de segments, segment disjoint (son rang). Le point le plus proche se cherche pas à pas depuis le précédent, jamais d'une branche à l'autre d'une boucle qui se recroise ; au-delà d'un bout ouvert, la voie se prolonge en droite. Le repère d'un point : la tangente (sens des abscisses), le haut, la droite. Évaluée à l'identique au serveur et au monde prédit (C-16) : ni fonction de la `libm`, ni `mul_add`. **Les rails de Minecraft** (ADR-218 D2, Q3) : un bloc de rail donne un segment entre les milieux des deux bords que sa forme relie (les dix formes de `RailShape`, que Forge rend pour les rails de tout mod), le rail plat à 1/16 de bloc au-dessus du bas du bloc, une pente montant d'un bloc ; un virage est un quart de cercle, ses tangentes les axes de ses bords ; à un raccord, la tangente prend la moyenne des pentes des deux blocs, à un bout libre celle du sien. Deux bouts au même point se raccordent, trois ou plus jamais. Les voies ne dépendent pas de l'ordre de lecture : ouvertes d'abord, chacune depuis son bout libre le plus petit (x, y, z), puis les boucles. Une voie du monde porte un identifiant que Java lui donne (`SET_RAIL_TRACK`, `REMOVE_RAIL_TRACK`, ADR-218 tranche 2) et un genre par segment (simple, motorisé alimenté, éteint) ; le natif la pose dans chaque grappe de sa dimension, son repère à son premier bout. Java la tient des rails des sections que la collision du monde tient déjà (R-640 : aucun chunk chargé pour elle), au serveur comme au monde prédit du client, et ne renvoie qu'une voie qui change ; une voie identique garde son identifiant. Toute assembly déclare aussi des voies (`rail_tracks`, schéma 17, ADR-218 tranche 3) : leurs points sont des nodes — position, −Z la tangente, +Y le haut —, tous sur un même corps ; la voie bouge avec lui, lui rend la réaction, migre et disparaît avec lui. Deux voies se raccordent quand un bout de l'une coïncide avec un bout de l'autre, au monde, à 0,05 bloc et 8° près, dans le sens de marche ; un aiguillage (`rail_switches`) choisit la branche au bout d'une voie, sinon la voie qu'un autre essieu du bogie tient, puis la plus petite. **Une voie qu'un mod fournit** (ADR-218 D2, tranche 4, amendement A215) : `ContentRegistrar.registerRailProvider(nom, fournisseur)`, nommé `<modId>:<nom>`, un par nom ; AXION le demande, pour chaque section de 16 blocs que la simulation tient, de rendre ses voies (`RailProvider.Track` : une clé stable de 1 à 64 caractères, des points position-tangente-haut, ouverte ou fermée). La réponse est pure : mêmes arguments, mêmes voies, au serveur et au monde prédit du client ; aucun chunk n'est chargé pour elle ; le mod est exigé du client (R-1640). Une voie invalide (moins de deux points, au-delà de 4096, valeur non finie, tangente nulle) est refusée seule, nommée par sa clé ; une exception est journalisée en nommant le mod et `content.listener_strikes` de suite désactivent le fournisseur. Les voies fournies sont de genre simple, fusionnées sans doublon avec celles des blocs, dans un ordre qui ne dépend pas de l'ordre des appels. **La trajectoire** (R-646) d'un véhicule dont un bogie est sur une voie de bloc ou d'un mod suit les points de cette voie devant lui — bouclée si elle est fermée, prolongée en droite après un bout ouvert — et non son arc ; sur la voie d'un modèle, elle garde l'arc.
- R-1105 : **le guidage d'un bogie** (ADR-218 D3, D4, amendement A140, CAP-19). Un bogie est sur un corps dynamique d'une assembly, **32 au plus** par assembly : son nœud (−Z l'avant, +Y le haut), **un à quatre essieux** sur son avant, sa hauteur au-dessus du rail. Chaque essieu est un joint du solveur entre le porteur de la voie (un corps, qui en reçoit la réaction, ou l'ancre fixe des voies du monde) et le corps du bogie : bloqué de côté et en hauteur, libre le long de la voie, en lacet et en tangage ; le premier essieu du premier bogie d'un corps tient aussi son roulis. Avant chaque sous-pas, le repère du joint est replacé au point de la voie le plus proche de l'essieu et avance pendant le pas avec la voie (correctif P7 de Rapier, ADR-152) : courbe, boucle et vrille tournent la vitesse sans la rogner. Ni ressort de rappel ni pose imposée : chocs, attaches, poids et passagers agissent. Domaine mesuré : 0,3 rad de tournant de la voie par pas sous un essieu (T-393). Un essieu à plus de 0,5 bloc de la voie ne se pose pas (refus nommé). Un bogie déclaré par `vehicle.rail.bogies` (schéma 17) **cherche sa voie** à la création de son véhicule, à `PLACE_ON_RAIL` et quand sa voie est remplacée : une seconde durant, la voie dont tous ses essieux sont à moins de 0,5 bloc ; sans, il déraille. Un véhicule qui déclare `rail.powered_rail` est poussé par un rail alimenté vers `on.speed`, dans son sens de marche (vers son avant à l'arrêt), sous `on.force` par essieu, et freiné par un rail éteint sous `off.force` ; sans déclaration, les rails motorisés sont sans effet sur lui (Q2). Une voie porte des sections commandées (`lift`, `brake`, `station`, `boost`, D6) qui mènent tout essieu par le moteur de son joint, sous `force` par essieu, dans le sens de leur point `from` vers `to` ; une source les met en marche au-dessus de 0,5, sinon l'API (`Assembly.railTracks()`). Un heurtoir arrête le bogie au bout sans le renvoyer : en approche, la vitesse qui l'arrête au bout à 20 blocs/s² est tenue par un joint de heurtoir, un moteur le long de la voie ancré au **centre de masse** du corps et non au rail (A298, T-1161 : un effort au rail, sous un centre de masse haut sur un empattement court, bascule le wagon vers l'avant dès que `a·h > g·L/2` et soulève l'essieu arrière de plus que son boudin) ; les butées des joints d'essieu restent pour l'arrêt tenu. `PLACE_ON_RAIL` **aligne** d'abord l'assembly sur la voie la plus proche du nœud du premier bogie, à 0,5 bloc au plus : l'avant dans le sens de la voie que le sien suit le mieux, le haut du bogie au haut de la voie, le nœud au point du rail, d'un mouvement rigide de tous les corps (A298, T-1160) ; sans voie à portée, il ne déplace rien. L'**objet** d'un véhicule à bogies utilisé sur un rail le pose sur cette voie de même : sur un rail montant, cabré de 45°, sa place jugée par sa boîte penchée et non à plat, l'assise de la voie (le bloc qui porte un rail) ne comptant pas pour un obstacle ; puis `PLACE_ON_RAIL` l'aligne (A376, T-1212). Mettre une section en marche réveille les wagons qui y dorment. **La traction** (ADR-218 D6, tranche 4, amendement A215, schéma 18) : un bogie déclaré `driven` est moteur, et `vehicle.rail.traction` (`force` par essieu, `max_speed`, `reverse_speed` — le tiers de la marche avant par défaut —, `brake_force`, `hold_force`) dit ce que le siège `driver` en tire ; l'une ne va pas sans l'autre (refus nommé). L'accélérateur vise la fraction de `max_speed` qu'il demande, sous `force`, sans retenir au-delà ; le frein (ou le frein à main) ramène à l'arrêt sous `brake_force`, sans jamais inverser ; l'inverseur est celui d'une boîte de voiture (frein tenu 0,3 s sous 0,5 m/s : marche arrière, pédales échangées) ; sans conducteur, `hold_force` tient la rame arrêtée, ou elle roule libre. Priorité du moteur d'un essieu : arrêt demandé, section en marche, rail motorisé de Minecraft, traction. Une rame est une suite d'assemblies attachées, chacune avec ses bogies : seuls les bogies moteurs poussent, l'attelage tire les autres. Ajout sans nouveau numéro de frontière : le drapeau 2 de l'en-tête des rails de `DEFN` et l'octet réservé du bogie (bit 0 : moteur) ; l'inverseur est sauvegardé (A299) : l'opcode `SET_RAIL_REVERSE` (115, 16 octets : le handle, la marche, 4 octets à zéro ; ABI 76) le pose sur une rame qui a un bogie moteur, le drapeau `REVERSE` (bit 5) du rapport du bogie le dit, et Java l'écrit dans `axion:bogies`, par nom de bogie, pour le rendre une fois à la relecture (T-1162, T-1164) ; il suit la rame qui change de grappe (R-610), et la copie que Minecraft en fait au changement de dimension (A377, T-1213).
- R-1106 : **retenue, déraillement et bout de voie** (ADR-218 D5, amendement A140, CAP-19). `captive` tient dessus, dessous et de côté, et ne déraille que sous un effort d'essieu au-delà de `break_force` (0 : jamais). `gravity` porte sans tirer : un essieu sans charge est soulevé ; il déraille soulevé de plus de `flange`, ou quand son effort latéral dépasse `derail_ratio` fois sa charge, comptée au moins pour un centième du poids que le corps donnerait à chaque essieu (amendement A293) : un essieu qui ne porte rien encore ne déraille pas sur le bruit du solveur. Au bout d'une voie ouverte, `buffer` arrête l'essieu au bout, `open` le laisse sortir et son bogie déraille. Déraillé, le corps est libre sur ses colliders ; un état restauré non déraillé le remet sur la voie depuis son abscisse. L'état d'un bogie : voie, abscisse, segment, sens, déraillé, soulevé, vitesse et parcours vers son avant, courbure, pente. Le bloc d'état natif (version 11) porte, par bogie, déraillé et son parcours ; restauré, un bogie sur la voie y retrouve sa place depuis la pose de son corps. `SIM_OUT` (schéma 17) rapporte chaque bogie ; les sources `rail.on_track` et `bogie.<nom>.speed`, `.travel`, `.grade`, `.curvature`, `.derailed` le lisent, au serveur, au client qui prédit, et chez un passager qui les reçoit ; `Assembly.rail()` les donne, `place()` et `derail()` (`PLACE_ON_RAIL`, `DERAIL`). La source `bogie.<nom>.section` donne le genre de la section en marche sous son premier essieu (0 aucune, 1 à 4). **L'écouteur** (ADR-218 D10, tranche 4, amendement A215) : `ContentRegistrar.registerRailListener` ; `RailListener.sectionEntered`, `sectionLeft` (genre `lift`, `brake`, `station`, `boost`), `placed` et `derailed`, au serveur, sur le thread autoritatif, une fois par tick et par bogie au plus, déduits de la comparaison de deux rapports consécutifs ; un écouteur qui lève est journalisé en nommant son mod, et désactivé après `content.listener_strikes` exceptions de suite. L'overlay `rails` (31.4) trace les voies tenues et l'état de chaque bogie. **Au monde prédit du client** (ADR-218 D9, amendement A292) : la voie que porte un modèle — le véhicule prédit, ses membres, ou une autre assembly posée en proxy — y est posée sous le même identifiant qu'au serveur, et suit son porteur ; le serveur annonce, dans les données d'entité du porteur, si chaque section est en marche et la branche de chaque aiguillage, seules valeurs que le client ne peut pas toujours lire (source privée, réglage par l'API).
- R-1107 : **les pattes d'un marcheur, en fonctions pures** (ADR-219 D2, D3, D5, amendement A143, CAP-64). Une seule mise en œuvre en Rust (`ax_vehicle::legs`), que le natif et le client appellent à l'identique, par les seules opérations `+ - * /`, `sqrt` et partie entière sur des vecteurs scalaires (R-510) : la même entrée rend les mêmes bits sur toute la matrice de validation. **Cinématique inverse** : une chaîne de la hanche au pied, de 1 à **8** segments, dont les longueurs se lisent aux nodes au repos (deux nodes confondus, aucun segment ou plus de huit : refus nommé) ; deux segments par la solution analytique, le genou du côté de `bend` ; plus de deux, une première pose en arc dans le plan de la cible et de `bend`, puis **16** tours fixes de FABRIK ; hors de portée, la patte se tend vers la cible ; atteinte à 1 mm près. La rotation d'un segment se calcule sans trigonométrie. **Cycle** : une phase dans [0, 1) qui avance de `dt / period` ; la patte décalée de son `phase` est en appui sur la fraction `duty` du cycle, puis en vol ; en vol, le pied suit la corde de son point levé à son point posé, levé d'une parabole de hauteur `lift`. L'allure se choisit à la vitesse absolue, parmi **8** au plus rangées par vitesse maximale : on monte au-delà de la vitesse maximale de l'allure courante, on ne redescend que sous 90 % de celle de l'allure inférieure. **Placement** : le point neutre de la patte, avancé de la vitesse de la hanche pendant la moitié de l'appui, corrigé de `√(h/g)` fois l'écart à la vitesse voulue ; puis tenu à portée de toute la foulée (amendement A151) : posé en `p` sous la hanche, le pied se lève en `p − foulée`, les deux dans la portée horizontale de la patte, et une foulée plus longue que deux portées se pose en son milieu. Le chemin de la hanche pendant un temps donné va vers la vitesse voulue à une accélération bornée, puis la tient. **Reprise du cycle** (A151) : au départ comme au changement d'allure, la phase est celle, parmi **64**, qui coupe le moins de vol, puis dont le plus grand écart d'étape est le plus petit (un appui qui recule, un vol qui commence en cours ou saute en avant), puis la somme des écarts ; posé, un pied compte au milieu de son appui ; un changement qui couperait plus de **5 %** d'un vol attend. Un vol repris en cours part d'où est le pied. Un point d'appui se refuse en le nommant : aucun sol, plus haut ou plus bas que `step_height`, ou une pente que le frottement ne tient pas (`tan θ > µ`). **32** pattes au plus. Rien de cela n'est encore lu d'une definition (tranche 3) ni exécuté au monde (tranche 2).
- R-1108 : **le soutien au pied d'un marcheur, au natif** (ADR-219 D2, D3, Q1, Q3, amendement A144, CAP-64). Un véhicule qui déclare des pattes (`VehicleDesc.legs` : pattes, allures, raideur et amortissement du soutien par kilogramme porté, lacet le plus rapide, `edge_walk`) et dont chaque patte est montée sur un corps par sa chaîne au repos (`PhysicsWorld::attach_legs`, refus nommés : pas un véhicule, sans pattes, pas une monture par patte, corps hors de l'assembly, chaîne refusée) marche par ses pieds, au serveur comme au monde prédit. Commande : `throttle − brake` fois la plus grande vitesse des allures, le long de l'avant ; `steer` fois le lacet le plus rapide, à droite positif ; sans conducteur, rien. Un pied **en appui** reste au point du sol où il s'est posé ; son corps y reçoit, la masse du corps partagée entre les pieds posés (R-1060), `m·(g + k·(h₀ − h) − c·v)` le long du haut (`h₀` : hauteur de la hanche au-dessus du pied dans le modèle, `v` : vitesse verticale de la hanche relative au sol, privée du biais du solveur), jamais tirant, et une force tangentielle `m·2√k·(v_voulue − v)` (vitesse voulue de la hanche, lacet compris) bornée par le frottement du sol fois la force normale ; le corps dynamique sous le pied reçoit la réaction. Une patte tendue au-delà de 102 % de sa longueur lâche. Au **lever**, le pied vise le placement de R-1107 vu de la hanche au moment de la pose, la hanche allant vers la vitesse voulue à l'accélération que le frottement du sol permet (`µ·g`) pendant le vol qui reste, le placement calculé à la vitesse qu'elle aura alors et tenu à portée de la foulée (amendement A151), qu'un rayon admet ou refuse ; refusé, il essaie un pas deux fois plus court, puis son point neutre, puis se repose où il était, et la vitesse voulue n'avance plus dans le sens refusé tant que la commande y pousse (Q3) ; `edge_walk` fait le pas dans le vide. En vol, il suit l'arc de R-1107 et ne porte rien ; si la cible, vue de la hanche d'alors, ne tient plus la foulée à 5 cm près (la commande a changé), le placement se refait et la remplace s'il est admis du premier coup, le point de levée décalé pour que le pied ne saute pas (A151). Au départ et au changement d'allure, le cycle reprend à la phase de R-1107 (A151). Sans commande, un pied posé chez lui (5 cm de son point neutre) ne refait pas de pas, et quand tous les pieds sont posés chez eux, le cycle s'arrête et le marcheur se tient ; posé, il se tient, ses pieds cherchant le sol sous ses hanches. L'allure suit la vitesse voulue ; elle ne redescend que quand la vitesse du corps le permet aussi (A151). Le reste du natif est en R-1109.
- R-1109 : **équilibre, colliders, sols mobiles et état d'un marcheur** (ADR-219 D4, D6, D7, D8, amendement A145, CAP-64). **Équilibre** : un marcheur qui déclare `balance` (le bloc d'ADR-215) reçoit, pieds au sol, le couple `I·(ω²·e − 2·ζ·ω·Ω)` (`e` : l'axe et le sinus de l'écart de son haut à la verticale du monde, `Ω` : sa vitesse angulaire hors du lacet, `ω` = `response`, `ζ` = `damping`), multiplié par `assist`, borné par `max_torque`, posé en impulsion sans réveil sur le corps racine ; au-delà de `fall_angle`, tombé, plus de couple, jusqu'à revenir sous la moitié de cet angle ; comparé par la tangente, sans fonction de bibliothèque mathématique. L'équilibre des roues (R-1101) ne s'applique pas à un marcheur. Sans `balance`, rien ne tient un appui à moins de trois pieds. **Colliders** : une patte montée peut nommer, par segment, un collider de son corps (une capsule d'axe Y) ; sa masse est retirée, et à chaque sous-pas il est posé sur la pose de la patte, calculée par la cinématique inverse de R-1107 de la hanche au pied ; le crochet de contact retire les points de contact du dernier segment à moins de 15 cm de son pied. **Sols mobiles** : un pied posé sur un corps dynamique ou cinématique, et le point où se pose un pied en vol, suivent ce corps ; la vitesse relative au sol est celle que le soutien amortit ; seul un corps dynamique reçoit la réaction. **État** : bloc d'état natif version 11 : le dernier compte de l'en-tête porte les pattes (drapeau bit 1), puis 24 octets d'état du marcheur (allure, repos, tombé, sens arrêté, phase) et 48 octets par patte (étape, pas refusé, pied, cible et point levé au repère du corps porteur, frottement) ; un état d'un autre nombre de pattes ne se pose pas ; relu, le corps mobile sous un pied est oublié jusqu'à son prochain appui.
- R-1124 : **les pattes déclarées, montées et montrées** (ADR-219 D1, D5, D8, amendement A146, CAP-64). Au schéma de definition 17, `vehicle.legs` déclare `list` (1 à 32 pattes, noms uniques : `chain`, 2 à 9 nodes du modèle de la hanche au pied, chacun enfant du précédent, sur un même corps ; `bend` ; `stance` `[x, z]` ; `step_height`), `gaits` (0 à 8, noms uniques : `max_speed`, `period`, `duty`, `lift`, `phase` par nom de patte, 0 sinon), `support` (`stiffness`, `damping`, exigé), `turn_rate` (1 rad/s par défaut), `edge` (`stop` par défaut, ou `walk`) et `balance` (`response`, `damping`, `max_torque`, `fall_angle`) ; chaque écart est refusé en nommant son chemin. Un véhicule à pattes n'a pas besoin de roues (R-1096). `DEFN` 10 : l'octet qui suit le drapeau d'équilibre porte celui des pattes, et leur enregistrement (en-tête de 40 octets, puis chaque patte et ses nodes, puis chaque allure et ses phases dans l'ordre des pattes) suit celui de l'équilibre. À la création de l'assembly, chaque patte est montée sur le corps de ses nodes, ses points au repos lus au modèle posé ; le collider d'un segment est le premier du corps porté par le node où il commence ou par un enfant de ce node hors de la chaîne, et la masse du corps est gardée quand sa densité tombe à zéro. `SIM_OUT` (schéma 17) porte après l'environnement des corps la pose de chaque patte d'un marcheur éveillé (`LegReport`, 128 octets : étape, et les points de la chaîne posée par la cinématique inverse, au repère du corps porteur) ; le serveur l'envoie aux joueurs (genre de message 17, protocole `AXION-33`, points au 1/512 de bloc), et le rendu tourne chaque node de la chaîne de `W⁻¹·D_parent⁻¹·D·W` (`D` : la rotation qui porte le segment au repos sur le segment posé, `W` : la rotation de repos du node dans son corps), le pied gardant son orientation dans le corps ; un delta de patte remplace celui d'une piste sur le même node. ABI 63.
- R-1125 : **la commande d'un marcheur, sa hauteur, son énergie, son assiette et son relèvement, au natif** (ADR-219 D3, D4, D9, tranche 6, amendement A230, CAP-64). **Commande** : l'opcode `SET_LEG_COMMAND` (91) pose, par assembly, `forward` et `turn` (qui prennent la place de `throttle − brake` et de `steer` du conducteur quand son en-tête les porte : un marcheur se mène alors sans siège), `strafe` (pas de côté, positif à droite) et `height` (hauteur du corps), tous dans [-1, 1] (une valeur non finie compte pour zéro, une valeur hors bornes y est ramenée), le rang d'une allure à tenir (−1 : le moteur choisit) et un point d'appui imposé à des pattes nommées. Elle **remplace** celle d'avant, vaut jusqu'à la suivante, et réveille le marcheur quand elle change ; une assembly sans marcheur, une allure ou une patte absentes, un point non fini ne changent rien et le disent. En-tête de 32 octets, puis 32 octets par pied (`LegFootOrder` : patte, drapeaux, point en `f64` aux coordonnées du monde, que le natif ramène à son repère local : un rebasage ne le déplace pas) ; au plus 32 pieds, un flux plus court ou plus long, ou un drapeau inconnu, est refusé avant toute allocation (R-901). **Pas de côté, hauteur, allure** : le pas de côté s'ajoute à l'avance, au vecteur voulu de la hanche, à la vitesse de l'allure ; la hauteur va de `−height_range` à `+height_range` (mètres, déclarés, 0 par défaut) à 0,5 m/s ; une allure imposée tient malgré la vitesse demandée. **`legs.max_force` et `legs.speed_scale`** bornent la force tangentielle des pieds et mettent à l'échelle les vitesses des allures ; `SET_PARAMETERS` (248 octets) les règle, avec `balance_assist` et `balance_max_torque`, que la tranche réutilise de l'équilibre d'un deux-roues. **Pied imposé** : le pied se lève, suit l'arc de la première allure en 0,4 s (levée de la patte ou 0,15 m) et se pose au point, où un sol à moins de 12 cm le porte ; plus haut ou sans sol, il reste levé à ce point (une patte qui danse) ; l'ordre retiré, il rentre à son point neutre avant de rendre la main au cycle, et un point qui ne bouge pas de plus d'un centimètre n'est pas un nouveau pas. **Énergie** : avec `store` et `consumption` (une courbe charge → unités par heure, 64 points au plus), la marche puise dans la réserve nommée la consommation de la vitesse du corps ; réserve vide, le marcheur se tient sans avancer. **Assiette** : avec `attitude: slope`, l'équilibre vise la normale du plan des pieds, bornée à 0,6 fois `fall_angle` pour qu'il ne se couche pas en suivant un mur ; sans, la verticale du monde. **Relèvement** : avec `get_up`, un marcheur tombé (R-1109), immobile (sous 0,5 m/s) une seconde, est ramené debout par le couple de l'équilibre ; sur le dos, l'axe est celui de l'avant du corps ; ses pieds reprennent alors leur place. Un marcheur tombé ne porte rien. Sans `get_up`, il reste couché. **État** : bloc d'état natif version 13 : 56 octets par marcheur (dont l'avance et le virage commandés, NaN pour « celui du conducteur », le pas de côté, la hauteur, l'allure imposée, la durée couché) et 88 par patte (dont le pied imposé, repère du corps porteur, et son pas) ; un état d'un autre nombre de pattes ne se pose pas. `LegReport` (144 octets, `SIM_OUT` 19) ajoute à chaque patte sa phase, son allure, sa cible, sa charge, et les drapeaux tombé, au repos et mené par la commande. `DEFN` 12 : l'en-tête des pattes passe à 48 octets (drapeaux d'attitude, de relèvement et d'énergie, octet de la réserve, nombre de points, puis dix `f32` dont `height_range`, `max_force` et `speed_scale`, puis les points de consommation). ABI 68.
- R-1126 : **les pattes d'un marcheur se déclarent, se commandent, se lisent et s'écoutent** (ADR-219 D3, D9, tranche 7, amendement A231, CAP-64, schéma de definition 18). **Clés** : `vehicle.legs` accepte, au schéma 18 et pas avant, `attitude` (`level` ou `slope`), `get_up` (booléen), `height_range` (0 à 10 m), `max_force` (0 à 1e9 N, 0 sans borne), `speed_scale` (au plus 100), `store` et `consumption` (ensemble : la réserve que la marche vide et sa courbe charge → unités par heure), et `command` ; elles écrivent les champs de `DEFN` 12 que la tranche 6 a posés. **`command`** : `forward`, `turn`, `strafe`, `height`, `gait`, chacune `{ source, scale, offset }` comme `joints[].command` ; valeur = source × `scale` + `offset`, bornée à [-1, 1] ; `gait` est un rang, hors des allures le moteur choisit ; `forward` et `turn` déclarés prennent la place de ceux du conducteur, les autres valent 0 sans source. Une source illisible ou non finie garde la valeur du tick d'avant et se dit une fois au journal ; une variable lue est répliquée et, par siège, nommée avec son siège (le client qui prédit calcule la même commande). **Sources** : `leg.<patte>.on_ground` (0 ou 1), `leg.<patte>.phase` (0 à 1), `legs.gait` (rang de l'allure tenue, −1 sans) et `legs.speed` (vitesse au sol, m/s), lues sur les pattes du dernier pas rapporté par le natif (serveur) ou par le monde prédit (client qui prédit ; sinon le dernier état reçu), répliquées aux passagers ; sans lecture, pas de valeur inventée. **Contrôleur** : `ControllerOutput.foot(patte, point)` (point du monde) et `ControllerOutput.gait(nom)` valent un tick, passent avant les sources, se fusionnent « le dernier gagne » et refusent une patte ou une allure inconnue en citant ce que le véhicule a ; la commande entière part en un `SET_LEG_COMMAND`, seulement si elle a changé, au serveur et dans le monde prédit du conducteur et de son ensemble. **API** : `VehicleView.legs()` rend `LegsView` (allure par son nom, vitesse, appui et phase de chaque patte) ; `LegListener` (`footDown`, `footUp`), enregistré par `ContentRegistrar.registerLegListener`, est appelé au serveur à chaque changement d'appui avec le point du pied dans le monde et, à la pose, le bloc dessous. **Avertissements** : un marcheur de deux pattes ou moins sans `balance`, une piste procédurale (rotation, translation) ou une animation masquée sur un node d'une chaîne de patte. **Sauvegarde** : le bloc d'état natif 13 porte les pattes et se relit par leur rang ; un autre nombre de pattes ne se pose pas et le marcheur repart au repos ; `rename.legs` et `rename.gaits` ne sont pas déclarés (rien n'est sauvegardé par nom).
- R-1127 : **les marcheurs se voient, se composent et se mesurent** (ADR-219 D8, D10, tranche 8, amendement A232, CAP-64). **Niveau de détail** : le client recompose la pose des nodes des chaînes de pattes à chaque image sous 32 blocs de la caméra, au plus tous les quarts de tick sous 64, toutes les demi-ticks sous 128, une fois par tick au-delà ; la pose gardée est celle que la recomposition aurait rendue, rien n'est retiré, le véhicule que le joueur prédit est toujours recomposé et la simulation ne change pas. **Overlay `legs`** (§31.4, Java seul, rang 41) : le pied de chaque patte en croix, vert s'il porte, orange sinon, et le polygone d'appui des pieds qui portent en cyan. **Composition** : un marcheur se compose avec des propulseurs, des roues, une charge sur le dos, une remorque attelée, un sol que commande un joint et un joueur porté ; une charge **affaisse** le corps de `m_charge·g/(m_corps·k)` (le soutien d'un pied suit la masse du corps seul, pas la charge) ; la traction d'un pied est bornée par le frottement × la charge portée. **Un marcheur dont un pied pose sur un corps éveillé non fixe se réveille, et un marcheur qui a un pas en cours réveille les corps dynamiques sous ses pieds** : ses pieds ne touchent le sol que par des rayons, que Rapier ne relie à rien. **Coût** : mesuré au natif (T-1002), jamais supposé ; les colliders de pattes (deux capsules par patte) sont le poste cher.
- R-1128 : **un pied posé ne se reporte pas sur une marche, et un marcheur se prédit et se relit tel qu'il est** (ADR-219 tranche 9, amendement A335, CAP-64). **Pied posé** : un pied posé et au sol que le corps éloigne de plus de `reach × 1,02`, quand le sol où il se poserait est plus haut que lui de plus de 0,1 m, fait un pas imposé comme tout pas (`LED_SWING_TIME`), vers un point que le placement de l'allure donne pour la durée du vol ; il n'est levé que si trois autres pieds portent (tous les autres s'ils sont moins de quatre), et attend, tendu, jusqu'à 1,25 fois sa portée ; le dernier recours (pied repris sous la hanche) ne sert qu'ensuite ; au plat aussi le pied attend sa levée jusqu'à cette portée (R-1131). Un pied posé ne se déplace pas de plus de 1 mm sur les contremarches de T-1011 (T-1130). **Prédiction** : un marcheur joué à deux processus (serveur dédié et client réels, `prediction.py --marcheur`) tient T-415 et T-416, et le verdict `MARCHE` compare, à chaque correction, le bloc d'état des pattes du monde prédit à celui du serveur (T-1131) ; `AssemblyStateView.walker` lit le marcheur et ses pattes du bloc d'état (T-1132). **Les sources du monde prédit se lisent comme celles du serveur** (ADR-173 D1) : l'accélérateur, le frein, le frein à main et l'attitude de l'entrée du pas d'avant, la direction que le natif a posée à ce pas-là (T-1133) ; une commande de marche lue à une source répond donc au tick d'après, au serveur comme au monde prédit. **Sauvegarde** : R-1131. **Coût** : celui des pattes au client est mesuré (`LegPoseCost`) et se lit à l'ADR-219, tranche 9.
- R-1131 : **un marcheur garde ses pattes** (ADR-219 D8, tranche 10, amendement A336, CAP-64, CAP-38). **Sauvegarde** : le monde garde la marche au schéma NBT 9 (`axion:legs`, `axion:leg_names`, `axion:leg_gait`) : allure, phase, repos, chute, hauteur et temps à terre du marcheur, étape, pied, cible, levée, frottement et pas imposé de chaque patte, au repère du corps porteur. Le natif rend ces octets à chaque tick où le marcheur est éveillé (section des marcheurs de `SIM_OUT` 23) et les reprend à la création du corps (`RESUME_LEGS`, opcode 133, ABI 75) ; un état tronqué, non fini, d'un autre nombre de pattes ou d'une allure inconnue ne change rien, le marcheur naît au repos. Relu, un pied posé est où il était (T-1171) et retrouve en quatre sous-pas au plus le sol qui le porte, fixe ou mobile (T-1172) ; sans sol à 0,1 m, il ne porte plus (T-1173). La commande n'est pas reprise. **Noms** : pattes et allure se rapprochent par leur nom ; `rename.legs` et `rename.gaits` des `migrations` les suivent ; ce qui manque ou naît est nommé (`E-7012`), une patte nouvelle prend son repos ; les longueurs suivent l'échelle de l'instance (T-1175). **Pied posé au plat** : un pied posé que l'inclinaison d'un départ ou un virage met au-delà de `reach × 1,02` attend sa levée jusqu'à 1,25 fois sa portée au lieu de se reprendre sous la hanche ; au départ, un quadrupède le faisait sauter de 0,47 à 0,63 m, avec ou sans `balance`, il ne bouge plus (T-1170) ; un corps qui culbute se reprend toujours sous la hanche. **Sol cassé** (A370) : un pied posé sur un corps fixe relit son sol à chaque pas fixe, au repos aussi, par un rayon court de 0,1 m ; sans sol, il ne porte plus (T-1204). **Lecture** : `LegView` porte la cible du pas dans le monde et le matériau du sol, `footDown` le matériau ; le matériau passe le réseau par son rang parmi les identifiants triés (protocole `AXION-39`). **Sources d'un pas prédit** : l'accélérateur, le frein, la direction et le régime du monde prédit se lisent à la quantification de l'état répliqué, comme au serveur (T-1133).

## 12.2 Modèle de roue

**Décision (ADR-003).** Roues par **raycast** (« raycast vehicle »), pas par corps rigides roulants.

Motifs : stabilité à haute vitesse, coût constant, absence de tunneling, contrôle direct du modèle de pneu, comportement prévisible sur géométrie en blocs.

```text
Pour chaque roue, à chaque sous-pas :
 1. rayon depuis l'ancrage de suspension, direction -up du châssis,
    longueur = rest_length + max_travel + radius
 2. si contact :
      compression = (rest_length + radius - distance) / max_travel
      F_ressort   = stiffness * compression * mass_ref
      F_amort     = damping * d(compression)/dt
      F_susp      = clamp(F_ressort + F_amort, 0, max_force)
      appliquer F_susp * normale au châssis au point d'ancrage
 3. vitesses de glissement longitudinale et latérale au point de contact
 4. forces de pneu (12.4) dans le plan de contact
 5. sinon : roue en l'air, seule la traînée de rotation s'applique
```

- R-1050 : le rayon inclut le rayon de la roue (détection avant interpénétration).
- R-1051 : un raycast de roue ignore les colliders de sa propre assembly, les proxies d'entités et les débris de la même assembly durant `vehicle.debris_ignore_s` (défaut 1 s).
- R-1052 : nombre de roues libre (0 à 32 ; zéro, un véhicule sans roue au schéma de definition 12, ADR-204 D3, amendement A90) ; aucune architecture n'est privilégiée.
- R-1053 : **couplage avec la déformation** : l'ancrage de suspension d'une roue suit la déformation de la région qui le porte. Un impact qui enfonce un passage de roue décale l'ancrage, ce qui modifie le carrossage apparent et la géométrie de direction — sans aucune règle dédiée. L'amplitude de ce décalage est bornée par `vehicle.max_suspension_misalignment` (défaut 0.15 m) au-delà duquel la roue est déclarée `JAMMED` (elle ne tourne plus librement) puis, au seuil structurel, se détache.

- R-1077 : **les roues escamotables** (ADR-228, CAP-100, amendement A382). Au schéma de definition 18, une roue peut déclarer
  `retract` : `{ node?, axis?, angle?, offset?, time, under_load?, command }`. Sa position va de 0 (sortie) à 1 (rangée) ; le
  centre de la roue tourne de `angle × position` (rad, [−π ; π]) autour de `axis` (+X par défaut) au node charnière `node`, puis
  glisse de `offset × position` (blocs, 1 024 au plus par coordonnée), dans le repère de ce node. La charnière est exigée avec
  un angle, et portée par le corps de la roue. `time` (s, [0,05 ; 600], exigé) est la durée de la course entière, à vitesse
  constante. `command` (exigé) est une source de l'ANNEXE A.4, `× scale + offset`, bornée à [0 ; 1], lue après les contrôleurs ;
  illisible, la précédente tient ; une variable non répliquée est refusée. `under_load: hold` (défaut) : la roue ne se range
  pas tant qu'une roue du véhicule touche le sol ; `fold` : elle se replie en charge ; sortir n'est jamais retenu. Le braquage est
  multiplié par `1 − position` ; rangée, la roue ne lance aucun rayon et est en l'air. À la position 0, le calcul est celui
  d'une roue fixe au bit près. La position est dans le bloc d'état (prédite), dans le snapshot avec les roues, dans la
  sauvegarde (`axion:retractions`), dans `WheelView.retraction()` et la source `wheel.<n>.retraction`.

## 12.3 Suspension

```json
"suspension": {
  "rest_length": 0.35, "max_travel": 0.25, "stiffness": 30.0,
  "damping_compression": 2.3, "damping_rebound": 2.8,
  "max_force": 60000.0, "anti_roll": 0.0
}
```

- R-1060 : paramètres exprimés **relativement à la masse**, pour rester plausibles sur des masses différentes. Cette masse
  de référence est celle du corps **sans ses charges portées** (R-1102) : la masse réglée par `mass` (R-1084) en fait
  partie, une charge non — un véhicule chargé s'enfonce et peut talonner (`max_force`), un véhicule réglé plus lourd garde
  son assiette (ADR-217 D8, amendement A137).
- R-1061 : l'anti-roulis est un couple entre deux roues d'un essieu **déclaré**, jamais déduit.
- R-1102 : **les charges portées** (ADR-217 D7, D8, amendements A137 et A139, CAP-34). Au schéma de definition 17, toute definition,
  véhicule ou non, déclare `loads`, **seize au plus**, noms uniques (catégorie `load`, renommable par `rename.loads`) :
  `{ name, node, max_mass, size, shift?, command? }`. Une charge est un pavé plein homogène de côtés `size` (strictement
  positifs, dans le repère du node), centré au node puis déplacé de `niveau × shift` (même repère), de masse
  `niveau × max_mass` (]0 ; 10⁶] kg) ; elle s'ajoute à la masse, au centre de masse et à l'inertie du **corps qui porte le
  node**. Le niveau, de 0 à 1, vient de `Assembly.loads().set(nom, kg)` — refusé et nommé hors de [0 ; `max_mass`],
  jamais tronqué —, qui l'emporte sur la source jusqu'à `release(nom)` ; sinon de `command`
  (`{ source, scale?, offset? }`, une source de l'ANNEXE A.4 lue au serveur au début du tick, bornée à [0 ; 1], une
  lecture non finie gardant le niveau précédent) ; sans l'un ni l'autre, 0. Une variable lue comme niveau est répliquée,
  et une variable par siège nomme son siège. Le natif recompose le corps depuis sa masse d'origine, dans l'ordre : masse
  de la definition, `mass` (R-1084), charges ; les envois successifs ne s'accumulent pas, et une liste sans masse rend la
  masse d'avant au bit près à un corps que `mass` n'a pas réglé. Le corps est réveillé. La suspension garde la raideur
  du corps à vide (R-1060). Au natif : `SET_LOADS` (43), en-tête de 12 octets puis seize `LoadEntry` de 48 au plus —
  rang du corps, masse, centre, rotation, côtés dans le repère du corps, que Java calcule depuis le résumé de
  compilation —, la liste remplaçant la précédente ; une entrée à rang inconnu, masse négative, non finie ou au-delà de
  10⁶ kg, côté non strictement positif ou rotation non unitaire est refusée et comptée (R-1110) ; ABI 63. Sauvegarde
  `axion:loads` (22.2, clé optionnelle du NBT 8) : la masse que l'API tient, par nom. Ni la masse ni les charges ne
  passent au bloc d'état : comme les paramètres, ce sont des entrées, que le monde prédit reçoit par commande.
  `load.<nom>.max_mass` est un paramètre de l'instance (R-1084), dans ]0 ; 10⁶] kg, que `rename.loads` porte ; la masse
  pleine d'une charge est ce paramètre réglé. Le serveur annonce la masse de chaque charge aux joueurs qui suivent
  l'assembly (donnée synchronisée de l'entité, comme sa vitesse maximale) : les sources `load.<nom>.mass` et `level`
  (A.4) la lisent partout, et le monde prédit d'un client pose les mêmes charges sur le véhicule et chaque membre de son
  ensemble (amendement A139).
- R-1103 : **les chenilles au natif** (ADR-217 D1 à D4, tranche 2, amendement A138, CAP-61). Un véhicule porte jusqu'à
  **huit chenilles**, de deux à **seize galets** chacune, roues et chenilles ensemble au plus 32. La bande d'une chenille
  est une roue de plus pour le groupe motopropulseur — rayon du barbotin, inertie déclarée, pneu de la chenille —, que
  le différentiel, la pédale et le frein à main mènent comme une roue motrice. Elle touche le sol par des échantillons :
  un rayon sous chaque galet et de 0 à 4 entre deux voisins (centre, rayon et suspension interpolés), chacun avec sa
  suspension, à l'équilibre de R-1060 ; deux échantillons de rampe au barbotin et au tendeur, selon la normale sortante
  du tracé, qui ne comptent pas dans le partage de la masse. Une surface moins raide que le tracé en ce point porte une rampe
  selon **sa propre normale** (charge du ressort divisée par le cosinus avec le rayon, `max_force` au plus), jamais selon le
  rayon : un engin garé que sa charge pose sur une rampe ne bouge pas ; une surface plus raide, la face d'une marche, la porte
  selon le tracé (ADR-225 D1, amendement A365). La force longitudinale de la bande se répartit au prorata
  des charges le long du tracé en chaque point ; la force latérale se calcule à chaque échantillon. La direction
  `differential` transfère entre les côtés un couple de somme nulle, borné par `max_torque`, vers l'écart de vitesse
  `steer × (|v| + pivot_speed)` (pivot à l'arrêt) ; `clutch_brake` coupe et freine le côté intérieur ; sans moteur qui
  tourne, rien ne transfère. Au schéma de definition 17 (amendement A139), un véhicule déclare
  `vehicle.tracks` : `steering { mode: differential | clutch_brake, max_torque, pivot?, pivot_speed? }` et `list`, de 1 à
  8 chenilles `{ name, sprocket { node, radius }, idler { node, radius }, road_wheels [ { node, radius, suspension? } ]
  (2 à 16), inertia, tire?, samples_per_gap? (0 à 4, défaut 1 ; aucun palier de qualité ne le baisse, ADR-223 D4, amendement A363), driven? (défaut vrai) }`, noms uniques (catégorie
  `track`), sur une definition de `kind` « vehicle » ; un véhicule sans roue qui a des chenilles garde `brakes` (la
  pédale et le frein à main tiennent les barbotins) et son groupe motopropulseur entraîne ses chenilles. Chaque chenille
  tient sur un seul corps, celui de ses nodes ; les colliders du sous-arbre d'un galet sont retirés, ses échantillons en
  tiennent lieu, comme le rayon d'une roue. Au natif : `DEFN` 10, drapeau `TRACKS`, la section après celle du
  véhicule (en-tête 16 octets, 68 par chenille, 36 par galet) ; ABI 63 ; la vitesse du barbotin de chaque chenille au
  bloc d'état 11 (8 octets par chenille, leur nombre dans l'en-tête), que le monde prédit restaure. Le tracé dessiné,
  la bande et ses maillons (`return_rollers`, `width`, `band`, `idler.travel`) viennent avec le rendu (tranche 4) et
  ne sont pas acceptés avant. **Ce que le moteur dit de chaque chenille** (amendement A200, tranche 3) : `SIM_OUT` 20
  porte une section de rapports par chenille (104 octets : sa vitesse, ses glissements, sa charge, son contact, le
  **chemin parcouru** en `f64` et la compression de chacun de ses galets, bornée à [−1 ; 1]) ; l'opcode `SET_TRACK_TORQUES`
  (79) porte le couple qu'un contrôleur pose sur le barbotin de chaque chenille, ajouté à celui du groupe motopropulseur
  et tenu jusqu'au prochain ordre ; ABI 69. Un contrôleur le pose par `trackTorque(nom, couple)` (nom inconnu refusé,
  les noms du véhicule listés) et lit la vue typée `VehicleView.tracks()` (`TrackView`) ; le client qui prédit calcule
  les mêmes lectures. Sources, au schéma 18 : `track.<nom>.speed | travel | on_ground | slip | slip_lateral | load` et
  `road_wheel.<node>.compression` ; les nodes que la definition nomme comme barbotin, tendeur et galets **tournent et
  montent sans qu'aucune piste soit écrite** — rotation autour de l'axe X du node, de `travel / rayon` (vers l'avant),
  et pour un galet une translation en Y de `compression × max_travel` (0,25 sans suspension déclarée) —, une piste de la
  definition sur le même node et le même canal l'emportant. Écart avec ADR-217 D6 : la compression d'un galet se lit à
  `road_wheel.<node>.compression`, par le node, non à `track.<nom>.compression.<galet>`. **La bande dessinée**
  (amendement A201, tranche 4) : au schéma 18, une chenille déclare `return_rollers` (1 à 8 `{ node, radius }`, qui
  tournent avec la bande comme le barbotin) et `band { node, repeat, axis?, reverse? }` — `repeat` mètres de bande font
  un tour de la texture du node (> 0, 64 au plus), `axis` `u` ou `v` (défaut `v`), `reverse` pour l'autre sens —, et la
  texture de ce node **défile** du chemin de la bande, modulo le tour : canaux `texture_u` et `texture_v`, que toute piste
  `procedural` peut aussi mener (au schéma 18, sans axe), ajoutés aux coordonnées de texture avant la tuile, additifs
  de parent à enfant, nuls au repos. Une texture qui défile se **répète** : un mesh dont les UV sortent de [0 ; 1]
  garde sa texture seule, et la répétition du matériel fait le reste.
 **Les maillons et le repos** (amendements A305 à A307, ADR-217 tranche 6) : au schéma 18, `band.link` et `band.pitch`
  (ensemble) dessinent le node du maillon en instances, tous les `pitch` blocs (0 à 4, 512 au plus), le long du tracé de la
  bande — barbotin, galets, tendeur et rouleaux de retour, les galets suivant leur compression —, qui avancent du
  chemin de la bande ; `idler.travel` (0 à 2 blocs) laisse le tendeur reculer pour garder la longueur de la bande ;
  `band.link_distance` (24 par défaut) et `band.scroll_distance` (64, plus grande) remplacent les maillons par la bande à
  texture qui défile, puis par la même bande fixe, sans rien retirer. `/axion tracks` rend une ligne par chenille et
  l'overlay `wheels` dessine les rayons, les cercles de galets et les ressorts des chenilles. Une chenille a un
  frottement de roulement plancher (`TRACK_ROLLING_FRICTION`, 0,03, valeur d'ingénierie non mesurée, le matériau du sol
  l'emportant s'il déclare plus) : sans lui, une bande libre sur un sol sans `rolling_friction` roulait indéfiniment.

## 12.4 Modèle de pneu

Courbe de glissement normalisée + cercle de friction combinée.

```text
slip_long = (v_roue - v_sol) / max(|v_sol|, eps)
slip_lat  = atan2(v_lat, |v_long|)
F_long = F_n * mu_long * curve(slip_long)
F_lat  = F_n * mu_lat  * curve(slip_lat)
cercle : si sqrt(F_long² + F_lat²) > mu * F_n -> mise à l'échelle des composantes exercées (R-1076)
```

`curve(s)` est déclarative (4 points : `peak_slip`, `peak_value`, `tail_slip`, `tail_value`), ce qui couvre route, tout-terrain, glace et chenilles sans code spécifique.

- R-1070 : le coefficient effectif est le produit du coefficient du pneu et de celui du **matériau physique de la surface touchée** (11.4). La glace est glissante sans aucune règle dédiée à la glace.
- R-1072 : **usure du pneu** (ADR-176 D4, amendement A27). Le profil d'un pneu (`axion/tires/<nom>.json`) déclare, en option, `wear { rate, grip_loss }` : `rate`, l'usure par **kilojoule** de travail de frottement (0 par défaut : le pneu ne s'use pas), `grip_loss`, la part d'adhérence qu'un pneu usé à fond perd (0,4 par défaut). Le natif accumule, par roue au sol et par sous-pas, `rate × charge (N) × (|vitesse de glissement longitudinal| + |vitesse latérale|) (m/s) × dt / 1000`, en `f64`, bornée à [0, 1] : un pneu qui roule sans glisser s'use à peine, un burnout l'use vite ; une roue en l'air ou un véhicule endormi n'use rien. L'usure multiplie le coefficient de surface de la roue par `1 − usure × grip_loss` — au contact, jamais sur la description du pneu, que les réglages d'une instance refont —, ni le rayon ni `peak_value`, qui restent au dommage (R-1071). L'API (`VehicleControl.setWear(roue, usure)`, `WheelView.wear()`), la commande d'administration `/axion wear <cible> [set <roue> <0..1> | reset]` (journalisée, R-810) et l'action de contenu `set_wear { wheel?, value }` d'une interaction changent un pneu ; l'overlay des roues dessine un second cercle, plus petit à mesure que le pneu s'use. `SET_WEAR` (opcode 29) pose l'usure d'une roue sans réveiller le véhicule ; le rapport de roue du natif (40 octets) la porte ; le bloc d'état d'ADR-168 est en version 3 (roue de 40 octets).
- R-1073 : **route mouillée** (ADR-176 D5, amendement A27). Le matériau physique déclare `wet` (DM-07, de 0,05 à 1, 0,75 par défaut : le facteur de son frottement quand il est mouillé ; la glace, qui glisse déjà, vaut 1), et le profil d'un pneu `wet_grip` (de 0,1 à 4, 1 par défaut : un pneu pluie dépasse 1). Le véhicule porte un **mouillé** de 0 à 1, une entrée que Java pose (`SET_WET`, opcode 30, sans réveiller le véhicule) et que le bloc d'état d'ADR-168 (version 4, véhicule de 80 octets) garde. Le natif multiplie le coefficient de surface de chaque roue par `1 − mouillé × (1 − min(1, matériau.wet × pneu.wet_grip))` : le mouillé est celui du véhicule, pas celui du monde, donc sous un toit rien ne glisse ; l'usure (R-1072) et le mouillé se multiplient. Un matériau non déclaré dans une table plus ancienne (`wet` à 0) n'a aucun effet. 11d1 : le natif et le transport. 11d2 : toutes les 10 ticks, le serveur lit `isRainingAt` au-dessus du véhicule (ciel visible, biome non froid ; l'orage compte comme la pluie) ; le mouillé monte vers 1 en `physics.wet_rise_seconds` (2 s) et redescend en `physics.wet_dry_seconds` (30 s), et part au natif par `SET_WET` quand il change ; il ne se sauvegarde pas : un véhicule rechargé repart sec. Le réseau (11d3) : le snapshot de véhicule passe de 11 à 12 octets, le mouillé au 1/255 (descripteur 15, protocole AXION-16) ; la source `vehicle.wet` le lit ; le client qui prédit reçoit le mouillé du serveur, que le bloc d'état de ses corrections lui rend, et un écart au-delà de `net.prediction_tolerance_wet` (0,05) corrige. Un mod le lit aussi par `VehicleView.wet()` (amendement A57) : au serveur, celui que le serveur tient ; dans la vue prédite, celui que le client a reçu ; et la vue prédite rend l'usure de chaque pneu comme le serveur.
- R-1074 : **matériau sous la roue** (ADR-181, amendement A32). Le rapport de chaque roue porte l'index, dans la table de la session, du matériau qu'elle touche au dernier sous-pas — sa cellule sur un champ de hauteurs —, `NO_MATERIAL` en l'air ou sur un collider sans matériau ; c'est une lecture, la simulation n'en dépend pas. `WheelView.surface()` en rend l'identifiant, au serveur comme aux contrôleurs du monde prédit, et `/axion wear` le dit, avec le mouillé de la route. Rien de plus ne traverse le réseau.
- R-1075 : **la force latérale se résout ensemble, quel que soit l'ordre des roues** (amendement A136, précisions d'ADR-215). En fin de sous-pas, les impulsions latérales `P` des contacts au sol d'un même corps minimisent `½·Pᵀ·K·P + vᵀ·P`, chacune entre 0 et celle que son pneu donne sur le sous-pas ; `K_ij = r_i·r_j / M + (p_i × r_i)·I⁻¹·(p_j × r_j)` (`r` la droite du contact, `p` son point relatif au centre de masse), sa diagonale majorée d'un millième (`LATERAL_COMPLIANCE` : deux contacts jumeaux d'un essieu ont des lignes égales), `v` la vitesse latérale des contacts, mouvement déjà reçu au sous-pas compris. La solution est unique : un contact dont le pneu n'est pas à sa borne s'arrête de côté, aucun ne franchit la vitesse latérale nulle, aucun pneu ne pousse dans le sens où son contact glisse, et l'énergie ne peut que baisser. Méthode : ensembles actifs depuis 0, Cholesky sans FMA, ordre fixe (C-16). Déclarer les roues dans un autre ordre ne change pas la trajectoire au-delà de l'arrondi. La borne de chaque impulsion se lit à son **glissement d'essai**, `atan2(v, |v_long|)` de la vitesse latérale que le contact aurait sans pneu, impulsions de suspension du sous-pas comprises ; le glissement que la roue **rapporte** (`WheelReport`, source `wheel.<n>.slip_lat`) est celui du contact en début de sous-pas, sans elles (amendement A147, T-386).
- R-1076 : **le cercle de friction porte sur les forces exercées** (amendement A375, précision d'ADR-215 du 2026-12-26). En début de sous-pas, le natif résout la force latérale que chaque contact demande pour s'arrêter de côté : la résolution de R-1075, avant toute force longitudinale. Quand la force longitudinale du glissement et la force latérale du glissement d'essai tiennent ensemble dans le cercle, rien ne change. Sinon la force longitudinale exercée et la force latérale **demandée** se mettent à la même échelle dans le cercle, et la latérale garde pour borne ce que la longitudinale en laisse, sans dépasser celle de son glissement d'essai. Un pneu qui freine en virage ne perd donc que ce que le virage prend ; un pneu qui glisse des deux côtés se comporte comme avant. Une bande de chenille (R-1103) n'est pas concernée : sa force longitudinale ne se rogne pas sur le latéral.
- R-1071 : un pneu peut être **endommagé** : sa part porte une santé ; en dessous d'un seuil déclaré, `peak_value` est multiplié par un facteur déclaré et le rayon effectif diminue (crevaison). C'est une application du modèle de dommage générique, pas un système « crevaison ».

## 12.5 Groupe motopropulseur

```json
"powertrain": {
  "engine": { "torque_curve": [[0,0],[1000,180],[3000,260],[5500,240],[7000,180]],
              "idle_rpm": 800, "max_rpm": 7000, "inertia": 0.3, "braking_torque": 25.0 },
  "transmission": { "type": "manual", "gears": [-3.2,0.0,3.5,2.1,1.4,1.0,0.8],
                    "final_drive": 3.7, "shift_time": 0.25,
                    "auto_shift_up_rpm": 6200, "auto_shift_down_rpm": 2200,
                    "efficiency": 0.92 },
  "differential": { "type": "open", "front_rear_split": 0.0, "lock": 0.0 },
  "drive_wheels": ["wheel_rl", "wheel_rr"]
}
```

- R-1080 : `type: "direct"` court-circuite la transmission (moteurs électriques, treuils, machines).
- R-1081 : différentiels `open`, `locked`, `limited_slip` ; la transmission intégrale s'obtient par un différentiel central déclaré.
- R-1082 : la simulation du groupe motopropulseur est **optionnelle** : une definition peut piloter directement le couple par roue via l'API.
- R-1083 : **couplage avec le dommage** : la part portant le moteur, la transmission ou le radiateur peut être `DISABLED` par le modèle de dommage ; l'effet (couple nul, régime plafonné, surchauffe) est **déclaratif** dans la definition (`"on_part_disabled": {"engine": {"torque_scale": 0.0}}`), jamais codé en dur.
- R-1084 : **paramètres d'une instance** (ADR-167 D1 à D3, amendement A15). Une assembly règle, pour elle seule, des grandeurs de sa definition : `mass` si la definition déclare `physics.mass`, et pour un véhicule `engine.torque` (le pic de la courbe), `engine.max_rpm`, `transmission.final_drive`, `transmission.shift_time`, `transmission.gear.<rang>`, `brakes.front`, `brakes.rear`, `brakes.handbrake`, `tires.grip`, `suspension.stiffness`, `suspension.damping` (trois facteurs de chaque roue), `steering.max_angle`, `aero.drag`, `aero.downforce_front` et `aero.downforce_rear` — et, par moteur électrique, `motor.<nom>.torque`, le pic de sa courbe (ADR-182 D4, amendement A33), et, pour un moteur qui déclare `regen`, `motor.<nom>.regen`, le facteur de ses couples de récupération, de 0 à 2, 1 à la base (ADR-182 F) ; par réserve qui déclare `feed`, `energy.<nom>.feed`, son débit par seconde (R-1079) — chacun seulement si la definition déclare ce qu'il règle. Chacun a une **base**, la valeur de la definition surcharges de l'administrateur comprises, et une **valeur effective** : `(base + Σ add) × (1 + Σ multiply_base) × Π (1 + multiply_total)`, chaque somme et chaque produit dans l'ordre des identifiants de cause, identique au bit près partout où elle se calcule. Une cause, identifiant à espace de noms (`axion` réservé au moteur), pose au plus un modificateur par paramètre et se retire seule ; 64 modificateurs au plus par assembly. La valeur effective reste dans la limite du schéma et dans la plage `tuning.ranges` de la definition (23.4), jugées sur la valeur que reçoit le cœur : un modificateur qui l'en ferait sortir est **refusé et nommé, jamais tronqué**. Un retrait réussit toujours ; un modificateur qu'il met hors bornes reste posé, inactif, avec sa raison, et redevient actif quand il y rentre. La masse réglée atteint la physique d'une assembly qu'elle ait un corps ou plusieurs : `physics.mass` est sa base dans les deux cas ; à sa base, un corps jamais réglé garde sa masse au bit près et son sommeil. Le monde prédit d'un client reçoit les paramètres de chaque assembly de l'ensemble qu'il prédit, pas du seul véhicule conduit (amendement A131).
- R-1085 : **réglage à chaud** (ADR-167 D6). Le cœur garde la description de base de chaque véhicule et en dérive l'effective au sous-pas suivant, sans replacer le véhicule : courbe de couple mise à l'échelle de son pic, seuils de la boîte automatique emmenés par le limiteur, traînée reversée au corps. La masse de chaque corps et son inertie se mettent à l'échelle depuis leur valeur d'origine, centre de masse gardé. L'ancrage d'une suspension est un point du châssis : une raideur réglée relève ou abaisse le véhicule, comme un vrai.
- R-1086 : **sauvegarde et réplication** (ADR-167 D7, D8). Les modificateurs posés se sauvegardent (22.2, `axion:params`) et partent aux joueurs qui suivent l'assembly, datés du tick où ils prennent effet (21.5) ; aucune valeur effective ne voyage : le client les rejoue sur la definition reçue et compose les mêmes valeurs, au bit près. Relu ou repris après une recompilation, un modificateur que la definition refuse désormais, ou qui vise un paramètre qu'elle n'a plus, est gardé inactif, nommé (`E-7011`), jamais jeté. Les contrôleurs de véhicule que l'API attache à une instance se sauvegardent (`axion:ctrls`) et partent aux joueurs de même ; relu, un contrôleur dont aucun mod ne s'enregistre plus reste attaché, inactif (`E-7011`).
- R-1088 : **démarreur et contact** (ADR-176 D1, amendement A27). Une definition au schéma 7 déclare `powertrain.engine.starter` : `{ "time": 0.8, "variable": "contact" }`, `time` de 0,05 à 10 secondes, `variable` une variable **booléenne de l'assembly, non sauvegardée** qui est le contact (refusé sinon, chemin `$.powertrain.engine.starter.variable`). Sans `starter`, le moteur tourne toujours, comme avant ; avec lui, il est arrêté à la création. Le contact **mis** (front montant de la variable) lance le démarreur pendant `time` secondes, puis le moteur tourne tant que le contact l'est ; le contact **coupé** l'arrête aussitôt. Arrêté ou au démarreur, le moteur ne donne aucun couple, son plancher de régime tombe à 0, il ne garde que son frein moteur, et une boîte automatique passe au point mort (une manuelle garde son rapport) ; `engine.running` et le drapeau `RUNNING` du rapport (A.4) en sont le reflet natif. Le contact se pose dans `VehicleInput::native_flags` (12.8), prédit et rejoué comme le reste de l'entrée ; le conducteur qui descend ne coupe pas le moteur. ADR-159 D6 tient : un moteur qui tourne ne cale pas. Un moteur qui tournait quand le corps natif de son assembly est parti, ou à sa sauvegarde, tourne encore au corps suivant, sans relancer le démarreur : le bit 1 de `axion:flags` le garde, le drapeau `ENGINE_RUNNING` de la création le rend, et un contact coupé l'arrête au premier pas (ADR-198, amendement A54).
- R-1089 : **énergie** (ADR-176 D3, amendement A27). Une definition au schéma 7 déclare `energy` : un réservoir `fuel { capacity (l), unit_mass (kg/l), consumption [[charge, l/h]...] }` et/ou une batterie `battery { capacity, starter_draw (par s), charge_rate (par s) }`. Le véhicule neuf les a pleins. Le natif brûle `consumption(charge) × régime / régime_max` litres par heure tant que le moteur tourne, en `f64` (un sous-pas au ralenti brûle moins que l'ulp d'un `f32` à 40 litres) ; le démarreur tire `starter_draw` de la batterie, le moteur qui tourne lui rend `charge_rate`. **Réservoir vide** : le moteur s'arrête et ne repart pas sans nouveau front du contact ; **batterie vide ou réservoir vide** : le démarreur ne part pas (le front est consommé). Sans `starter`, un moteur à réservoir tourne tant qu'il y a du carburant. Un véhicule **endormi** ne brûle rien. Une batterie exige un `starter`, `unit_mass` exige `physics.mass` (la masse à sec) et un réservoir une consommation de charges strictement croissantes dans [0, 1] ; l'énergie exige un groupe motopropulseur. Sans `energy`, rien ne change. La masse suit le carburant : la masse déclarée est la **masse à sec**, et le moteur y ajoute, par la cause `axion:energy` (origine « moteur », visible dans `/axion params`, jamais sauvegardée), `unit_mass` × le carburant au cran de 1/255 de la capacité. Le carburant et la batterie se sauvegardent (`axion:energy`, 22.2) et repartent au natif à la lecture. L'API (`Assembly.energy()` : `fuel`, `fuelCapacity`, `fuelRatio`, `battery`, `refuel`, `setBattery`), la commande d'administration `/axion energy <cible> [refuel <litres> | battery <charge>]` (journalisée, R-810) et l'action de contenu `refuel { litres }` d'une interaction versent et lisent l'énergie ; AXION ne fournit pas de pompe. `SET_ENERGY` (opcode 28) pose le carburant et la batterie d'un véhicule sans le réveiller ; le rapport du natif porte les deux (`VehicleReport`, 32 octets) ; le bloc d'état d'ADR-168 est en version 2 (véhicule de 72 octets).
- R-1092 : **réserves d'énergie au natif** (ADR-182 D1, amendement A33). Un véhicule porte jusqu'à **4 réserves**, chacune de sa capacité et de son contenu (`f64`), dont celle que le moteur brûle et celle que tire le démarreur (chacune facultative, distinctes) ; une réserve que ni l'un ni l'autre ne vise ne change que par `SET_ENERGY`. La consommation, en unités de la réserve par heure, appartient au moteur. Le rapport du natif porte les 4 contenus (`VehicleReport`, 40 octets, `SIM_OUT` au schéma 9), `SET_ENERGY` (24 octets) les pose, le bloc d'état d'ADR-168 est en version 5 (véhicule de 96 octets), la section du véhicule de `DEFN` a un en-tête de 148 octets (`DEFN` version 4), ABI 38. Le snapshot porte les 4 contenus sur leur capacité au 1/255 (descripteur 16, protocole AXION-17). Une definition au schéma 7 range son réservoir puis sa batterie, et se comporte comme avant.
- R-1093 : **réserves nommées et typées** (ADR-182 D1, D2, D6, amendement A33). Au schéma de definition 8, `energy.stores` déclare des réserves `{ name, carrier?, capacity, unit_mass?, max_fill_rate? }`, **quatre au plus**, la batterie `energy.battery` comprise ; `carrier` est un identifiant à espace de noms libre, dont le moteur n'en traite aucun à part, et son absence accepte tout ; la capacité est de 0 (exclu) à la limite du réservoir, `unit_mass` exige `physics.mass`, et le nom `battery` est réservé quand `energy.battery` est déclarée. Le moteur nomme la réserve qu'il brûle et sa consommation en unités par heure (`powertrain.engine.fuel { store, consumption }`) ; le démarreur tire `energy.battery` ou une réserve (`starter.store`, avec `draw` et `charge_rate`), jamais les deux ni celle du moteur. `energy.fuel` n'existe pas à côté de `stores`. Une réserve se déclare **sans groupe motopropulseur** — une citerne —, sur une definition qui a des roues. La masse ajoute, par la cause `axion:energy`, la somme des réserves à `unit_mass`, chacune au cran de 1/255 de sa capacité. Un versement d'un autre type n'entre pas ; ce qui entre ne dépasse ni la place ni `max_fill_rate` sur le tick du jeu, quel que soit le nombre de versements et leur origine. L'API (`Energy.stores()`, `Energy.store(nom)`, `EnergyStore` : `name`, `carrier`, `capacity`, `amount`, `ratio`, `fill(type, quantité)`, `set(quantité)`), l'action `refuel { amount, carrier?, store? }` — sans `store`, la première réserve qui accepte le type et où quelque chose entre — et la commande `/axion energy <cible> [refuel <quantité> [type]]` (journalisée, R-810) versent et lisent ; `refuel(litres)` et `refuel { litres }` ne visent que le réservoir sans type que le moteur brûle. La sauvegarde garde les contenus par nom de réserve ; une migration `rename.stores` les renomme, une réserve disparue reste gardée (`E-7012`), une réserve nouvelle naît pleine. Au schéma 7, le réservoir et la batterie se lisent comme les réserves `fuel` et `battery`, sans changement. Un versement sur un véhicule endormi part aux joueurs au snapshot suivant ; il ne le réveille que si sa masse change.
- R-1094 : **moteurs électriques** (ADR-182 D3, D5, amendement A33). Au schéma de definition 8, `powertrain.electric_motors` déclare **quatre moteurs au plus** : `{ name, store, variable?, torque_curve, max_rpm, efficiency?, regen? { lift_off, brake, efficiency? }, coupling? { wheels, ratio } }`, la réserve en kWh, jamais le carburant que le moteur brûle ; `efficiency` vaut 0,9 et `regen.efficiency` 0,7 sans être déclarées, et sans `regen` rien ne se récupère. `engine` est facultatif s'il y a un moteur électrique ; sans lui, rien ne brûle, `engine.*` vaut 0 et `engine.max_rpm` n'est pas un paramètre. Les roues motrices sont exigées pour un moteur à combustion et pour un moteur couplé à la boîte. Au natif, à chaque micro-pas : sous accélérateur, le couple de la courbe au régime du moteur, multiplié par la pédale, nul au-delà de `max_rpm` ou réserve vide, ajouté à l'entrée de la boîte (sans `coupling`) ou partagé à parts égales entre ses roues par son rapport, dans le sens engagé ; la réserve paie la puissance mécanique `couple × vitesse` divisée par le rendement, en `f64`. Accélérateur lâché, un frein de `lift_off` N·m, plus `brake` N·m à pleine pédale, retient les roues sans jamais les faire repartir ; la réserve reçoit l'énergie de rotation prise, fois le rendement de la boîte pour un moteur couplé à elle, fois `regen.efficiency` ; rien réserve pleine, au point mort ou pendant un changement ; l'ABS relâche la récupération avec le frein. Un moteur est autorisé quand sa variable (un booléen de l'assembly) est vraie, ou toujours sans variable : un bit par moteur dans `VehicleInput::native_flags` (bits 1 à 4), prédit et rejoué. L'antipatinage couvre les roues des moteurs. Avec un moteur électrique, un moteur à combustion arrêté reste débrayé et la boîte garde son rapport. Le rapport du natif porte le régime et la puissance de chaque moteur (`VehicleReport`, 72 octets, `SIM_OUT` au schéma 10), le snapshot les quantifie (descripteur 17, protocole AXION-18) ; sources `motor.<nom>.rpm` (tr/min, positif dans le sens engagé) et `motor.<nom>.power` (kW électriques, négatifs en récupération), A.4. ABI 39, `DEFN` version 5.
- R-1095 : **hybride** (ADR-182 D4, amendement A33). Avec `engine` et `electric_motors`, les couples s'additionnent (R-1094 : un moteur à combustion arrêté reste débrayé) ; `motor.<nom>.torque` (R-1084) met la courbe d'un moteur électrique à l'échelle de son pic, la récupération restant la sienne. `powertrain.engine.generator { store, power_kw, efficiency?, start_below?, stop_above? }` (rendement 0,9, seuils 0,2 et 0,8 sans déclaration, `start_below` < `stop_above`, la réserve en kWh et jamais le carburant) fait du moteur à combustion un **prolongateur d'autonomie** : découplé des roues, il démarre quand la réserve passe sous le seuil bas et s'arrête au haut (hystérésis gardée dans le bloc d'état), par le contact du moteur quand il a un démarreur ; il tourne au régime de plus grande puissance de sa courbe, rend à la réserve `min(power_kw, puissance × rendement)`, brûle selon sa consommation à la charge correspondante, et tient le véhicule éveillé tant qu'il charge. `engine.running`, `engine.rpm` et `engine.load` le décrivent. ABI 40, `DEFN` version 6, `SET_PARAMETERS` de 88 octets, bloc d'état en version 6 (104 octets de véhicule), protocole AXION-19.
- R-1079 : **une réserve se vide dans l'assembly attachée** (ADR-229, amendement A380, CAP-102). Au schéma de definition 18, une réserve de `energy.stores` peut déclarer `feed { socket, rate }` : `socket`, un socket de la même definition ; `rate`, un débit de 0 (exclu) à 100 000 unités par seconde. Tant qu'une assembly est attachée à ce socket, quelle que soit la sorte de l'attache et l'assembly d'où elle part, la réserve se vide dans celles de l'autre qui acceptent son contenu (R-1093), dans l'ordre de leur definition. Au natif, au début de chaque sous-pas et avant la consommation : un versement donne au plus `rate × dt` et ce que sa réserve contient ; une réserve reçoit au plus sa place et son `max_fill_rate` ; quand la place manque, chaque versement donne à proportion de ce qu'il offrait, quel que soit l'ordre des attaches ; ce qui sort de l'une entre dans l'autre. Tant que ça coule, les deux assemblies restent éveillées ; rien ne coule d'un véhicule figé ou endormi par la dégradation, ni vers lui. Le débit effectif est le paramètre `energy.<réserve>.feed` (R-1084), de 0 à 100 000, qu'une variable, l'API ou un administrateur règle ; `rename.stores` le renomme. Une attache défaite ou rompue arrête le versement : l'assembly larguée garde son contenu et sa masse. L'opcode `SET_ATTACHMENT_FEEDS` (136, 40 octets, puis 8 par versement, 8 au plus) pose ce qui coule à travers une attache ; le monde prédit du conducteur reçoit les mêmes versements (ABI 77). `/axion energy` dit le socket, le débit et si une assembly y est attachée.
- R-1087 : **une variable règle un paramètre** (ADR-167 D4, amendement A15). `tuning.modifiers` relie une variable de la definition à un paramètre, avec une opération et une quantité : `values`, une par valeur d'une variable `int` (depuis son minimum) ou `bool`, ou `scale`, proportionnelle à une variable bornée — tirée de la valeur arrondie en `f32`, celle que les joueurs reçoivent. Sa cause est `<id de la definition>/<nom>` ; il passe avant les modificateurs posés, et ne se sauvegarde pas : sa variable l'est si elle est `persist`. La variable doit être `replicate: all`, pour que chaque joueur le compose (décision de Killian du 2026-11-12). La compilation refuse une quantité qui, seule, sortirait le paramètre de ses bornes ; en jeu, une écriture explicite de la variable qui l'en sortirait, ou rendrait inactif un modificateur actif, est refusée (`E-7010`), et un retour automatique (`hold` relâché, fin d'un `press`) passe, comme un retrait.

## 12.6 Direction et freinage

```json
"steering": { "max_angle": 0.61, "speed": 3.0, "return_speed": 4.0,
              "speed_sensitivity": 0.6, "ackermann": 1.0,
              "steered_wheels": ["wheel_fl","wheel_fr"] },
"brakes":   { "max_torque_front": 3000.0, "max_torque_rear": 1800.0,
              "handbrake_torque": 4000.0, "handbrake_wheels": ["wheel_rl","wheel_rr"],
              "abs": { "enabled": false, "slip_threshold": 0.15 } }
```

- R-1090 : ABS, antipatinage et contrôle de stabilité sont des **modules déclaratifs** optionnels, désactivés par défaut, implémentés comme des correcteurs sur les couples.
- R-1091 : une déformation de la région portant la crémaillère au-delà d'un seuil déclaré introduit un **biais de direction** persistant (`steering_bias`), effet émergent du couplage déformation/socket (R-941), déclaré et borné.
- R-1101 : **l'équilibre d'un deux-roues** (ADR-215 D1 à D6, amendement A121, CAP-19). Un véhicule qui déclare `balance` (`max_lean`, `fall_angle`, `response`, `damping`, `max_torque`, `rest_speed`, `parked`, `rider_pitch_torque`) est tenu en roulis par un couple sur son corps racine ; sans lui, rien ne change. L'inclinaison `φ` se lit contre la verticale de la gravité du monde, positive à droite. Consigne : l'inclinaison qui équilibre le virage parcouru, `φ* = atan(a / g)` (`a` : accélération latérale mesurée, lacet par vitesse), du côté du virage, bornée à `φ_lim = min(max_lean, atan µ)` (`µ` : adhérence latérale des roues au sol) ; nulle sous `rest_speed`. Une roue braque autour du haut de son corps (`tan δ_sol = tan δ·cos φ`) ; la direction est bornée en retour à `tan δ = L·g·t·√(1 + t²) / v²`, `t = min(tan max_lean, 0,7·µ)` : elle ne demande que 70 % de l'adhérence latérale, le reste accélère et freine au cercle de friction (amendement A147). Correction, roues au sol : `(I + m·h²)·(ω²·(φ* − φ) − 2·ζ·ω·dφ/dt)` autour de l'avant projeté à l'horizontale (`h` : distance du centre de masse de la racine à la ligne des contacts de ses roues au sol), bornée par `max_torque`, multipliée par `assist`, posée en impulsions sans réveil qui font pivoter le corps sur cette ligne (`I·α` autour du centre de masse, `m·α·(axe × bras)` en son centre) ; en l'air, aucune ; tombé, un couple seul, que le pneu compte comme la suspension. La suspension de ses roues pousse au point de contact, non à l'ancrage. Au-delà de `fall_angle`, **tombé** : plus de couple ; un conducteur qui monte sous `rest_speed` le réveille et le relève, roues au sol ou non, et il cesse d'être tombé revenu sous `max_lean` ; sans conducteur, sous `rest_speed` et `parked: upright`, il est tenu droit, sinon lâché. « Tombé » est au bloc d'état natif (version 10) et se relit par l'angle seul. `rider_pitch_torque · pitch` lève le nez, positif, au sol comme en l'air. Arc tangente et tangente sans fonction de bibliothèque mathématique (C-16). Au schéma 16 (amendement A130), `vehicle.balance` le déclare : `max_lean` (]0 ; 1,4]), `fall_angle` (]max_lean ; π/2]), `response` (]0 ; 100]), `damping` ([0 ; 10]), `max_torque` ([0 ; 10⁶]), `rest_speed` ([0 ; 50]), requis ; `parked` (`upright` par défaut, `free`) et `rider_pitch_torque` ([0 ; 10⁶], 0 par défaut). Refusé et nommé sans roue, et à `fall_angle` qui n'excède pas `max_lean`. `DEFN` 9 en porte l'enregistrement (32 octets) en fin de section véhicule. Les paramètres `balance.assist` ([0 ; 1], 1 à la fiche) et `balance.max_torque` le règlent par instance ; un contrôleur qui pose `balance.assist` à 0 et son couple le remplace. Les sources `balance.fallen` et `balance.lean_target` (ANNEXE A.4) et `VehicleView.balance()` le lisent ; le rapport du véhicule porte le drapeau `FALLEN` et l'inclinaison de consigne au dix-millième de radian. Un corps racine qui touche le sol avant `max_lean` est un avertissement de compilation, avec l'angle où il touche.

## 12.7 Aérodynamique

```json
"aero": { "drag_coefficient": 0.32, "frontal_area": 2.2,
          "downforce_front": 0.0, "downforce_rear": 0.0,
          "surfaces": [ { "node": "wing_l", "area": 1.2, "cl": 0.8, "cd": 0.05 } ] }
```

Au schéma 18 (R-1004), une surface est nommée et suit la loi à incidence :

```json
"surfaces": [ { "name": "aile_g", "node": "aile_g", "area": 4.3,
                "foil": { "cl_alpha": 5.5, "alpha_zero": -2, "stall_angle": 14, "cd0": 0.015, "induced_drag": 0.05 },
                "control": { "input": "roll", "gain": 1, "rate": 90, "max_deflection": 15, "effectiveness": 0.25 } } ]
```

- R-1100 : la déformation d'une région augmente le `drag_coefficient` effectif selon un facteur déclaré proportionnel au déplacement plastique moyen — effet émergent, borné, désactivable.

## 12.8 Entrées

```rust
#[repr(C)]
pub struct VehicleInput {   // 36 octets (ABI 58, ADR-208 D3)
    pub throttle: f32, pub brake: f32, pub steer: f32, pub clutch: f32, pub handbrake: f32,
    pub pitch: f32, pub roll: f32, pub yaw: f32,
    pub gear: i8, pub native_flags: u8, pub flags: u16,
}
```

- R-1110 : toute entrée réseau est clampée dans ses bornes avant usage ; NaN → zéro et journalisation (INV-02). `flags` porte les seize commandes génériques d'ADR-163 D2 et d'ADR-208 D3 (huit avant l'ABI 58), que le natif ignore ; `pitch`, `roll` et `yaw` sont bornés à [−1, 1] et réveillent le véhicule comme l'accélérateur, le frein et la direction (ADR-208 D3, amendement A112) ; `native_flags` porte ce que le natif lit : le bit 0, `IGNITION`, le contact du moteur (ADR-176 D1, amendement A27, ABI 30), et les bits 1 à 4, les moteurs électriques autorisés (ADR-182 D3, amendement A33, ABI 39) ; un bit inconnu est ignoré.
- R-1116 : **tangage, roulis, lacet et seize commandes** (ADR-208 D3, amendement A112, CAP-17, schéma 14). Un siège déclare `pitch`, `roll` et `yaw` dans `controls` (au schéma 14 seulement ; refusés et nommés avant), qu'un axe peut aussi mener ; chacun vaut dans [−1, 1], `NaN` à 0 (R-1110), nul si le siège ne le déclare pas. Un siège a **seize commandes génériques** au schéma 14 (huit avant) : `bindings`, seize au plus, et `command`, `up`, `down` de 1 à 16. L'entrée qui les porte va du client au serveur (`C2S_Input`, `AXION-27`), du serveur au natif (`SET_VEHICLE_INPUT`, ABI 58), au bloc d'état que la prédiction restaure (version 9), et à l'état répliqué du véhicule (descripteur d'états 21, au 1/127) ; un mod la pose par `DriverInput` (le constructeur à six valeurs reste, tangage, roulis et lacet nuls). Elles **réveillent** un véhicule endormi quand le siège conducteur est occupé et le gardent éveillé tant qu'elles ne sont pas nulles ; le natif ne les exécute pas de lui-même : un propulseur s'y branche par sa `command` (`vehicle.pitch`, A.4), les gouvernes les liront (ADR-208, chantier 7). Au client (amendement A113), les commandes 9 à 16 sont des touches, **sans affectation par défaut** jusqu'à l'amendement A361, puis page précédente, page suivante, début, fin, insertion, suppression, `O` et `I` (ADR-223 D3) : aucune n'est une touche du jeu de base ni d'une autre commande du moteur ; et le tangage, le roulis et le lacet six touches du pavé numérique, réassignables, libellées en français et en anglais, sans conflit avec la conduite ; tangage positif nez en haut, roulis positif côté droit vers le bas, lacet positif à droite, comme `steer`. Tests : `VehicleKeysTest`, `VehicleAttitudeInputTest`. Tests : `FlightInputsTest` (schémas 14 et 13 : contrôles, cibles, sources), `InputMessageTest` (réseau et bornage), `SimCommandStreamTest` (disposition de `SET_VEHICLE_INPUT`), `SnapshotCodecTest` (réplication), `PropulsionTest` (une commande de propulseur) ; au natif, la disposition, les bornes et `moves` (`vehicle.rs`), le réveil et le bloc d'état (`adr208_d3_tangage_roulis_et_lacet_reveillent_le_vehicule_et_sont_bornes`).
- R-1117 : **le regard et la souris** (ADR-208 D4, amendement A114, CAP-81, schéma 14). Un siège qui déclare `look: true` envoie, avec ses entrées, le regard de son occupant **dans le repère du siège** : lacet dans [−180°, 180°) positif vers la droite, tangage dans [−90°, 90°] positif vers le haut, chacun sur seize bits dans `C2S_Input`, calculés chez le client de la vue du joueur et de la pose du siège. Au serveur, un siège qui ne le demande pas le voit à zéro, quoi qu'envoie le client. Il se lit par les sources `seat.<n>.look_yaw` et `seat.<n>.look_pitch`, en radians (A.4) — refusées au schéma, le siège nommé, pour un siège sans `look` ; zéro pour un siège libre ou muet — et par `Assembly.look(siège)` (`@Experimental` ; vide sans `look`, siège libre ou muet). Le regard ne commande rien, ne réveille pas un véhicule et n'est pas une entrée de `DriverInputListener`. Un axe prend, au lieu de `up` et `down`, une `source` (`mouse_x`, `mouse_y`) et une `sensitivity` en unités de position par degré de vue, dans [−1, 1] et non nulle (son signe inverse le sens) : `progressive` ou `return`, jamais `direct`, sans `rate`, un axe par direction et par siège. Le mouvement voyage en 1/128 de degré, borné à ±256° par entrée, le reste d'un pas reporté. Tant qu'un tel axe tient la souris et qu'aucun écran n'est ouvert, **la caméra ne tourne pas** ; la touche « regard libre » (`key.axion.free_look`, Alt gauche, réassignable) la rend, la position restant. **Sans cible Mixin** : Forge 47 n'annonce pas le mouvement de la souris, le client reprend au début de chaque image ce que la vue a tourné depuis la fin du tick ou de l'image d'avant, et la remet (R-1910). Le conducteur prédit son regard et ses axes à la souris avec l'entrée. Protocole `AXION-28` ; ni ABI ni format persistant. Au schéma 18, un siège déclare `sealed: true` (ADR-213 D8, amendement A154) : son occupant, joueur ou mob, respire sous l'eau — avant son tick, que Minecraft fait après celui de l'assembly, il regagne cinq d'air, au plus son maximum, des deux côtés ; aucun événement de Forge ni cible Mixin. Tests : T-450 et T-451 (`SeatLookSchemaTest`, schéma 14, table compilée, refus nommés), T-452 (`GazeTest` : repère du siège, bornes, tenue de la souris), T-453 (`MouseAxisTest` : l'axe à la souris et son rejeu), T-454 (`SeatLookSourceTest` : les sources), `InputMessageTest` (réseau) ; au serveur, `SeatAxesGameTests` ; à deux processus, `prediction.py --souris`.
- R-1129 : **le périphérique analogique du joueur** (ADR-223 D2, amendement A362, CAP-17, CAP-60). Le client lit, par GLFW, un
  périphérique — une manette connue de sa table ou un appareil quelconque par le rang de ses axes —, le premier branché ou
  celui d'`input.device_rank`, une fois par tick, joueur assis, fenêtre active et sans écran ouvert ; ni Minecraft 1.20.1
  ni Forge 47 n'en exposent un. **Les réglages sont au joueur** (`[input]` d'`axion-client.toml`, A.3) : la source de
  chaque contrôle (`left_x`, `left_y`, `right_x`, `right_y`, `left_trigger`, `right_trigger`, `axis_0` à `axis_7`, un `-`
  l'inverse, `none` l'éteint), la zone morte, la courbe, la commande générique de chaque bouton ; aucune definition ne
  nomme un périphérique. Un contrôle de `controls` vaut la position du périphérique, une touche tenue passant avant. Un
  axe à `target` la suit : `direct` prend cette fraction de sa course, `return` la rejoint à `rate` et la tient,
  `progressive` avance à cette part de `rate` ; une commande tenue passe avant ; un axe à la souris et un `trim` ne la
  lisent pas. L'entrée porte déjà ces valeurs (`C2S_Input`, INV-02 et R-1110 les bornent) : **aucun protocole nouveau** ; le
  serveur ne garde que les contrôles que le siège mène, et le client du conducteur prédit l'axe avec elles. Tests : T-1181 à
  T-1183, T-1188.
- R-1132 : **la souris qui pilote** (ADR-230, amendement A393, CAP-122, schéma 18). Un siège conducteur déclare `mouse` :
  `aim`, la souris libre, `stick`, la souris dans un cercle, ou les deux ; `reticle` ; `modes` (`aim`, `stick`, `keys` ; sans
  lui, ceux qui sont réglés). **Libre** : une boucle par commande, `pitch`, `yaw`, `roll`, `steer`, avec `gain` (exigé, par
  degré d'écart), `damping` (par degré par seconde), `max_rate` (exige `damping`) et `limit` (1) ; `roll` exige `max_bank`
  (90° au plus) et admet `bank_gain` (1) ; `steer` admet `reverse`, `invert` (défaut) ou `keep` ; puis `min_speed` et
  `pointer`. Le client fait un pas par tick : l'écart est l'angle entre l'avant du véhicule prédit et la direction visée,
  partagé dans son repère, sans repli à ±180° ; la commande est bornée à `limit` et arrondie au 1/256. La direction visée
  est fixe dans le monde : la souris la tourne, la vue la suit, son tangage s'arrête à 89,9° ; elle est le regard envoyé
  (R-1117) ; une vue solidaire tient alors l'horizon (R-1118) et une poursuite se place derrière le véhicule le long d'elle.
  **Dans un cercle** : l'écart du curseur au centre, en part du rayon, est la commande de `x` (à droite) et de `y` (en
  haut) ; `sensitivity` (0,025) par degré dont la souris aurait tourné la vue ; `return_rate`, son retour au centre par
  seconde, sans lequel il reste ; il ne sort pas du cercle, et la caméra ne tourne pas. **La même place dans l'entrée** : la
  touche tenue, puis le périphérique (R-1129), puis la souris ; l'entrée envoyée est celle qui se prédit et se rejoue, ni le
  régulateur ni le curseur ne se rejouent. Le regard libre et un écran ouvert les laissent où ils sont. Refusés au
  chargement, au chemin fautif : un contrôle qu'un siège passager, aucune entrée du siège ou un axe `progressive` mène ; un
  `aim` sans boucle à un siège sans `look` ; un mode sans son réglage et l'inverse ; un axe à `source` au même siège ;
  aucun gain n'est supposé. Le client dessine la visée et l'avant du véhicule ou de `pointer`, ou le cercle, sa zone morte et
  le curseur, sauf `reticle: false`. Les touches `key.axion.mouse_mode` (`Z`) et `key.axion.mouse_center` (`V`),
  réassignables, font défiler `modes`, gardé pour la session par definition et par siège, et recentrent le curseur. Au
  joueur, dans `[input]` (A.3) : `stick_radius`, `stick_deadzone`, `stick_sensitivity`, `stick_invert`. Ni ABI, ni protocole,
  ni sauvegarde. Tests : T-1296 à T-1306.

## 12.9 Tests véhicules

```text
T-320  équilibre de suspension au repos, pas d'enfoncement
T-321  accélération : vitesse croissante, monotone, plafonnée
T-322  freinage : distance d'arrêt cohérente et reproductible
T-323  virage : rayon cohérent avec l'angle et l'empattement (± 10 %) ; sur le deux-roues (A136), l'angle au sol
       (tan δ·cos φ), sept virages de 3 à 8 m/s, dans les deux ordres de déclaration des roues (écart < 2 %) ; en
       roue libre dans un virage serré, il ne prend pas de vitesse
T-324  perte d'adhérence sur faible friction, récupération
T-325  franchissement d'escalier de blocs sans blocage ni éjection
T-326  chute de 10 blocs : atterrissage sans explosion numérique
T-327  véhicules à 6 roues, à 1 roue et à 0 roue fonctionnels sans code spécifique (0 roue : A90)
T-328  différentiel : roue en l'air ne consomme pas tout le couple en locked
T-329  100 véhicules simultanés : budget respecté ou dégradation propre (R-1870 à R-1894, A83)
T-335  véhicule sans roue (schéma 12) : un propulseur direct puis un propulseur mené par l'arbre le font avancer,
       la réserve se vide, le moteur trouve son régime contre la charge ; deux exécutions, mêmes bits (ADR-204, A89)
T-336  bloc non exécuté : refusé et nommé au schéma 12 (chaque ligne du tableau d'ADR-204 D1) ; aux schémas 1 à 11,
       accepté, inchangé, et nommé au journal et dans /axion defs (ADR-204, A89)
T-337  sources body.* et joint.* : conventions de signe sur des poses connues, mêmes valeurs au serveur, au client qui
       prédit et chez un passager (à la quantification près) ; une piste qui les lit bouge (ADR-204, A89)
T-338  contrôleur qui pousse et tourne un corps nommé : effet au serveur, et le monde prédit le reproduit sans
       correction due à la force ; plafond de 64 entrées, surplus écarté et nommé (ADR-204, A89)
T-339  API sur un corps nommé : impulsion, force, couple, pose cinématique d'une assembly figée ; un nom inconnu lève
       (ADR-204, A89)
T-331  deux-roues à équilibre (A121) : droit sur sa béquille sans dérive 10 s ; en virage établi, inclinaison
       atan(v·ω/g) à 5 % des deux côtés, mêmes bits sur deux courses ; témoins : correction coupée ou absente, il
       tombe ; charge à l'ancrage, il est retenu penché (T-323 sur le deux-roues : tenu, A136)
T-332  deux-roues tombé (A121) : couché, il le reste sans conducteur ; un conducteur à l'arrêt le relève ; le pilote
       qui saute en virage le laisse tomber ; posé couché, il se lit tombé ; l'état passe le bloc d'état
T-333  deux-roues cabré (A121) : le couple du pilote mené par pitch lève l'avant ; un couple fort à la roue arrière
       le lève par le seul pneu
T-341  charge portée (A137) : 600 kg à l'arrière d'un châssis de 1 200 kg multiplient sa compression moyenne par 1,5
       à 2 % près, l'arrière s'enfonce plus que l'avant, sans dérive ; déchargé, il remonte ; témoin : à masse de
       référence chargée, la compression ne bouge pas ; niveau 0 : masse et centre au bit près ; pas d'accumulation ;
       composition après `mass`
T-342  charges côté Java (A137) : forme et refus nommés, seize au plus, variable répliquée, niveau borné et source
       illisible, centre déplacé, montures, encodage de SET_LOADS contre le natif, sauvegarde et renommage par nom ;
       en jeu, la charge posée par l'API enfonce le véhicule et la sauvegarde la rend
T-343  chenilles au natif (A138) : repos sans dérive ni rampement, 15° frein serré, ligne droite à 2 %, pivot à
       l'arrêt sur place et témoin sans moteur, virages des deux côtés, clutch_brake sans pivot, glace
T-344  marche de 0,7 bloc sous un châssis à 0,45 bloc : franchie par les échantillons de rampe ; témoin sans rampe
       arrêté (A138)
T-345  chenilles déclarées (A139) : `vehicle.tracks` au schéma 17, refus nommés, section de DEFN 10 à la disposition
       du natif, compilation sur le corps des nodes (colliders des galets retirés) ; en jeu, l'engin tient sur ses
       échantillons, avance plein gaz et pivote à l'arrêt par steer seul
T-346  bloc d'état 11 (A139) : la vitesse des bandes y passe et se restaure ; une bande de moins ne se pose pas
T-347  roues, chenilles, rails et pattes ensemble (A150) : une definition qui les déclare tous est acceptée ; au
       DEFN 10, l'équilibre, les rails puis les pattes terminent la section véhicule, la section chenilles la suit, et
       chacun y ajoute ce qu'il ajoute seul ; relue au natif à l'identique, avec ou sans roue
T-1012  rapport natif des chenilles (A200) : l'engin posé dit sa charge, son contact et la compression de ses galets,
       son chemin suit la distance parcourue et croît pas à pas ; au repos endormi, aucun rapport ; le couple posé
       par `SET_TRACK_TORQUES` fait rouler sans accélérateur, une liste tronquée ou trop longue est refusée
T-1013  chenilles côté Java (A200) : le rapport de 104 octets et sa section de `SIM_OUT` 20, l'encodage de l'opcode 79
       contre le natif, les sources `track.<nom>.*` et `road_wheel.<node>.compression` (noms inconnus refusés,
       répliquées chez un passager), les pistes que la déclaration fait naître (rotation de `travel / rayon`, galets
       qui montent, la piste de la definition prime), `trackTorque` (nom inconnu refusé, somme des contrôleurs) ; en
       jeu, un contrôleur fait avancer l'engin par le seul couple des chenilles et la vue typée dit leur bande
T-1014  bande dessinée (A201) : `band` et `return_rollers` au schéma 18, refus nommés (tour nul, axe inconnu, schéma 17) ;
       canaux `texture_u` et `texture_v` du schéma 18 sans axe ; le décalage de la texture s'ajoute de parent à enfant, vaut 0
       au repos et ne teinte pas ; le chemin de la bande le mène modulo le tour, dans l'un ou l'autre sens, et fait tourner
       les rouleaux de retour
T-1015  surface sans contact au sol (A202) : au natif, un collider `ground_free` traverse le monde par le bas, reste porté
       par un collider qui n'est pas du monde, heurte toujours par ses flancs, porte ce qu'on pose dessus, et un corps
       retourné est porté par ses colliders ; `DEFN` : le mot de drapeaux se relit, un bit inconnu est refusé ; Java :
       `ground_contact: false` s'écrit au `DEFN` et se refuse sans `vehicle.tracks`
T-1016  pelleteuse chenillée (A202), en jeu : la définition se charge, elle roule sur ses deux bandes, son godet chargé
       enfonce l'engin et un item posé sur sa chenille avance avec la bande
T-1017  tombereau chenillé (A202), en jeu : sa benne se charge, sa masse s'ajoute à l'engin, et la bascule la décharge
T-1018  exemples chenillés (A202) : les deux fiches se déclarent, chaque chenille nomme sa bande, ses rouleaux de retour et
       sa surface sans contact au sol, la bande lit la vitesse de sa chenille
T-1019  coût des chenilles (A202) : une mesure, non un seuil — le pas d'un monde d'engins chenillés à plein gaz, à 0, 1 et 4
       échantillons par intervalle de galet, pour 1, 4 et 16 engins
T-1060  repos du tombereau chenillé (A307), en jeu : trois tombereaux, conducteur assis, sans commande, débrayé et au frein à
       main, glissent de moins de 0,1 mm par tick sur les cent derniers ticks ; `/axion tracks` dit chaque chenille
T-1061  engin chenillé qui remorque (A306), en jeu : le tombereau tire un maillon d'essai par une corde à son socket `attelage`
T-1062  tracé de la bande (A305) : longueur, tendeur qui rend la longueur, cercle enterré écarté, position le long du tracé
T-1063  maillons de la chenille (A305) : leur nombre, les niveaux de détail à 24 et 64 blocs, le tendeur, la phase
T-1064  maillons à la definition (A305) : refus nommés de `link`, `pitch`, `link_distance`, `scroll_distance` et `idler.travel` ;
       la piste implicite du maillon avance du chemin de la bande, une période par pas
T-1065  overlay des chenilles (A306) : l'overlay `wheels` trace un rayon par échantillon, le cercle de chaque galet et le
       ressort des échantillons au sol
T-1066  ballast d'un engin chenillé (A306, ADR-213) : une masse enfonce les échantillons et garde la raideur du vide
T-1067  résistance au roulement des chenilles (A307) : sur un sol sans roulement incliné d'un demi-degré, boîte automatique au
       point mort, l'engin tient (moins de 2 cm en 5 s) ; plancher à 0, il glisse de 1,73 m
T-1068  tombereau posé au repos (A307), en jeu : éveillé dès son premier tick, il ne s'élève pas de plus de 5 cm ni ne dépasse 0,5 m/s en 40 ticks
T-371  cinématique inverse d'une patte (A143) : deux segments atteignent la cible, pliés du côté de bend ; 3, 5 et
       8 segments à 1 mm près en gardant leurs longueurs ; hors de portée, tendue ; refus nommés ; mêmes bits sur deux
       courses et empreinte d'or d'une grille
T-372  cycle d'une patte (A143) : phase, appui et vol, arc du pied, trois appuis à la marche et phases de vol à la
       course, allure avec hystérésis, placement du pied, refus d'un point d'appui (vide, marche, pente, glace)
T-373  marcheur au natif (A144) : debout sans dérive ni tremblement ; marche à la vitesse demandée ; l'allure suit
       la commande ; patine sur la glace ; tourne à droite au lacet demandé ; refuse le pas au bord du vide et s'arrête,
       le témoin edge_walk tombe ; monte une marche d'un demi-bloc ; mêmes bits sur deux courses ; refus nommés au montage
T-374  équilibre d'un marcheur (A145) : au trot, le quadrupède tenu, et le témoin sans équilibre roule plus ; un
       bipède tient debout par son équilibre et bascule sans ; il marche par son équilibre
T-381  colliders des pattes (A145) : ni masse ni appui ajoutés ; une patte arrête ou dévie une caisse que le témoin
       laisse passer
T-382  sol mobile et état d'un marcheur (A145) : sur un pont cinématique qui avance, il suit sans que ses pieds
       glissent ; l'état passe le bloc d'état version 11 à l'identique, et restauré il rejoue la même course
T-383  pattes déclarées (A146) : `DEFN` 10 relu à l'identique, refus nommés (node hors des références, phase de 1,
       raideur nulle) ; Java : bloc accepté et chaque refus nommé, schéma 16 refusé ; section `LegReport` lue ;
       message des pattes relu ; deltas de rotation d'une chaîne pliée ; GameTests du quadrupède et du bipède d'exemple
T-386  deux-roues penché en virage établi (A147) : le glissement latéral rapporté est celui du contact, à 0,02 rad
       près, à 3, 5 et 8 m/s ; penché de 0,318 rad, roues bloquées, il freine de ce que le cercle de friction laisse au
       virage, à 3 % près, que la gomme bloquée prenne 0,75 ou 1 du cercle, sans dépasser le cercle (A375, R-1076) ; un frein
       au dixième tenu dans le virage le ralentit sans le faire tomber ni pencher davantage
T-389  moto d'exemple en jeu, par les gestes du joueur (A147) : droite sur sa béquille sans pilote, montée au clic,
       penchée du côté de chaque virage sans tomber, droite quittée à l'arrêt ; un choc la couche, son pilote la relève
T-391  deux-roues sur une pente de 10° (A147) : garé dans le sens de la pente et en travers, droit contre la
       verticale de la gravité, sans glisser ; conduit, il la monte droit
T-393  guidage d'un essieu (A140) : un corps tenu sur un cercle par un joint replacé à chaque pas ; témoin à repère
       immobile, il perd la vitesse (×0,33 en 2 s à 8 blocs/s sur un virage de rail) ; repère qui avance (P7), il la
       garde (×0,96 au même virage, à 0,5 % sous 0,13 rad par pas) à 1 mm du cercle
T-394  voie (A140) : droite, quart de cercle sur son cercle, abscisse à vitesse unité, boucle et vrille, voie fermée,
       point le plus proche, prolongement d'un bout ouvert, refus nommés, mêmes bits ; rails de Minecraft (Java) : les dix formes,
       raccords, boucle de virages, pente raccordée en douceur, trois bouts sans raccord, ordre de lecture indifférent
T-395  bogie retenu (A140) : droite, cercle, pente (g·sin α), boucle tête en bas, deux bogies sur un corps, heurtoir,
       état restauré, mêmes bits ; la vitesse gardée et l'écart des essieux à la voie sous des tolérances écrites
T-396  bogie porté (A140) : décolle et déraille en haut d'une boucle (son témoin retenu passe) ; déraille au-delà du
       rapport effort latéral sur charge, pas en deçà ; bout ouvert : il sort, déraillé
T-397  rails au schéma 17 (A141) : vehicle.rail lu, refus nommés, enregistrement DEFN 10 ; les voies du monde
       tenues (une fois, remplacées, retirées avec leur section, identifiant gardé) ; natif : une voie cherchée puis
       trouvée ou déraillée, remplacée sans dérailler, rails motorisés, rebasage, bloc d'état 11, migration
T-398  rails en jeu (A141) : un wagonnet se tient sur des rails de Minecraft, des rails motorisés le poussent, l'API
       le fait dérailler puis le repose
T-399  le heurtoir arrête sans renvoyer (A142) : à 2, 6 et 12 m/s, aucun recul
T-401  pied posé (A151) : le quadrupède qui part au pas, passe au trot, revient au pas et s'arrête ne déplace aucun
       pied posé d'un tick à l'autre (moins de 1 mm), et aucun pied, posé ou en vol, de plus de 0,15 m par tick ; le
       parcours du film (pas, virage, trot, arrêt), l'arrêt joué à chaque tick d'un cycle de trot, non plus
T-402  foulée et reprise du cycle (A151) : chemin de la hanche à accélération bornée ; foulée tenue à portée, écart
       latéral gardé puis borné ; au départ, aucun appui au tout début ni vol au-delà de sa moitié ; un changement
       d'allure accepté ne coupe aucun vol de plus de 5 % ; un vol repris part d'où est le pied
T-990  commande d'un marcheur (A230) : refusée sans rien changer (allure ou patte absente, point non fini) ; avance et
       virage commandés mènent un marcheur sans conducteur et prennent la place du sien ; pas de côté à droite et à
       gauche à la vitesse de l'allure sans dériver en avant ; hauteur dans sa course ; allure imposée tenue ; flux
       `SET_LEG_COMMAND` relu, tronqué, trop long ou à drapeau inconnu refusé
T-991  pied imposé (A230) : un point au sol porte et le pied y reste, en l'air il reste levé et les autres tiennent,
       l'ordre retiré le pied rentre chez lui sans se relancer
T-992  énergie des pattes (A230) : la marche vide la réserve nommée à la consommation de la vitesse ; vide, le marcheur
       se tient sans avancer ; `legs.max_force` et `legs.speed_scale` se lisent de la fiche
T-993  assiette et relèvement (A230) : sur une pente, l'assiette suit le plan des pieds et le niveau la refuse ; couché
       sur le flanc ou sur le dos, un marcheur qui déclare `get_up` se relève et ses pieds reprennent leur place, sans
       `get_up` il reste couché ; un marcheur tombé ne porte pas
T-994  bloc d'état 13 (A230) : la commande, les pieds imposés et le relèvement se sauvent et se rejouent à l'identique ;
       `LegReport` 144 octets, message des pattes avec phase et allure (`AXION-36`)
T-995  clés et sources des pattes (A231) : au schéma 18 `attitude`, `get_up`, `height_range`, `max_force`, `speed_scale`,
       `store`, `consumption` et `command` se lisent et se refusent hors bornes à leur chemin, inconnues au schéma 17 ;
       `leg.<patte>.*` et `legs.*` se lisent dans une piste, une patte inconnue est refusée
T-996  commande des pattes (A231) : une source commande sa grandeur, à son échelle, bornée ; une source illisible garde la
       précédente ; un contrôleur passe avant elle et le dernier l'emporte pied par pied ; une demande inconnue est refusée
       en citant ce que le véhicule a ; une variable non répliquée est refusée
T-997  envoi de la commande (A231) : un marcheur neuf ne reçoit pas de repos, une commande identique ne repart pas, une
       restauration la renvoie une fois, les pieds imposés partent en doubles du monde
T-998  lecture des pattes (A231) : appui, phase, allure et vitesse lus sur le dernier pas ; `VehicleView.legs()` rend l'allure par
       son nom et chaque patte, vide sans trame, sans noms ou sans lecture
T-999  avertissements des pattes (A231) : un bipède sans `balance`, une piste ou une animation sur une chaîne de patte sont
       signalés, un marcheur qui s'équilibre ne l'est pas
T-1000 overlay des pieds (A232) : vert posé, orange levé, croix de 0,08 ; polygone d'appui ordonné autour de son centre, un trait pour
       deux pieds, rien en dessous ; sans lecture, aucun pied
T-1001 niveau de détail de pose (A232) : 0, ¼, ½ et 1 tick selon 32, 64 et 128 blocs ; la pose gardée égale la pose recomposée ;
       le véhicule que le joueur prédit n'est jamais gardé
T-1002 coût des marcheurs (A232) : mesuré à 1, 8 et 32 marcheurs, avec et sans colliders de pattes, avec et sans équilibre
T-1003 propulseur (A232) : un propulseur vertical commandé enlève le marcheur, qui retombe sur ses pattes sans tomber
T-1004 roues (A232) : deux roues libres sur son flanc le laissent debout et marcher
T-1005 charge et remorque (A232) : une charge sur le dos l'affaisse de la valeur attendue ; une remorque attelée suit
T-1006 sol commandé (A232) : une plateforme que commande un joint emporte le marcheur, ses pieds ne glissent pas
T-1007 sol poussé (A232) : le pied pousse le sol libre, qui recule, et avance sur le sol tenu
T-1008 en jeu (A232) : `LegListener` et `LegsView` d'un quadrupède au trot
T-1009 en jeu (A232) : la hauteur du corps commandée par une source (`vehicle.pitch`)
T-1010 en jeu (A232) : un joueur debout sur le dos d'un marcheur le suit
T-1011 pente de marches (A232) : trois marches d'un demi-bloc se gravissent à `step_height` 0,6, le corps se pose au plateau ;
       une marche égale à `step_height` n'est pas montée
T-1130 un pied posé ne se reporte pas (A335) : le quadrupède d'exemple avec `balance`, sur les trois marches de T-1011, 14 s de marche ; aucun pied posé et au sol ne se déplace de plus de 1 mm d'un tick à l'autre, le corps se pose au plateau (0,6189 m avant la correction)
T-1131 prédiction d'un marcheur à deux processus (A335) : le quadrupède, le bipède et un marcheur à commande du siège, serveur dédié et client réels, 60 ms par sens et 0 à 10 ms de gigue : T-415, T-416 et le verdict `MARCHE` (pied posé, phase, cible, hauteur, allure, appui et commande du monde prédit contre ceux du serveur)
T-1132 lecture du marcheur au bloc d'état (A335) : `AssemblyStateView.walker` lit le marcheur (56 octets) et ses pattes (88 octets) après les joints de 24 octets
T-1133 sources d'un pas prédit (A335) : `PredictedControl.sourceInput` rend l'entrée du pas d'avant et la direction du natif, comme l'état répliqué du début du tick que le serveur lit ; direction, pédales et régime y ont la quantification de cet état (A336)
T-1170 au départ, aucun pied ne saute (A336) : le quadrupède au plat, avec et sans `balance`, au pas, à demi-pas et en virage des deux côtés ; aucun pied posé ne se déplace de plus de 1 mm d'un pas à l'autre (0,47 à 0,63 m avant)
T-1171 la marche d'une sauvegarde (A336) : un quadrupède au trot sauvegardé à chacun des 60 pas d'un cycle, repris dans un monde neuf : pieds posés, allure et phase d'alors ; sans la reprise, il repart de son repos
T-1172 reprise sur un sol mobile (A336) : un marcheur repris sur un pont que son moteur emmène le suit
T-1173 reprise sans sol (A336) : un pied repris au-dessus d'un sol disparu ne porte plus
T-1174 `RESUME_LEGS` (A336) : relu, tronqué, trop long, non fini, d'un autre nombre de pattes ou d'une allure inconnue refusé ; une patte nouvelle garde son repos
T-1175 la marche au NBT (A336) : aller-retour, noms, renommages `legs` et `gaits`, patte ajoutée ou retirée, échelle, blob illisible ; en jeu, un trotteur relu d'une sauvegarde reprend ses pieds, son allure et sa phase, sous sa definition et sous celle qui renomme ses pattes et son allure ; la même sauvegarde au schéma 8 repart au repos
T-494  deux voies raccordées bout à bout se parcourent comme une seule, dans les deux sens (A142)
T-495  l'aiguillage choisit la branche ; sans préférence, la plus petite ; en talon, un seul chemin (A142)
T-496  les sections commandées : chaîne, frein, gare, lanceur, à rebours, arrêtées ; leurs refus (A142)
T-497  une voie de modèle bouge avec son corps et lui rend la réaction (A142)
T-498  la voie d'un modèle part avec son corps, et le suit d'une grappe à l'autre (A142)
T-499  les voies d'un modèle au schéma 17 et leurs commandes au natif ; en jeu, un module à aiguillage et son
       heurtoir (A142)
T-515  la traction des bogies moteurs (A215) : l'accélérateur monte à la vitesse visée sous `force`, le frein ramène à l'arrêt
       sans inverser, l'inverseur d'une boîte de voiture, la rame sans conducteur tenue ou libre ; sans `traction`, aucun bogie
       n'est moteur ; la traction et ses refus au schéma 18 (Rust, Java)
T-516  une rame attelée (A215) : un wagon moteur tire sa remorque par un attelage rigide, en ligne droite et dans une courbe de
       rayon 40, à la même vitesse, l'écart de l'attelage sous 1 cm, aucun déraillement ; le frein les arrête ensemble
T-517  une voie fournie par un mod (A215) : validation et refus nommés, désactivation après les exceptions, identique d'un
       appel à l'autre ; en jeu, le wagonnet tient la voie fournie (GameTest)
T-518  la trajectoire suit la voie (A215) : le couloir longe la polyligne, boucle une voie fermée, se prolonge en droite après
       un bout ouvert, change de sens avec la marche du bogie
T-519  l'écouteur et l'overlay des rails (A215) : sections entrées et quittées, pose, déraillement, au serveur ; l'overlay
       publié au serveur et au client, sa géométrie et ses couleurs
T-504  flotteurs déclarés (A152) : un pont sur deux flotteurs s'enfonce de ce que sa masse déplace de leur volume,
       non du sien ; un volume déclaré l'emporte sur la boîte ; un flotteur tourné par son node porte comme sa boîte
       tournée
T-505  coque qui se redresse (A152) : le pont incliné de 20° sur deux flotteurs écartés revient à moins de 1°
T-506  traînée et amortissement déclarés (A152) : la traînée suit les axes déclarés, échangés compris ; sans traînée
       ni amortissement, l'erre ne se perd pas ; un amortissement plus fort arrête le pilonnement plus tôt
T-507  bits et refus de la coque (A152) : une description vide rend un corps à ses octants au bit près ; deux
       exécutions aux mêmes bits ; flotteurs, traînée et amortissement invalides ignorés et comptés (`SET_WATER`)
T-508  radeau d'exemple en jeu (A152, GameTest) : posé incliné dans un bassin, il revient à plat sur ses flotteurs
       et flotte à la hauteur qu'ils donnent ; sa traînée et son amortissement sont des paramètres de l'instance
T-509  hélice (A153) : hors de l'eau elle ne pousse pas, sous l'eau selon la densité, sa poussée tombe avec l'avance,
       son couple de réaction tourne le corps autour de l'axe ; refus comptés de `SET_PROPELLERS`
T-510  canot d'exemple en jeu (A153, GameTest) : monté au clic, il avance à l'eau plein gaz et s'arrête au frein ;
       posé à sec, plein gaz, il ne bouge pas
T-511  ballasts (A154) : une coque qui flotte plonge ballasts pleins et reprend sa hauteur vidée ; la masse d'un
       ballast s'ajoute et se retire au bit près ; un ballast avant met le nez en bas, un arrière le relève ;
       niveau au débit, masse selon la densité, refus nommés au schéma (Java)
T-512  moteur électrique à l'arbre (A154) : sans roue, il fait tourner l'arbre, l'hélice pousse et la réserve se
       vide ; non autorisé, rien ne tourne ; couplé à des roues absentes, refusé au schéma
T-513  sous-marin d'exemple en jeu (A154, GameTest) : il flotte, plonge ballasts pleins par les axes du pilote,
       remonte vidé ; au siège étanche, un passager sous l'eau ne perd pas d'air ; en surface, le moteur
       électrique mène l'hélice
T-1020  safran et barres de plongée dans l'eau (A246) : un safran à braquage nul ne pousse rien ; braqué, il vire la
       coque dans le sens du braquage ; sa portance à 0,4 m/s de dérive vaut la formule à 5 % près et le rapport eau/air
       celui des densités à 10 % près ; à 1,2 m/s de dérive il décroche (moins de 0,8 fois le linéaire), à 0,3 m/s non ;
       le sous-marin d'exemple porte deux barres de plongée et un gouvernail (schéma 18, pistes de braquage)
T-1021  poussée vectorielle (A247) : la poussée d'un propulseur de poupe s'incline avec la direction et fait virer le
       châssis du côté qu'elle dit, sans second corps ; le natif juge l'angle à chaque sous-pas et refuse une
       description invalide (comptée) ; au schéma 18 la lecture, l'axe tourné par le node, les refus (schéma 17, axe nul,
       entrée inconnue) et les octets de `SET_GIMBALS` ; le canot d'exemple vire par son hélice orientable
T-1022  contact coque-eau (A248) : la part immergée qui passe par 0 dit une entrée ou une sortie, jamais l'état, un NaN
       compte pour 0 (JUnit) ; en jeu (GameTest), le radeau lâché de deux blocs entre à la vitesse de la chute dans
       un fluide de 1 000 kg/m³, puis entrées et sorties alternent
T-501  surfaces à incidence (A158) : une surface symétrique ne porte rien à incidence nulle et porte avec le signe
       de l'incidence ; au-delà du décrochage la portance tombe ; l'envergure ne porte pas ; la traînée d'une
       surface décentrée fait un moment ; immergée, la densité de son fluide ; deux vols, mêmes bits ; en jeu,
       l'avion d'exemple porte dans le vent d'une zone
T-502  gouvernes (A158) : le braquage suit sa commande à sa vitesse, se borne, revient ; une gouverne braquée
       porte et fait tourner ; `SET_SURFACES` commande et règle la portance ; le bloc d'état porte le braquage ;
       en jeu, la profondeur de l'avion suit le manche
T-514  enveloppes plus légères que l'air (A159) : la poussée (ρ_air − ρ_gaz)·V·|g| opposée à la gravité ; un ballon
       à gaz se stabilise à l'altitude que la formule donne (à 10 cm près, mesuré) ; une montgolfière monte au
       brûleur et redescend sans lui, au natif et en jeu (l'exemple axion:example/balloon) ; dans un fluide, au bit
       près du corps sans enveloppe ; `SET_ENVELOPES` borne et règle le volume ; le bloc d'état porte la
       température ; deux vols, mêmes bits ; refus nommés des bornes
T-1030  hélice d'air et rotor (A185) : la poussée d'un propulseur d'air suit ρ au point de son node ; la courbe d'entrée
       est nulle à l'arrêt et pleine à vitesse ; l'effet de sol se mesure près d'un solide et s'efface au loin ; le
       cyclique incline la poussée vers l'arrière et vers la droite ; un rotor mené par l'arbre qui descend est
       entraîné par l'air (autorotation) ; `SET_ROTORS` refuse ses bornes ; deux vols, mêmes bits ; l'hélicoptère
       d'exemple se lit et se vérifie
T-1031 température et aspiration (A186) : la température monte avec la charge et redescend vers l'air, plus vite avec
       l'air qui circule ; un moteur arrêté ne chauffe pas ; la table `power` module le couple et la poussée, `crank`
       le démarreur ; un véhicule endormi se refroidit d'un coup au réveil ; la sauvegarde rend la température de
       l'enveloppe d'une montgolfière et celle du moteur par leur nom ; `SET_TEMPERATURES` refuse ses bornes ;
       la tuyère d'essai chauffe en poussant (en jeu) ; un item devant l'aspiration est avalé, vu de l'écouteur, et
       ressort derrière ; un être vivant est retenu à l'entrée sans dommage
T-1032 sillage (A187) : un véhicule dans le sillage d'un autre traîne de moins de la réduction que la distance donne ;
       rien hors du cylindre, devant l'émetteur, au-delà de la longueur ou sous 1 m/s ; une réduction nulle coupe le
       sillage, sans déclaration il est tiré de l'emprise ; le plafond garde les plus proches et les compose ;
       l'ordre des véhicules ne change pas les bits ; `body.wake` lit la réduction ; `aero.wake` se juge et part au natif
T-1033 larguer et lancer (A188) : une paire écartée ne se touche pas, et sans écart le chevauchement repousse ; le natif la
       lève quand les boîtes sont dégagées assez de ticks de suite, ou au plus `max_ticks` ; refusée si une assembly est
       inconnue ou la marge non finie, bornée, remplacée ; l'état la porte (version 14) et la rend à un monde qui rejoue ;
       elle part avec son assembly ; deux passes aux mêmes bits ; en jeu, une charge larguée garde la vitesse du porteur,
       un lancer prend `v + ω × r` au point, et sans collision écartée il reste dans son porteur sans s'éjecter
T-1180 compensation (A360) : elle avance, reste relâchée, s'arrête à sa borne, revient au neutre par `reset` ; elle s'ajoute au
       manche comme à la touche, une seule fois, dans les bornes du contrôle (`TrimAndDeviceAxisTest`)
T-1181 axe et périphérique (A362) : `direct` prend la fraction, `return` la rejoint à sa vitesse, `progressive` avance à
       sa part de vitesse et tient ses crans ; une touche tenue passe avant le périphérique (`TrimAndDeviceAxisTest`)
T-1182 prédiction : compensation et manche compris, le client rejoue la suite du serveur (`TrimAndDeviceAxisTest`)
T-1183 lecture d'un périphérique (A362) : zone morte, courbe, sens, gâchettes, axes par rang, boutons, sources
       inconnues (`DeviceMappingTest`)
T-1184 touches des commandes 9 à 16 (A361) : aucune partagée avec une touche de Minecraft ni entre elles ; la ligne du siège
       les nomme et dit la compensation (`VehicleKeysTest`, `SeatCommandsTest`)
T-1185 schéma de la compensation (A360) : `trim` et `reset` au schéma 18, refus nommés (`SeatAxesTest`)
T-1186 échantillons d'une chenille sur une arête (A363) : ce que retirer les échantillons entre galets change à la charge
       portée et à la hauteur tenue (`tracks.rs`)
T-1187 sources du rotor (A364) : collectif appliqué et inclinaisons du disque, inverse et bornes compris ; refus d'un
       cyclique qui se lirait lui-même (`ThrusterSourcesTest`, `RotorsTest`)
T-1194 engin chenillé garé, chargé sur sa rampe avant ou arrière (A365) : moins de 1 cm en 5 s au plat, sur ±1°, et frein serré
       sur ±15° (`tracks.rs`)
T-1195 franchissement gardé (A365) : marches de 0,5 à 1,1 bloc et escaliers, à vide et sous 3 t (`tracks.rs`)
T-1196 pente de 10° gravie, chargé derrière (A365) ; la même pose au bit près, rejoué (`tracks.rs`)
T-1188 compensation et manche au serveur (A360, A362), en jeu : ajoutée une seule fois, entrée reçue, muette et siège quitté
       (`SeatAxesGameTests`)
T-1035 FM-22 et les proxies (A290) : un joueur porté qui marche à contre-sens de son support, au pas de celui-ci, ne fait
       ni amortir ni endormir le corps qui le porte ; un corps simulé qui s'agite sur place l'est toujours
T-1036 rotation du fil (A291) : l'identité se rend sans erreur ; à 40 blocs de l'origine d'une longue assembly, pente et
       dévers compris, la pose reçue est celle du serveur à 1 cm près
T-1037 voyageur debout (ADR-218) : dans une voiture menée à 6 m/s, un aiguillage puis une courbe de 10 blocs de rayon puis
       un frein, il garde son support à chaque tick et dérive de moins de 5 cm
T-1038 portes au clic (ADR-218) : le bouton visé ouvre puis ferme la porte ; du dehors, la paroi arrête le rayon ; un clic
       sur la paroi ne fait rien
T-1039 voies au monde prédit (A292) : la voie d'un modèle est posée une fois par génération du corps, ses commandes
       repartent quand elles changent, une voie que le natif refuse est nommée une fois
T-1040 voie d'un corps mené (A292) : un wagon roule sur la voie d'un proxy cinématique comme sur celle d'un module fixe, et
       avance avec un porteur qui avance
T-1041 voie vrillée (ADR-218) : un tour de dévers en 24 blocs, à 5, 10 et 20 m/s, l'essieu qui tient le roulis reste au
       dévers de la voie à 0,5° près
T-1042 courbe d'un rail de Minecraft (ADR-218) : rayon 0,5, empattements 0,4, 0,76 et 1,2, à 2, 4 et 8 m/s, aucun bogie ne
       déraille, essieux à moins de 0,1 bloc de la voie
T-1043 voie d'un mod en jeu (ADR-218 D2) : un wagonnet y descend une rampe, passe une courbe et arrive au bout
T-1044 essieu qui ne porte pas encore (A293) : un wagon `gravity` posé dans une pente de 20 % ne déraille pas sur le
       bruit du solveur, descend la rampe, passe la courbe et arrive au bout de la voie
T-1045 boutons du siège (R-794) : `seats[].buttons` lu, liste vide gardée ; node inconnu, en double ou qui ne porte rien
       refusés par leur chemin
T-1046 boutons du siège en jeu (R-794) : assis au banc, le voyageur vise et actionne les deux boutons de sa liste et reste
       assis ; la paroi n'en est pas un ; à la liste vide, rien n'est visé et le clic forgé est refusé
T-1047 clic en roulant (A296) : à 6 m/s, joué entre deux ticks comme un paquet, le clic d'un passager tombe sur le bouton
       qu'il regardait à l'arrêt ; dans la courbe, un retard faux de deux ticks l'atteint encore, de cinq n'atteint rien
T-1160 pose sur une pente (A298) : un wagon `gravity` posé à plat sur une pente de 5, 20 et 50 % est mis à l'assiette de la
       voie par `PLACE_ON_RAIL`, essieux à moins de 0,01 bloc du rail dès le premier tick, aucun déraillement
T-1161 heurtoir d'un wagon court (A298) : empattement 1,2, centre de masse à 0,25, 0,35 et 0,6 bloc du rail, arrivé à 1, 2,
       4, 6 et 8 m/s, il s'arrête à 0,6 bloc du bout, aucun essieu soulevé de plus de 5 mm, aucun déraillement, avec la
       même décélération de 20 m/s²
T-1162 inverseur de la traction (A299) : le rapport dit la marche arrière ; `SET_RAIL_REVERSE` la rend à une rame neuve,
       dont l'accélérateur ne pousse pas et dont le frein recule à 3 m/s ; refusé sans bogie moteur
T-1163 pose sur une pente en jeu (A298) : un wagonnet déraillé puis reposé par `Assembly.rail().place()` au milieu d'une
       montée de 45° est sur sa voie, son dessus penché de 45°
T-1164 inverseur sauvegardé en jeu (A299) : la locomotive qui recule, arrêtée puis sauvegardée et relue, a gardé l'inverseur ;
       trois ticks d'accélérateur ne la font pas avancer
T-1225 la loi d'escamotage (A382, R-1077, `ax-vehicle::retract`) : centre au bit près à 0, charnière et glissement, course à vitesse
       constante arrêtée à sa cible, `hold` et `fold`, bornes ; au monde : contact, braquage, sommeil, bloc d'état 16, et une roue
       sortie qui ne change pas un bit de la course (`cap100_*`, `crates/ax-physics/tests/vehicles.rs`)
T-1226 l'escamotage d'une definition (A382) : lecture, repère du corps, refus nommés, commande bornée, octets de
       `SET_WHEEL_RETRACTS` et `SET_RETRACTIONS` contre le natif, source `wheel.<n>.retraction` (`RetractsTest`)
T-1227 la position dans le rapport d'une roue et dans le bloc d'état, et l'écart qui dément une prédiction (A382 ;
       `WheelReportTest`, `AssemblyStateViewTest`)
T-1228 la position au snapshot (A382) : deux octets par roue, aucun quand toutes sont sorties, forme unique (`SnapshotCodecTest`)
T-1229 en jeu (A382) : au sol le train attend, en chute il se range et le véhicule se pose sur son ventre, puis il ressort et le
       soulève (`VehiculesGameTests`)
T-1230 sauvegardé rangé, relu rangé dès le premier état publié (A382 ; `VehiculesGameTests`, `AssemblyTagsTest`)
T-1231 à deux processus (A382) : `prediction.py --train`, quatre roues repliées à l'accélérateur, T-415, T-416 et le verdict TRAIN
T-1232 en jeu (A382, ADR-173 D1) : une source lit l'entrée du pas d'avant, véhicule endormi ou éveillé : la même commande au même
       tick (`VehiculesGameTests`)
T-960  moteur DISABLED par dommage -> couple nul selon la definition
T-961  passage de roue enfoncé -> décalage d'ancrage borné puis JAMMED
T-962  pneu endommagé -> adhérence et rayon réduits selon la definition
T-963  déformation -> augmentation bornée de la traînée
```

## 12.10 Vues et tableau de bord

Ce que voit l'occupant d'un véhicule : ses vues et son tableau de bord (ADR-170, CAP-10, CAP-11 ; amendement A20).
Tout se passe chez le client : rien ne se réplique ni ne se sauvegarde, le serveur n'en sait rien.

- R-1111 : **les vues.** Chaque siège a des vues que la touche de perspective du joueur (F5, telle qu'il l'a assignée)
  fait défiler, dans l'ordre de la definition ; à pied, elle reste celle de Minecraft, et en descendant la perspective
  d'avant la montée revient. La vue choisie se garde, chez le client, par definition et par siège, le temps de la
  session. Trois sortes : `cockpit` (l'œil de l'occupant, ou le node du siège décalé de `eye`), `follow` (derrière le
  véhicule, dans le sens de sa vitesse quand il roule et de son cap à l'arrêt ou en marche arrière, lissée sur
  `smoothing_ms`, orbitée à la souris et recentrée après `recenter_ms` sans mouvement, rapprochée par un bloc entre le
  véhicule et elle) et `fixed` (un node du modèle, qui regarde le long de son −Z, son haut sur +Y). Sans `cameras`,
  chaque siège a `cockpit` et une poursuite de recul 3 + 1,6 × la plus grande dimension horizontale de l'emprise,
  hauteur 1 + 0,45 × la même.
- R-1112 : **la déclaration** (schéma de definition 5, 23.4) : `cameras` remplace les vues par défaut ; 16 vues au plus,
  noms uniques ; `distance` 0,5 à 64 m, `height` -8 à 32 m, `fov` 30 à 110°, `smoothing_ms` et `recenter_ms` 0 à 5 000,
  `look.yaw` et `look.pitch` 0 à 180°, `eye` dans ±4 m. Un champ d'une autre sorte (`eye` hors `cockpit`, `node` hors
  `fixed`, recul ou lissage hors `follow`) est refusé et nommé, jamais ignoré ; une vue `fixed` nomme un node du modèle.
  Sans `look`, le regard est libre au cockpit et figé sur une vue fixe.
- R-1113 : **sans Mixin** (R-1910, R-1920) : la position de la caméra se pose dans `ViewportEvent.ComputeCameraAngles` par
  `Camera.setPosition(double, double, double)` (SRG `m_90584_`), appelée par réflexion, le champ de vision dans
  `ComputeFov`, à la pose dessinée de l'image ; seulement pour la vue du joueur lui-même. Si la méthode manque, `follow`
  et `fixed` se replient sur la troisième personne de Minecraft orientée par AXION, et le journal le dit une fois. Un
  autre mod qui pose la caméra après AXION l'emporte : les vues s'effacent pour la session, et le journal le dit une fois
  (R-1912).
- R-1118 : **l'assiette d'une vue** (ADR-209 D1, D2, amendement A118, CAP-80, schéma 15). Chaque vue déclare `attitude` :
  `level` (défaut : l'horizon reste tenu) ou `attached` (la vue suit le roulis et le tangage) ; refusée et nommée avant le
  schéma 15, et toute autre valeur l'est. `camera.level_horizon` (client, A.3) tient l'horizon sur toutes les vues. En vue
  solidaire, **le lacet et le tangage du joueur tournent avec son siège**, avant la visée, qui reste au centre de l'écran ;
  la caméra n'ajoute que le roulis (`ComputeCameraAngles.setRoll`). Le regard se tient dans le repère du siège et ne dérive
  pas ; la souris y agit, avant comme après la verticale, sans saut de lacet ; une souris reprise par un axe (R-1117) ne le
  tourne pas. Une vue `fixed` suit la tête et le roulis de son node ; une poursuite se tient dans le repère du véhicule.
  **L'orientation de la caméra** (amendement A275) : `GameRenderer` ne donne à `Camera` que le lacet et le tangage de la vue
  (`setAnglesInternal`, qui ne refait pas son orientation) et ne pose le roulis que sur la matrice de vue ;
  `Camera.rotation()`, sur laquelle se tournent les étiquettes de nom et les particules, et dont les vecteurs servent
  l'écoute des sons, restait donc celle du regard du joueur, sans roulis. Au premier temps de rendu de l'image
  (`RenderLevelStageEvent.AFTER_SKY`), l'orientation de la caméra du joueur local, dans un véhicule à vues, est refaite du
  lacet, du tangage et du roulis de la vue, ses trois axes recalculés : le haut, la gauche et l'avant de l'écran sont ceux
  des étiquettes, des particules et de l'écoute, sur toute vue (cockpit, poursuite, fixe). Le lacet d'un véhicule que lit la vue à l'horizon tenu se lit, avant
  vertical, sur son haut comme celui d'un siège. Sans Mixin, sans réplication ni effet au serveur. Tests : T-455
  (`AttachedLookTest`), T-456 (`ViewRigTest`), T-457 (`CamerasTest`, `VehicleViewsTest`), T-1102 (`RolledCameraTest` : refaite
  d'une orientation périmée, l'orientation de la caméra est celle de la matrice de vue, pour 140 poses de lacet, tangage et roulis jusqu'à
  la verticale et sur le dos), T-1103 (`OccupantRenderTest` : le lacet du véhicule à la verticale).
- R-1119 : **le dessin d'un occupant penche avec son siège** (ADR-209 D3, amendement A133, CAP-80), quelle que soit la
  vue de son joueur. Avant que Minecraft n'y pose le lacet du corps, `RenderLivingEvent.Pre` (`LOWEST`, sans les dessins
  annulés) pose autour du point du siège `R · Ry(lacet du corps − 180°)` : le corps assis se tient dans le repère du
  siège, son lacet compris, quel que soit celui que Minecraft lui donne (amendement A149 ; debout, `R · Ry(lacet du
  corps − azimut − 180°)`, le corps se tient à l'azimut répliqué de l'occupant dans son siège, R-1668 ; azimut inconnu, `R ·
  Ry(lacet du siège − 180°)`), roulis et tangage compris, au-delà
  de la verticale ; l'identité sur un siège droit, le corps à son lacet. Le lacet d'un siège se lit sur son
  haut quand son avant est vertical, et le joueur local tourne avec lui. Le nom affiché reste droit au-dessus de la tête
  penchée (`RenderNameTagEvent`) ; `Post` rend la matrice ; un écran (l'inventaire) ne penche rien. La boîte de
  collision reste droite. **La tête regarde le long du regard du joueur** (amendement A275) : son lacet et son tangage
  sont ceux du regard exprimés dans le repère du corps dessiné (`R · Ry(180° − corps)`), bornés à ±85° et ±90° ; cabré,
  penché ou sur le dos, le nez de la tête suit la direction du regard, et sur un siège droit ce sont l'écart du regard au
  corps et le tangage de Minecraft. **Vu d'un autre client**, un occupant assis (`sit`, `ride`) tourne exactement comme son
  siège au passage d'un pôle de boucle, quel que soit le retard et la quantification du lacet de son corps que le réseau
  livre ; un occupant debout (`stand`) de même, son azimut dans le siège étant répliqué (R-1668, amendement A351). Sans Mixin, au client seul. Tests : T-458 (`OccupantTiltTest`, `SeatPlacementTest`,
  `OccupantRenderTest`), T-1100 (`OccupantRenderTest` : la tête le long du regard dans neuf sièges penchés, la tête
  d'un siège droit celle de Minecraft), T-1101 (`OccupantRenderTest` : l'occupant assis passe les pôles d'une boucle de 360°
  à 2° par image, vu avec un lacet reçu en retard et à 1,4° près), T-1150 (`OccupantRenderTest` : l'occupant debout, de
  même, par son azimut ; le lacet du monde seul le tourne de plus de 100° en une image).
- R-1122 : **les poses d'un occupant** (ADR-209 D4, amendement A134, CAP-101, schéma 16). `seats[].occupant.poses`
  déclare d'une à huit poses (`pose`, et `lean`, l'inclinaison du buste vers l'avant de −60° à 60°), et
  `pose_variable`, une variable entière par siège que tous reçoivent (`type: int`, `scope: seat`, `replicate: all`),
  obligatoire dès deux poses : sa valeur, arrondie et bornée, dit la pose prise ; le joueur la change par une commande
  liée (`bindings`, `cycle`), un mod par l'API. `poses` exclut `pose`. La pose prise règle le serveur (hauteur de la
  monture, debout ou assis) et le dessin de chaque client ; le buste penche le dessin vers l'avant du corps, autour du
  point du siège (assis) ou des pieds (debout). Tests : T-459 (`OccupantPosesTest`, `OccupantRenderTest`).
- R-1123 : **la posture de pilote** (ADR-209 D4, amendement A135, CAP-80, schéma 16). `pose` et `poses[].pose`
  admettent `ride` : assis, les bras vers le guidon, les jambes de part et d'autre de la selle, posés à la fin de
  `HumanoidModel.setupAnim` (cible de §26.2) sur le seul modèle de l'occupant que le rendu dessine, jamais sur le bras
  à la première personne. Un modèle qui réécrit ses bras après (zombie, squelette) les garde. L'API dit `RIDE`. Les
  jambes retirent l'inclinaison du buste : elles restent devant et sous les hanches quel que soit `lean`. Au même
  point, la tête de tout occupant dessiné prend le lacet de son regard dans le repère du siège, borné à ±85°, le chapeau
  avec elle (amendement A149), et regarde le long du regard dans le repère du corps dessiné (amendement A275, R-1119).
  Tests : T-466 (`OccupantRenderTest`, `OccupantPosesTest`) ; client filmé `runFilmAssiette`.
- R-1114 : **le tableau de bord.** Le défaut (vitesse dans l'unité du joueur, régime, rapport) s'affiche au conducteur
  seul, sauf `dashboard.seats` ; `dashboard.default: false` le retire. Les jauges déclarées (`dial`, `bar`, `text`,
  `light`, 32 au plus) lisent une source de la grammaire des sources procédurales (ANNEXE A.4) ; `dial` et `bar` exigent
  `min` < `max` ; un voyant s'allume à `min`, 0,5 sans ; le libellé est une clé de traduction. Sans `offset`, les
  éléments d'une même ancre s'empilent sans recouvrir la barre d'objets. Les valeurs sont celles que voit le client :
  prédites pour le conducteur (R-1680), interpolées pour un passager. Le joueur le masque, le met à l'échelle et choisit
  l'unité de vitesse (ANNEXE A.3, `[hud]`) ; F1 le masque avec le reste de l'interface.
- R-1115 : **les widgets** (CAP-11) : un mod enregistre un `DashboardWidget` (`ContentRegistrar.registerDashboardWidget`,
  23.3), qui dessine à chaque image sur une `DashboardCanvas` — rectangles, segments, texte, texte traduit, textures du
  mod —, sans classe cliente de Minecraft, à partir de la `VehicleView` que voit le joueur. Une definition le nomme dans
  `dashboard.widgets` (16 au plus) ; un widget qu'aucun mod n'enregistre la refuse, et son mod est exigé des clients
  (R-1640). Son coût est isolé (R-1770) : `hud.widget_budget_ns` par image, vingt fautes consécutives — dépassements ou
  exceptions — le désactivent pour la session (`E-1011`).

**Tests.** `CamerasTest`, `ViewRigTest`, `DashboardTest`, `DashboardWidgetsTest`, `DefinitionBuilderTest` (schéma 5) ;
GameTest `tachometerDrawsTheEngine` de l'addon témoin ; en jeu, le film des vues (`runFilmVues`).

---
# PARTIE 13 : IMPACTS, ÉNERGIE ET MODÈLE DE DOMMAGE

## 13.1 Principe

Le dommage n'est **jamais** une variable abstraite décrémentée. Il est le produit d'un événement physique réel, converti en énergie, localisé, puis distribué entre quatre effets : **déformation**, **dommage structurel**, **usure de surface** et **état fonctionnel**.

```text
contact physique -> ImpactDesc (C-41) -> distribution (C-35) -> 4 effets
```

Aucun de ces effets ne connaît le type d'objet concerné (P-01).

## 13.2 Sources d'impact

| Source | Origine | Conversion |
|---|---|---|
| `CONTACT` | manifold de contact de C-31 | directe (C-41) |
| `FALL` | contact au sol avec vitesse verticale dominante | `CONTACT` avec drapeau `BLUNT` |
| `CRUSH` | contact persistant à forte impulsion normale sur plusieurs ticks | `CONTINUOUS` |
| `EXPLOSION` | `ExplosionEvent.Detonate` vanilla ou API | rayon → N impacts échantillonnés sur l'enveloppe exposée |
| `PROJECTILE` | dégât de projectile vanilla ou API | impact ponctuel `SHARP` à l'endroit du raycast |
| `FIRE` | dégât de feu ou de lave vanilla | impact `THERMAL`, énergie = f(durée, source) |
| `API` | `Assembly.damage(...)` ou `applyImpact(...)` | direct, validé |

**Conversion d'une explosion (normative).**

```text
1. pour chaque assembly dans le rayon :
2.   échantillonner K points sur l'enveloppe convexe de l'assembly, K = clamp(
       surface_apparente / damage.explosion_sample_area, 4, 64)
3.   pour chaque point : raycast depuis le centre de l'explosion ;
       si occulté par un autre collider de la même assembly -> énergie réduite
       du facteur déclaré d'occultation interne
4.   énergie du point = E_total * exposition * attenuation(distance) / K
5.   normale = direction centre -> point ; drapeau BLUNT
6.   émettre un ImpactDesc par point
```

- R-1120 : la conversion des sources Minecraft est **déclarative** : `data/<ns>/axion/damage_sources/*.json` associe un type de `DamageSource` vanilla à un profil (`energy_per_damage_point`, `flags`, `sample_mode`). Le moteur ne connaît aucun nom de source ; le mod fournit un fichier par défaut couvrant les sources vanilla usuelles.
- R-1121 : une source non mappée produit un impact `BLUNT` d'énergie `damage * default_energy_per_point` au centre de masse, avec avertissement une seule fois par source.

## 13.3 Distribution de l'énergie (C-35)

```text
Entrée : ImpactDesc (part, zone, région, énergie E, aire A, normale N, drapeaux)

 1. multiplicateurs :
      E_eff = E * zone.multiplier * material.damage_multiplier
              * (zone.parent_zone ? parent.multiplier : 1)
 2. contrainte apparente :
      sigma = E_eff / (A * thickness)          [Pa]
 3. répartition (fractions déclarées par le matériau, somme = 1) :
      f_deform    = part de l'énergie allant à la déformation
      f_structure = part allant au dommage structurel
      f_surface   = part allant à l'usure
      f_lost      = part dissipée (son, chaleur, mouvement)
    Les trois premières fractions sont dérivées du matériau :
      f_deform    = plasticity_weight  = clamp(sigma / yield_strength, 0, 1) * ductility
      f_structure = clamp(sigma / fracture_strength, 0, 1)
      f_surface   = (1 - hardness) * shear_ratio
      puis normalisation, avec f_lost = 1 - somme, plancher à 0
 4. effets :
      C-42 reçoit (E_eff * f_deform, point, normale, aire, sigma)
      C-43 reçoit (E_eff * f_structure, part, liaisons attachées)
      C-47 reçoit (E_eff * f_surface, point, normale, drapeaux)
 5. santé fonctionnelle de la part :
      health -= E_eff / part.max_health_energy      (borné à 0)
      max_health_energy est dérivé de part.max_health et du matériau
 6. propagation vers la part parente : E_eff * part.propagation, en tant
    qu'impact secondaire de source CONTINUOUS, sans effet de surface
 7. étapes : INTACT -> SCRATCHED -> DAMAGED -> HEAVY -> DESTROYED,
    seuils déclarés par la definition, hystérésis pour éviter les oscillations
```

- R-1130 : un matériau `BRITTLE` force `f_deform = 0` et transfère cette part à `f_structure` : le verre ne se cabosse pas, il casse.
- R-1140 : un matériau `NON_DEFORMABLE` force `f_deform = 0` sans transfert : la pierre absorbe sans se marquer.
- R-1150 : la profondeur de la chaîne de propagation est plafonnée (`damage.max_propagation_depth`, défaut 4) pour empêcher toute récursion pathologique.
- R-1160 : un impact ne peut jamais produire plus d'énergie qu'il n'en apporte (conservation vérifiée par test T-837).

## 13.3bis Modèle d'indentation plastique (référence normative)

Le moteur doit dériver d'une énergie d'impact une **aire de contact** et une
**profondeur** dimensionnellement correctes, calculables en temps réel et
compatibles avec le noyau déterministe. Le modèle retenu est une **indentation
plastique à pression constante**, dans l'esprit de la relation de Meyer/Tabor.

**Hypothèses explicitement assumées.**

```text
H-I1  l'enfoncement est dominé par l'écoulement plastique et non par le contact
      hertzien élastique : le travail est absorbé à pression sensiblement
      constante H_eff sous l'indenteur
H-I2  l'indenteur est assimilé à une sphère de rayon effectif R_eff
H-I3  l'empreinte est une calotte sphérique peu profonde (d << R_eff)
H-I4  aucune dépendance à la vitesse de déformation n'est modélisée
```

**Formulation et vérification dimensionnelle.**

```text
V_ind = E / H_eff                        [J] / [Pa]            = m³
d_ind = sqrt( V_ind / (pi * R_eff) )     sqrt( m³ / m )        = m
A     = 2 * pi * R_eff * d_ind
      = 2 * sqrt( pi * R_eff * V_ind )   sqrt( m * m³ )        = m²
```

La seconde écriture de `A` est celle réellement utilisée : elle évite de
propager `d_ind` et n'emploie que `+ - * / sqrt`, donc elle reste utilisable par
le noyau déterministe (R-510). L'ancienne formulation en puissance `2/3` est
supprimée : elle était dimensionnellement fausse et exigeait `powf`, interdit
dans un chemin déterministe.

**Domaine de validité et bornes.**

```text
E = 0                -> V_ind = 0, d_ind = 0, A = A_min       (aucun dommage)
E petit              -> A et d_ind croissent en sqrt(E)       (monotone)
d_ind > R_eff / 2    -> H-I3 violée : d_ind plafonné à R_eff/2 et A à pi*R_eff²,
                        incrément de axion.impact.deep_clamped
A_min = thickness²                    plancher, empêche une aire nulle
A_max = aire projetée de l'AABB de la part sur le plan de contact
R_min = thickness / 2 , R_max = plus petite demi-dimension de l'OBB de la région
H_eff borné à [1e5, 1e11] Pa
```

- R-1155 : ce modèle est une **approximation temps réel documentée**, ni une
  résolution du contact de Hertz, ni une simulation FEM. Hypothèses, formulation
  et limites sont reprises dans `DAMAGE.md`.
- R-1156 : `sharp_factor` et `blunt_factor` sont déclarés (matériau ou profil de
  source de dégât), sans dimension, bornés à `[1, 64]` et `[1, 16]`. Un impact
  `SHARP` réduit `R_eff`, donc réduit `A` et augmente `d_ind` à énergie égale :
  comportement attendu d'une pointe.
- R-1157 : toutes les grandeurs produites sont finies et bornées avant écriture
  dans l'`ImpactDesc` ; une valeur non finie rejette l'impact (`E-8020`).
- R-1158 : la stabilité numérique est assurée par les bornes ci-dessus et par le
  plancher `A_min` : aucune division par une quantité pouvant tendre vers zéro
  n'apparaît dans le chemin.

## 13.4 Effets fonctionnels

Les conséquences de gameplay sont **entièrement déclaratives** :

```json
"on_part_stage": {
  "engine":     { "DAMAGED":  { "set_variable": { "engine_power": 0.6 } },
                  "DESTROYED":{ "set_variable": { "engine_power": 0.0 },
                                "emit_event": "engine_dead" } },
  "door_l":     { "HEAVY":    { "jam_joint": "door_l_hinge" } },
  "headlight_l":{ "DESTROYED":{ "hide_node": "headlight_l_beam" } },
  "glass_ws":   { "DESTROYED":{ "swap_mesh": "windshield_broken",
                                "spawn_debris": "axion:debris/glass" } }
}
```

- R-1170 : la liste des actions est **fermée** : `set_variable`, `emit_event`, `hide_node`, `show_node`, `swap_mesh`, `jam_joint`, `break_joint`, `detach_part`, `disable_seat`, `spawn_debris`, `play_animation`, `set_material_param`. Toute action supplémentaire passe par l'API Java (ADR-009).
- R-1171 : les variables définies alimentent les sources procédurales et les contrôleurs déclaratifs (par exemple `engine_power` multiplie le couple). Le moteur n'attribue **aucune** sémantique à ces noms. Ces contrôleurs déclaratifs sont les modificateurs déclarés de R-1087 : un modificateur n'est pas une action, et R-1170 reste fermée (ADR-167 D4, amendement A15).

## 13.5 Dommage continu

- R-1180 : un contact persistant à forte charge (écrasement, véhicule sur le toit, poids d'un autre objet) produit des impacts `CONTINUOUS` d'origine `CRUSH` jusqu'à un **équilibre**, puis plus rien (ADR-235 D4, CAP-126, amendement A398 ; l'ancienne formule, `impulse_normale * v_relative * dt`, n'était pas une énergie et valait zéro sous une presse). La force tenue `F`, la plus faible des trois derniers ticks, s'enfonce jusqu'à la profondeur où l'aire portante la tient : `d_eq = max(0, F / H_eff - A_0) / (2 * pi * R_eff)`, bornée à `R_eff / 2`, `A_0` étant l'aire de l'empreinte. Seul l'écart entre `d_eq` et le creux déjà là est émis, à `damage.crush_speed` (défaut 0,5 m/s) au plus, avec l'énergie qui creuse cet écart, `E = H_eff * pi * R_eff * d²` ; il est agrégé par cellule.
- R-1181 : le feu produit un impact `THERMAL` par tick tant que la source est active, alimentant l'usure `burn` et, au-delà du seuil du matériau `FLAMMABLE`, le dommage structurel.

## 13.6 Budgets et dégradation

| Élément | Budget | Comportement en surcharge |
|---|---|---|
| Impacts par tick | `damage.max_impacts_per_tick` (512) | agrégation par cellule, jamais perte silencieuse |
| Temps de la chaîne de dommage | `budgets.damage_ns_per_tick` (1 ms) | report des impacts de plus faible énergie au tick suivant, file bornée |
| Profondeur de propagation | 4 | tronquée |
| Assemblies traitées par tick | `damage.max_assemblies_per_tick` (64) | rotation équitable, priorité aux assemblies visibles par un joueur |

- R-1190 : le report d'impacts est **borné** (`damage.pending_queue_max`, défaut 4096) ; au-delà, agrégation forcée. Le compteur de report est une métrique.

## 13.7 Tests

```text
T-830..T-835  (C-41, voir 5.33)
T-836  conversion d'une explosion vanilla en impacts échantillonnés
T-837  conservation de l'énergie : somme des effets <= énergie de l'impact
T-838  matériau BRITTLE : aucune déformation, rupture au seuil
T-839  matériau NON_DEFORMABLE : ni déformation ni transfert
T-843  propagation vers la part parente, profondeur plafonnée
T-844  étapes avec hystérésis, pas d'oscillation
T-845  actions déclaratives appliquées (chaque action de la liste fermée)
T-846  dommage continu par écrasement
T-847  dommage thermique depuis un feu vanilla
T-848  budget dépassé -> report borné, aucune perte silencieuse
T-849  source de dégât non mappée -> impact par défaut, avertissement unique

TESTS DU MODÈLE D'INDENTATION (13.3bis)
T-830b DIMENSIONS : chaque grandeur du modèle est recalculée avec des unités
       symboliques ; V_ind en m³, d_ind en m, A en m², sigma en Pa. Toute
       expression produisant une unité inattendue fait échouer le test.
T-830c PÉNÉTRATION NULLE : E = 0 -> V_ind = 0, d_ind = 0, A = A_min, aucun
       dommage, aucune allocation de champ
T-830d PÉNÉTRATION FAIBLE : E juste au-dessus de damage.min_impact_energy ->
       d_ind > 0, d_ind << R_eff, A comprise entre A_min et A_max
T-830e PÉNÉTRATION CROISSANTE : sur 20 énergies croissantes, d_ind et A sont
       strictement croissantes et suivent sqrt(E) à 1 % près
T-830f BORNES : E extrême -> d_ind plafonné à R_eff/2, A plafonnée à pi*R_eff²,
       compteur deep_clamped incrémenté ; E négative ou non finie -> rejet E-8020
T-830g STABILITÉ NUMÉRIQUE : R_eff -> R_min, thickness -> 0+, H_eff -> bornes,
       10 000 tirages aléatoires : aucun NaN, aucun Inf, aucune division par zéro
T-830h SHARP/BLUNT : à énergie égale, SHARP donne A plus petite et d_ind plus
       grande que BLUNT, dans les bornes déclarées
T-840b UNITÉS DES MATÉRIAUX : chaque champ de PhysicsMaterial est validé contre
       l'unité déclarée en 11.5 ; une valeur hors plage physique est refusée
```

---

# PARTIE 14 : DÉFORMATION CONTINUE DE GÉOMÉTRIE

> Cette partie spécifie le système central de la révision 2. Il est **générique** : il s'applique à toute géométrie portant une région de déformation, quelle que soit la nature de l'objet (carrosserie, panneau, porte, structure, machine, bloc complexe, créature, objet souple). Aucune règle n'y dépend d'un type de contenu.

## 14.1 Évaluation des approches

| Approche | Coût CPU | Coût GPU | Coût mémoire | Coût réseau | Qualité | Verdict |
|---|---|---|---|---|---|---|
| Variantes de mesh (intact/abîmé/détruit) | nul | nul | faible | 2 bits | discrète, non progressive | **conservé comme fallback Q-0** |
| **Champ de déformation par lattice (FFD trilinéaire)** | faible (N nœuds ≪ N sommets) | nul en CPU, quelques lectures en vertex shader | 1,5 à 12 KiB par région | événements seulement | continue, lisse, progressive | **retenu, cœur du système** |
| Résidu épars par sommet | modéré, borné | une lecture supplémentaire | 8 octets par sommet touché | jamais transmis | détails fins, arêtes vives | **retenu aux niveaux Q-3/Q-4** |
| Déformation par bones dédiés | faible | nulle (déjà skinné) | négligeable | poses | limitée aux articulations | **retenu comme complément déclaratif** |
| Morph targets | faible | mémoire GPU importante | élevé (une copie par cible) | poids | prédéfinie par l'auteur | **retenu comme complément déclaratif Q-2+** |
| Simulation masse-ressort sur le lattice | modéré | nulle | +2 tableaux | événements | plis, oscillations, propagation | **retenu au niveau Q-4** |
| FEM volumétrique complet | très élevé | — | très élevé | — | physiquement exact | **hors périmètre** (exigence 6) |
| Déformation par sommet non structurée | élevé (upload par frame) | élevé | très élevé | prohibitif | excellente | **rejeté** |
| Fracture Voronoï dynamique | très élevé | élevé | élevé | prohibitif | excellente | **hors périmètre**, remplacée par la découpe en parts précompilée |

**Décision (ADR-011).** Le système retenu est un **champ de déformation par lattice (FFD trilinéaire) avec composantes élastique et plastique**, complété par : un **résidu épars par sommet** aux niveaux élevés, une **simulation masse-ressort sur les nœuds du lattice** au niveau maximal, et des **compléments déclaratifs** (bones de déformation, morph targets) que l'auteur peut ajouter. Les variantes de mesh restent le fallback du niveau `Q-0`.

Ce choix satisfait simultanément : progressivité, généricité, coût indépendant de la densité du maillage, stockage compact, réplication par événements, et compatibilité avec le skinning et les LOD.

## 14.2 Modèle mathématique

Une région définit une boîte orientée (OBB) et un lattice régulier de `res.x × res.y × res.z` nœuds.

```text
Coordonnées normalisées d'un point p en espace de part :
    u = OBB⁻¹(p) ∈ [0,1]³

Déplacement au point p (interpolation trilinéaire des 8 nœuds de la cellule) :
    D(p) = Σ_{i∈cellule} w_i(u) · d_i          avec Σ w_i = 1

Position déformée d'un sommet v :
    v' = v + def_w(v) · D(v)

Gradient de déformation (pour les normales) :
    F(p) = I + ∂D/∂p = I + def_w · Σ_i (∇w_i(u) · OBB⁻¹) ⊗ d_i

Normale déformée :
    n' = normalize( cof(F) · n )    où cof(F) = det(F) · F⁻ᵀ
Tangente déformée :
    t' = normalize( F · t )
```

- R-1200 : `cof(F)` est calculé **analytiquement** dans le vertex shader et dans le solveur CPU. Aucune recalcul de normales par parcours de triangles n'est nécessaire — c'est ce qui rend la déformation compatible avec des meshes très denses sans coût CPU (exigence 8).
- R-1201 : lorsque `det(F) <= 0` (inversion locale), la normale est conservée et un compteur `axion.deform.inverted_cells` est incrémenté. Le champ est alors localement clampé au tick suivant.
- R-1202 : un node portant `NO_DEFORM_NORMALS` conserve ses normales d'origine (utile pour les surfaces où la modification des normales produirait des artefacts, par exemple une texture plate).

## 14.3 Composantes du champ

```text
d_i = d_plastique_i + d_élastique_i

d_plastique  i8[3], pas de quantification quant_step = max_disp / 127
             AUTORITATIF, persisté, répliqué par reconstruction
d_élastique  f16[3], transitoire, jamais persisté ni répliqué
             (le client le recalcule identiquement à partir des mêmes impacts,
              et sa divergence éventuelle est visuellement sans conséquence)
v_i          f16[3], vitesse de nœud, niveau Q-4 uniquement
```

- R-1210 : le champ plastique est la **seule** donnée autoritative. Sa quantification `i8` garantit que la reconstruction client est exacte (INV-14) et que le stockage est compact (3 octets par nœud).
- R-1211 : `max_disp` est déclaré par région et plafonné par la validation à la moitié de la plus petite dimension de l'OBB, ce qui borne l'amplitude et évite les auto-intersections grossières (INV-18). **Pour une coque (`SHELL`), la plus petite dimension qui compte est celle du panneau — la deuxième de l'OBB —, non son épaisseur : une tôle peut plier plus que son épaisseur** (ADR-234 D7, amendement A397 ; le validateur vérifiait jusque-là le quart de la plus petite dimension, quelle que soit la région).

## 14.4 Application d'un impact (noyau déterministe)

```text
ENTRÉE : point P (espace de part), normale N, énergie E_def, aire A,
         contrainte sigma, rayon R_eff, tangente T, shear_ratio, drapeaux,
         tous relus de l'impact arrondi (R-292) ; matériau M, région R

 1. profondeur nominale (même modèle d'indentation qu'en 13.3bis, appliqué à
    la seule fraction d'énergie destinée à la déformation) :
      V_def [m³] = E_def / M.hardness_pressure
      depth [m]  = sqrt( V_def / (PI * R_eff) ) / M.deformation_resistance
      depth       = clamp(depth, 0, R.max_disp)
    R_eff est celui porté par l'ImpactDesc ; la cohérence A ≈ 2·PI·R_eff·depth
    entre C-41 et C-42 est vérifiée par T-810b.
 2. rayon d'influence :
      radius = sqrt(A / pi) * M.spread_factor
               + R.thickness * M.thickness_spread
      radius = clamp(radius, R.cell_size, R.max_radius)
      (spread_factor et thickness_spread sont des constantes du matériau,
       déclarées, jamais codées en dur)
 3. direction : dir = -N (enfoncement), plus une composante tangentielle
      dir = normalize( -N * (1 - shear_ratio) + T * shear_ratio )
      où T est la direction tangentielle de l'impact et
      shear_ratio = E_shear / (E_normal + E_shear)
 4. pour chaque nœud i du lattice dans radius autour de P :
      r  = |x_i - P| / radius
      w  = det::falloff(r)                       // (1-r²)², nul au-delà de r=1
      si le nœud est ancré : continuer
      delta = dir * depth * w
      // séparation élastique / plastique
      sigma_local = sigma * w
      si sigma_local <= M.yield_strength :
          d_élastique_i += delta
      sinon :
          excess   = (sigma_local - M.yield_strength) / sigma_local
          d_plast  = delta * excess * M.plasticity
          d_élast  = delta - d_plast
          d_plastique_i = det::quantize_i8(
              clamp(d_plastique_i * step + d_plast, -max_disp, +max_disp), step)
          d_élastique_i += d_élast
 5. contrainte de non-inversion : après application, chaque cellule dont le
    jacobien devient négatif voit ses nœuds ramenés par bissection (au plus
    4 itérations) jusqu'à jacobien positif
 6. accumulation : R.energy += E_def ; R.max_strain = max(...) ; R.last_seq = seq
 7. déchirure (si R.flags & ALLOW_TEAR et sigma_local > M.fracture_strength) :
    marquer la cellule TORN -> voir 14.10
 8. marquer les tranches modifiées dans dirty_slabs ; version += 1
```

- R-1220 : toutes les opérations de ce noyau utilisent exclusivement `+ - * / sqrt` et les fonctions de `det` (C-16). Aucune fonction transcendante. Ordre d'itération des nœuds fixé par index croissant.
- R-1221 : le retour élastique est intégré chaque tick : `d_élastique_i *= (1 - M.damping·dt)`, avec seuil d'annulation. Au niveau `Q-4`, un ressort amorti est intégré à la place, produisant une oscillation de tôle.
- R-1222 : l'accumulation est **naturellement correcte** : deux impacts successifs au même endroit s'additionnent dans le champ plastique, en saturant à `max_disp` (T-812).

## 14.5 Niveaux de qualité de déformation

| Niveau | Champ plastique | Champ élastique | Résidu par sommet | Solveur masse-ressort | Normales | Refit de collider | Usage |
|---|---|---|---|---|---|---|---|
| `Q-0 OFF` | non | non | non | non | — | variantes de collider | fallback : variantes de mesh uniquement |
| `Q-1 LOW` | oui, lattice ≤ 6³ | non | non | non | gradient analytique | au franchissement d'étape | machines modestes |
| `Q-2 MEDIUM` | oui, lattice ≤ 10³ | oui | non | non | gradient analytique | seuil de déplacement | défaut |
| `Q-3 HIGH` | oui, lattice ≤ 14³ | oui | oui, borné | non | gradient + résidu | seuil de déplacement | recommandé |
| `Q-4 ULTRA` | oui, lattice ≤ 16³ | oui | oui | oui (plis, oscillations, propagation entre nœuds) | gradient + résidu | seuil réduit | machines puissantes |

- R-1230 : le niveau s'applique **par assembly**, choisi par le gouverneur de qualité à partir du niveau global, de la distance à la caméra et du budget restant.
- R-1231 : la **baisse de niveau ne perd jamais le champ plastique** : elle réduit la résolution effective par sous-échantillonnage (moyenne des nœuds), ce qui conserve l'aspect général du dommage. La remontée de niveau ré-interpole. Le champ persisté est toujours celui de la résolution compilée, jamais celui du niveau courant (INV-18).
- R-1232 : le niveau `Q-0` reste **visuellement cohérent** : les étapes de dommage déclenchent les variantes de mesh, et l'objet paraît endommagé sans être déformé. C'est le fallback obligatoire de tout le système (exigence 25 : « désactivation → fallback fonctionnel »).
- R-1233 : **côté serveur**, le niveau de déformation n'affecte que la finesse du refit de collider et la fréquence du retour élastique, jamais le champ plastique lui-même : la simulation autoritative produit le même champ à tous les niveaux (R-841, T-983).

## 14.6 Pipeline de rendu de la déformation (C-68)

```text
STOCKAGE GPU
  - un pool de pages de 1 KiB dans un TBO (format RGBA8_SNORM, 256 nœuds/page)
    -> le champ plastique quantifié i8 est uploadé tel quel, sans conversion
  - un second TBO pour le champ élastique (RGBA16F), alloué seulement si Q >= 2
  - un TBO de résidus (index de sommet u32 + i8[3]) si Q >= 3
  - une table de régions par instance (OBB inverse, résolution, quant_step,
    offsets de pages) dans un UBO de 64 KiB, paginé si nécessaire

UPLOAD
  - seules les pages marquées dirty sont uploadées (glBufferSubData sur la plage)
  - au plus render.max_deform_pages_per_frame pages par frame (défaut 256) ;
    les pages restantes attendent la frame suivante (le rendu montre alors
    l'état de la frame précédente pour ces zones, écart borné à 1 frame)

VERTEX SHADER
  int   r  = v_region;                         // attribut de sommet
  if (r != 255) {
      Region reg = u_regions[inst.deform_offset + r];
      vec3  u  = (reg.obb_inv * vec4(pos,1)).xyz;      // coordonnées normalisées
      vec3  D  = trilinear(reg, u);                    // 8 lectures TBO
      mat3  F  = deformationGradient(reg, u);          // 8 lectures partagées
      pos     += v_def_w * D;
      normal   = normalize(cofactor(F) * normal);
      tangent  = normalize(F * tangent);
  }
  #ifdef DEFORMED_RESIDUAL
      pos += residualLookup(gl_VertexID + inst.residual_base);
  #endif

ORDRE
  skinning -> déformation -> transform d'instance      (R-792)

CHEMIN COMPUTE (optionnel, H-05)
  si ARB_compute_shader est disponible et Q >= 3, le calcul des résidus et la
  pré-transformation des meshes très denses (> compute.threshold_vertices,
  défaut 200 000) sont effectués une fois par changement de champ dans un
  buffer persistant, au lieu d'être refaits à chaque sommet et chaque frame.
  Ce chemin est une OPTIMISATION : le rendu est identique sans lui.
```

- R-1240 : la déformation n'entraîne **aucune reconstruction de mesh** ni réallocation de VBO. La géométrie source reste partagée entre toutes les instances (R-960).
- R-1241 : les 8 lectures TBO sont partagées entre le calcul de `D` et celui de `F` (les mêmes valeurs de nœuds servent aux deux), ce qui borne le coût à 8 lectures par sommet déformé.
- R-1242 : un mesh dont aucun sommet n'a de région (`region == 255` partout) est compilé avec la variante de shader **non déformée** : il ne paie aucune lecture de champ ni aucun calcul de gradient. C'est un coût GPU **identique à celui d'un mesh non déformable**, et non un coût nul au sens absolu (14.11bis).
- R-1243 : en backend `VANILLA_CONSUMER`, la déformation est appliquée sur CPU au moment de l'émission des sommets, avec le plafond `render.vanilla_max_deformed_vertices` ; au-delà, l'instance est émise non déformée et un compteur est incrémenté.

## 14.7 LOD de déformation

```text
distance / taille apparente -> niveau de déformation effectif
  taille_px > 200          : niveau global
  200 >= taille_px > 80    : min(niveau global, Q-3)
  80  >= taille_px > 30    : min(niveau global, Q-2)
  30  >= taille_px > 10    : min(niveau global, Q-1)
  taille_px <= 10          : Q-1 (champ plastique seul, lattice sous-échantillonné)
```

- R-1250 : le champ plastique reste appliqué **à toute distance** tant que l'objet est rendu : un véhicule cabossé doit rester visiblement cabossé de loin. Seuls l'élastique, les résidus et le solveur sont supprimés à distance.
- R-1251 : hystérésis de 10 % sur les seuils, comme pour le LOD géométrique.

## 14.8 Compléments déclaratifs

En plus du champ, un auteur peut déclarer :

```json
"deformation_extras": {
  "bones": [ { "bone": "door_l_bend", "driven_by": "region:door_l",
               "axis": "z", "scale": 0.8, "max_angle": 0.35 } ],
  "morphs": [ { "target": "hood_crumple", "driven_by": "region:hood.max_strain",
                "map": [[0,0],[0.3,1.0]] } ]
}
```

- R-1260 : les **bones de déformation** sont pilotés par une statistique du champ (déplacement moyen, direction dominante, déformation maximale) et permettent des effets structurels qu'un lattice local rend mal : une porte qui se voile globalement, un châssis qui se vrille. Ils réutilisent le squelette existant : **aucun coût GPU supplémentaire par rapport à un mesh déjà skinné**, seul le calcul de la statistique de champ s'ajoute côté CPU (mesuré par B-19).
- R-1261 : les **morph targets** sont pilotés de la même façon ; ils sont chargés en mémoire GPU seulement si la definition les déclare, et sont plafonnés (`render.max_morph_targets_per_asset`, défaut 8).
- R-1262 : ces compléments sont **facultatifs** ; leur absence ne dégrade pas le système de base.

## 14.9 Déformation et collision (C-45)

> Règle fondamentale (P-14, INV-13) : la géométrie visuelle déformée et la géométrie de collision sont **deux représentations distinctes**. Il est interdit de transformer un mesh visuel déformé en trimesh dynamique.

```text
LIAISON
  chaque collider REFITTABLE conserve ses points d'enveloppe (<= 256), liés au
  même lattice que les sommets (compilé par C-28)

DÉCLENCHEMENT
  un refit est planifié lorsque, depuis le dernier refit :
      max_i |d_plastique_i - d_plastique_i_au_dernier_refit|
        > deformation.collider_refit_threshold   (défaut 0.04 m)
    OU la part change d'étape de dommage
    OU une déchirure est apparue dans la région

EXÉCUTION (budgétée)
  au plus budgets.max_collider_refits_per_tick refits par tick (défaut 8),
  ordonnés par (visible par un joueur, énergie récente, ancienneté)
  1. appliquer D(p) à chaque point d'enveloppe (même noyau, même champ)
  2. recalculer l'enveloppe convexe (QuickHull sur <= 256 points : coût borné)
  3. si le nombre de points dépasse 256 -> réduction par distance
  4. remplacer la forme du collider dans Rapier (Collider::set_shape) sans
     recréer le body ni perdre son état
  5. recalculer masse et inertie du compound si la variation de volume
     dépasse deformation.mass_update_threshold (défaut 5 %)

VARIANTES DE COLLIDER
  une definition peut déclarer des colliders alternatifs par étape de dommage
  ("collider_variants": {"HEAVY": "body_collider_crushed"}). Ils sont utilisés
  au niveau Q-0 et comme secours si le refit échoue.

ÉCART TOLÉRÉ
  la géométrie de collision peut retarder d'au plus collider_refit_threshold
  sur la géométrie visuelle. Cet écart est documenté, mesuré
  (axion.deform.collider_lag_m) et exposé par le debug renderer.
```

- R-1270 : un refit ne DOIT jamais réveiller un body endormi ni modifier sa vitesse. C'est un changement de forme, pas une impulsion.
- R-1271 : si le re-hull échoue (points dégénérés), le collider **conserve sa forme précédente** et un compteur est incrémenté. Jamais de collider invalide.
- R-1272 : le refit est interdit sur un collider `NO_REFIT` et sur tout collider de body `STATIC`.
- R-1273 : le coût d'un refit est mesuré (B-21) et son budget est distinct de celui de la déformation.

## 14.10 Déchirure

- R-1280 : la déchirure est **`EXPERIMENTAL`** en V1.0, activée par région (`ALLOW_TEAR`) et par niveau (`Q-3`+). Elle est **implémentée**, pas seulement spécifiée (R-003).
- R-1281 : mécanisme : lorsqu'une cellule dépasse `fracture_strength`, elle est marquée `TORN`. Les sommets appartenant à une cellule `TORN` reçoivent un déplacement supplémentaire séparant les deux côtés selon la normale de rupture, et le matériau bascule sur une variante « bord déchiré » (matériau déclaré). Aucune retopologie n'a lieu : la géométrie n'est pas re-maillée.
- R-1282 : au-delà de `tear.max_cells_per_region` (défaut 8 %), la région entière est considérée rompue et déclenche le mécanisme de rupture structurelle (PARTIE 15), qui lui **peut** détacher une part entière — ce qui produit une vraie séparation, avec une géométrie propre issue de la découpe en parts précompilée.
- R-1283 : fallback : si la déchirure est désactivée, le dépassement de `fracture_strength` alimente directement le dommage structurel. Le résultat reste correct, simplement moins spectaculaire.

## 14.11 Budgets, mémoire et performance

| Ressource | Budget | Comportement en surcharge |
|---|---|---|
| Temps CPU par tick | `budgets.deformation_ns_per_tick` (1,5 ms) | traitement par lot avec report borné ; baisse de niveau par C-77 |
| Mémoire de champ | `budgets.deform_mem_bytes` (128 MiB) | compactage par sous-échantillonnage, puis éviction LRU des assemblies lointaines, puis refus avec `E-8001` |
| Mémoire par assembly | `deformation.max_field_bytes_per_assembly` (256 KiB) | sous-échantillonnage automatique de la région la plus grande |
| Assemblies déformées simultanées | `budgets.max_deformed_assemblies` (256) | les assemblies excédentaires conservent leur champ mais ne reçoivent plus de nouveaux impacts déformants ; elles reçoivent toujours le dommage structurel |
| Pages uploadées par frame | `render.max_deform_pages_per_frame` (256) | report d'une frame, borné |
| Résidus par assembly | `deformation.max_residual_vertices` (4096) | les résidus les plus faibles sont fusionnés dans le champ |

**Règles de performance obligatoires :**

- R-1290 : **aucune allocation** dans la boucle chaude de déformation après échauffement. Les pages sont prises dans un pool préalloué ; les tampons de travail sont des arènes `SCRATCH` (T-816).
- R-1291 : le traitement est **vectorisé** : les nœuds d'une région sont traités par blocs de 4 ou 8 avec `Vec3A`, avec un ordre de réduction fixe (R-511).
- R-1292 : le traitement est **parallélisé par assembly** (jamais à l'intérieur d'une région, pour préserver le déterminisme d'ordre).
- R-1293 : seules les **tranches modifiées** (`dirty_slabs`) sont ré-uploadées et ré-évaluées.
- R-1294 : une assembly sans champ alloué ne consomme **ni mémoire d'arène `DEFORM`, ni temps de simulation de déformation, ni variante de shader déformée**. La portée exacte de cette garantie est donnée en 14.11bis (INV-16).
- R-1295 : le champ élastique d'une assembly endormie et sans impact récent est **libéré** après `deformation.elastic_release_s` (défaut 5 s), le plastique étant conservé.

## 14.11bis Modèle de coût : portée exacte des garanties

Le système distingue **quatre coûts indépendants**. Les garanties de « coût nul »
portent sur les trois premiers, jamais sur le quatrième.

| Coût | Assembly intacte | Assembly déformée | Garantie |
|---|---|---|---|
| **1. État et simulation CPU** | **nul** : aucun pas de déformation exécuté, aucune entrée dans la boucle de C-42 | proportionnel au nombre de nœuds des régions touchées et aux tranches marquées `dirty` | INV-16, T-808, budget `budgets.deformation_ns_per_tick` |
| **2. Mémoire** | **nul** : aucune page de l'arène `DEFORM`, aucune page GPU de champ | plastique 3 o/nœud + élastique 6 o/nœud (Q≥2) + vitesses 6 o/nœud (Q-4) + résidus | INV-16, T-808, budget `budgets.deform_mem_bytes` |
| **3. Compilation et chargement** | **non nul, payé une fois par asset** : régions, poids, ancrages, liaisons d'enveloppe sont produits à la compilation et chargés avec l'asset. Ce coût est indépendant de l'état de dommage et est plafonné par `assets.max_deform_bytes`. | identique | budget `assets.max_compile_ms`, B-09, B-10 |
| **4. Rendu GPU** | **coût de la variante non déformée**, mesuré identique à un asset non déformable (T-910) : ni lecture de champ, ni calcul de gradient | par sommet déformé : 8 lectures de nœuds partagées entre déplacement et gradient, plus le cofacteur pour la normale, plus une lecture de résidu si `Q ≥ 3` | budget de frame, B-25, gradué par 14.5 et 14.7 |

**Règles normatives.**

- R-1296 : les termes « coût nul » et « aucun coût » employés au sujet de la
  déformation désignent **exclusivement** les coûts 1 et 2 ci-dessus, pour une
  assembly intacte. Aucune formulation du document ne DOIT laisser entendre que
  le rendu d'un mesh déformé est gratuit.
- R-1297 : le coût 4 est **réel, mesuré et budgété**. Il est comptabilisé dans le
  budget de frame, mesuré par B-25 séparément pour les chemins UBO, TBO et
  compute, et gradué par le niveau de qualité et le LOD de déformation.
- R-1298 : le coût 3 est payé une fois par asset, indépendamment du nombre
  d'instances et de leur état, et il est nul si l'auteur a désactivé la
  déformation à la compilation (`deformation.enabled: false`, R-872).
- R-1299 : une assembly entièrement réparée libère son champ après
  `deformation.elastic_release_s` et **retrouve exactement** le profil de coût
  d'une assembly intacte (T-808b).

## 14.12 Réplication et persistance (résumé, détail en PARTIE 21 et 22)

- R-1300 : **aucune donnée par sommet ni par nœud n'est transmise en régime normal** (INV-15). Le serveur envoie les `ImpactDesc` compacts ; le client les rejoue avec le même noyau et obtient le même champ (INV-14).
- R-1301 : le serveur joint périodiquement une **empreinte** de champ ; en cas de divergence, il envoie un instantané compact (champ plastique quantifié, zstd) de la seule région divergente.
- R-1302 : la persistance stocke le champ plastique quantifié compressé, jamais la géométrie.

## 14.13 Tests

```text
T-808  assembly intacte : zéro octet dans l'arène DEFORM, zéro pas de simulation
       de déformation, variante de shader non déformée sélectionnée
T-808b assembly déformée puis entièrement réparée : le champ est libéré et
       l'assembly retrouve exactement le profil de coût d'une assembly intacte
T-809  bornes : aucun déplacement ne dépasse max_disp ; budget mémoire respecté
T-810  impact faible -> petite déformation locale, profondeur cohérente
T-811  impact fort  -> déformation importante, saturée à max_disp
T-812  impacts répétés -> accumulation correcte et monotone, puis saturation
T-813  sous le seuil plastique -> déformation purement élastique, retour à zéro
T-814  au-dessus du seuil -> déformation permanente conservée après retour élastique
T-815  normales : gradient analytique cohérent avec des normales recalculées
       par différences finies (erreur < 2 %)
T-816  aucune allocation dans la boucle chaude après échauffement
T-817  axion-cli deform produit le même champ que le jeu (bit à bit)
T-818  nœuds ancrés immobiles ; bord soudé non déformé
T-810b COHÉRENCE C-41 / C-42 : pour un même impact, A ≈ 2·pi·R_eff·depth à 2 %
       près ; les deux composants utilisent le même modèle d'indentation
T-810c deformation_resistance agit bien comme DIVISEUR : doubler sa valeur
       divise la profondeur par deux, à énergie et géométrie égales
T-819  cellule inversée détectée et corrigée, aucun artefact visuel persistant
T-820  vecteurs d'or du noyau déterministe sur 3 plateformes
T-821  même séquence d'impacts -> même empreinte client/serveur
T-822  résultat indépendant du nombre de workers
T-823  reconstruction client depuis les événements, sans instantané
T-824  divergence forcée -> instantané envoyé, convergence
T-825  aucune donnée par sommet ni par nœud en régime normal (audit de paquets)
T-826  client falsifié ne produit aucune déformation autoritative
T-827  client n'exécute pas la chaîne de dommage des assemblies distantes
T-828  sauvegarde/rechargement : champ identique bit à bit
T-851  Q-0 : fallback par variantes de mesh, cohérent et testé
T-852  baisse puis remontée de niveau : le champ plastique est conservé
T-853  LOD de déformation : cabossage visible à toute distance de rendu
T-854  1000 objets déformables : budget respecté ou dégradation propre
T-855  aucun collider dynamique n'est un trimesh après déformation
T-856  collision cohérente avec la géométrie déformée, écart <= seuil déclaré
T-857  refit budgété : au plus N par tick, priorité respectée
T-858  refit n'éveille pas un body endormi et ne modifie pas sa vitesse
T-859  déchirure : cellules TORN, bascule de matériau, seuil de rupture régionale
```

## 14.14 Acceptance de la PARTIE 14

```text
Sur le scénario de référence « collision frontale d'un véhicule à 12 m/s contre
un mur de blocs » :
  - l'avant du véhicule s'enfonce visiblement et progressivement ;
  - la profondeur d'enfoncement croît avec la vitesse d'impact sur une série
    de 5 vitesses, de façon monotone et reproductible ;
  - un second impact au même endroit accroît l'enfoncement jusqu'à saturation ;
  - la déformation est permanente après arrêt du véhicule ;
  - les pièces adjacentes sont affectées selon la propagation déclarée ;
  - le capot atteint son seuil structurel et se détache, devenant un débris
    physique autonome ;
  - le compartiment moteur devient visible ;
  - la collision du véhicule reflète l'avant enfoncé, à l'écart déclaré près ;
  - un second client connecté voit exactement la même déformation ;
  - après sauvegarde, arrêt et rechargement du serveur, l'état est identique ;
  - une réparation restaure progressivement la géométrie ;
  - aucun de ces comportements n'a nécessité de code spécifique au véhicule.
```

---
# PARTIE 15 : INTÉGRITÉ STRUCTURELLE, RUPTURE, DÉTACHEMENT, DÉBRIS

## 15.1 Modèle

Le graphe structurel est un **réseau** dont les sommets sont les parts et les arêtes les `StructuralLinkDesc` (DM-14). Sa **hiérarchie de parts** (le parent de chacune) est acyclique ; ses **liaisons** peuvent former des boucles — une porte tenue par sa charnière et son loquet —, et une part ne tombe que quand plus aucun chemin ne la relie à la racine (A397, ADR-234 D6). Il est compilé par C-28, complété automatiquement pour les liens non déclarés, et validé.

```text
Exemple générique (aucune de ces valeurs n'est codée dans le moteur) :

  chassis
    ├─(weld,  cap 12 kJ)─ body
    │                       ├─(weld,  cap 9 kJ)─ fender_fl
    │                       ├─(hinge, cap 4 kJ)─ door_l      [joint revolute]
    │                       ├─(hinge, cap 5 kJ)─ hood        [joint revolute]
    │                       ├─(bolt,  cap 3 kJ)─ bumper_front
    │                       └─(glue,  cap 1 kJ)─ glass_ws    [BRITTLE]
    ├─(bolt,  cap 40 kJ)─ engine
    ├─(bolt,  cap 20 kJ)─ suspension_fl ─(bolt, cap 15 kJ)─ wheel_fl
    └─(bolt,  cap 8 kJ)─ light_l
```

## 15.1bis Estimation de l'aire de liaison (référence normative)

Une liaison structurelle non déclarée reçoit des capacités dérivées de la
géométrie. Cela exige une **aire** `A_link` [m²] et un **bras de levier**
`r_link` [m] définis sans ambiguïté. L'intersection de deux boîtes englobantes
étant un **volume**, elle ne peut pas être employée telle quelle.

**Méthode normative (compilation, C-28).**

```text
ENTRÉE : AABB_a et AABB_b des deux parts, en espace d'asset

1. boîte de recouvrement O = AABB_a inter AABB_b
   demi-dimensions de O triées par ordre croissant : e0 <= e1 <= e2   [m]

2. CAS 1 - recouvrement non vide (e0 > 0) :
       le plan de liaison est perpendiculaire à l'axe le plus mince (e0)
       A_link = (2*e1) * (2*e2)                                  [m * m] = m²
       r_link = sqrt(e1*e1 + e2*e2)                              [m]
   A_link est l'aire de la SECTION de la zone de recouvrement dans le plan de
   jonction. Ce n'est ni le volume de O, ni l'aire totale de sa surface : c'est
   une section, explicitement définie.

3. CAS 2 - parts adjacentes sans recouvrement (O vide ou e0 = 0) :
       n = axe du plus petit écart entre les deux boîtes
       A_link = aire de l'intersection des PROJECTIONS de AABB_a et AABB_b sur
                le plan perpendiculaire à n                       [m²]
       r_link = demi-diagonale de cette intersection projetée     [m]
       si l'écart dépasse struct.max_gap (défaut 0.05 m), aucune liaison n'est
       générée

4. BORNES :
       A_link = clamp(A_link, A_link_min, A_link_max)
       A_link_min = min(thickness_a, thickness_b)²
       A_link_max = struct.max_link_area (défaut 4 m²)
       r_link     = clamp(r_link, 0.01, 4.0)                      [m]

5. le matériau de la liaison est celui de la part la plus FAIBLE des deux au sens
   de fracture_energy (choix conservateur)
```

**Ce que la méthode approxime.** `A_link` approxime l'aire réelle de la surface
soudée, boulonnée ou collée entre deux pièces. L'approximation par boîtes
englobantes est retenue pour son coût constant et son déterminisme ; elle
**surestime** pour des pièces creuses ou concaves. C'est pourquoi elle est
plafonnée, et pourquoi une valeur déclarée par l'auteur est **toujours
prioritaire** sur la valeur dérivée.

- R-1315 : la génération automatique ne s'applique qu'aux liaisons non déclarées.
  Une liaison déclarée n'est jamais recalculée.
- R-1316 : les valeurs dérivées sont écrites en clair dans le rapport de
  compilation et exposées par `axion-cli inspect`, afin que l'auteur puisse les
  reprendre et les figer dans sa definition.
- R-1317 : le calcul est déterministe et vérifié dimensionnellement (T-806b).

## 15.2 Propagation de l'énergie structurelle (C-43)

```text
Entrée : E_struct pour une part p (issu de C-35, étape 4)

 1. p.absorbed += E_struct
 2. p.integrity = clamp(1 - p.absorbed / p.structural_capacity, 0, 1)
 3. pour chaque liaison L attachée à p :
      part_transmise = E_struct * L.propagation * (1 - p.integrity_avant)
        (une part déjà affaiblie transmet davantage : la structure ne tient plus)
      L.absorbed += part_transmise
      L.integrity = clamp(1 - L.absorbed / L.capacity, 0, 1)
      si L.integrity == 0 -> rupture (15.3)
      sinon, propager le reliquat à l'autre part, en décrémentant la profondeur
 4. profondeur maximale damage.max_propagation_depth (4)
 5. contribution de la déformation : une région dont max_strain dépasse
    material.max_strain injecte de l'énergie structurelle dans sa part,
    proportionnellement au dépassement. C'est le pont entre déformation et
    rupture : trop cabossé finit par casser.
 6. contribution des charges statiques : une liaison LOAD_BEARING dont la force
    ou le couple mesurés dans le joint associé dépassent tensile/shear/torque
    perd de l'intégrité par tick, proportionnellement au dépassement
    (une porte pendante finit par tomber).
```

- R-1310 : l'intégrité ne remonte jamais spontanément ; seule la réparation (PARTIE 16) la restaure.
- R-1311 : toute variation d'intégrité franchissant un multiple de 1/16 émet un événement réseau.
- R-1312 : les liaisons `REFORMABLE` (magnétique, encliquetage) peuvent être rétablies sans réparation, selon des conditions déclarées.

## 15.3 Rupture et détachement (C-44)

```text
Déclencheurs de rupture d'une liaison L :
  - L.integrity atteint 0
  - la force, le couple ou l'énergie instantanés dépassent tensile/shear/torque
  - la part associée atteint DESTROYED et déclare detach_threshold
  - une région ALLOW_TEAR dépasse tear.max_cells_per_region

Conséquence :
 1. le joint physique associé (s'il existe) est détruit -> événement JOINT_BROKEN
 2. si la part devient déconnectée de la racine dans le graphe résiduel :
      -> DÉTACHEMENT   (aucun chemin ne la relie plus, quelle que soit la boucle
                        qui la tenait : A397)
 3. sinon : la part reste attachée par ses autres liaisons, avec un jeu accru
    (le joint restant reçoit une friction et des limites dégradées : JAMMED)

DÉTACHEMENT (normatif)
 1. calcul de la composante connexe détachée (parts + nodes + colliders)
 2. création d'une NOUVELLE assembly de type RigidObject :
      - asset : le même, avec un masque de nodes restreint au sous-arbre
      - masse : somme des masses des parts détachées
      - colliders : ceux des parts détachées, déjà refités
      - CHAMP DE DÉFORMATION : les régions détachées sont TRANSFÉRÉES telles
        quelles (le capot arraché reste cabossé) — c'est un transfert de
        propriété de pages, sans copie ni recalcul
      - vitesse : vitesse du point de détachement de l'assembly d'origine,
        plus une impulsion de séparation dérivée de l'énergie excédentaire
      - états d'usure et décalques de la zone concernée : transférés
 3. l'assembly d'origine :
      - masque les nodes détachés, met à jour son compound de collision en une
        opération (retrait des colliders concernés), recalcule masse et inertie
      - révèle les nodes INTERNAL désormais exposés
      - marque la part DETACHED
 4. événement DETACH émis et synchronisé
```

- R-1320 : le détachement est **atomique** du point de vue du tick : il n'existe aucun état intermédiaire où la part appartiendrait aux deux assemblies ou à aucune.
- R-1321 : une part `CRITICAL` détachée déclenche l'événement déclaratif associé (par exemple `assembly_disabled`), dont l'effet est data-driven.
- R-1322 : le nombre de détachements par tick est plafonné (`damage.max_detach_per_tick`, défaut 4) ; les autres sont reportés au tick suivant, dans un ordre déterministe.

## 15.4 Débris

```text
- un débris est une assembly normale, marquée LOW_PRIORITY pour le réseau
- durée de vie damage.debris_lifetime_s (défaut 90 s), plafond global
  damage.max_debris (défaut 96 par dimension), éviction FIFO des plus anciens
- un débris peut lui-même être déformé et cassé (récursivement), avec un niveau
  de qualité réduit d'un cran et une profondeur de récursion plafonnée
  (damage.max_debris_generation, défaut 2)
- un débris immobile depuis debris_sleep_s (défaut 5 s) est endormi
- un débris peut être ramassé si la definition le déclare : il devient un item
  portant son champ de déformation compact (R-732)
```

- R-1330 : un débris ne peut pas engendrer indéfiniment d'autres débris : la génération est bornée et vérifiée (T-865).
- R-1331 : les débris sont persistés seulement si `damage.persist_debris` est vrai (défaut faux) ; en revanche, **les parts détachées encore rattachées logiquement** à leur assembly d'origine (mode `dangling`) sont toujours persistées.

## 15.5 Effets sur les mécanismes

- R-1340 : une liaison `HINGE` dont l'intégrité descend sous un seuil déclaré met le joint associé en `JAMMED` : friction interne augmentée, plage angulaire réduite selon le désalignement de socket (R-941). Une porte cabossée s'ouvre mal, puis ne s'ouvre plus, puis tombe. Cette progression est entièrement déclarative.
- R-1341 : un siège dont la part est détachée éjecte son occupant (R-712).
- R-1342 : un socket porté par une part détachée devient invalide et rompt les attaches (R-940).

## 15.6 Budgets

| Élément | Budget | Surcharge |
|---|---|---|
| Propagation structurelle | inclus dans `budgets.damage_ns_per_tick` | profondeur tronquée |
| Détachements par tick | 4 | report déterministe |
| Débris par dimension | 96 | éviction FIFO |
| Génération de débris | 2 | refus, la part reste masquée |
| Composante connexe | 64 parts | au-delà, détachement refusé et journalisé |

## 15.7 Tests

```text
T-850  hiérarchie de parts acyclique, réseau de liaisons valide (boucles admises, A397), complété automatiquement
T-860  seuil structurel dépassé -> rupture de la liaison
T-861  part déconnectée -> détachement en nouvelle assembly valide
T-862  le débris conserve la déformation, l'usure et les décalques de la part
T-863  vitesse héritée cohérente avec le point de détachement
T-864  masse, inertie et compound de l'assembly d'origine mis à jour
T-865  génération de débris bornée, aucun engendrement infini
T-866  plafond de débris respecté, éviction FIFO
T-867  charge statique : porte pendante finit par tomber
T-868  déformation excessive -> énergie structurelle -> rupture
T-869  détachement pendant qu'un joueur est assis -> éjection sûre
T-806b DIMENSIONS DE LIAISON : capacity en J, tensile et shear en N, torque en
       N·m ; A_link en m², r_link en m ; toute combinaison incohérente échoue
T-806c AIRE DE LIAISON, CAS 1 : deux boîtes se recouvrant -> A_link égale la
       section attendue (2·e1 × 2·e2), jamais le volume de recouvrement
T-806d AIRE DE LIAISON, CAS 2 : deux boîtes adjacentes sans recouvrement ->
       A_link égale l'aire des projections intersectées ; au-delà de max_gap,
       aucune liaison générée
T-806e BORNES ET PRIORITÉ : A_link plafonnée ; une valeur déclarée par l'auteur
       n'est jamais recalculée
T-879  parts détachées en mode dangling persistées et restaurées
```

---

# PARTIE 16 : RÉPARATION, RESTAURATION ET REMPLACEMENT

## 16.1 Niveaux de réparation

| Niveau | Effet | Réversible |
|---|---|---|
| `SURFACE` | remet à zéro l'usure (rayures, saleté, brûlure) et supprime les décalques | oui |
| `DEFORM` | réduit progressivement le champ plastique vers zéro | oui |
| `PART` | restaure la santé et l'étape d'une part, remet son mesh intact | oui |
| `STRUCTURAL` | restaure l'intégrité des liaisons, dégrippe les joints | oui |
| `REPLACE` | remplace une part détruite ou détachée par une part neuve | oui |
| `FULL` | applique tous les niveaux précédents | oui |

## 16.2 Restauration du champ de déformation

```text
repair_deform(part, amount ∈ [0,1]) :
  pour chaque région de la part :
    pour chaque nœud i :
      d_plastique_i = det::quantize_i8(d_plastique_i * step * (1 - amount), step)
    marquer les tranches modifiées, version += 1
  recalculer max_strain ; planifier un refit de collider
```

- R-1350 : la réparation du champ est **progressive et déterministe** : le client la reconstruit à partir de l'événement `RepairEvent(part, level, amount)`, sans transfert de champ (INV-15).
- R-1351 : la réparation ne peut jamais **augmenter** un déplacement ni introduire de nouvelle déformation.
- R-1352 : une part `DETACHED` ne peut pas être réparée en place : elle doit être rattachée (`reattach`) ou remplacée. `reattach` échoue si la part parente est `DESTROYED`.

## 16.3 Règles data-driven

```text
data/<ns>/axion/repair_rules/<name>.json
{
  "schema": 1,
  "levels": {
    "surface":    { "time_s": 5.0,  "cost": [], "requires": [] },
    "deform":     { "time_s": 20.0, "amount_per_second": 0.05,
                    "requires": ["axion:tool/hammer"] },
    "part":       { "time_s": 15.0, "consumes": ["minecraft:iron_ingot x2"] },
    "structural": { "time_s": 30.0, "consumes": ["minecraft:iron_ingot x4"] },
    "replace":    { "time_s": 40.0, "consumes": ["<part.repair_item>"] }
  },
  "partial_allowed": true,
  "interruptible": true
}
```

- R-1360 : les coûts et les prérequis sont **déclaratifs** et exprimés en items Minecraft ou en événements ; le moteur ne connaît aucun item. Un modpack peut définir ses propres outils.
- R-1361 : la réparation est **interruptible** et son avancement est persisté si `interruptible` est vrai.
- R-1362 : l'API publique expose `repair(part, level, amount)` sans passer par les règles, pour les mods qui implémentent leur propre économie.

## 16.4 Remplacement de part

```text
1. la part cible doit être DESTROYED ou DETACHED
2. les nodes de la part sont restaurés depuis l'asset (mesh intact)
3. le champ de déformation des régions de la part est remis à zéro
4. les colliders sont restaurés depuis l'asset (pas de refit)
5. les liaisons structurelles attachées retrouvent leur intégrité nominale
6. l'usure et les décalques de la part sont effacés
7. si la part était détachée en une assembly de débris, cette assembly n'est pas
   supprimée automatiquement : le remplacement crée une pièce neuve, le débris
   reste dans le monde (comportement déclarable par "consume_debris": true)
```

**Tests.**

```text
T-880  réparation de surface : usure et décalques effacés
T-881  réparation de déformation progressive, monotone, convergente vers zéro
T-882  réparation de part : mesh, santé, colliders restaurés
T-883  réparation structurelle : intégrité et joints restaurés, JAMMED levé
T-884  état de réparation partielle persisté et repris après rechargement
T-885  remplacement d'une part détachée
T-886  reattach d'une part dangling ; échec si parent détruit
T-887  réparation reconstruite par le client depuis l'événement, sans champ transmis
T-888  la réparation n'introduit jamais de déformation
T-889  règles data-driven : coûts, temps, prérequis, interruption
```

---

# PARTIE 17 : SOLVEUR DE PARTICULES — TISSU, CORDES, CÂBLES, FILETS, CORPS SOUPLES

## 17.1 Positionnement

Le solveur de particules est un **système générique unique** (C-36) qui couvre tissus, drapeaux, vêtements, capes, cordes, câbles, filets, sangles et objets souples. Il n'existe pas de « système cape » ni de « système corde » : il existe des ensembles de particules avec des contraintes et des ancrages.

## 17.2 Modes d'autorité

| Mode | Simulation | Réseau | Effet gameplay | Maturité V1.0 |
|---|---|---|---|---|
| `VISUAL` | client uniquement | aucun | aucun | **STABLE** |
| `SERVER_SIMPLE` | serveur, jeu de particules réduit (≤ 32) | état compact à basse fréquence | oui (contraintes, collisions) | **STABLE** |
| `SERVER_FULL` | serveur, jeu complet | état compressé, priorité basse | oui | **EXPERIMENTAL** |

- R-1370 : le mode est déclaré par ensemble de particules dans la definition. Un tissu décoratif est `VISUAL` ; une corde de remorquage est `SERVER_SIMPLE` ; un filet de cargaison qui retient réellement des objets est `SERVER_FULL`.
- R-1371 : en mode `VISUAL`, aucun code de particules n'est exécuté ni chargé sur serveur dédié.
- R-1372 : en mode `SERVER_SIMPLE`, le serveur simule une **version réduite**
  (≤ 32 particules) qui porte l'intégralité de l'autorité physique et gameplay ;
  le client simule une version complète **purement visuelle**, contrainte par
  l'état serveur interpolé. C'est le meilleur rapport coût/qualité et le mode par
  défaut pour tout ce qui doit avoir un effet.

## 17.2bis Autorité et reconstruction visuelle (référence normative)

Cette section vaut pour **tous** les systèmes où le client dispose d'une
représentation plus fine que le serveur : particules (`SERVER_SIMPLE`), champ
élastique de déformation, décalques, usure interpolée, animations non
autoritatives.

**Répartition normative de l'autorité.**

| Domaine | Autorité | Le client peut |
|---|---|---|
| État physique (positions, vitesses, contacts, contraintes résolues) | **serveur exclusif** | interpoler, extrapoler de façon bornée |
| Gameplay (contrôles, montée, interaction, effets déclaratifs) | **serveur exclusif** | émettre des intentions, jamais des résultats |
| Dégâts, santé, intégrité, étapes de part | **serveur exclusif** | afficher |
| Événements de rupture, détachement, attache | **serveur exclusif** | recevoir et rejouer visuellement |
| États persistants (champ plastique, structure, usure, attaches) | **serveur exclusif** | reconstruire à l'identique, jamais initier |
| Champ élastique de déformation | dérivé, non persisté | simuler intégralement |
| Particules `VISUAL` | aucune autorité | simuler intégralement |
| Particules `SERVER_SIMPLE` / `SERVER_FULL` | **serveur** sur le proxy ou l'état complet | raffiner visuellement autour de l'état reçu |
| Décalques, usure sub-quantum, poses non autoritatives | dérivé | générer localement |

- R-1373 : **une simulation visuelle client, quelle que soit sa finesse, ne peut
  jamais modifier un état physique, gameplay ou persistant autoritatif.** Elle
  n'écrit que dans des tampons de rendu et dans des états locaux non persistés.
  Aucun chemin de code ne relie une sortie de simulation visuelle à une entrée du
  serveur (INV-02, INV-17). Vérifié statiquement par T-938b.
- R-1374 : le client **ne renvoie jamais** l'état de sa simulation visuelle. Les
  seuls paquets C→S sont ceux listés en 21.4 ; aucun ne transporte de position de
  particule, de nœud de champ ou de sommet.

**Reconstruction visuelle à partir de l'état serveur (normatif).**

```text
CORDES ET CÂBLES (kind = rope | cable)
 1. le serveur publie N_s particules proxy (positions quantifiées 1/1024 m,
    N_s <= server_segments), à la fréquence de snapshot de l'assembly
 2. le client interpole ces N_s positions dans le temps (Hermite)
 3. le client possède N_c particules visuelles (N_c >= N_s), liées aux proxies
    par une CORRESPONDANCE PRÉCOMPILÉE PAR ABSCISSE CURVILIGNE : la particule
    visuelle j est ancrée entre les proxies floor(j*(N_s-1)/(N_c-1)) et le
    suivant, avec un poids barycentrique fixe
 4. à chaque frame, le solveur visuel résout ses contraintes AVEC les positions
    proxy interpolées imposées comme contraintes dures d'ancrage
 5. dérive maximale autorisée d'une particule visuelle par rapport à sa position
    interpolée de référence : particles.visual_drift_max (défaut 0.25 m) ;
    au-delà, la particule est ramenée par projection

TISSUS ET FILETS (kind = cloth | net)
 1. le serveur publie les positions des seules particules ANCRÉES et d'un
    sous-ensemble régulier de particules de contrôle (au plus 32)
 2. la correspondance contrôle -> maillage visuel est une LIAISON BARYCENTRIQUE
    PRÉCOMPILÉE par C-28, stockée dans la section PART_SET
 3. le solveur visuel ajoute ses contraintes internes au-dessus de ces ancrages
 4. même règle de dérive maximale

CHAMP ÉLASTIQUE DE DÉFORMATION
 le client le recalcule intégralement à partir des mêmes impacts ; il n'est ni
 transmis ni persisté (R-1210). Une divergence élastique est visuellement
 négligeable et sans effet gameplay, puisque seule la composante plastique est
 autoritative.
```

- R-1375 : la correspondance visuelle ↔ proxy est **précompilée**, déterministe
  et versionnée ; elle n'est jamais recalculée au runtime.
- R-1376 : si l'état serveur d'un ensemble n'a pas été reçu depuis
  `particles.visual_freeze_ms` (défaut 500 ms), la simulation visuelle est gelée
  dans sa dernière pose et fondue vers la pose de repos. Elle ne continue jamais
  d'évoluer librement, ce qui bornerait mal la divergence.
- R-1377 : la dérive visuelle est **mesurée** (`axion.particles.visual_drift_m`)
  et exposée par l'overlay de debug, afin qu'une divergence anormale soit
  observable plutôt que silencieuse.

## 17.3 Solveur

**Décision (ADR-012).** XPBD (Extended Position Based Dynamics) implémenté dans AXION, sans dépendance externe.

```text
Par sous-pas :
 1. prédiction : x_pred = x + v·dt + a·dt²
 2. n_iterations (défaut 8, gradué par la qualité) résolutions de :
      - contraintes de distance (structurelles) avec compliance
      - contraintes de flexion (particules distantes de 2)
      - contraintes d'ancrage (particule fixée à un socket, déformation incluse)
      - contraintes de volume (mode SOFT, préservation approchée)
      - collisions contre proxies (sphères, capsules) — tous niveaux
      - collisions contre les tuiles de collision monde — Q >= 2
      - auto-collision par hachage spatial — Q >= 3, EXPERIMENTAL
 3. v = (x_pred - x)/dt ; amortissement global et amortissement de vent
 4. déchirure : une contrainte dont l'étirement dépasse tear_threshold est
    supprimée — Q >= 3, EXPERIMENTAL
```

- R-1380 : le nombre d'itérations, la fréquence de sous-pas et les types de collision activés sont gradués par le niveau de qualité `particles`.
- R-1381 : les collisions contre le monde utilisent les mêmes tuiles que la physique (C-38) : aucune structure supplémentaire.

## 17.4 Limites et budgets

| Ressource | Budget | Surcharge |
|---|---|---|
| Particules par ensemble | 4096 (`SERVER_FULL` : 512) | refus à la compilation |
| Ensembles simulés simultanément | `particles.max_sets` (défaut 48 client, 16 serveur) | sélection par distance et priorité ; les autres figés en pose de repos avec fondu de 0,5 s |
| Temps CPU | `budgets.particles_ns_per_tick` (1 ms) | réduction des itérations, puis du nombre d'ensembles |
| Mémoire | comptée dans l'arène `PERSISTENT` | éviction des ensembles lointains |

- R-1390 : un ensemble figé est repris **exactement** là où il s'était arrêté, sans saut, grâce à un fondu de position.
- R-1391 : le maillage de simulation est dérivé du mesh de rendu par fusion de sommets ; au-delà du plafond, une grille plus grossière est générée et le mesh de rendu est piloté par interpolation barycentrique (liaison précompilée par C-28).

## 17.5 Définition

```json
"particles": [
  { "name": "cape", "kind": "cloth", "authority": "visual",
    "mesh": "cape", "anchors": ["cape_anchor_l", "cape_anchor_r"],
    "stiffness": 0.8, "bending": 0.3, "damping": 0.05,
    "mass_per_particle": 0.02, "wind_influence": 1.0,
    "collision_proxies": [ { "type": "capsule", "node": "body",
                             "radius": 0.4, "height": 1.2 } ],
    "max_distance_from_anchor": 3.0 },

  { "name": "tow_rope", "kind": "rope", "authority": "server_simple",
    "from": { "assembly": "self", "socket": "socket_towbar" },
    "to":   { "attachment": "current" },
    "segments": 24, "server_segments": 12,
    "max_length": 6.0, "stiffness": 0.9, "break_force": 20000.0,
    "radius": 0.03, "material": "axion:rope" },

  { "name": "cargo_net", "kind": "net", "authority": "server_full",
    "mesh": "net", "anchors": ["hook_1","hook_2","hook_3","hook_4"],
    "stiffness": 0.95, "tear_threshold": 1.6, "self_collide": false }
]
```

## 17.6 Cordes et câbles physiques

- R-1400 : une corde `SERVER_SIMPLE` fournit **à la fois** une contrainte de distance maximale entre les deux ancrages (joint `ROPE`, résolu par le solveur physique, stable et peu coûteux) **et** une chaîne de particules serveur qui donne sa forme et permet la collision. La contrainte garantit la correction ; les particules donnent le réalisme.
- R-1401 : un treuil (`WINCH`) fait varier `max_length` dans le temps, piloté par une variable de definition ou par l'API.
- R-1402 : la rupture au-delà de `break_force` émet un événement, détruit l'attache et laisse deux extrémités libres qui continuent d'être simulées en mode `VISUAL`.

## 17.7 Interaction avec la déformation

- R-1410 : les ancrages suivent la **déformation** de leur région (R-941). Un crochet enfoncé déplace la corde qui y est attachée.
- R-1420 : un ancrage dont la part est détachée bascule sur l'assembly de débris si elle existe, sinon devient libre.

## 17.8 Tests

```text
T-350  cape suspendue : repos sans oscillation perpétuelle
T-351  suivi d'ancrage sans étirement au-delà de max_distance
T-352  collision contre proxy capsule sans interpénétration visible
T-353  plafond d'ensembles respecté, transition sans scintillement
T-354  serveur dédié : aucun code de particules VISUAL exécuté
T-355  corde SERVER_SIMPLE : distance entre ancrages jamais > max_length
T-356  corde : rupture au seuil, événement reçu, extrémités libres
T-357  4096 particules : budget respecté ou dégradation propre
T-930  collision contre les tuiles monde (Q >= 2)
T-931  auto-collision (Q >= 3) : pas d'auto-traversée visible
T-932  déchirure de contrainte au seuil (Q >= 3)
T-933  filet SERVER_FULL retient un objet physique
T-934  treuil : variation de longueur pilotée
T-935  ancrage suivant la déformation
T-936  ancrage sur part détachée -> transfert ou libération
T-937  ensemble figé puis repris sans saut
T-938  mode VISUAL n'a aucun effet gameplay (test d'égalité d'état serveur)
T-938b AUDIT STATIQUE : aucun chemin de code ne relie une sortie de simulation
       visuelle client à une entrée serveur, à un état persistant ou à un champ
       plastique (règle ArchUnit + scan du crate ax-particles)
T-938c DIVERGENCE VISUELLE SANS DIVERGENCE GAMEPLAY : deux clients dont les
       solveurs visuels sont volontairement désaccordés (itérations, dt, ordre)
       observent des poses de corde différentes, mais l'état serveur, les
       événements, les dégâts et la persistance sont strictement identiques
T-938d dérive visuelle plafonnée : au-delà de visual_drift_max, projection
       appliquée et métrique incrémentée
T-938e gel visuel après visual_freeze_ms sans état serveur, puis reprise sans saut
T-938f la correspondance proxy -> maillage visuel est précompilée et déterministe
T-945  1000 ensembles VISUAL : dégradation propre, framerate borné
```

---
# PARTIE 18 : ANIMATION ET COUPLAGE ANIMATION / PHYSIQUE / DÉGÂTS

## 18.1 Types d'animation

| Type | Source | Côté | Usage |
|---|---|---|---|
| Squelettique | pistes glTF sur des bones | client (+ serveur si un socket, un collider ou une déformation en dépend) | personnages, créatures, machines articulées |
| Node (rigide) | pistes glTF sur des nodes | idem | pièces mobiles simples |
| Procédurale | calculée par un système | les deux | roue, direction, suspension, aiguilles, variables |
| Joint-driven | état d'un joint physique | serveur → client | portes, capots, bras, vérins |
| Déformation-driven | statistique d'un champ de déformation | les deux | bones de voilage, morph targets (14.8) |
| Événementielle | déclenchée par un événement de gameplay | serveur → client (déclencheur) | ouverture, tir, démarrage |

- R-1430 : l'échantillonnage côté serveur est **conditionnel** : il n'a lieu que si un socket, un collider, une région de déformation ou une attache en dépend (T-360).

## 18.2 Échantillonnage et blending

```text
- recherche binaire avec curseur mémorisé par instance (O(1) amorti)
- interpolation STEP | LINEAR | CUBIC_SPLINE conforme à glTF 2.0
- rotations : slerp ou spline quaternion normalisée
- 4 couches (BASE, ADDITIVE_1, ADDITIVE_2, OVERRIDE), poids [0,1], masque de bones
- blending en espace local (TRS), jamais en matrices
- crossfade linéaire sur une durée déclarée
```

- R-1440 : le nombre de couches est figé à 4. Une machine à états d'animation complète est hors périmètre V1.0 ; elle est remplacée par des couches, des poids pilotables et des variables déclaratives, ce qui couvre les besoins sans introduire un langage de graphe. Au schéma 7, le `trigger` d'une animation suit une grammaire fermée, évaluée au serveur — `interact:<node>`, `event:<événement>`, `var:<variable>` (non nulle : le clip joue ; revenue à 0 : il s'arrête), `seat:<siège>:enter`, `seat:<siège>:exit`, `stage:<part>:<étape>` (M6) —, et ce qu'il nomme existe ; un déclencheur ne lit qu'un fait, jamais un autre clip (ADR-174 D4, amendement A25). Le poids d'une couche se pilote par la `weight_source` d'une animation, une source de l'ANNEXE A.4 que chaque client évalue à l'image et que le serveur ne réplique pas — une couche au plus par source, commande native `SET_WEIGHT` (ABI 28) —, et une couche se restreint aux nodes de son `mask`, que le descripteur 10 réplique avec elle.

## 18.3 Animation procédurale déclarative

```json
"procedural": [
  { "node": "wheel_fl", "channel": "rotation", "axis": "x",
    "source": "wheel.wheel_fl.spin_angle", "scale": -1.0 },
  { "node": "steering_wheel", "channel": "rotation", "axis": "z",
    "source": "vehicle.steer", "scale": 8.0 },
  { "node": "needle_rpm", "channel": "rotation", "axis": "z",
    "source": "engine.rpm", "map": [[0,0.0],[7000,-4.2]] },
  { "node": "susp_fl", "channel": "translation", "axis": "y",
    "source": "wheel.wheel_fl.compression", "scale": -0.25 },
  { "bone": "door_l_bend", "channel": "rotation", "axis": "z",
    "source": "region.door_l.mean_disp", "scale": 2.0, "clamp": [-0.35, 0.35] }
]
```

- R-1450 : la liste des `source` est **fermée, documentée et versionnée** (ANNEXE A.4). Elle inclut désormais les sources de déformation, de structure, d'usure et d'attache.
- R-1451 : **un mod ajoute ses sources** (ADR-190 D1, amendement A42). `ContentRegistrar.registerSource` enregistre un `AddonSource` sous `<modId>:<nom>` ; au schéma de definition 10, il se nomme partout où une source de l'A.4 se nomme — pistes et portes, jauges et voyants, poids d'une couche —, et `Assembly.source` et `VehicleView.source` le lisent. Il ne lit qu'une vue construite depuis l'état répliqué (variables, paramètres, sources de l'A.4 et des mods ; ni glissement ni matériau de roue, ni embrayage) : il vaut la même chose au serveur, chez chaque client et dans la prédiction. Une definition qui nomme une source qu'aucun mod n'enregistre est refusée ; son mod est exigé des clients (R-1640). Une exception, une valeur non finie ou une boucle de sources compte une faute et vaut 0 ; `content.listener_strikes` fautes de suite la désactivent pour la session (`E-1012`).
- R-1452 : **un mod ajoute ses canaux** (ADR-190 D2, amendement A42). `ContentRegistrar.registerChannel` enregistre un `ChannelSink` sous `<modId>:<nom>` ; au schéma de definition 10, une piste procédurale le nomme comme canal, sans axe, avec les sources, formules, lissage et porte des canaux du moteur. À chaque image où une assembly qui a de telles pistes est dessinée, le client remet à chaque puits, pour chacune de ses pistes, un `ChannelOutput` : assembly, entité, definition, canal, nom du node, valeur, position et orientation du node dans la pose courante de son corps — les clips et les pistes procédurales ne l'y déplacent pas. Une assembly non dessinée n'appelle rien ; aucun puits n'est appelé au serveur, et un puits ne modifie pas la simulation. Une definition qui nomme un canal qu'aucun mod n'enregistre est refusée ; son mod est exigé des clients (R-1640). Une exception compte une faute ; `content.listener_strikes` de suite désactivent le puits pour la session (`E-1012`).

## 18.4 Palettes de skinning et ordre d'application

- R-1460 : les palettes sont calculées en natif et écrites directement dans le tampon de rendu, sans copie côté Java.
- R-1461 : ordre figé : **skinning → déformation → transform d'instance** (R-792). Justification : la déformation est une propriété du volume physique de l'objet, pas du squelette ; l'appliquer après le skinning permet de cabosser une créature ou une machine animée sans que le cabossage suive les mouvements des os.
- R-1462 : conséquence documentée : pour un objet très articulé, une région de déformation doit couvrir une zone dont la pose varie peu, sinon le champ paraît « accroché au monde ». La validation émet un avertissement lorsqu'une région couvre des sommets influencés par des bones dont l'amplitude d'animation dépasse un seuil.

## 18.5 Couplage animation / physique / dégâts (scénario normatif de la porte)

Ce scénario est **spécifié et testé** ; il illustre le mécanisme générique.

```text
ÉTAT INITIAL
  door_l : part, région de déformation, liaison structurelle HINGE vers body,
           joint REVOLUTE, node JOINT_DRIVEN, animation "door_open" pilotant
           le MOTEUR du joint (pas la transform)

(1) CHOC
    C-41 produit un ImpactDesc sur la part door_l, zone door_l_edge

(2) DOMMAGE
    C-35 répartit : f_deform vers C-42, f_structure vers C-43, f_surface vers C-47
    door_l.health baisse, étape passe INTACT -> DAMAGED

(3) DÉFORMATION
    C-42 enfonce la région door_l ; le socket de la charnière se décale
    (misalignment > 0) ; le bone door_l_bend voile la porte (18.3)

(4) DÉSALIGNEMENT ET GRIPPAGE
    R-1340 : l'intégrité de la liaison HINGE descend ;
    le joint REVOLUTE reçoit une friction interne accrue et une plage réduite,
    calculées à partir de misalignment et de l'intégrité, selon les paramètres
    déclarés. La porte s'ouvre plus difficilement, puis reste bloquée (JAMMED).

(5) DÉPASSEMENT DE LIMITE
    Si une force externe force la porte au-delà de la plage réduite,
    le joint accumule de l'énergie structurelle (15.2, contribution des charges).

(6) RUPTURE
    L'intégrité de la liaison atteint 0 -> JOINT_BROKEN.

(7) DÉTACHEMENT
    door_l devient déconnectée -> nouvelle assembly RigidObject, conservant
    sa déformation, son usure et ses décalques (15.3).

(8) ÉTAT D'ANIMATION
    Le node passe de JOINT_DRIVEN à DETACHED. L'animation "door_open" cesse
    d'avoir un effet sur ce node. Si la definition déclare
    "on_detach": {"door_l": {"emit_event": "door_lost"}}, l'événement est émis.
    Une definition peut au contraire déclarer que la part détachée conserve une
    animation propre (par exemple un rotor qui continue de tourner) via
    "detached_animation": "spin_down".
```

- R-1470 : ce couplage n'introduit **aucune** règle spécifique aux portes. Il combine : part, région, liaison structurelle, joint, socket, état de node, et actions déclaratives.
- R-1471 : le passage `JOINT_DRIVEN → DETACHED` est atomique et synchronisé.

## 18.6 Root motion

- R-1480 : le root motion est lu mais n'affecte jamais la position d'une assembly physique. Il est utilisable par l'API pour piloter un contrôleur cinématique (`AssemblyKind::Character`).

## 18.7 Tests

```text
T-360  serveur dédié : aucune animation échantillonnée si rien n'en dépend
T-361  interpolation conforme à glTF (comparaison à un échantillonneur de référence)
T-362  crossfade sans saut
T-363  couches additives correctes ; T-364 masque de bones respecté
T-365  roue tourne proportionnellement à la distance parcourue
T-366  source inconnue -> definition refusée
T-367  128 bones : palette correcte
T-368  1000 assemblies animées : budget respecté ou dégradation propre
T-950  porte : choc -> déformation -> désalignement mesurable
T-951  porte : grippage progressif du joint, plage réduite
T-952  porte : rupture de liaison au seuil
T-953  porte : détachement, assembly valide, déformation conservée
T-954  ordre skinning -> déformation vérifié numériquement
T-955  bone de voilage piloté par la statistique de champ
T-956  morph target piloté par max_strain
T-957  occupant éjecté si le siège est détaché
T-958  animation d'une part détachée selon la definition
T-959  avertissement si une région couvre des sommets fortement animés
T-985  siège : exit_when lu, jugé, refusé par son chemin
T-986  habitacle : un joueur debout est arrêté par les parois, le toit, le plancher et la porte fermée
T-987  habitacle : la porte ouverte laisse sortir le joueur debout, refermée elle l'enferme
T-988  habitacle : assis, la descente voulue ne passe que porte ouverte, une éjection passe toujours
```

---

# PARTIE 19 : RENDU

## 19.1 Ce qui est réellement contrôlable depuis un mod Forge 1.20.1

| Capacité | Disponible ? | Mécanisme | Décision AXION |
|---|---|---|---|
| Dessiner de la géométrie custom dans le monde | ✔ | `RenderLevelStageEvent` | utilisé |
| Shaders GLSL propres | ✔ | compilation via LWJGL | utilisé |
| VAO/VBO/EBO/UBO/TBO propres | ✔ | LWJGL | utilisé |
| Instancing (`glDrawElementsInstanced`) | ✔ si GL 3.3 | LWJGL | utilisé, avec repli |
| Multi-draw indirect | ✔ si GL 4.3 | LWJGL | chemin accéléré optionnel |
| Compute shaders | ✔ si GL 4.3 | LWJGL | chemin accéléré optionnel |
| Matrices de vue/projection courantes | ✔ | `RenderLevelStageEvent`, `RenderSystem` | utilisé |
| Lightmap vanilla | ✔ | texture liée, `LevelRenderer.getLightColor` | utilisé |
| Texture de couleur et de profondeur du framebuffer principal | ✔ | `Minecraft.getMainRenderTarget()` | utilisé pour SSR et contact shadows (H-11) |
| Rendu dans un FBO propre (depth map) | ✔ | FBO créé par le mod | **utilisé pour les ombres AXION** |
| Écrire dans le G-buffer d'un shaderpack | ✘ | pipeline privé d'Iris | backend vanilla à la place |
| Modifier l'éclairage vanilla | ✘ | non additif (P-02) | jamais |
| Post-processing plein écran | techniquement possible | conflit systématique avec les shaderpacks | **hors périmètre**, remplacé par du tone mapping en shader |
| Framebuffer HDR | ✘ en 1.20.1 (RGBA8) | H-10 | tone mapping local |

**Conséquence normative** : AXION rend ses objets **en plus** du monde vanilla, dans le même framebuffer, avec sa propre géométrie, ses propres shaders et une passe d'ombre dédiée, sans altérer aucune passe vanilla.

## 19.2 Les deux backends

```text
NATIVE_GL         pipeline dédié GL 3.3 (+ chemins GL 4.3 optionnels) :
                  VAO/VBO/EBO/UBO/TBO, shaders AXION, PBR, instancing,
                  skinning et déformation GPU, décalques, ombres, occlusion
                  -> chemin par défaut

VANILLA_CONSUMER  RenderType + VertexConsumer + PoseStack, skinning et
                  déformation CPU plafonnés, décalques en quads, pas d'ombre
                  propre, éclairage fourni par vanilla ou par le shaderpack
                  -> obligatoire avec Iris/Oculus actif, et repli universel
```

- R-1490 : le choix est automatique (`render.backend = auto`), réévalué au chargement du monde, au changement de resource pack et au changement de shaderpack.
- R-1491 : les deux backends sont maintenus, testés et livrés. Le backend vanilla n'est pas un chemin mort.
- R-1492 : les deux backends respectent les mêmes **invariants géométriques**
  (19.2bis) : même position, même orientation, même échelle, même LOD, même
  géométrie déformée, mêmes pièces visibles ou masquées. Les capacités visuelles
  (éclairage, ombres, décalques, réflexions, parallax) diffèrent selon une
  matrice déclarée. Aucune équivalence pixel à pixel n'est exigée ni promise.

## 19.2bis Portée de l'équivalence entre backends (référence normative)

**Ce qui est garanti identique — invariants géométriques (testés strictement).**

```text
- présence et absence des instances (mêmes objets rendus, mêmes objets cullés)
- transform monde de chaque instance et de chaque node
- niveau de LOD sélectionné
- géométrie déformée : mêmes positions de sommets après champ et résidus,
  aux tolérances de quantification près
- pose de skinning
- visibilité des parts (masquées, détruites, révélées, détachées)
- silhouette : la couverture en pixels d'une instance ne diffère pas de plus de
  render.backend_silhouette_tolerance (défaut 1 %) entre les deux backends
- ordre des passes opaque / cutout / translucide
```

**Ce qui peut différer — capacités visuelles (matrice déclarée).**

| Capacité | NATIVE_GL | VANILLA_CONSUMER | Si indisponible |
|---|---|---|---|
| Modèle d'éclairage | PBR + sonde synthétisée | `VANILLA_COMPAT`, ou shaderpack actif | dégradation propre, jamais d'objet noir |
| Ombres AXION | carte d'ombre + contact | contact uniquement, ou ombres du shaderpack | désactivée, signalée |
| Décalques | passe dédiée, projection en espace objet | quads translucides plafonnés | réduits puis désactivés, signalé |
| Parallax, clearcoat, sheen, anisotropie | disponibles | non disponibles | ignorés, matériau rendu sans eux |
| SSR | `EXPERIMENTAL`, Q-4 | jamais | repli sur la sonde |
| Instancing, multi-draw indirect | disponibles | non | draw calls individuels |
| Skinning et déformation | GPU | CPU, plafonnés | pose de repos / géométrie non déformée au-delà du plafond, avec métrique |
| Occlusion culling logiciel | disponible | disponible (indépendant du backend) | désactivé, signalé |

- R-1493 : toute capacité indisponible dans le backend actif est **désactivée
  proprement** (aucun artefact, aucune erreur GL) et **signalée** : entrée de log
  unique au démarrage du backend, ligne dans `/axion status`, et indicateur dans
  l'overlay de diagnostic.
- R-1494 : le basculement de backend ne DOIT **jamais** modifier la simulation,
  les données persistées, l'état réseau ou le gameplay. Il ne touche qu'au rendu.
  Vérifié par T-491b.
- R-1495 : la matrice de capacités est **exposée par l'API** (`AxionApi.render()
  .capabilities()`) afin qu'un mod tiers sache ce qui est disponible avant de
  s'appuyer dessus.
- R-1496 : aucune formulation du document ne DOIT affirmer que les deux backends
  produisent une image identique. Le terme retenu est « équivalence fonctionnelle
  et géométrique ».

## 19.3 Gestion d'état OpenGL (règle critique)

- R-1500 : tout état **mis en cache par `GlStateManager`/`RenderSystem`** (blend, blend func, depth test/mask/func, cull, color mask, textures liées, programme, viewport, scissor, polygon offset, FBO lié) DOIT être modifié **exclusivement** via `RenderSystem`/`GlStateManager`. L'appel GL brut correspondant est interdit.
- R-1501 : les états non gérés par vanilla (VAO, VBO/EBO/UBO/TBO, attributs, `glVertexAttribDivisor`) peuvent être manipulés directement mais DOIVENT être restaurés en fin de passe.
- R-1502 : chaque passe est encadrée par un `GlStateGuard` en `try-finally`.
- R-1503 : en développement (`-Daxion.debug.gl=true`), comparaison post-passe de l'état réel à l'état attendu et `glGetError` après chaque groupe d'appels. Coût nul en production.
- R-1504 : aucun appel GL hors du render thread (INV-12).
- R-1505 : la passe d'ombre lie un FBO propre et **restaure** le FBO vanilla via `RenderSystem`, avec vérification en mode développeur.

## 19.4 Format de vertex GPU et attributs d'instance

```text
Sommet (48 o) :
  0  vec3   position          (float)
  1  vec4   normal            (byte normalisé)
  2  vec4   tangent           (byte normalisé)
  3  vec2   uv0               (ushort normalisé)
  4  vec2   uv1               (ushort normalisé)
  5  vec4   color             (ubyte normalisé)
  6  uvec4  bones             (ubyte entier)
  7  vec4   weights           (ubyte normalisé)
  8  uvec2  region_defw       (ubyte entier : region, def_w)

Instance (88 o, divisor 1) :
  9..11  mat4x3 model
  12     vec4   tint
  13     ivec2  lightmap
  14     uint   palette_offset
  15     uint   deform_offset
  16     uint   decal_offset_count
  17     uint   flags
```

## 19.5 Modèle d'éclairage : PBR avec environnement synthétisé

**Décision (ADR-008, révisée).** AXION implémente un **PBR metallic-roughness complet (Cook-Torrance GGX + Smith + Fresnel Schlick)**, alimenté par une **sonde d'environnement synthétisée** (C-81), et non par un simple Blinn-Phong.

**Justification technique.** L'objection classique — « Minecraft ne fournit pas d'irradiance environnementale » — se résout en **synthétisant** cette irradiance à partir de données que le jeu fournit réellement : couleur du ciel, couleur du brouillard, position et couleur du soleil et de la lune, heure, météo, biome, et lightmap vanilla à la position de l'objet. C'est une approche éprouvée et cohérente : elle produit des métaux et des vernis crédibles tout en restant accordée au monde.

```text
SONDE D'ENVIRONNEMENT (C-81)
  - un cubemap dynamique 32x32x6, 6 niveaux de mip, reconstruit toutes les
    render.probe_interval_frames frames (défaut 20) ou au changement notable
    de conditions (heure, météo, dimension)
  - contenu : dégradé de ciel vanilla, couleur de brouillard, couleur du soleil
    ou de la lune, couleur du sol dominante (échantillonnée sous la caméra),
    modulés par la pluie et l'épaisseur de nuages
  - préfiltrage GGX par niveau de mip (roughness croissante), calculé en une
    passe de 6*32*32 pixels : coût négligeable et borné
  - une harmonique sphérique L1 (4 coefficients RGB) est extraite pour la
    diffuse ambiante
  - un facteur d'occlusion par instance module la sonde selon la lightmap
    vanilla au centre de l'assembly (ou par node si render.per_node_lightmap)

BRDF
  vec3  F0 = mix(vec3(0.04), albedo, metallic);
  float D  = GGX(N, H, roughness);
  float G  = SmithHeightCorrelated(N, V, L, roughness);
  vec3  F  = FresnelSchlick(dot(H,V), F0);
  vec3  spec_direct = D*G*F / (4*NdotL*NdotV);
  vec3  diff_direct = (1-F)*(1-metallic)*albedo/PI;
  vec3  direct = (diff_direct + spec_direct) * sunColor * NdotL * shadow;

  vec3  irradiance = shDiffuse(u_shL1, N) * lightmapFactor;
  vec3  prefiltered = textureLod(u_probe, R, roughness*5.0).rgb * lightmapFactor;
  vec2  brdfLUT = texture(u_brdfLut, vec2(NdotV, roughness)).rg;
  vec3  ambient = (1-metallic)*albedo*irradiance*ao
                + prefiltered*(F0*brdfLUT.x + brdfLUT.y);

  vec3  color = direct + ambient + emissive;
  #ifdef CLEARCOAT
      color += clearcoatLobe(...);      // couche de vernis, carrosserie
  #endif
  color = tonemap(color);               // 19.9
```

- R-1510 : la table `brdfLUT` (256×256 RG16F) est **précalculée et embarquée** dans le JAR, pas générée au démarrage.
- R-1511 : `lightmapFactor` accorde le PBR à l'éclairage vanilla : un objet dans une grotte sombre reste sombre. Sans ce facteur, le PBR paraîtrait déconnecté du monde.
- R-1512 : le modèle est **gradué** : `Q-1` désactive le préfiltrage spéculaire (spéculaire analytique seulement), `Q-2` active la sonde, `Q-3` ajoute clearcoat/sheen/anisotropie, `Q-4` ajoute le parallax et le SSR optionnel.
- R-1513 : le backend `VANILLA_CONSUMER` utilise le modèle `VANILLA_COMPAT` : albedo × lightmap, avec une modulation douce par la normale et l'émissive. Il n'y a pas de PBR dans ce backend, car les `RenderType` vanilla n'exposent pas les entrées nécessaires ; cette limite est documentée. Quand un shaderpack est actif, c'est **lui** qui fournit l'éclairage, ce qui est le comportement attendu par le joueur.
- R-1514 : `RENDERING.md` documente précisément ce qui est physiquement fondé et ce qui est synthétisé.

## 19.6 Déformation dans le pipeline de rendu

Voir **14.6**. Points normatifs complémentaires :

- R-1520 : la variante de shader `DEFORMED` n'est compilée et utilisée que pour les meshes dont au moins un sommet porte une région. Un asset non déformable n'a **aucun surcoût**.
- R-1521 : les normales déformées sont obtenues par le gradient analytique (14.2) ; aucun recalcul CPU.
- R-1522 : le calcul du gradient partage les 8 lectures de nœuds avec le calcul du déplacement.
- R-1523 : les instances déformées et non déformées d'un même mesh sont regroupées séparément (clé de batch incluant la variante), ce qui évite toute branche divergente coûteuse dans le shader.

## 19.7 Occlusion culling logiciel (C-82)

**Décision (ADR-022).** AXION implémente un **rastériseur d'occlusion logiciel en Rust**, plutôt que des requêtes d'occlusion GPU.

**Justification.** Les requêtes GPU introduisent une latence d'au moins une frame, produisent des artefacts de pop et s'intègrent mal avec le culling vanilla. Un rastériseur logiciel de faible résolution donne un résultat **dans la même frame**, sans synchronisation GPU, et se parallélise bien.

```text
1. tampon de profondeur logiciel 256x144 (résolution configurable), f32
2. occluders :
     - boîtes des sections de chunk marquées opaques par le renderer vanilla
       (obtenues via C-64/Mixin ; si indisponible, cette source est désactivée)
     - AABB des assemblies AXION suffisamment grandes et opaques
     - au plus render.max_occluders (défaut 512), triés par surface projetée
3. rastérisation conservative des faces avant, SIMD, par tuiles de 8x8
4. test : l'AABB d'une instance est projetée ; si sa profondeur minimale est
   supérieure à la profondeur maximale du tampon sur son rectangle -> occultée
5. hystérésis : une instance déclarée occultée le reste au moins 3 frames
```

- R-1530 : le rastériseur est **conservatif** : il ne peut produire que des faux négatifs (objet visible déclaré visible à tort), jamais des faux positifs (objet visible déclaré occulté). Vérifié par T-925.
- R-1531 : budget `budgets.occlusion_ns` (défaut 800 µs) ; dépassement → réduction de la résolution puis désactivation, journalisée.
- R-1532 : désactivé aux niveaux `Q-0` et `Q-1`.

## 19.8 Ombres AXION (C-80)

**Décision (ADR-021).** AXION rend une **carte d'ombre dédiée à ses propres objets**, appliquée uniquement à ses propres objets.

**Justification.** Ombrer le monde vanilla exigerait de modifier son shading, ce qui est non additif (P-02) et incompatible avec les shaderpacks. En revanche, une carte d'ombre couvrant les seules instances AXION est peu coûteuse (peu d'objets, une passe de profondeur) et apporte l'essentiel : auto-ombrage d'un véhicule, ombre d'un objet sur un autre, ancrage visuel au sol.

```text
- une texture de profondeur 1024² à 2048² (selon le niveau), FBO propre
- projection orthographique depuis la direction du soleil/lune vanilla, cadrée
  sur l'AABB des instances AXION visibles, avec marge et quantification de la
  position pour éviter le scintillement
- rendu de profondeur : seules les instances SHADOW_CASTER, LOD réduit d'un cran,
  au plus budgets.max_shadow_instances (défaut 128)
- application : PCF 3x3 (Q-2), PCF 5x5 avec bruit bleu (Q-3+), biais de pente
- ombre de contact : un quad projeté sous l'assembly, dimensionné par l'AABB,
  toujours actif à partir de Q-1, et seul mécanisme au niveau Q-1
- l'ombre AXION est appliquée sur les objets AXION et sur un quad de réception
  au sol optionnel (render.shadow_ground_quad, défaut vrai), jamais sur les
  blocs vanilla eux-mêmes
```

- R-1540 : la passe d'ombre est **désactivée** en backend `VANILLA_CONSUMER` (le shaderpack fournit ses propres ombres) et aux niveaux `Q-0`.
- R-1541 : la passe d'ombre restaure intégralement l'état GL et le FBO vanilla (R-1505).
- R-1542 : budget `render.shadow_ns` inclus dans le budget de frame ; dépassement → réduction de résolution puis retour à l'ombre de contact seule.

## 19.9 Effets intégrés (C-83)

**Tone mapping (STABLE).** Le shading est calculé en linéaire HDR interne ; la sortie applique un opérateur de tone mapping (`ACES` approché ou `Reinhard` étendu, configurable) puis la correction gamma, calibré pour que les surfaces neutres correspondent exactement au rendu vanilla d'une texture équivalente. Cela évite le clipping des spéculaires et des émissives sur un framebuffer LDR (H-10).

- R-1550 : la calibration est vérifiée par un test d'image : une surface diffuse blanche AXION sous éclairage vanilla donne la même valeur de pixel qu'un bloc blanc vanilla, à 2 LSB près (T-927).

**Réflexions en espace écran — SSR (EXPERIMENTAL).** Utilise la texture de couleur et de profondeur du framebuffer principal (H-11), en marche de rayon à pas fixe avec raffinement binaire, uniquement sur les fragments dont `roughness < render.ssr_max_roughness` (défaut 0.25) et `metallic > 0.5`.

- R-1560 : SSR est `EXPERIMENTAL`, désactivé par défaut, niveau `Q-4` uniquement, désactivé automatiquement en backend vanilla et en présence d'un shaderpack. Ses artefacts (bords d'écran, occultations) sont documentés. En cas d'échec du rayon, le résultat retombe sur la sonde d'environnement — donc **jamais** de pixel noir.
- R-1561 : SSR est **implémenté**, pas seulement spécifié (R-003), et couvert par T-928.

**Hors périmètre.** Bloom, DOF, motion blur, et tout post-processing plein écran : ils modifieraient l'image entière, donc le rendu vanilla, ce qui est non additif et entre systématiquement en conflit avec les shaderpacks.

## 19.10 Passes de rendu

```text
PASSE 0  SHADOW      FBO propre, depth only, instances SHADOW_CASTER
PASSE 1  OPAQUE      depth write on, blend off, tri par (programme, matériau, mesh)
PASSE 2  CUTOUT      depth write on, discard par alpha
PASSE 3  DECALS      lecture de profondeur, blend, projection en espace objet
PASSE 4  TRANSLUCENT depth write off, blend, tri arrière-avant strict
PASSE 5  EMISSIVE    additif, éléments marqués EMISSIVE
PASSE 6  DEBUG       lignes et formes
```

- R-1570 : passes 0 au stage `AFTER_SKY` ; 1, 2, 3, 5 au stage `AFTER_ENTITIES` ; 4 au stage `AFTER_TRANSLUCENT_BLOCKS` ; 6 au stage `AFTER_PARTICLES`.

## 19.11 Transparence

- R-1580 : tri des translucides en natif, par distance au carré ; deux instances translucides qui se recouvrent dans l'axe de vue ne sont jamais regroupées.
- R-1581 : le tri **intra-mesh** des triangles translucides n'est pas effectué (coût prohibitif) ; la documentation recommande de séparer les surfaces translucides en meshes distincts. Limite explicite.

## 19.12 Budgets de rendu et dégradation

Ordre de dégradation côté rendu (chaque palier journalisé, réversible avec hystérésis) :

```text
1. SSR désactivé
2. parallax désactivé
3. résolution d'ombre réduite, puis ombre de contact seule, puis aucune ombre
4. occlusion culling : résolution réduite, puis désactivé
5. sonde d'environnement : intervalle de reconstruction allongé, puis SH seule
6. déformation : niveau réduit d'un cran (résidus, puis élastique)
7. décalques : nombre réduit
8. biais de LOD +1, puis +2
9. distance de rendu AXION réduite par paliers de 16 blocs
10. nodes de détail et d'intérieur masqués
11. instances skinnées réduites (pose de repos au-delà)
12. plafond d'instances rendues (les plus proches d'abord)
```

## 19.13 Tests de rendu

```text
T-470  rendu vanilla inchangé (comparaison d'images, tolérance 0)
T-471  aucune erreur GL sur 10 000 frames
T-472  état GL et FBO restaurés après chaque passe
T-473  aucun appel GL hors du render thread
T-474  assembly visible, orientée, éclairée
T-475  LOD aux distances attendues ; T-476 transparence ordonnée
T-477  instancing : 200 copies en <= 3 draw calls
T-478  chemin non instancié visuellement équivalent, sur une scène endormie qu'aucune copie ne
       quitte d'une image à l'autre (A294)
T-479  échec de compilation de shader -> bascule vanilla
T-480  Iris actif -> backend vanilla, objets visibles et éclairés par le shaderpack
T-481  bascule de backend à chaud sans fuite GPU
T-482  ombre de contact présente et dimensionnée
T-483  changement de resource pack : ressources reconstruites
T-484  budget GPU dépassé -> dégradation par paliers, journalisée
T-485  100 assemblies visibles : draw calls et triangles mesurés et bornés
T-900  PBR : métal, vernis, plastique visuellement distincts et stables
T-901  déformation visible en backend vanilla, géométrie identique au backend
       natif aux tolérances de quantification près
T-902  plafonds CPU du backend vanilla respectés
T-903  pool de pages de déformation : pas de fuite après 10 000 cycles
T-904  compilation de variantes à la demande sans à-coup mesurable
T-905  cache binaire de shaders valide et invalidé au changement de pilote
T-906  culling stable, sans scintillement
T-907  chemin indirect (GL 4.3) visuellement identique au chemin instancié
T-908  skinning + déformation combinés corrects (comparaison CPU)
T-909  overlay de lattice de déformation
T-910  variante non déformée : coût GPU par sommet mesuré identique à celui d'un
       asset non déformable équivalent (B-25), et lectures de champ à zéro
T-911  8 lectures TBO par sommet déformé (compteur d'instrumentation)
T-912  pages dirty seules uploadées
T-913  plafond de pages par frame respecté, écart d'une frame au plus
T-914  décalques projetés correctement sur surface déformée
T-915  atlas de décalques, éviction correcte
T-916  usure visible et cohérente avec les canaux
T-917  ombre AXION : auto-ombrage d'un véhicule
T-918  ombre AXION : pas de scintillement au déplacement
T-919  ombre désactivée sous shaderpack
T-920  sonde d'environnement : métal reflète le ciel, change avec l'heure
T-921  sonde : coût borné, reconstruction espacée
T-922  objet en grotte reste sombre (lightmapFactor)
T-923  occlusion : objet derrière un mur non dessiné
T-924  occlusion : budget respecté
T-925  occlusion conservative : aucun faux positif sur 10 000 cas aléatoires
T-926  occlusion désactivée -> image identique, seulement plus de draw calls
T-927  tone mapping calibré sur le rendu vanilla (2 LSB)
T-928  SSR : reflet plausible, repli sur la sonde si le rayon échoue
T-929  SSR désactivé automatiquement sous shaderpack et en backend vanilla
```

---

# PARTIE 20 : MATÉRIAUX DE RENDU, DÉCALQUES, USURE ET ÉTATS DE SURFACE

## 20.1 États visuels

Le renderer distingue les états suivants, **sans variante de mesh obligatoire** :

| État | Mécanisme visuel |
|---|---|
| intact | matériau nominal |
| rayé | canal `scratch` → rugosité accrue, albédo légèrement éclairci, normal map de rayures modulée |
| sale | canal `soil` → mélange vers une couleur de saleté, rugosité accrue, réflexions atténuées |
| oxydé | canal `rust` → mélange vers une texture de rouille, métallicité réduite |
| brûlé | canal `burn` → assombrissement, rugosité maximale, émissive résiduelle si actif |
| légèrement déformé | déplacement du champ + accentuation des normales par le gradient |
| fortement déformé | idem + `damage_tex` canal G modulé par `max_strain` local |
| cassé / déchiré | matériau de bord déclaré, arêtes vives |
| détruit | variante de mesh `destroyed` ou masquage |
| détaché | rendu comme une assembly indépendante |

- R-1590 : les canaux d'usure et la déformation modulent des **paramètres de matériau**, ce qui produit une transition continue et évite la multiplication des textures. Les textures de dommage (`damage_tex`) sont facultatives ; en leur absence, une modulation procédurale par défaut est appliquée.
- R-1591 : `max_strain` local est reconstruit dans le fragment shader depuis le gradient de déformation (`||F - I||`), sans donnée supplémentaire.

## 20.2 Décalques (C-69)

```text
- projection en ESPACE OBJET : chaque décalque est un disque orienté défini par
  (centre local, normale, rayon, rotation, index d'atlas, intensité, type)
- rendu : passe dédiée, lecture de la profondeur, reconstruction de la position
  monde, transformation en espace de part, test d'appartenance au disque,
  puis échantillonnage de l'atlas
- LE DÉCALQUE SUIT LA DÉFORMATION : la position locale du fragment est
  dé-déformée par l'inverse approché du champ avant le test, ce qui fait qu'une
  rayure reste sur la tôle même quand la tôle s'enfonce
- au plus render.max_decals_per_assembly (64) et budgets.max_decals_frame (512)
- éviction : plus ancien et moins intense d'abord ; fondu de disparition
```

- R-1600 : l'inverse du champ est approché par une itération de Newton unique à partir de la position déformée. L'erreur est bornée et documentée ; elle est imperceptible pour les amplitudes autorisées.
- R-1601 : les décalques sont **client-only** dans leur représentation ; seuls les événements qui les créent et les canaux d'usure sont autoritatifs (R-681).
- R-1602 : un décalque de type `DENT_RING` est généré automatiquement autour d'un impact plastique significatif, ce qui accentue visuellement le cabossage sans coût géométrique.

## 20.3 Profils d'usure

```json
data/<ns>/axion/wear_profiles/painted_steel.json
{
  "schema": 1,
  "scratch_gain": 1.0, "soil_gain": 0.6, "burn_gain": 1.0, "rust_gain": 0.2,
  "scratch_decay": 0.0, "soil_decay": 0.25,
  "decal_atlas": "axion:decals/metal",
  "rust_requires_scratch": true
}
```

- R-1610 : `rust_requires_scratch` illustre la composition : la rouille n'apparaît que là où la peinture est entamée. C'est une règle de données, pas de code.

## 20.4 Budgets

| Ressource | Budget | Surcharge |
|---|---|---|
| Décalques par assembly | 64 | éviction |
| Décalques par frame | 512 | les plus lointains ignorés |
| Atlas de décalques | 2048² | refus de nouvelles entrées à la compilation |
| Zones d'usure par part | 32 | agrégation |
| Coût de la passe de décalques | inclus dans le budget de frame | passe désactivée au niveau `Q-1` |

**Tests.** T-870..T-879, T-914..T-916.

---
# PARTIE 21 : CLIENT / SERVEUR ET NETWORKING

## 21.1 Modèle d'autorité

```text
SERVEUR (autoritatif)                        CLIENT
 - simulation physique                        - interpolation des snapshots
 - impacts, dommage, déformation plastique    - reconstruction déterministe de
 - intégrité, rupture, détachement              la déformation depuis les impacts
 - usure quantifiée                           - déformation élastique visuelle
 - validation des entrées                     - décalques, particules VISUAL
 - décision de spawn/despawn                  - prédiction du seul véhicule piloté
                                              - aucune autorité, jamais
```

- R-1620 : le serveur ne fait jamais confiance au client, y compris en solo (serveur intégré, même code). INV-02, INV-17.

## 21.2 Canal et protocole

```text
Canal Forge : SimpleChannel "axion:main"
Version de protocole : "AXION-1"
```

- R-1630 : AXION est **requis des deux côtés**. Un client sans AXION ne peut pas rejoindre un serveur avec AXION : les entités AXION ne pourraient être ni représentées ni simulées, et toute dégradation produirait des entités fantômes.
- R-1631 : la version de protocole est indépendante de la version du mod et n'est incrémentée qu'en cas de rupture.

## 21.3 Handshake

```text
S2C_Handshake :
  protocol_version u16 | sim.fixed_dt f32 | sim.max_substeps u8
  physics.gravity f32  | snapshot_rate_hz u8 | interpolation_delay_ms u16   (gravité par défaut, R-1001)
  prediction_enabled bool | deformation_enabled bool
  deform_quant_policy u8  (politique de quantification, doit être identique)
  definitions_hash u64 | damage_sources_hash u64 | materials_hash u64
  det_kernel_version u32 | in_matrix bool | det_profile u64        (ADR-150 D4)
  content_mods u16 | content_mods × (mod_id str | version str)      (ADR-165 D2, protocole 7)
  controllers u16 | controllers × controller_id str  (triés : ceux que les definitions nomment, ADR-167 Q7)

C2S_Handshake (ADR-150 D4) :
  protocol_version u16 | det_kernel_version u32 | in_matrix bool | det_profile u64
  content_mods u16 | content_mods × version str     (dans l'ordre reçu ; vide si l'addon manque)
  missing_controllers u16 | missing_controllers × controller_id str  (ceux qu'il n'enregistre pas)
```

- R-1640 : si un hash diffère, le serveur envoie les données correspondantes (definitions, matériaux, sources de dégâts) compressées avant l'entrée en jeu. Les **assets** ne transitent jamais par le réseau : ils viennent des mods installés chez le client, qui les enregistrent ; un resource pack n'en remplace que l'apparence (ADR-162 D5, amendement A8). Le serveur exige donc du client chaque mod propriétaire d'une entrée de son contenu, dans la même version : un addon absent, ou d'une autre version, refuse la connexion avant l'entrée en jeu, par un message qui nomme chaque addon en cause, la version attendue et celle du client (ADR-165 D1 à D3, amendement A12). De même, un contrôleur de véhicule que les definitions du serveur nomment et que le client n'enregistre pas refuse la connexion en le nommant (ADR-167 Q7, amendement A15) ; le mod d'un widget du tableau de bord, d'une source ou d'un canal d'addon qu'elles nomment est exigé comme propriétaire de leur contenu (ADR-170 D6, amendement A20 ; R-1451 et R-1452, amendement A42). Un asset manquant d'un addon présent produit l'asset de secours et un avertissement, jamais une déconnexion.
- R-1642 : `prediction_enabled` porte `server.allow_client_prediction` : un client ne prédit que si le serveur le permet (ADR-168, amendement A19).
- R-1641 : `deform_quant_policy` garantit que les deux côtés quantifient identiquement. Une divergence de politique désactive la reconstruction et bascule sur les instantanés (mode dégradé, journalisé).

## 21.4 Paquets

| Paquet | Sens | Fréquence | Contenu |
|---|---|---|---|
| `S2C_Handshake` | S→C | login | 21.3 |
| `S2C_Registry` | S→C | login / reload | definitions, matériaux, sources, profils d'usure (zstd) |
| `S2C_AssemblySpawn` | S→C | apparition | definition, transform, états de parts, intégrités, **empreinte de champ + instantané compressé si déformée**, usure, attaches |
| `S2C_AssemblyDespawn` | S→C | disparition | handle, raison |
| `S2C_Snapshot` | S→C | `snapshot_rate_hz` | delta d'états des assemblies visibles |
| `S2C_Impacts` | S→C | à l'occurrence | **lot d'impacts arrondis**, un bloc par assembly (21.6 ; source de la reconstruction) |
| `S2C_DamageState` | S→C | au changement | états de parts, intégrités de liaisons, canaux d'usure modifiés |
| `S2C_Structural` | S→C | à l'occurrence | ruptures de liaisons, détachements (avec identifiant de la nouvelle assembly) |
| `S2C_DeformSnapshot` | S→C | resynchronisation | champ plastique quantifié d'une région, zstd |
| `S2C_Repair` | S→C | à l'occurrence | part, niveau, quantité |
| `S2C_Attachment` | S→C | à l'occurrence | création, rupture d'attache |
| `S2C_Correction` | S→C | à chaque tick où le véhicule piloté avance, au seul conducteur (ADR-168 D4) | état autoritatif complet de l'ensemble prédit, séquence appliquée, profondeur de la file des entrées, variables ; un véhicule ou un ensemble **figé** : une fois par seconde, la première aussitôt, une correction qui ne vise aucun véhicule (entité 0), à laquelle le client ferme sa prédiction (ADR-183 D3, A34) |
| `S2C_Event` | S→C | après le snapshot d'un tick qui a émis des événements vers ce joueur (protocole 13, ADR-174 D2, amendement A25) | les événements de contenu, dans l'ordre : entité, rang de l'événement dans la definition, valeur f64 ; `net.events_per_player_tick` au plus |
| `S2C_CustomData` | S→C | quand un joueur commence à suivre une assembly, puis après le snapshot d'un tick qui a changé des données envoyées (protocole 22, R-1667, ADR-190 D3, amendement A42) | par entrée : entité, espace de noms, présence, octets ; au plus 256 entrées et environ 32 Kio par tick et par joueur, dans son débit, sans perte |
| `C2S_Input` | C→S | une par tick, deux après une file trouvée vide, aucune pour en retenir une (ADR-168 D3) | entrées + numéro de séquence + octet de cadence |
| `C2S_Carried` | C→S | à chaque tick où le joueur est porté (protocole 21, ADR-185, amendement A36) | sa place sur l'assembly : identifiant réseau varint, corps u8, place dans le repère du corps 3 x varint zigzag au 1/256 de bloc |
| `C2S_Azimuth` | C→S | quand il change d'un pas, à la fin d'un tick, et une fois par seconde sinon, tant que le joueur est debout sur un siège (protocole 38, ADR-209, amendement A351) | l'azimut de son corps dans le repère du siège : identifiant réseau varint, siège u8, azimut u8 au 360/256 de degré |
| `C2S_Interact` | C→S | action | montée, descente, interaction, réparation demandée |
| `C2S_Ack` | C→S | par snapshot | dernier snapshot reçu, **empreintes datées des régions déformées des assemblies proches** (R-1677) |

- R-1650 : tout paquet reçu est validé (taille, bornes, cohérence, appartenance). Un paquet invalide est ignoré et journalisé ; il ne lève jamais d'exception dans le pipeline Netty (`E-5001`).
- R-1651 : taille maximale d'un paquet AXION : 32 KiB ; au-delà, fragmentation ordonnée.

## 21.5 Snapshots, quantification, delta

```text
Entrée d'assembly dans un snapshot :
  handle          varint
  flags           varint (champs présents ; 17 depuis le descripteur 24, u16 avant)
  position        3 x i32 quantifié 1/1024 bloc, en delta sur le dernier ack
  rotation        u48  quaternion "smallest three" (2 bits + 3 x 15 bits ; descripteur 23, protocole 37,
                  amendement A291) : pas symétriques autour de zéro, une composante nulle se rend exactement nulle
  lin_vel/ang_vel 3 x i16 quantifiés (optionnels)
  états procéduraux selon un descripteur déclaré et versionné
  modificateurs des paramètres (descripteur 6, protocole 8, amendement A15) : tick d'effet, puis
                  chacun dans l'ordre de sa pose — cause, paramètre, opération, origine,
                  quantité f64 bit pour bit (R-1086) ; puis les contrôleurs de véhicule
                  attachés par l'API, par identifiant, dans l'ordre de l'attache
  attaches (descripteur 8, protocole 12, amendement A21) : celles que l'assembly a posées,
                  rangées par socket — rang du socket et du type, autre assembly (son
                  identifiant réseau) et rang de son socket, ou point d'ancrage f64 ;
                  longueur et écart au millième de bloc, tension au newton ; puis ses
                  réglages en pleine précision (ADR-171 Q8) : identifiant, seuils de
                  force et de couple, cône, longueur, bornes et vitesse du treuil, f32
  état des nodes (descripteur 9, amendement A25) : ceux que les actions ont changés, rangés par
                  index — index, drapeaux (caché, émission, teinte, remplacé), émission f32,
                  teinte 3 x f32, index du remplaçant ; 256 au plus
  masque des couches (descripteur 10, amendement A25) : après chaque couche d'animation
                  jouée, le nombre de nodes de son masque puis leurs index, croissants ;
                  256 au plus, aucun : tous
  variables par siège (descripteur 11, amendement A25) : après le masque des variables
                  présentes, celui des variables par siège ; chacune porte le nombre de sièges
                  puis la valeur f32 de chacun, 16 au plus, au lieu de sa valeur
  capteurs (descripteur 12, amendement A25) : le nombre de capteurs déclarés, puis ce que
                  compte chacun ; 16 au plus
  énergie (descripteur 13, protocole 14, amendement A27) : l'état du véhicule passe de 9 à 11
                  octets, le carburant puis la batterie en rapport de leur capacité, u8 au 1/255
  usure des pneus (descripteur 14, protocole 15, amendement A27) : chaque roue passe de 4 à 5
                  octets, l'usure de son pneu en dernier, u8 au 1/255 ; le bloc ne change qu'à un cran
  route mouillée (descripteur 15, protocole 16, amendement A27) : l'état du véhicule porte le
                  mouillé sous lui, u8 au 1/255
  réserves (descripteur 16, protocole 17, amendement A33) : à la place du carburant et de la
                  batterie, les 4 réserves du véhicule sur leur capacité, u8 au 1/255
  moteurs électriques (descripteur 17, protocole 18, amendement A33) : l'état du véhicule passe à
                  30 octets : pour chacun des 4 moteurs, son régime i16 au pas de 2 tr/min puis sa
                  puissance i16 au dixième de kW
  entités portées (descripteur 18, protocole 20, amendement A35) : le nombre d'entités que
                  l'assembly porte, puis pour chacune son identifiant réseau varint, le corps u8
                  et sa place dans le repère de ce corps, 3 x varint zigzag au 1/256 de bloc ;
                  rangées par identifiant, 1024 au plus
  vitesses larges (descripteur 22, protocole 32, amendement A125) : une entrée dont une
                  composante de la vitesse linéaire sort de ±300 m/s (la pleine échelle de l'i16)
                  porte −32 768 dans son pas x, que le bornage ne produit jamais, et ses trois
                  composantes en f32 après ses six pas ; l'i16 reste au pas de 300/32 767 m/s
                  pour toutes les autres
  azimuts (descripteur 24, protocole 38, amendement A351) : le nombre d'occupants debout dont
                  l'azimut est connu, puis pour chacun son siège u8 et l'azimut de son corps dans le
                  repère de ce siège, u8 au 360/256 de degré ; sièges croissants
```

- R-1660 : la quantification est **déclarée par champ**, jamais implicite.
- R-1661 : delta par rapport au dernier snapshot **acquitté** (fenêtre de 32) ; sinon snapshot complet.
- R-1662 : fréquence adaptative par assembly : `HIGH` 20 Hz (pilotée par un joueur proche), `NORMAL` 10 Hz, `LOW` 2 Hz (endormie ou lointaine, débris), `NONE` hors `net.sync_radius` (96 blocs). Une assembly endormie qui porte des entités (R-1665) ou un occupant debout (R-1668) part à `NORMAL`.
- R-1663 : une assembly endormie et inchangée n'envoie **rien**.
- R-1664 : débit plafonné par joueur (`net.max_bytes_per_second_per_player`, défaut 32 KiB/s) ; au-delà, dégradation par priorité, jamais omission silencieuse.
- R-1665 : **ce que les autres voient d'une entité portée** (ADR-184, amendement A35, CAP-14). Le serveur dit dans les snapshots d'une assembly ce qu'elle a porté au tick — les joueurs d'abord, les autres entités dans la limite de `physics.carry_max_entities` — et leur place sur le corps ; une entrée ne le porte que changé depuis sa base. Un client autre que le porté dessine chacune à chaque image à cette place sur le corps qu'il dessine, interpolée au temps de rendu entre les deux descripteurs qui l'encadrent ; l'animation et l'orientation du corps d'un être vivant ne lisent que son mouvement sur lui ; plus listée, il revient à la position de Minecraft en 200 ms. La place d'un joueur est celle qu'il envoie (R-1666), quand elle sert.
- R-1666 : **la place qu'un joueur porté envoie** (ADR-185, amendement A36, CAP-14). Le client porté envoie à la fin de chaque tick sa place sur le corps qui le porte (`C2S_Carried`). Le serveur la diffuse au lieu de la sienne seulement s'il reconnaît lui-même le joueur porté par cette assembly et ce corps, si elle a été reçue il y a moins de cinq ticks, et si elle concorde avec la position qu'il a jugée, à `net.carry_tolerance` près, pour l'un des retards des poses gardées (segments entre retards voisins compris) ; sinon il garde la sienne, et compte la place non confirmée. Elle ne sert qu'au dessin chez les autres : jugement et portage restent ceux de R-716.
- R-1667 : **les données qu'un mod fait envoyer** (ADR-190 D3, amendement A42, CAP-11). `ContentRegistrar.registerSyncedData` fait envoyer aux clients ce que le mod écrit sous son modId dans les `CustomData` d'une assembly : à un joueur quand il commence à la suivre, puis après le snapshot du tick qui change ces octets, une fois par tick au plus ; la valeur la plus fraîche remplace celle qui attendait, et le débit du joueur (21.10) la retient sans la perdre. Seul le serveur écrit ; une écriture de plus de `net.max_synced_custom_bytes` octets est refusée sans rien changer, et une valeur plus grosse relue d'une sauvegarde reste gardée sans partir, journalisée. Chez le client, `Assembly.customData()` les lit en lecture seule et le `SyncedDataListener` du mod est prévenu de chaque changement, sur son thread principal, isolé comme un écouteur (`E-1012`). Le mod n'est pas exigé au handshake par ces données.
- R-1668 : **l'azimut d'un occupant debout** (ADR-209 tranche 7, amendement A351, CAP-80). Un occupant en pose `stand` tourne sur son siège, et l'azimut de son corps se réplique **dans le repère du siège**, jamais déduit de deux lacets du monde : celui du siège fait un demi-tour d'une image à l'autre quand son avant passe par la verticale, et celui du corps n'arrive que par le réseau, plus tard. Le client du joueur le tient — à l'horizon tenu, l'écart de son corps au lacet dont son siège l'a tourné ; en vue solidaire, le corps suit le regard dans le siège par la règle de Minecraft, à 50° au plus — et l'envoie (`C2S_Azimuth`). Le serveur le garde s'il vient de l'occupant du siège nommé, l'ignore et le journalise une fois sinon, l'oublie à la descente ; il tient lui-même celui d'un occupant qui n'est pas un joueur. L'entrée de snapshot porte la liste entière quand elle a changé depuis sa base. L'observateur l'interpole au temps de rendu, par le plus court chemin, et dessine le corps à `R · Ry(−azimut)` ; inconnu, le dessin d'avant. Il ne sert qu'au dessin : ni la visée, ni la collision, ni un canal de contenu ne le lisent. Tests : T-1150 à T-1155.

## 21.6 Réplication de la déformation (mécanisme central)

**Décision (ADR-018).** La déformation est répliquée **par événements et reconstruction**, pas par données.

```text
SERVEUR
  1. arrondit les impacts au format ci-dessous, applique les valeurs relues (R-292),
     produit le champ plastique quantifié
  2. envoie ces impacts arrondis aux clients dans le rayon de synchronisation
  3. joint périodiquement (toutes les net.digest_interval_ticks, défaut 40)
     une empreinte 64 bits par région déformée, datée de son last_seq (R-1677)

CLIENT
  4. rejoue les impacts reçus, dans l'ordre de seq, avec le noyau C-16
  5. obtient le même champ plastique, bit à bit (INV-14)
  6. renvoie ses empreintes dans C2S_Ack

RESYNCHRONISATION
  7. si le serveur constate une empreinte différente au même last_seq, il envoie un
     S2C_DeformSnapshot de la ou des régions divergentes (champ i8 zstd)
  8. le client applique l'instantané et repart de là
```

**Format d'un bloc d'impacts (R-1675, amendement A395), un par assembly dans `S2C_Impacts` :**

```text
S2C_Impacts  count varint, puis par assembly : identifiant réseau varint, longueur varint, bloc
bloc         count varint, puis par impact, little-endian :
  seq        varint           écart avec l'impact précédent du bloc, le premier avec 0 ; jamais nul
  region     varint
  flags      u8
  author     varint           identifiant d'entité, 0 : personne
  point      3 x varint zigzag  1/1024 m, espace de part, ±(2^20 - 1)
  normal     2 x i16          octaèdre
  shear      u8               part tangentielle de l'énergie, 1/255
  tangent    2 x i16          octaèdre ; absente quand shear vaut 0
  E_def      u24              flottant compact : les 24 bits hauts d'un f32
  sigma      u24              flottant compact
  R_eff      u24              flottant compact
  area       u24              flottant compact
```

- R-1670 : **aucune donnée par nœud de lattice ni par sommet n'est envoyée en régime normal** (INV-15). Le trafic de déformation est proportionnel au nombre d'impacts, pas à la complexité géométrique.
- R-1671 : un `S2C_DeformSnapshot` d'une région de 8³ nœuds pèse 1536 octets bruts, typiquement quelques centaines d'octets après zstd. Il est plafonné (`net.max_deform_snapshots_per_second`, défaut 4) et priorisé par proximité.
- R-1672 : un client qui rejoint en cours de partie reçoit l'instantané complet dans `S2C_AssemblySpawn`, jamais l'historique des impacts.
- R-1673 : les impacts sont émis en **lots** (un paquet par tick au plus, contenant tous les impacts de ce tick pour les assemblies visibles), avec un plafond `net.max_impacts_per_packet` (défaut 64) ; l'excédent est reporté ou remplacé par un instantané si le retard devient important.
- R-1674 : la réparation est répliquée de la même manière (événement `S2C_Repair`, reconstruction déterministe).
- R-1675 : un impact pèse 24 à 44 octets. Une valeur n'a qu'une écriture : un varint trop long est refusé. Aucune énergie n'est en demi-précision, qui plafonne à 65 504 J : le choc de référence, une tonne à 12 m/s, en porte 72 000. La part, la zone, les énergies totale, normale et tangentielle et la masse effective n'y sont pas : le client ne les lirait pas (ADR-232, amendement A395).
- R-1676 : l'ordre des `seq` est l'ordre d'application ; des trous sont normaux, un impact sans déformation ne partant pas. Chaque région garde le `seq` du dernier impact appliqué (`last_seq`), que tout instantané porte ; un impact qui ne le dépasse pas est déjà dans le champ et ne se rejoue pas (amendement A395).
- R-1677 : les empreintes sont **par région et datées** : `count varint`, puis par région, rangs croissants, `region varint | last_seq varint | digest u64`. À `last_seq` égal, deux empreintes différentes sont une divergence, et cette région seule est renvoyée ; à `last_seq` différent, un choc est en route et rien ne se conclut (amendement A395).

## 21.7 Interpolation client

```text
- tampon de snapshots, rendu à (temps_serveur_estimé - interpolation_delay_ms)
- position par Hermite (position + vitesse), rotation par slerp
- tampon vide -> extrapolation bornée à extrapolation_max_ms (250 ms) puis figement
- retour de snapshot -> correction douce sur 200 ms, ou téléportation si l'écart
  dépasse net.snap_threshold (2 blocs) x borne(vitesse / 20 m/s ; 1 ; 8)   (ADR-225 D2)
```

## 21.8 Prédiction et réconciliation

- R-1680 : la prédiction porte sur le **véhicule piloté et l'ensemble qui lui est attaché** ; les autres assemblies proches sont extrapolées au temps prédit, et leurs contacts sont corrigés par le serveur (amendement A5, CAP-37).
- R-1681 : le client prédit le mouvement, **jamais la déformation plastique** (INV-17). Un choc pendant la prédiction produit chez le client une déformation **élastique** provisoire ; le plastique n'apparaît qu'à la réception de l'impact autoritatif. L'écart est imperceptible (une frame ou deux) et cette règle supprime toute possibilité de dommage fantôme.
- R-1682 : réconciliation : historique de 64 entrées, rejeu depuis l'état serveur ; si le rejeu dépasse son budget (`net.prediction_replay_budget_ns`), le client accepte l'état serveur sans rejeu. La reprise se lisse à l'écran en 200 ms, ou se téléporte au-delà de l'écart de 21.7 : `net.snap_threshold` jusqu'à 20 m/s, puis en proportion de la vitesse de l'état rejoint, huit fois au plus (ADR-168 D5, ADR-225 D2, amendement A366).
- R-1683 : la prédiction est désactivable et automatiquement désactivée au-delà de `net.prediction_max_ping` (400 ms) (le ping du lien : de l'envoi de la dernière entrée arrivée au serveur à la réception de la correction qui le montre, l'attente dans la file du siège non comprise, une entrée déjà acquittée ne comptant plus ; amendement A385) ou si la part des 100 dernières corrections qui l'ont démentie (rejouées, ou acceptées sans rejeu) dépasse `net.prediction_max_corrections`. Une correction qui n'acquitte aucune entrée neuve ne compte pas dans cette part (amendement A352). Coupée par sa latence, elle se rétablit sous `net.prediction_reenable_ratio` × `net.prediction_max_ping` ; coupée par son taux, elle se retente 100 corrections plus tard (ADR-168 D8, amendements A18 et A19). Elle est aussi coupée tant que le véhicule, ou un membre de son ensemble, touche à l'état du serveur une section que R-640 rend pleine faute de chunk chez le client, ou en toucherait une d'ici le présent du client (sa vitesse × la latence) ; elle s'ouvre au tick où le chunk est là, et le pas où le véhicule naît au monde prédit porte toutes les tuiles qu'il occupe, au-delà de `world.tiles_per_tick` s'il le faut (amendement A320). Elle ne s'ouvre pas non plus tant que la definition d'une assembly à `net.prediction_proxy_radius` n'est pas compilée chez le client (amendement A295).
- R-1684 : le serveur applique une entrée par tick et par siège, dans l'ordre des séquences ; la file d'un client qui la règle (octet de cadence) ne rattrape qu'au-delà de 10 entrées, celle d'un autre au-delà de 2 ; immobile, une file rattrape aussi les entrées égales à celle qu'elle applique (ADR-168 D3, précision 6e).
- R-2413 : **à grande vitesse, le client ne change plus sa cadence** (ADR-168 D3, amendement A388, CAP-107). Une entrée retenue ou ajoutée déplace l'engin prédit du chemin d'un tick : 8 blocs à 160 m/s, 17,5 à 350. Dès que ce chemin passe `net.snap_threshold` (compté à l'échelle des distances), le client porte une fois sa file à deux entrées au plus bas, puis ne retient ni n'ajoute plus rien ; seul un gros excédent se retient encore. Il reprend ses ajustements sous la moitié de ce seuil.
- R-1685 : **la prédiction s'échauffe à la connexion** (ADR-195, amendement A49, CAP-53). À la première connexion à un serveur distant, un fil de fond de basse priorité initialise les classes du chemin de la prédiction, désignées par référence dans le code, et répète à blanc sa logique pure sur des données inventées. Il ne touche ni le contexte natif (R-450), ni le niveau, ni un objet vivant de Minecraft. Une faute se journalise une fois et ne change rien d'autre. Rien ne part sur une connexion en mémoire, qui n'a pas de monde prédit. Aucune option.

## 21.9 Sécurité réseau

- R-1690 : limitation de débit C→S (`net.max_packets_per_second`, défaut 40) ; abus soutenu → déconnexion. Les `C2S_Input`, les `C2S_Carried` et le reste (acquittements) se comptent chacun à part, sous le même plafond ; les `C2S_Azimuth` avec les `C2S_Carried`, un joueur étant porté ou passager, jamais les deux (amendement A351) ; un fragment se compte avec le reste (ADR-185 et ADR-186, amendements A36 et A37).
- R-1691 : toute donnée décompressée est bornée ; un `S2C_Registry` ou un `S2C_DeformSnapshot` malformé ne peut pas provoquer d'allocation non bornée.
- R-1692 : aucun paquet ne transporte de chemin de fichier, de nom de classe ou de donnée sérialisée Java.
- R-1693 : les `ImpactDesc` reçus par le client sont **validés et bornés** avant rejeu (énergie, aire, indices) ; un impact invalide écarte son bloc entier et déclenche une demande d'instantané (amendement A395 : les suivants, rejoués sans lui, donneraient un autre champ).

## 21.10 Budgets réseau

| Élément | Budget | Surcharge |
|---|---|---|
| Débit par joueur | 32 KiB/s | dégradation par priorité |
| Impacts par paquet | 64 | report ou instantané |
| Instantanés de déformation par seconde | 4 | priorisation par distance |
| États de dommage par tick | 128 | agrégation par assembly |
| Taille d'un paquet | 32 KiB | fragmentation |

## 21.11 Tests

```text
T-410  connexion, apparition, mouvement
T-411  bande passante mesurée sous le plafond
T-412  perte de 20 % : mouvement plausible
T-413  latence 200 ms : interpolation sans saccade
T-414  extrapolation bornée puis figement
T-415  prédiction : réponse immédiate du véhicule piloté
T-416  réconciliation : correction douce
T-417  entrée falsifiée -> ignorée
T-418  débit plafonné : dégradation, pas d'omission silencieuse
T-419  client sans AXION -> refus clair
T-420  registres synchronisés, hash vérifié
T-421  asset manquant côté client -> fallback visuel
T-422  paquet corrompu -> ignoré, pas d'exception Netty
T-423  100 assemblies + 10 joueurs : bande passante et CPU mesurés
T-424  reconnexion : état complet reçu, déformation incluse
T-425  1 heure, 20 joueurs simulés : aucune désynchronisation
T-823  reconstruction depuis les événements, sans instantané
T-824  divergence forcée -> instantané, convergence
T-825  audit de paquets : aucune donnée par sommet ni par nœud en régime normal
T-829  100 impacts par seconde sur 20 assemblies : trafic mesuré et borné
T-1104 départ du monde prédit (A320) : avant toute commande, le véhicule prédit reste à 5 cm au plus de celui du serveur, son
       chunk arrivant après lui ; `tools/campagne/prediction.py --loin 4096`, verdict DEPART. Un engin que le serveur lui-même
       déplace de plus de 5 cm avant l'appui (l'eau le balance) se juge au même pas : 5 cm au p90, dix acquittements au moins (A370)
T-1105 sol du monde prédit (A320) : une section pleine faute de chunk, sous le véhicule ou à un bloc de lui, retient la
       prédiction, une section vide ou chargée non ; le pas de la naissance porte toutes les tuiles occupées
T-1150 occupant debout au passage d'un pôle (A351) : boucle de 360° à 2° par image, à roulis 0° et 20°, le lacet du corps reçu
       en retard ; par l'azimut répliqué, le dessin tourne comme son siège à 0,01° près ; du lacet monde seul, il tourne de
       plus de 100° en une image (`OccupantRenderTest`)
T-1151 azimut à la source (A351) : en vue solidaire, il suit le regard dans le siège et ne bouge pas aux pôles ; la règle des
       50° de Minecraft, l'octet et le plus court chemin (`StandingAzimuthTest`, `OccupantRenderTest`)
T-1152 `C2S_Azimuth` (A351) : aller-retour, refus d'un message mal formé, plafond commun avec les places portées
       (`AzimuthNetTest`)
T-1153 azimut dans un snapshot (A351) : entier, en delta, retiré à la descente ; assembly endormie à `NORMAL` ; interpolation
       au temps de rendu (`AzimuthNetTest`)
T-1154 occupant debout vu d'un second client (A351), à deux processus de jeu : un véhicule boucle quatre fois, le joueur debout
       dedans derrière 100 ms de latence, à l'horizon tenu puis en vue solidaire ; son corps tourne de 3° au plus dans son
       siège en une image, à 3° au plus de son azimut ; `tools/campagne/portage.py --boucle horizon|solidaire`
T-1155 azimut au serveur (A351), en jeu : reçu du seul occupant du siège, publié debout, tu assis et descendu ; celui d'un mob
       est l'écart de son corps au siège (`SiegesGameTests`)
T-1190 calage du client et part de corrections (A352) : une volée de corrections qui n'acquittent aucune entrée neuve ne compte
       qu'une fois dans la part de R-1683 et ne coupe pas la prédiction (`CorrectionRateTest`)
T-1191 engin retenu au sol (A352) : l'appui d'un propulseur se juge au pas du serveur ; un pas de trop, un propulseur éteint ou
       une réponse vue après celle du serveur sont refusés (`ReponsePrediteTest`)
T-1192 appui d'un client calé (A352), à deux processus : client figé 1,5 s ou écran ouvert 15 ticks juste avant l'appui ; T-415
       réussit quand l'appui attend, échoue à tick fixe (`prediction.py --calage`, `--ecran`, `--appui-fixe`)
T-1193 charge portée prédite (A352), à deux processus : charge posée avant la montée puis changée en conduite ; le monde prédit
       pèse la masse annoncée à chaque pas et suit le serveur, vide ou chargé (`prediction.py --charge`, verdict CHARGE)
T-1197 seuil de téléportation et vitesse (A366) : un tick de décalage se lisse de 10 à 150 m/s sans que l'image recule, vingt se
       téléportent, un véhicule arrêté garde le seuil du réglage (`PredictedTrackTest`, `InterpolationTest`)
T-1201 un monde fermé en cours de partie se ramasse (A368, R-2411), en jeu : un monde créé après le démarrage, un engin de chaque famille
       (roues, deux roues, chenilles, rails, marcheurs, avion, hélicoptère, canoë, porté, pelleteuse) qui roule, un joueur assis, la fermeture dans l'ordre
       de l'arrêt du serveur ; le GC prend le monde, le natif rend les corps de l'engin, un monde sans engin en témoin ; échoue en disant la chaîne de références
       qui le retient (`FuiteDeMondeGameTests`, `ChaineDeReferences`)
T-1202 un monde fermé puis rouvert rend son engin (A368), en jeu : l'engin sauvegardé en roulant revient par son UUID avec un corps neuf, près de sa
       position, puis le monde rouvert se ramasse à son tour (`FuiteDeMondeGameTests.rouvrir`)
T-1203 le registre et la file oublient un monde (A368) : corps, assemblies mises de côté et attentes du monde fermé oubliés, ceux d'un autre monde gardés
       (`BodyLedgerTest`, `LoadQueueTest`)
T-1204 le sol cassé sous un marcheur au repos ne le porte plus (A370) : au natif, dalle retirée sous un quadrupède immobile, un sol un demi-bloc plus bas
       le reprend, sans sol il tombe ; en jeu, les blocs cassés sous lui (`MarcheursGameTests`)
T-1205 un joueur factice est emmené sans que les chunks le suivent (A370), en jeu : assis dans un véhicule posé deux fois sans tick de l'entité, il est à
       son siège et sa dernière section connue n'a pas changé (`SuiviDuVolGameTests`)
T-1206 après une correction, ce qu'une assembly prédite porte repart des poses du serveur (A370) : un véhicule arrêté que le serveur tient un
       centimètre plus loin ne donne aucune vitesse à ce qu'il porte ; le tick d'avant est celui que le serveur a dit, sinon le corps y remonte de
       ses vitesses ; deux ticks à la même séquence ne doublent pas la vitesse (`BodyTrailTest`)
T-1207 un engin dont chaque bande a un collider aussi long que son tracé (`ground_contact: false`) monte une marche de 0,25 à 1 bloc, et un
       mur l'arrête au châssis (A370, `tracks.rs`) ; en jeu, les deux exemples chenillés, à vide et chargés, montent une dalle d'un
       demi-bloc (`ExemplesChenillesGameTests`)
T-1208 un corps rapide posé au sol ne perd aucune part de pas aux jointures du sol (A371, R-645, `ccd_jointures.rs`) : caisse, coque au dessous
       relevé, bille, capsule, cylindre et cône, de 10 à 90 m/s, sur les six repères, entre tuiles et entre deux matériaux d'une tuile,
       face au même sol d'un seul tenant ; le trajet est identique au bit près selon l'ordre de pose ; un mur derrière une jointure,
       un sol mince et le creux entre un mur et un sol arrêtent toujours
T-1209 l'entité qu'un véhicule rapide emporte ne lui prend aucune part de pas (A371, R-614, `proxies.rs`) : passager au-dessus du toit, de masse finie ou
       infinie, de 10 à 43 m/s, toit qui remonte vers lui, véhicule qui monte ; une entité heurtée jusqu'à 200 m/s n'est jamais traversée
T-1210 l'avion d'exemple, au clavier, se pose d'où qu'il parte (A372, ADR-214), en jeu : le vol du GameTest `adr214`, décollage, virage et posé, joué
       aussi de départs décalés de 4 et 8 blocs, sous le même juge ; le posé ne tient pas à l'instant où le sol arrive (`AirGameTests`)
T-1211 ce qu'une assembly porte le reste à toute vitesse du corps (A373, R-716), en jeu : un porte-armure debout sur un véhicule, téléporté avec lui ou non,
       en chute libre, lancé à 30 et 80 m/s vers le haut, 40 vers le bas, 30 de côté, reposé au tick même de la téléportation : dans
       `Assembly.carried()` à chaque tick, à moins de 0,05 bloc de sa place ; sous une poutre à hauteur de sa tête, il est arrêté hors de
       la pierre et le véhicule file (`PortesEnVolGameTests`)
T-1212 l'objet d'un véhicule sur un rail qui monte (A376), en jeu : l'objet du wagonnet d'essai, utilisé au milieu d'une montée de 45°
       par un joueur, le pose sur sa voie, son dessus penché de la pente, sans dérailler ; pur : la pose cabrée et sa place
T-1213 l'inverseur au transfert (A377, `rails.rs`) : une rame en marche arrière qui passe d'une grappe à l'autre recule encore à
       l'accélérateur ; en jeu (T-1164 étendu), la copie que Minecraft fait d'elle dans une autre dimension garde l'inverseur
T-1214 le planificateur d'un engin seul (A378, `TrajectoryPlannerTest`) : très haut, les colonnes où il sera se demandent, et elles seules, en
       ligne droite comme sur une voie ; la marge du couloir reste vide (R-647)
T-1215 un engin sans joueur quitte la zone des joueurs (A378, R-612), en jeu : bail accordé, lancé une fois à 25 m/s, il vole 400 blocs de terrain
       neuf, un seul observateur resté au départ
T-1216 le même vol au-dessus du sol estimé (A378, R-649), en jeu : il ne s'arrête pas devant un chunk que rien ne demanderait
T-1217 un véhicule conduit une fois par un mod (`VehicleControl.drive`) roule 400 blocs sans joueur (A378), en jeu ; vert aussi avant
T-1218 un conducteur téléporté au loin garde son véhicule (A379, R-646, ADR-183), en jeu : le chunk d'une assembly qui porte un joueur est tenu
       tant qu'il est à bord et ne l'est plus un tick après sa descente ; huit véhicules et leurs conducteurs téléportés au même tick, chacun à son
       chunk d'arrivée, sont tous suivis quarante ticks plus tard, conducteur à son siège (`TeleportationGameTests`)
T-1220 une réserve se vide dans l'assembly attachée, au natif (A380, R-1079) : le total conservé, la place partagée à proportion, la limite de
       celle qui reçoit, l'éveil tant que ça coule et le sommeil ensuite, l'attache défaite ou rompue qui arrête tout, deux réservoirs
       aux mêmes bits quel que soit l'ordre des attaches, un versement mal formé refusé et compté (`feed.rs`, `alimentation.rs`)
T-1221 les versements d'une attache se résolvent des deux fiches (A380, R-1079) : contenus acceptés, sens, robinet à zéro, renommage, et
       seul un changement part au natif (`EnergyFeedsTest`, `FeedWireTest`)
T-1222 le réservoir largable, en jeu (A380, CAP-102) : attaché il verse et chacun pèse ce qu'il porte, le robinet le coupe, largué il garde
       son reste ; une tuyère tient sur lui ; déchargés et rechargés, le versement reprend (`ReservoirLargableGameTests`)
T-1223 une citerne remorquée remplit le véhicule pendant la conduite, à deux processus (A380, ADR-168) : le contenu prédit suit celui du
       serveur au même pas, à 0,01 unité près pour neuf acquittements sur dix (`prediction.py --citerne`, verdict `ALIMENTATION`)
T-1224 un véhicule et sa remorque prédits à 1 000 m/s, au natif (A381, CAP-107) : le monde prédit suit le serveur, et s'en
       écarte quand la remorque n'a pas reçu sa borne (`grande_vitesse_predite.rs`)
T-1233 un engin conduit par un vrai client à une vitesse donnée, à deux processus (A383, CAP-107, ADR-211 précision du 2026-12-27) : le
       monde prédit tient 95 % de V pendant cent ticks sans se couper ni téléporter, à 5 cm du serveur au même pas (neuf acquittements
       sur dix), la limite annoncée au client est V ; le terrain devant l'engin est mesuré des deux côtés, pas jugé (`prediction.py
       --vitesse V [--terrain-genere | --terrain-charge]`, verdict `VITESSE`, définition `axion:test/engin_rapide`). **Depuis A388,
       terrain généré d'avance : réussi trois passes sur trois à 160 et à 250 m/s, deux sur trois à 350 m/s** (échoué avant à toute
       vitesse au-delà de 100 m/s) ; à 350, la prédiction ne se coupe plus, mais un vol sur trois environ garde un arrêt bref de R-649 et ses téléportations.
T-1234 le coût de la composition des bornes de vitesse (A383, CAP-107, ADR-211 D9) : le plafond de la dimension, les causes forcées
       et `SpeedLimits.resolve`, par assembly et par tick, de 73 ns sans réglage à 0,4 µs avec quatre causes (JMH
       `SpeedLimitCost`, mesuré, pas jugé)
T-1235 le réservoir largué en vol, filmé (A383, CAP-102, ADR-229 précision du 2026-12-27) : un porteur sans pesanteur tient à trente
       mètres un réservoir attaché, lui verse son carburant, accélère, le largue ; le réservoir tombe de plus de 20 m, se pose et
       garde son contenu à 1e-6 près ; le film se juge lui-même (`./gradlew :axion-mod:runFilmLargage`, `termine.json`)
T-1236 le planificateur marque les colonnes d'une course avec joueur, et celles où l'engin passe (A384, `TrajectoryPlannerTest`) : un
       engin sans joueur n'en marque aucune à envoyer, une course en biais marque les colonnes qu'elle traverse
T-1237 le chunk est prêt à partir avant la vue (A384, R-646), en jeu : devant un joueur à bord, les colonnes du couloir sont au point où
       Minecraft peut les envoyer avant d'entrer dans sa vue, et la vue suit l'engin sans paquet du client (`SuiviDuVolGameTests`)
T-1238 l'engin tourne à chaque tick à 250 m/s (A384, R-646), en jeu : aucun tick perdu devant un chunk pas encore promu
T-1239 le couloir avance aussi vite que l'engin (A384, `TrajectoryPlannerTest`) : les demandes par tick et la file croissent avec la
       vitesse au-delà de 100 m/s, zéro reste zéro, les colonnes tenues gardent leurs bornes
T-1240 la latence qui coupe la prédiction est celle du lien (A385, R-1683, ADR-168 D8) : une rafale du client emplit la file du siège
       sans que le ping en bouge (relevé réel de la citerne, 100 ms par sens) ; une entrée réacquittée ou sautée ne vieillit pas la
       mesure ; un lien trop lent, ou un lien montant bloqué, passe toujours le plafond (`PredictionTest`)
T-1241 lire un corps ou un joint dans une vue ne relit pas la definition (A386, R-1770) : le lecteur relève les noms une fois ; ils
       restent connus quand le document a changé sous lui (`SourceReaderTest`)
T-1242 le verdict GEL de l'essai à deux processus compte à part les rejeux du gel et ceux du dégel (A387, ADR-183 D3) : aucun tant que
       la prédiction est fermée, au plus un par correction reçue au tick qui la rouvre (`RejeuxDuGelTest`)
T-1270 un tick chargé ne retarde pas le suivant (A388, R-2412, `ChunkGraceTest`) : l'échéance des chunks est l'heure du tick suivant, pas
       50 ms de plus
T-1271 une horloge en retard se rattrape et laisse toujours du temps aux chunks (A388, R-2412, `ChunkGraceTest`)
T-1272 un tick qui prend tout son temps garde l'échéance de Minecraft (A388, R-2412, `ChunkGraceTest`)
T-1273 l'échéance est ramenée dès qu'un joueur conduit, et pas avant (A388, R-2412), en jeu (`HorlogeConduiteGameTests`)
T-1274 une dimension dont la file de chunks est pleine ne reçoit qu'une colonne neuve par tick (A388, R-646, `TrajectoryPlannerTest`)
T-1275 à grande vitesse, la cadence prend sa marge une fois puis ne bouge plus, ni sur une file vide, ni pour sonder ; sous la moitié du
       seuil elle reprend (A388, R-2413, `InputPacingTest`, `InterpolationTest`)
T-1276 une rangée proche inachevée retient le couloir (A388, R-646, `TrajectoryPlannerTest`)
T-1277 jusqu'à 100 m/s, un joueur à bord ne fait demander les voisins d'une colonne qu'une fois son chunk là (A389, R-646,
       `TrajectoryPlannerTest`)
T-1278 un engin sans joueur, rapide, avance sur un terrain neuf pendant que des joueurs conduisent ailleurs, à 20 ticks par seconde (A389, A391, R-646, R-649), en jeu
       (`EnginSansPiloteGameTests`)
T-1279 le ticket d'une colonne absente, devant un engin lent conduit, reste au niveau d'un chunk complet (A389, R-646), en jeu
       (`EnginSansPiloteGameTests`)
T-1280 T-415 : la place du serveur avant l'appui est celle du même pas, pas du dernier état reçu (A390, `ReponsePrediteTest`)
T-1281 T-415 : un engin que l'eau balance se juge à son propulseur et au serveur, pas à la phase du balancement (A390,
       `ReponsePrediteTest`)
T-1282 T-415 : une entrée prédite un pas trop tard se voit sur un engin que l'eau balance ; un seul pas sauté, non (A390,
       `ReponsePrediteTest`)
T-1290 une vitesse imposée par un mod ne rompt pas l'attente de R-649, elle devient la course à reprendre (A391, `ImposedVelocityTest`)
T-1291 un mod qui redit sa vitesse à chaque tick : l'engin attend le terrain, le monde le suit toujours, il repart (A391, R-649), en jeu
       (`EnginSansPiloteGameTests`)
T-1292 la dernière échelle propre retirée dans une dimension sans échelle : l'échelle rapportée retombe à 1 et l'engin parcourt un bloc par mètre (A392, R-102,
       CAP-117, `echelle_assembly.rs`)
T-1293 le retrait d'une échelle propre laisse celle des autres assemblies de la dimension (A392, R-102, CAP-117, `echelle_assembly.rs`)
T-1294 l'exemption ou le retrait d'une assembly endormie rend 1 sans qu'elle se réveille (A392, R-102, CAP-117, `echelle_assembly.rs`)
T-1295 le retrait du réglage d'un membre d'un ensemble attaché rend 1 à tous ses membres (A392, R-102, CAP-117, `echelle_assembly.rs`)
T-1296 la visée à la souris pousse chaque commande du bon côté, dans sa limite, freinée par la rotation, et l'engin arrive sur la
       visée d'où qu'il parte (A393, R-1132, `AimRegulatorTest`)
T-1297 la visée franchit ±180° sans saut, garde son côté passée derrière, et braque à l'envers en marche arrière (A393, `AimRegulatorTest`)
T-1298 sur le dos elle remet à plat, à la verticale elle ne commande pas de roulis (A393, `AimRegulatorTest`)
T-1299 rejouées depuis un acquittement, les entrées de la souris redonnent l'axe au bit près (A393, `MouseInputTest`)
T-1300 `seats[].mouse` se compile, et chaque faute se refuse à son chemin (A393, R-1783, `SeatMouseSchemaTest`)
T-1301 la touche avant le périphérique, le périphérique avant la souris ; un axe `return` la suit et y reste (A393, `MouseInputTest`)
T-1302 l'avion d'exemple décolle et vole à la souris libre seule (A393, `ViseeGameTests`)
T-1303 une voiture prend le cap visé en avançant (A393, `ViseeGameTests`)
T-1304 la poursuite suit la visée, et un repère tombe où regarde la caméra (A393, `AimViewTest`)
T-1305 le curseur ne sort pas de son cercle, y reste ou revient, et sa zone morte rend zéro (A393, `StickCursorTest`)
T-1306 le curseur poussé au bord droit de son cercle tourne la voiture à droite ; recentré, elle va droit (A393, `ViseeGameTests`)
T-1310 jusqu'où le terrain devant un engin est prêt : distance au bord du premier chunk non suivi, horizon, vitesse nulle ou sous 0,5 m/s, ensemble, et la garde de R-649 inchangée sur 20 000 cas (A396, R-649, CAP-130, `TerrainAheadTest`)
T-1311 un engin lancé lit `terrainAhead` : la distance est celle que Minecraft donne chunk par chunk, un horizon plus court dit « prêt », rien n'est forcé (A396, R-649, CAP-130, GameTest `unEnginLitJusquOuLeTerrainEstPret`, écrit, non joué avant la recette de M6)
T-1320 disposition des types de M6 : taille, alignement et place de chaque champ ; natures d'impact au même bit en Java
       (A395, DM-12, DM-13, `dm/impact.rs`, `dm/deform.rs`, `BoundedImpactSpecsTest`)
T-1321 chaque élément de tampon fait l'aller-retour au bit près ; tronqué ou impossible, il est refusé (A395, R-272, idem)
T-1322 un flottant compact relu puis arrondi rend son code, croît avec lui, erreur d'au plus 2^-16 (A395, R-1675, `ax-det/tests/impact.rs`)
T-1323 une direction relue est unitaire à 1e-6, à moins de 0,01° ; les axes exacts ; les bits relus figés (A395, R-292, idem)
T-1324 un point de la grille se relit exactement ; hors de la plage, refusé (A395, R-1675, idem)
T-1325 ce que le client relit d'un bloc est au bit près ce que le serveur applique ; l'auteur n'y change rien ; octets
       figés ; toute région jusqu'à 65 534 (A395, R-292, R-1675, idem et `ax-net/tests/impact.rs`)
T-1326 72 000 J et 1 GJ, au bout d'une coque de 60 m, tiennent ; un choc droit n'exige pas de tangente (A395, R-1675, `ax-det/tests/impact.rs`)
T-1327 un bloc tronqué, altéré à chaque bit ou quelconque est refusé et nommé, sans panique ni allocation ; aucun impact hors
       bornes n'entre dans le noyau (A395, R-292, R-1691, R-1693, idem et `ax-net/tests/impact.rs`)
T-1328 un impact pèse 24 à 44 octets, 32 au plus en moyenne sur un véhicule de 8 m sans auteur (A395, R-1675, `ax-net/tests/impact.rs`)
T-1329 empreintes par région : aller-retour, refus, et un choc en route n'est pas une divergence (A395, R-1677, `ax-net/tests/digest.rs`)
T-1330 une carrosserie reçoit ses régions automatiques (volume pour le châssis, coques pour les panneaux), une région déclarée l'emporte, un panneau
       mince plie plus que son épaisseur (A397, R-591, R-1211, `ax-asset/tests/deform_compile.rs`)
T-1331 les LOD gardent la région et le poids de chaque sommet (A397, T-801, idem)
T-1332 les poids suivent le groupe de sommets, s'annulent aux bords tenus, et `no_deform` garde la pièce rigide (A397, T-802, idem)
T-1333 les bords soudés sont ancrés, le cœur reste libre, une pièce isolée n'a aucun ancrage, les faces déclarées s'ancrent (A397, T-803, idem)
T-1334 chaque point d'enveloppe est lié à un lattice qui le contient, retrouvé par interpolation ; `no_refit` n'est pas lié (A397, T-804, idem)
T-1335 une boucle de liaisons est un réseau valide, la hiérarchie de parts est acyclique, l'ordre les range toutes (A397, T-805, idem)
T-1336 la maille grandit sous la limite de taille, les pièces restent rigides au pire, avec avertissement ; `max_regions` (A397, T-806, idem)
T-1337 même asset, mêmes octets, sur plusieurs fils (A397, R-592, T-807, idem)
T-1338 les capacités sont des énergies et des forces par aire, jamais par volume ; l'option et les bornes ; une liaison déclarée n'est pas recalculée (A397, T-806b, idem)
T-1339 une coque de 60 m est pavée sans trou, ses coutures sont égales au bit, une couture altérée est refusée (A397, CAP-128, idem)
T-1340 le bilan d'énergie du tick contre un mur à 2, 5, 10, 20 et 40 m/s, de travers, avec rebond, à deux, en glissade, au repos (A398, T-831)
T-1341 la masse effective compte le bras de levier ; deux masses infinies ne s'échangent rien (A398, FM-30, T-830)
T-1342 l'indentation : dimensions, énergie nulle, faible, croissante, bornes, stabilité (A398, T-830b à T-830g)
T-1343 une pointe s'enfonce plus sur une aire plus petite, un choc étalé l'inverse (A398, T-833, T-830h)
T-1344 le partage de l'énergie : somme égale à un, le plus tendre prend plus (A398, R-1160)
T-1345 deux assemblies : la somme des deux côtés est l'énergie du contact, chacune nomme l'autre (A398)
T-1346 agrégation et plafond sans perte d'énergie, un impact au moins par assembly (A398, R-671, T-832, T-834)
T-1347 ordre et rangs indépendants de l'ordre d'arrivée (A398, R-670, T-835)
T-1348 1 GJ, énergie minimale, et chaque malformation rejetée et comptée (A398, R-672, R-673, R-1157)
T-1349 une charge tenue enfonce jusqu'à l'équilibre puis plus rien (A398, R-1180, CAP-126, T-846)
T-1350 les formules de la charge tenue (A398, R-1180)
T-1351 part, zone et région de chaque collider (A398, FM-32)
T-1352 l'auteur : qui mène, qui a poussé, l'oubli (A398)
T-1353 ni un client ni un solveur éteint n'en produisent (A398, INV-17)
T-1354 rang, cibles et creux suivent l'assembly d'une grappe à l'autre (A398)
T-1355 une chute se dit, un mur non (A398)
T-1356 la section des impacts de `SIM_OUT` 25 et l'opcode 137, des deux côtés de la frontière (A398, `ImpactReportTest`)
T-1357 une roue écrase ce qu'elle porte, à l'arrêt ne le ronge pas, et au-delà de trois charges marque l'engin (A398, CAP-125)
T-1358 une chenille écrase ce qu'elle porte, puis s'arrête de l'enfoncer (A398, CAP-125)
T-1359 une patte marque ce qu'elle foule, puis s'arrête (A398, CAP-125)
```

- T-415 (amendement A76) : le véhicule prédit a répondu quand sa position **horizontale** s'est écartée d'au moins
  0,25 mm de celle qu'il avait au tick de l'appui, au plus **un tick** après lui, la prédiction tenant la seconde qui
  suit. Le mouvement vertical ne compte pas : à l'appui, la conduite avance le véhicule de 0,5 à 0,6 mm, et le réveil
  d'un véhicule endormi le soulève de 1,9 mm sans que l'entrée y soit pour rien ; au repos, le bruit horizontal est de
  0,1 mm au plus (relevés du 2026-12-11, précision d'ADR-168). Joué par `tools/campagne/prediction.py`.
- T-415 d'un véhicule à propulseur, sans roue ni bande (amendement A352) : le déplacement se mesure le long de l'axe déclaré
  du premier propulseur, vertical pour un rotor, 0,04 mm au moins, au plus un tick après l'appui, ce propulseur prédit
  allumé. Quand la poussée ne libère pas l'engin au premier pas, au serveur non plus — un hélicoptère posé, dont le rotor
  doit porter le poids avant de le lever —, il a répondu si son propulseur est prédit allumé au tick qui suit l'appui, si
  l'engin prédit se dégage (5 mm le long de la poussée) au même pas que celui du serveur pour la même entrée, à un pas
  près, et si le joueur le voit avant que le serveur ne le dise.
- T-415 d'une hélice menée par un arbre (`drive: shaft`, amendement A370) : au pas de l'appui le moteur lance l'arbre, et l'hélice
  ne pousse qu'au pas suivant, au serveur comme au monde prédit. Deux ticks au plus, à condition que les deux mondes soient à
  0,04 mm l'un de l'autre à chacun de ces pas.
- T-415 d'un engin à propulseur **déjà en mouvement** le long de sa poussée à l'appui, de 0,04 mm par tick ou plus dans les
  vingt ticks d'avant — l'eau le balance — (amendement A390) : son déplacement dit la phase du balancement, pas la réponse. Il
  a répondu si le niveau prédit de son premier propulseur monte dans les ticks admis (un, deux pour une hélice d'arbre), avant
  que le serveur n'acquitte ce pas, et si les deux mondes sont, au même pas, à 0,04 mm l'un de l'autre au p90 de la seconde qui
  suit, sur dix acquittements au moins. Partout, la place du serveur « avant l'appui » est celle du pas d'avant l'appui ; le
  dernier état reçu, vieux de l'aller-retour, ne la remplace que pour un engin endormi, dont ce pas n'est pas acquitté.
- T-416 (amendement A366) : ce que D5 permet d'une image à l'autre se calcule du seuil de 21.7 à la vitesse horizontale du
  véhicule, au plus sa vitesse ; inchangé jusqu'à 20 m/s.
- L'appui de T-415 (amendement A352) attend un client prêt : aucun écran ouvert, la prédiction tenue et aucun arrêt de 250 ms
  entre deux ticks, quarante ticks de suite ; un client jamais prêt en une minute fait échouer la passe en disant pourquoi.

---

# PARTIE 22 : PERSISTANCE

## 22.1 Ce qui est persisté

| Donnée | Persistée | Forme |
|---|---|---|
| Definition appliquée | ✔ | id 64 bits |
| Transform monde, vitesses, sommeil | ✔ | quantifié |
| Santé, intégrité, étape, énergie absorbée par part | ✔ | 8 octets par part |
| Intégrité des liaisons structurelles | ✔ | 2 octets par liaison |
| **Champ plastique de chaque région déformée** | ✔ | i8 quantifié, zstd |
| Canaux d'usure par zone de surface | ✔ | 4 octets par zone |
| Décalques marquants | ✔ | au plus 16 par assembly |
| Parts détachées encore rattachées logiquement (dangling) | ✔ | liste |
| État du groupe motopropulseur | ✔ | compound |
| Attaches | ✔ | par identifiant d'assembly |
| Avancement d'une réparation en cours | ✔ | part, niveau, fraction |
| Blob personnalisé d'un mod tiers | ✔ | CBOR, plafonné |
| Occupants | ✘ | reconstruit par la monture vanilla |
| Champ élastique, vitesses de nœud | ✘ | dérivé, transitoire |
| Résidus par sommet | ✘ | reconstruits depuis le champ |
| Matrices, poses, palettes, contacts, îlots | ✘ | dérivé |
| État de particules | ✘ | dérivé (repos au chargement) |
| Débris séparés | configurable, faux par défaut | assemblies indépendantes |

- R-1700 : rien de dérivable n'est persisté. Le coût de sauvegarde est proportionnel à l'**état réel de dommage**, pas à la complexité géométrique.
- R-1701 : la taille totale du blob de persistance d'une assembly est plafonnée (`persistence.max_bytes_per_assembly`, défaut 64 KiB). Au-delà : les régions les moins déformées sont sous-échantillonnées avant écriture, en dernier recours les décalques et l'usure sont abandonnés (dans cet ordre), et l'événement est journalisé. **Le champ plastique n'est jamais abandonné.**

## 22.2 Format NBT

```text
axion:v         int      version du schéma (9 depuis l'amendement A336, 8 depuis l'amendement A122, 7 depuis
                         l'amendement A90, 6 depuis l'amendement A26)
axion:def       long
axion:pos       [double] 3        axion:rot  [float] 4
                         (le Pos de l'entité fait foi : relue ailleurs, ses corps sauvegardés la suivent ; ADR-183,
                         correction du 2026-11-27, amendement A34)
axion:lvel      [float]  3        axion:avel [float] 3
axion:flags     int      bit 0 : endormie ; bit 1 : moteur tournant (ADR-198, amendement A54) ; les autres réservés
axion:body_names list    le nom du node racine de chaque corps secondaire sauvegardé (ADR-175 D1, amendement A26)
axion:joint_names list   le nom de chaque joint sauvegardé, dans le même ordre (idem)
axion:joint_motors byte[] la position du moteur commandé de chaque joint, f32, dans le même ordre, NaN sans ;
                         absente tant qu'aucun n'en a (R-636, amendement A122)
axion:joint_commands compound  la commande de l'API sur chaque moteur de joint, par nom, absente sans elle
                         (R-637, amendement A166)
axion:legs      byte[]   la marche d'un marcheur : 56 octets, puis 88 par patte, au repère du corps porteur ; absente sans
                         pattes (ADR-219 D8, R-1131, amendement A336)
axion:leg_names list     le nom de chaque patte de axion:legs, dans le même ordre ; axion:leg_gait  string  l'allure tenue,
                         absente sans elle (idem)
axion:rev       int      révision de la definition à laquelle l'état a été écrit ; axion:sha  string  empreinte
                         SHA-256 de son contenu (ADR-175 D3, amendement A26)
axion:parts     byte[]   12 octets par part : stage, flags, health u8, integrity u8,
                         absorbed f32, deform_max f32 (amendement A395 : en f16, l'énergie plafonnait à 65 504 J)
axion:links     byte[]   2 octets par liaison : integrity u8, flags u8
axion:deform    byte[]   blob binaire : nombre de régions, puis par région
                         (voir 22.3)
axion:wear      byte[]   4 octets par zone de surface
axion:decals    byte[]   décalques marquants (16 octets chacun)
axion:dangling  list     parts détachées encore rattachées
axion:attach    list     attaches (uuid distant, type, sockets)
axion:repair    compound réparation en cours
axion:power     compound
axion:custom    byte[]   CBOR, optionnel
axion:vars      compound valeur de chaque variable persist, par nom (amendement A10) ; une variable
                par siège, un compound de ses sièges par nom (amendement A25)
axion:params    list     modificateurs posés sur les paramètres, dans l'ordre de leur pose :
                         cause, paramètre, opération, quantité (R-1086, amendement A15)
axion:ctrls     list     contrôleurs de véhicule attachés par l'API, dans l'ordre de l'attache
axion:energy    compound contenu de chaque réserve d'énergie déclarée, par son nom, en double ; au schéma
                         de definition 7, fuel et battery (ADR-176 D3, R-1089, amendement A27 ; ADR-182 D6,
                         R-1093, amendement A33)
axion:wheels    compound usure du pneu de chaque roue, par nom de roue (le node), en double de 0 à 1 ;
                         absente si aucun pneu n'est usé (ADR-176 D4, R-1072, amendement A27)
axion:retractions compound position de chaque roue escamotable, par nom de roue, en double de 0 à 1 ; absente si toutes
                         sont sorties ; relue, posée au natif avant le premier pas (ADR-228, R-1077, amendement A382)
axion:thrusters compound niveau suivi de chaque propulseur direct, par nom, en double de -1 à 1 ; absente sans
                         propulseur ; relu, posé au natif avant le premier pas (ADR-204 D8, R-1097, amendement A90)
axion:loads     compound masse que l'API tient sur chaque charge portée, par nom, en double (kg) ; absente sans
                         elle ; clé optionnelle du NBT 8 (ADR-217 D7, R-1102, amendement A137)
axion:ballasts  compound niveau de chaque ballast, par nom, en double de 0 à 1 ; absente sans ballast ; relu, posé
                         avant le premier pas ; clé optionnelle du NBT 8 (ADR-213 D7, R-642, amendement A154)
axion:frozen    byte     vrai tant que l'assembly est figée ; absente sinon (ADR-183 D3, amendement A34)
axion:freeze_causes list  les causes du gel, des textes `espace:chemin`, dans l'ordre de leur pose, seize au plus ;
                         absente sans gel ; sans elle, `axion:frozen` se relit comme `axion:admin` (ADR-183, K, A38)
axion:render_distance double  distance de dessin de l'instance, en blocs ; absente : celle de la definition
                         (ADR-194, R-1786, amendement A48)
axion:lod_bias  int      biais de LOD de l'instance, de -2 à 3 ; absente : celui de la definition (R-1786, A48)
axion:vmax      compound vitesse maximale forcée par chaque cause de l'API, en m/s ; absente sans elles
                         (ADR-211 D4, R-180, amendement A125)
axion:dscale    compound échelle des distances propre posée par chaque cause de l'API, `{scale, axes, near,
                         far}` ; absente sans elles (ADR-207, R-102, amendement A181)
axion:scale_cause string qui a demandé l'échelle de l'instance, `espace:chemin` ; absente tant que personne ne l'a
                         changée ; mal formée, elle se lit comme absente (ADR-201 D3, R-635, amendement A65)
axion:atts      list     attaches que l'assembly a posées : socket, autre assembly (UUID), son socket et la
                         révision de sa definition à laquelle ce nom vaut (ADR-179, amendement A30), ou bloc
                         d'ancrage ; type, longueur, mod (ADR-171 D7, R-692, amendement A21) ; la consigne
                         d'un treuil donnée par l'API, tant qu'elle tient (`target`, amendement A53)
axion:nodes     compound état des nodes que les actions ont changé, par nom : caché, émission, teinte ; un
                         node que la definition ne nomme plus garde l'état lu (ADR-174 D3, amendement A25)
                         (R-1086, amendement A15)
```

- R-1710 : le schéma est versionné ; une version **supérieure** rend l'assembly inerte **sans perte** (les octets sont conservés et réécrits tels quels). Une version inférieure est migrée par une fonction explicite et testée.
- R-1711 : AXION n'écrit rien en dehors du NBT de ses propres entités, du NBT de ses `BlockEntity`, de `<gameDir>/axion/` (INV-10) et, dans les données persistantes d'un joueur assis, des clés `axion:seat` et `axion:seat_assembly`, retirées à sa descente (ADR-158 ; amendement A64). Un unique `SavedData` `axion_registry` conserve le jeton du journal latéral du monde (22.5.2, ADR-153 D6) ; son absence est tolérée : un jeton neuf est tiré, et le journal existant est mis de côté, intact. Les attaches se sauvegardent dans le NBT des entités (`axion:atts`, ADR-171 ; amendement A81).

## 22.3 Sérialisation du champ de déformation

```text
Par région déformée :
  index u16 | res u8[3] | quant_step f32 | flags u8 | last_seq u32
  données : node_count * 3 octets i8, compressés zstd niveau 3
Optimisation : les régions dont tous les nœuds sont nuls ne sont pas écrites.
```

`quant_step` en `f32` et `last_seq` : amendement A395. Le pas arrondi en `f16` aurait rendu d'autres déplacements, contre R-1721.

- R-1720 : la sérialisation est effectuée **en natif** (C-42) et transmise à Java comme un blob opaque, ce qui évite toute traversée FFI par nœud.
- R-1721 : au chargement, le champ est restauré tel quel, sans rejeu d'impacts : le rechargement est donc exact et instantané (T-828).
- R-1722 : ordre de grandeur documenté et **mesuré** par B-24, jamais affirmé sans mesure.

## 22.4 Chargement et déchargement de chunk

```text
chunk chargé   -> AxionEntity désérialisée, assembly créée ENDORMIE,
                  champ de déformation restauré, colliders refités une fois,
                  réveil si un joueur est proche
chunk déchargé -> assembly détruite côté natif, état écrit dans le NBT
dimension déchargée -> monde physique détruit ; corps rendus, registres vidés : le monde se ramasse (R-2411)
```

- R-1730 : la création au chargement ne bloque pas le thread autoritatif au-delà de `persistence.max_load_ns_per_tick` (défaut 500 µs) ; l'excédent est mis en file. La file fait quatre créations par tick au moins, même au-delà de ce budget et de `budgets.submit_ns` (R-280), pour qu'une rafale apparaisse à 80 corps par seconde au moins ; ce qui ne se crée pas (retiré, asset attendu) reste sous le budget, quatre éléments au moins (ADR-192 D9, amendement A44). Ce qui attend — son sol (C-38), sa definition compilée — garde son tour : il repasse devant ce qui n'a pas encore été vu, pour qu'un appui arrivé avant ce qui est posé dessus se crée avant lui ; seul un tick qui n'a rien pu créer le remet en fin de file, et seul le temps réellement pris borne la revue des attentes (amendement A132). Le refit initial de collider est compté dans le budget de refit.

## 22.5 Compatibilité de sauvegarde et retrait du mod

### 22.5.1 Constat technique

Lorsqu'un monde est chargé **sans** AXION, Minecraft rencontre des entités et des
`BlockEntity` dont le type n'est pas enregistré. Le comportement vanilla est de
**les ignorer au chargement du chunk** ; si ce chunk est ensuite sauvegardé, les
données correspondantes ne sont pas réécrites et sont donc perdues. Ce
comportement appartient à Minecraft, pas à AXION, mais AXION ne peut pas se
contenter de le constater : il doit rendre la perte **récupérable**.

### 22.5.2 Journal latéral (side-car)

- R-1743 : AXION maintient un **journal latéral** hors du monde, dans
  `<gameDir>/axion/world/<worldId>/assemblies.<n>.journal`, où `worldId` est un
  hachage stable du chemin du niveau et de sa graine. Il contient, pour chaque
  assembly et chaque bloc AXION persistant : identifiant, dimension, position,
  definition, et le blob de persistance complet (22.2), avec magic, version de
  schéma et CRC.
- R-1744 : le journal est écrit **de façon incrémentale** au même moment que la
  sauvegarde du monde, par segments append-only compactés périodiquement. Son
  écriture est budgétée (`persistence.journal_ns_per_tick`, défaut 200 µs) et ne
  bloque jamais le thread autoritatif.
- R-1745 : le journal est un **filet de sécurité**, jamais la source de vérité.
  Tant que l'entité existe dans le monde, c'est son NBT qui fait foi. Le journal
  n'est consulté que pour les assemblies dont l'entité a disparu sans événement
  de suppression explicite.
- R-1746 : le journal respecte INV-10 : il est hors du monde, et son absence
  n'empêche jamais le chargement ni le jeu. Sa taille est plafonnée
  (`persistence.journal_max_bytes`, défaut 256 MiB) avec compactage puis éviction
  des entrées les plus anciennes, journalisée.

### 22.5.3 Matrice de comportement (normative)

| # | Situation | Comportement | Données |
|---|---|---|---|
| 1 | **Monde chargé sans AXION** | Minecraft ignore les entités et `BlockEntity` AXION ; le monde se charge, se joue et se sauvegarde normalement | le NBT des entités peut être perdu par vanilla ; le **journal latéral subsiste** dans `<gameDir>/axion/`, intact |
| 2 | **Definition AXION supprimée, mod présent** | l'assembly est chargée **inerte** : pas de physique, pas de rendu, pas de dommage, **NBT réécrit à l'identique** ; message une fois par definition | aucune perte ; réapparition de la definition = retour à la normale |
| 3 | **Monde rechargé après réinstallation d'AXION** | les assemblies dont l'entité a survécu reprennent depuis leur NBT ; celles dont l'entité a disparu sont **restaurées depuis le journal** si le `worldId` correspond, à leur position et dimension enregistrées, en état endormi, avec un rapport listant les restaurations | restauration complète, déformation et structure incluses |
| 4 | **Asset visuel absent** (resource pack retiré) | l'assembly reste simulée et persistée ; le rendu utilise `axion:builtin/missing` ; avertissement unique | aucune perte ; **jamais** de déconnexion ni de suppression |
| 5 | **Entité/assembly dont le mod fournisseur de contenu est absent** (definition d'un mod tiers) | identique au cas 2 : inerte, préservée, restaurable | aucune perte |
| 6 | **Mode `DISABLED`** (natif absent, ABI incompatible) | assemblies chargées inertes, NBT réécrit à l'identique, journal non mis à jour | aucune perte (R-410) |

- R-1740 : un monde créé avec AXION est **toujours chargeable sans AXION**, sans
  erreur bloquante et sans corruption. Vérifié par T-435 et T-713.
- R-1741 : le retrait puis la réinstallation d'AXION restaure les assemblies avec
  leur déformation, leur structure, leur usure et leurs attaches : depuis le NBT
  si l'entité a survécu, **sinon depuis le journal latéral**. Vérifié par T-713 et
  T-713b.
- R-1742 : une definition supprimée rend les assemblies concernées **inertes mais
  préservées**, jamais supprimées automatiquement. Seule une commande explicite
  (`/axion remove`) les supprime.
- R-1747 : AXION ne supprime **jamais** silencieusement une donnée persistante.
  Toute suppression est soit demandée explicitement, soit imposée par un plafond
  déclaré, et elle est journalisée avec sa cause.
- R-1748 : la restauration depuis le journal est **idempotente** et refuse de
  créer un doublon : une assembly dont l'identifiant est déjà présent dans le
  monde n'est jamais recréée.
- R-1749 : la règle R-1630 reste inchangée : **AXION demeure obligatoire côté
  client pour se connecter à un serveur AXION.** Rien dans cette section ne rend
  le mod optionnel en réseau ; il ne s'agit que de la survie des données locales.

## 22.6 Tests

```text
T-430  transform et vitesses préservées
T-431  états de parts et intégrités préservés
T-432  blob personnalisé préservé, dépassement refusé proprement
T-433  version future -> entité inerte, données intactes après re-sauvegarde
T-434  migration v1 -> v2
T-435  monde chargé sans AXION puis rechargé avec : état identique
T-436  10 000 assemblies : temps de sauvegarde mesuré, pas de blocage
T-437  aucune écriture hors des emplacements autorisés (audit de fichiers),
       journal latéral inclus et situé hors du monde
T-713b RETRAIT PUIS RÉINSTALLATION AVEC PERTE D'ENTITÉS : monde joué sans AXION
       sur les chunks concernés, entités supprimées par vanilla, puis
       réinstallation : les assemblies sont restaurées depuis le journal latéral,
       à leur position, avec champ, structure, usure et attaches identiques
T-713c journal absent ou corrompu -> aucune restauration, aucun crash, message
       clair, monde jouable
T-713d restauration idempotente : aucun doublon si l'entité a survécu
T-713e definition absente (cas 2) puis réapparue : NBT inchangé entre-temps,
       retour à la normale sans perte
T-713f asset visuel absent (cas 4) : simulation et persistance intactes,
       rendu de secours, aucune déconnexion
T-828  champ de déformation identique bit à bit après cycle
T-890b attaches restaurées, suspendues si l'autre extrémité est déchargée
T-884  réparation en cours reprise après rechargement
```

---

# PARTIE 23 : API PUBLIQUE ET CONTENU DATA-DRIVEN

## 23.1 Principes

- R-1750 : `axion-api` est un module Gradle séparé, publié indépendamment, **sans dépendance à l'implémentation ni au natif**.
- R-1751 : versionnement sémantique de l'API, indépendant du mod ; compatibilité binaire ascendante garantie en 1.x.
- R-1752 : annotations `@Stable`, `@Experimental`, `@Internal` ; rien d'`@Internal` dans `axion-api`.
- R-1753 : aucun type Rapier, glam ou handle natif brut n'est exposé.
- R-1754 : chaque méthode documente effet, thread autorisé, coût et conditions d'échec.
- R-1755 : toute méthode mutante vérifie le thread appelant et lève `IllegalStateException` hors du thread autoritatif.
- R-1756 : un addon déclare la version minimale de l'API qu'il exige dans son `mods.toml`, `[modproperties.<modId>] axion_api = "1.0"`. Si l'API présente ne la satisfait pas (`ApiVersion.satisfies`), ou si la valeur est mal écrite, AXION ajoute un avertissement de chargement que Forge affiche à l'écran, nommant l'addon, la version exigée et la version présente ; le contenu de l'addon n'est pas enregistré, et le jeu démarre (ADR-166 D1, amendement A14).
- R-1757 : un addon se vérifie sans lancer le jeu. Le JAR d'AXION porte `dev.axion.tools.ContentCheck`, qui fait tourner le moteur et sa bibliothèque native hors de Minecraft et applique au dossier `axion/` de l'addon exactement les règles du chargement en jeu, modèles compris ; le modèle d'addon le branche sur `./gradlew build` (`checkAxionContent`), qu'une faute fait échouer. Le code Java de l'addon ne s'y charge pas : un contrôleur, un widget, un paramètre, une source ou un canal d'addon qu'une definition nomme n'y est pas refusé, mais dit non vérifié, en avertissement, avec son chemin (CAP-42, amendement A23) ; chaque section d'extension (`custom`) l'est de même (R-1784). En jeu, `AxionApi.content()` dit ce qu'AXION a fait d'une definition, et le paquet `dev.axion.api.testing` aide les GameTests d'un addon (ADR-166 D2 à D4, amendement A14).

## 23.2 Surface de l'API

La surface ci-dessous est la cible. La façade publiée ne porte que ce que le moteur rend réellement : un service, une
vue ou un événement y entre avec le composant qui le livre, en méthode `default` (ADR-162 D1, amendement A8).

```java
package dev.axion.api;

public interface AxionApi {
    static AxionApi get();
    static Optional<AxionApi> getIfReady();

    ApiVersion        version();
    RuntimeState      state();       // ADR-191 D1 : READY, DEGRADED, SAFE, DISABLED (R-1763, amendements A43, A44)
    List<StateCause>  stateCauses(); // pourquoi, avec le code E-xxxx quand il y en a un ; vide à l'état nominal
    QualityProfile    quality();     // ADR-191 D7 : sous-systèmes, rendu, palier de la simulation (R-1769, amendement A43)
    QualityForceResult forceQuality(String modId, String subsystem, int level); // ADR-192 D10 : tient un niveau chez ce joueur (R-848, amendement A46)
    AssemblyService   assemblies();
    ContentQuery      content();     // ADR-166 D2, ADR-191 D3, D4 : definitions, causes des refus, assets et registres (R-1765, R-1766)
    PhysicsService    physics();
    DamageService     damage();
    DeformationService deformation();
    AttachmentService attachments();
    Diagnostics       diagnostics(); // ADR-191 D2 : recentErrors(), metric(nom) ; en lecture seule (R-1764)
}

public interface AssemblyService {
    Assembly spawn(Level level, DefinitionRef def, Vec3 pos, Quaternionf rot);
    Optional<Assembly> byEntity(Entity e);
    Collection<Assembly> inRange(Level level, Vec3 center, double radius);
    Optional<Assembly> byId(UUID id);                 // serveur ; CAP-114, ADR-211 D10, amendement A126
    Collection<Assembly> all(Level level);            // serveur ; idem
}

public interface Assembly {
    UUID id(); DefinitionRef definition(); Entity entity();
    Transform transform(); Vec3 linearVelocity(); Vec3 angularVelocity();

    void applyForce(Vec3 f, @Nullable Vec3 worldPoint);   // le prochain pas, à chaque sous-pas (ADR-183 D1, A34)
    void applyImpulse(Vec3 j, @Nullable Vec3 worldPoint);
    void applyTorque(Vec3 t);                              // de même (ADR-183 D1, A34)
    void setLinearVelocity(Vec3 v);                        // imposée au prochain pas, bornée par speedLimit() (ADR-211 D10, A126)
    void setAngularVelocity(Vec3 w);                       // de même, bornée à 100 rad/s (R-180)
    Optional<MassProperties> massProperties();             // masse, centre de masse, inertie monde (ADR-211 D10, A127)
    boolean requestTrajectoryLoading(int ticks);           // 1..1200 ; faux si le serveur refuse (CAP-97, ADR-212 Q3, A173)
    void cancelTrajectoryLoading();                        // ses chunks expirent seuls
    SpeedLimit speedLimit();                               // vitesse maximale effective, sa source, ses causes (ADR-211 D1, A125)
    void forceMaxSpeed(String cause, double metresPerSecond); // la plus petite cause l'emporte ; sauvegardée (ADR-211 D4)
    void releaseMaxSpeed(String cause);
    void setDistanceScale(DistanceScale scale, String cause); // échelle des distances propre, remplace celle de la dimension ; la plus petite cause l'emporte ; sauvegardée (CAP-117, A181)
    boolean clearDistanceScale(String cause);             // vrai si la cause en posait une
    Optional<DistanceScale> ownDistanceScale();           // celle qui l'emporte ; au client, celle annoncée
    Map<String, DistanceScale> distanceScaleCauses();     // serveur ; vide au client
    void setFrozen(boolean frozen);                        // figée : cinématique, sauvegardée ; la cause `axion:api` (ADR-183 D3, A34)
    void freeze(String cause);                             // figée tant qu'une cause tient (ADR-183, K, A38)
    boolean unfreeze(String cause);                        // retire cette cause seule ; vrai si elle était tenue
    List<String> freezeCauses();                           // dans l'ordre de leur pose
    void setScale(double factor, String cause);            // l'échelle d'une instance, au nom de sa cause (ADR-201 D3, A65)
    Optional<String> scaleCause();                         // qui a demandé l'échelle tenue ; vide au client
    boolean isFrozen();                                    // une cause au moins
    void setKinematicTransform(Transform t);               // une figée, au prochain pas (ADR-183 D4, A34)
    void teleport(Transform t, boolean reset);              // l'ensemble attaché, ancres défaites (ADR-183 D2, A34)

    Optional<Socket> socket(String name);
    Collection<String> socketNames();

    PartView part(String name);
    Collection<String> partNames();
    StructureView structure();
    DeformationView deformation();
    SurfaceView surface();

    Optional<VehicleControl> vehicle();   // ADR-167 D9 : état du début du tick, contrôleurs, pilotage par un mod
                                          // (seul un joueur au volant le refuse, jamais un mob) ;
                                          // vide sans roues ; état et pilotage au serveur (amendement A15)
    AnimationControl animation(); // play, stop, setSpeed, playing ; setWeight et toggle (ADR-190, amendement A72)
    Collection<ParticleSetView> particleSets();
    Attachments attachments();            // ADR-171 D4 : poser, ancrer, défaire, lister, piloter un treuil ;
                                          // au serveur (amendement A21) ; `detach(socket, Release)` : larguer,
                                          // collision écartée jusqu'au dégagement (ADR-214 D10, amendement A188)
    OptionalDouble renderDistance(); OptionalInt lodBias();   // le dessin de l'instance ; vide : sa definition (R-1786, A48)
    void setRenderDistance(OptionalDouble blocks); void setLodBias(OptionalInt bias);   // au serveur
    CustomData customData();   // au client, en lecture : les données qu'un mod fait envoyer (R-1667, amendement A42)
    Nodes nodes();             // ADR-190 D5 : cacher, montrer, remplacer, émission et teinte d'un node par son nom, aux
                               // bornes d'ADR-174 D3, sauvegardé et répliqué ; au serveur (amendement A42) ; caché par
                               // causes, chacune retirable seule (CAP-39, amendement A62)
    Parameters parameters();   // ADR-167 D5 : paramètres réglables de l'instance, lus au client (R-1084, amendement A15)
    List<Seat> seats();                                    // ADR-177 : nom, pose et échelle de l'occupant
    Optional<Entity> occupant(String seat);                // ADR-199 D1 : vide si libre ; nom inconnu : IllegalArgumentException
    SeatResult seat(String seat, Entity passenger);        // ADR-199 D2 : SEATED | UNKNOWN_SEAT | OCCUPIED | REFUSED |
                                                           // CANNOT_RIDE ; les SeatListener jugent comme un clic ;
                                                           // un passager à bord change de siège : allowSwitch, switched (A179)
    boolean eject(String seat);                            // ADR-199 D3 : éjection, sans refus (R-712) ; au serveur (A55)

    boolean isValid(); void remove();
}

public interface PhysicsService {                              // ADR-191 D5 (R-1767, amendement A43)
    Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, @Nullable Assembly excluded);
    default Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to);
    default Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, @Nullable Assembly excluded,
                                     RayExclusion exclusion);   // ASSEMBLY | ENSEMBLE (ADR-193 D2, R-1774, A45)
    DimensionTerrain dimensionTerrain(Level level);        // NORMAL | NONE et sa source (ADR-212 D6, R-647, A172)
    void setDimensionTerrain(ResourceKey<Level> dimension,
                             Optional<DimensionTerrain.Terrain> terrain); // la source « API » ; vide : la retirer
}

public record RayHit(Assembly assembly, Vec3 point, Vec3 normal, double distance,
                     Optional<String> node, Optional<String> part,
                     boolean approximate) {}               // vrai au-delà du budget (ADR-193 D3, R-1775, A45)

public record QualityProfile(List<SubsystemQuality> subsystems, Optional<RenderQuality> render,
                             SimulationQuality simulation) {}      // ADR-191 D7 (R-1769) ; distinct de DM-18
public interface QualityListener { void changed(QualityProfile profile, String cause); }

/// Point d'entrée unique du dommage : tout passe par un impact.
public interface DamageService {
    /// Applique un impact physique complet. Serveur uniquement.
    void applyImpact(Assembly target, ImpactSpec spec);
    /// Raccourci : convertit un DamageSource Minecraft selon le mappage déclaratif.
    void applyVanillaDamage(Assembly target, DamageSource src, float amount,
                            @Nullable Vec3 point);
    /// Réparation.
    void repair(Assembly target, @Nullable String part, RepairLevel level, float amount);
    /// Détachement forcé (outil, gameplay).
    boolean detach(Assembly target, String part);
}

public interface ImpactSpec {
    static Builder builder();
    interface Builder {
        Builder point(Vec3 worldPoint);
        Builder normal(Vec3 worldNormal);
        Builder energy(float joules);
        Builder area(float squareMeters);
        Builder effectiveMass(float kg);
        Builder flags(ImpactFlag... flags);   // SHARP, BLUNT, THERMAL, CONTINUOUS
        Builder source(ImpactSource src);
        ImpactSpec build();                   // valide et borne toutes les valeurs
    }
}

public interface DeformationView {
    boolean isDeformed();
    float   maxDisplacement(String part);      // m
    float   meanDisplacement(String part);
    float   maxStrain(String part);
    int     regionCount();
    QualityLevel activeLevel();
    /// Lecture d'un champ, en lecture seule, copiée. Coûteux : usage debug/outil.
    @Experimental float[] sampleField(String region);
    /// Restauration progressive. Serveur uniquement.
    void    restore(String part, float amount);
}

public interface StructureView {
    float integrity(String link);
    Collection<String> linkNames();
    boolean isDetached(String part);
    /// Graphe résiduel : parts encore connectées à la racine.
    Set<String> connectedParts();
}

public interface SurfaceView {
    float scratch(String part); float soil(String part);
    float burn(String part);    float rust(String part);
    void  clean(String part);   // serveur
}

public interface PartView {
    String name(); PartStage stage();
    float health(); float integrity(); float absorbedEnergy();
    boolean isJammed(); boolean isRevealed();
}
```

**Écouteurs d'assembly** (ADR-187, A39) : `AssemblyListener` (`added`, `removed`, avec leur cause), `ContactListener` (`contact`, filtré par `minimumImpulse`) et `DriverInputListener` (`driverInput`, observation seule), enregistrés par `ContentRegistrar` ; ils tiennent `AssemblySpawnEvent`, `AssemblyRemoveEvent`, `ContactEvent` et `VehicleInputEvent`. **Le contact avec un fluide** (ADR-213 tranche 6, amendement A248, CAP-84) : `AssemblyListener.fluidContact(Assembly, FluidContact)` dit, une fois, qu'un corps de l'assembly touche un fluide (`ENTERED`, sa part immergée passe de 0 à plus de 0) ou le quitte (`LEFT`, elle retombe à 0), avec le node du corps, son point, sa vitesse et sa vitesse verticale, sa part immergée et la masse volumique du fluide ; déclencheur seul, ni effet ni sillage ; sans ABI ni protocole ; test T-1022.

**Événements** : `AssemblySpawnEvent`, `AssemblyRemoveEvent`, `ContactEvent`, `SensorEvent`, `ImpactEvent`, `PartStageChangeEvent`, `PartDeformedEvent`, `LinkBrokenEvent`, `PartDetachedEvent`, `DebrisSpawnedEvent`, `RepairEvent`, `AttachEvent`, `DetachEvent`, `SeatEnterEvent`, `SeatExitEvent`, `VehicleInputEvent`, `QualityChangeEvent`, `DegradationEvent`. Il n'y a pas d'`EventBus` : chacun arrive comme un écouteur typé, enregistré par `ContentRegistrar`, avec son composant (ADR-174 Q1, ADR-191 Q4, amendement A43) ; `QualityListener` tient `QualityChangeEvent` et `DegradationEvent` (R-1769).

- R-1760 : tous les événements sont émis sur le **thread autoritatif**, dans la phase `TICK_COLLECT`. Aucun événement depuis un worker.
- R-1761 : un handler qui lève une exception est isolé, journalisé avec le mod propriétaire quand il est identifiable, et désactivé après 5 échecs.
- R-1777 : **toute sortie d'une assembly d'un monde est dite une fois et une seule** (ADR-187 D1, précision du 2026-12-17, amendement A180). `AssemblyListener.removed` la dit avec sa cause — `DESTROYED`, `UNLOADED`, `LEFT_DIMENSION` — quand Minecraft retire l'entité, par toute voie (tronçon qui se décharge, `/kill`, API, changement de monde, joueur qui l'emporte en partant), et quand son monde se ferme — arrêt du serveur compris —, où Minecraft ne retire rien : `UNLOADED`. Une assembly que le serveur cesse seulement de suivre n'est pas sortie. Un changement de monde dit `LEFT_DIMENSION` avant le `CREATED` de l'autre monde.
- R-2411 : **un monde qui se ferme en cours de partie n'est retenu par rien d'AXION** (ADR-226, amendement A368). Un mod qui crée puis ferme un `ServerLevel` — `LevelEvent.Unload`, `close`, retrait de la table des mondes — le voit ramassé par le GC, qu'un véhicule y ait roulé ou non : à `LevelEvent.Unload` d'un monde serveur, le pont rend au natif le corps de chaque assembly du monde et l'oublie (registre des corps, assemblies mises de côté, file de création, attentes), les attaches du monde sont suspendues et celles à rétablir oubliées, et l'index des assemblies et les portages (`CarrySupports`) retirent le monde. Ni l'état ni la sauvegarde ne changent : les assemblies sont dans le NBT que la sauvegarde du monde a écrit, un monde rouvert les relit avec un corps neuf. Une `WeakHashMap` dont la valeur tient la clé ne libère jamais : aucun registre d'AXION ne garde un monde par ce moyen. Le client n'est pas jugé (A368).
- R-1762 : `ImpactSpec.Builder.build()` **valide et borne** toutes les valeurs : un mod tiers ne peut pas injecter une énergie aberrante.
- R-1763 : **l'état du moteur se lit** (ADR-191 D1, amendement A43). `state()` vaut `READY` au régime nominal ; `DEGRADED` quand un palier de la dégradation de la simulation (25.6) ou un hook désactivé (`E-1010`) le réduit ; `SAFE` au palier `SAFE` de cette dégradation (R-1893, ADR-192, amendement A44) ; `DISABLED` avant le démarrage, après un démarrage refusé, ou quand le contexte natif ne répond plus — une panic l'a empoisonné (25.7, `E-2000`), et AXION reste inactif jusqu'au redémarrage. `stateCauses()` dit chaque cause en une ligne, avec son code quand il en a un. AXION installé mais désactivé se rend toujours par `AxionApi.get()`.
- R-1764 : **le diagnostic se lit** (ADR-191 D2, amendement A43). `diagnostics().recentErrors()` rend les lignes `WARN` et `ERROR` des journaux d'AXION qui portent un code `E-xxxx`, les 500 dernières au plus, avec leur heure et le mod en cause quand AXION le connaît (écouteur, source, canal, contrôleur ou widget en faute) ; `metric(nom)` rend une métrique de l'export (R-502). En lecture seule, pour ce processus ; rien n'est écrit ni envoyé (R-440).
- R-1765 : **une definition chargée se décrit** (ADR-191 D3, amendement A43). `content().describe(definition)` rend son genre, son asset et ce que ce processus en a (`LOADED`, `PENDING`, `FALLBACK`, `ABSENT`), les noms de ses pièces, ses sièges et lequel conduit, les nodes de ses roues, ses sockets, ses variables avec leur type, leurs bornes et leur portée, et ses événements ; vide si elle n'est pas chargée. Il tient les services `assets()` et `definitions()`.
- R-1766 : **les registres résolus se lisent** (ADR-191 D4, amendement A43). `content().materials()`, `tires()` et `collisionGroups()` rendent les entrées telles que le moteur les applique — parents hérités, défauts et surcharges de l'administrateur comprises —, sous les clés de leurs fichiers, non modifiables ; un groupe dit ce qu'il heurte par défaut, ou rien. Ils tiennent le service `registries()` ; l'enregistrement reste chez `ContentRegistrar`.
- R-1767 : **un rayon se lance contre les assemblies** (ADR-191 D5, amendement A43). `physics().raycast(level, de, à, exclue)` rend la première assembly que le segment touche : son point, sa normale, sa distance, et le node et la pièce (celle dont le `root_node` est l'ancêtre le plus proche du node, R-623) de la forme touchée. Seules les formes solides comptent : ni capteurs, ni roues, ni blocs, que `Level.clip` lance. Une origine dans une forme touche à la distance 0, la normale opposée au rayon. Au serveur, le rayon voit la simulation du début du tick ; chez un client, les formes de la definition posées là où l'assembly est connue, à 0,2 mm près, une forme portée par un node animé à sa place de repos. `sweep` et `overlap` viennent avec M6.
- R-1774 : **un rayon peut traverser un ensemble** (ADR-193 D2, amendement A45). `raycast(level, de, à, exclue, RayExclusion.ENSEMBLE)` traverse l'assembly exclue et toutes celles que des attaches lui relient, de proche en proche, dans les deux sens ; un ancrage au monde n'y relie rien, et une assembly posée sans attache reste touchable. Au client, l'ensemble se lit des attaches reçues (R-1090 et suivantes).
- R-1775 : **le rayon a un budget, et un mode approché au-delà** (ADR-193 D3, R-1850, amendement A45). `budgets.query_ns_per_tick` borne le temps passé dans les rayons d'un tick, de chaque côté à part ; `0` : sans limite. Le budget épuisé, les rayons suivants du même tick ne testent plus que les boîtes englobantes : `RayHit.approximate()` est vrai, le point et la normale sont ceux de la boîte, la distance celle de son entrée, sans node ni pièce. Aucun rayon n'est refusé. La consommation et les dépassements se lisent comme ceux des autres budgets. `/axion raycast` les dit par mod — rayons, temps, rayons approchés, dépassements causés, depuis le lancement du jeu —, le mod étant lu sur la pile des appels ; son propre rayon est exact et hors budget (amendement A63).
- R-1768 : **un socket se trouve** (ADR-191 D6, amendement A43). `Assembly.socketNames()` et `socket(nom)` rendent les sockets que la definition déclare et leur place monde à l'appel, en instantané : celle du corps qui porte le node et de ses joints, au serveur la pose du dernier tick, chez un client celle que l'image dessine. `isValid()` est faux dès que l'assembly n'existe plus ; `misalignment()` vaut 0 jusqu'à la déformation (M6, R-941).
- R-1769 : **la qualité se lit et s'écoute** (ADR-191 D7, ADR-192 D8, amendement A43). Sur le thread principal d'un client, `quality()` rend chaque sous-système livré (niveau, forcé, contrainte, dernier changement avec sa cause), les crans de dégradation du rendu (R-847) et le palier de la simulation de ce processus ; sur le thread du serveur, le palier de la simulation seul, le rendu étant propre à chaque joueur ; ailleurs, l'appel se refuse. `ContentRegistrar.registerQualityListener` prévient une fois de chaque changement, avec sa cause en une ligne : à la fin du tick, sur le thread du serveur pour le palier de la simulation, sur celui du client pour les niveaux et les crans du rendu.

## 23.3 Points d'extension

| Extension | Mécanisme | Registry |
|---|---|---|
| Matériau physique | JSON ou `registerDynamic` | `axion:physics_material` |
| Groupe de collision | JSON | `axion:collision_group` |
| Correspondances bloc → matériau | JSON, ou `ContentRegistrar.registerBlockMaterials` et `replaceBlockMaterials` (ADR-180, précision du 2026-11-26, amendement A31) | — |
| Profil d'usure | JSON | `axion:wear_profile` |
| Règle de réparation | JSON | `axion:repair_rule` |
| Mappage de source de dégât | JSON | `axion:damage_source` |
| Source procédurale | `AddonSource`, `ContentRegistrar.registerSource` : nommée `<modId>:<nom>` au schéma 10 partout où une source de l'A.4 se nomme, lue sur la vue répliquée, isolée par `content.listener_strikes` (R-1451, ADR-190 D1, amendement A42) | `axion:procedural_source` |
| Canal procédural | `ChannelSink`, `ContentRegistrar.registerChannel` : nommé `<modId>:<nom>` au schéma 10 sur une piste procédurale ; la valeur et la place du node remises au client à chaque image dessinée, isolé par `content.listener_strikes` (R-1452, ADR-190 D2, amendement A42) | — |
| Données d'un mod envoyées aux clients | `SyncedDataListener`, `ContentRegistrar.registerSyncedData` : l'espace de noms du mod, écrit au serveur, lu et suivi au client (R-1667, ADR-190 D3, amendement A42) | — |
| Contrôleur de véhicule | `VehicleController`, `ContentRegistrar.registerController` ; nommé par `vehicle.controllers` ou attaché par `VehicleControl.attach` (ADR-167 D9, amendement A15) | `axion:vehicle_controller` |
| Paramètre d'addon | `ContentRegistrar.registerParameter` : il existe là où un contrôleur de son mod est attaché (ADR-167 D1, Q6) | — |
| Section d'extension d'une definition | `SectionValidator`, `ContentRegistrar.registerDefinitionSection` : juge les sections de son mod au chargement ; relues par `ContentQuery.sections` (R-1784, ADR-190 D4, amendement A42) | — |
| Widget du tableau de bord | `DashboardWidget`, `ContentRegistrar.registerDashboardWidget` ; nommé par `dashboard.widgets` (R-1115, ADR-170 D6, amendement A20) | `axion:dashboard_widget` |
| Écouteur des attaches | `AttachmentListener`, `ContentRegistrar.registerAttachmentListener` : suit chaque attache posée ou défaite, et peut en refuser (ADR-171 D4, amendement A21) | — |
| Écouteur des événements de contenu | `ContentEventListener`, `ContentRegistrar.registerContentEventListener` ; `Assembly.emit` : au serveur au tick de l'émission, chez un client pour les événements que la definition lui envoie (ADR-174 D2, amendement A25) | — |
| Actions et interactions des mods | `ActionHandler`, `InteractionHandler`, `ContentRegistrar.registerAction` et `registerInteraction` : étendent les listes fermées de R-1782, nommées `<modId>:<nom>` au schéma 7 ; `open_container` délégué ; isolées par `content.listener_strikes` ; `Assembly.sensorOccupants` rend ce qui est dans un capteur (ADR-174 D5, D6, amendement A25) | — |
| Écouteurs des sièges et des interactions | `SeatListener`, `InteractionListener`, `ContentRegistrar.registerSeatListener` et `registerInteractionListener` : jugent une montée, une descente voulue, un changement de siège dans la même assembly ou une interaction avant qu'elle ait lieu — le premier refus l'emporte, sa clé de traduction dite au joueur —, suivent après coup ; une éjection ne se refuse pas (R-712) ; un changement de siège, par le clic du joueur comme par `Assembly.seat`, passe par `allowSwitch` puis `switched`, dont les défauts reviennent à `allowEnter` du siège visé, puis `exited(…, "switched")` et `entered` ; une place que la reliure change se dit par `switched` sans se refuser, l'occupant qu'elle éjecte faute de place par `exited(…, "ejected")`, un passager arrivé avant que sa definition ne soit compilée reçoit `entered` quand il trouve son siège (amendement A179) ; isolés par `content.listener_strikes` (R-1770, `E-1012`, ADR-174 D1, amendement A25) | — |
| **Modèle de dommage** | `DamageDistributor` (remplace la répartition 13.3) | `axion:damage_distributor` |
| **Noyau de déformation** | `DeformationKernel` (`@Experimental`, doit rester déterministe) | `axion:deformation_kernel` |
| Hook de rendu | `AssemblyRenderHook` (client) | `axion:render_hook` |
| Importer de format | `AssetImporter` | `axion:importer` |

Un JSON n'est jamais lu dans un datapack : le mod qui le livre l'enregistre (ADR-162, amendement A8) ; chaque liste
fermée du schéma s'étend par un registre de l'API (ADR-160 D5).

- R-1770 : une extension tierce est **isolée** : son coût est mesuré séparément et son dépassement répété du budget la désactive avec un message la nommant, au journal du client aussi quand c'est lui qui la désactive (amendement A386). Son coût ne porte pas le travail du moteur : ce qu'une vue relève de la definition se relève une fois, pas à chaque lecture. Pour un contrôleur de véhicule : `vehicle.controller_budget_ns` par appel, `vehicle.controller_strikes` fautes consécutives — dépassements ou exceptions —, puis `E-1011` (ADR-167 D9, amendement A15) ; un contrôleur demande à sa vue si le véhicule a une variable (`VehicleView.hasVariable`) comme un paramètre (`hasParameter`), sans passer par une exception, dont le coût le ferait couper (amendement A123). Pour un widget du tableau de bord : `hud.widget_budget_ns` par image, vingt fautes consécutives (ADR-170 D6, amendement A20).
- R-1771 : les extensions Java ne s'exécutent jamais sur les workers natifs ; elles sont appelées sur le thread autoritatif entre deux pas, ou sur le render thread pour les hooks de rendu.
- R-1772 : un `DeformationKernel` tiers **doit** respecter le contrat de déterminisme ; s'il ne le respecte pas, la reconstruction client échoue et le système bascule automatiquement sur l'envoi d'instantanés pour les assemblies concernées, avec un avertissement nommant le mod. Le jeu reste correct.

## 23.4 Schéma de Definition (normatif)

```json
{
  "schema": 1,
  "asset": "mymod:models/pickup.glb",
  "kind": "vehicle",

  "physics": { "mass": 1650.0, "center_of_mass": [0,0.45,-0.1],
               "linear_damping": 0.05, "angular_damping": 0.3, "ccd": true,
               "collision_group": "assembly",
               "collides_with": ["world","assembly","entity_proxy","debris"] },

  "bodies": [ { "name": "chassis", "root_node": "body", "colliders": "auto_compound" } ],

  "joints": [ { "name": "hood_hinge", "type": "revolute", "a": "chassis", "b_node": "hood",
                "axis": [1,0,0], "limits": [0.0,1.4],
                "motor": { "speed": 2.0, "max_force": 200.0 },
                "break_force": 8000.0, "jam_curve": [[0,1.0],[0.05,0.5],[0.12,0.0]] } ],

  "wheels": [ { "node": "wheel_fl", "steering": true, "powered": false,
                "radius": 0.36, "width": 0.24, "mass": 20.0, "tire": "mymod:tire/road",
                "suspension": { "rest_length": 0.35, "max_travel": 0.25,
                                "stiffness": 30.0, "damping_compression": 2.3,
                                "damping_rebound": 2.8, "max_force": 60000.0 } } ],

  "powertrain": { }, "steering": { }, "brakes": { }, "aero": { },

  "parts": [
    { "name": "hood", "root_node": "hood", "material": "axion:steel",
      "health": 100.0, "structural_capacity": 9000.0,
      "detach_threshold": 0.0, "propagation": 0.25, "mass": 18.0,
      "meshes": { "intact": "hood", "damaged": null, "destroyed": "hood_wrecked" },
      "flags": ["detachable"],
      "deform_regions": ["hood_front", "hood_rear"],
      "collider_variants": { "HEAVY": "hood_collider_crushed" },
      "repair_item": "minecraft:iron_ingot" }
  ],

  "structural_links": [
    { "name": "hood_to_body", "a": "body", "b": "hood", "kind": "hinge",
      "capacity": 5000.0, "tensile": 14000.0, "shear": 9000.0, "torque": 600.0,
      "joint": "hood_hinge", "propagation": 0.35, "flags": ["load_bearing"] }
  ],

  "damage_zones": [
    { "name": "front", "part": "hood", "region": "hood_front",
      "multiplier": 1.5, "deform_multiplier": 1.6, "node": "zone_front" },
    { "name": "front_center", "parent": "front", "multiplier": 1.2 }
  ],

  "deformation": { "enabled": true, "min_quality": "low",
                   "extras": { "bones": [], "morphs": [] } },

  "wear": { "profile": "axion:painted_steel" },

  "particles": [ ],

  "seats": [ { "name": "driver", "node": "seat_driver", "role": "driver",
               "exit_offsets": [[-1.2,0,0],[1.2,0,0]],
               "controls": ["throttle","brake","steer","gear"] } ],

  "sockets": ["socket_towbar", "socket_exhaust"],

  "procedural": [ ],
  "animations": { "door_open": { "clip": "door_l_open", "layer": 1,
                                 "drives_joint": "door_l_hinge",
                                 "trigger": "interact:door_l" } },

  "on_part_stage": { },
  "on_detach": { },

  "render": { "shadow": "map", "max_distance": 128, "lod_bias": 0,
              "decals": true },

  "interaction": [ { "node": "door_l", "action": "toggle_animation",
                     "animation": "door_open" },
                   { "node": "seat_driver", "action": "sit", "seat": "driver" } ],

  "repair_rule": "axion:default_vehicle",

  "tuning": { "ranges": { "engine.torque": { "min": 200, "max": 420 },
                          "mass": { "min": 900 } } },

  "vehicle": { "controllers": [ "mymod:traction_control" ] },

  "cameras": [ { "name": "capot", "kind": "fixed", "node": "cam_hood", "fov": 80 },
               { "name": "loin", "kind": "follow", "distance": 9, "height": 2.5 } ],
  "dashboard": { "gauges": [ { "name": "turbo", "kind": "dial", "source": "var.boost",
                               "min": 0, "max": 2, "label": "gauge.mymod.turbo" } ],
                 "widgets": [ "mymod:tachometer" ] },

  "custom": { }
}
```

- R-1780 : `schema` obligatoire ; valeur inconnue → refus (`E-7003`).
- R-1781 : tous les champs sauf `schema`, `asset` et `kind` sont optionnels avec des défauts documentés. **Un objet déformable et destructible fonctionne avec `asset` + `kind` seuls**, grâce aux générations automatiques de C-28.
- R-1782 : les actions d'interaction et les actions de `on_part_stage` forment des **listes fermées** (13.4, PARTIE 24). Au schéma 7, une interaction joue aussi une liste ordonnée d'actions sur l'état de ses nodes — `hide_node`, `show_node`, `swap_mesh` (le node de remplacement, du même asset, se montre à la place de l'original ; sans `with`, l'original revient ; un node nommé par un `with` est caché tant qu'aucun `swap_mesh` ne l'appelle), `set_material_param`, `emit_event` (un événement déclaré dans `events`, et sa valeur), chacune un objet à une seule clé, seize au plus —, au serveur, au même tick ; `action: "actions"` ne joue que la liste (ADR-174 D3, amendement A25). Un mod étend ces listes : une action `{"<modId>:<nom>": {…}}` et une interaction `"action": "<modId>:<nom>"` avec ses `parameters`, enregistrées par `ContentRegistrar.registerAction` et `registerInteraction` ; absente, elle avertit sans refuser la definition, et son mod est exigé des joueurs ; `open_container` est délégué à l'interaction `open_container` d'un mod (ADR-174 D6). Un node caché le reste tant qu'**une cause** tient (CAP-39, précision d'ADR-190, amendement A62) : `axion:action` pour `hide_node` et `show_node`, `axion:swap` pour le remplacement, `<modId>:api` ou le `espace:chemin` qu'il nomme pour un mod ; chacune se retire seule, la sauvegarde les garde (`axion:nodes.<nom>.causes`, facultatif, relu `axion:action` s'il manque), le réseau ne les porte pas.
- R-1783 : le schéma JSON complet est publié dans `docs/schema/definition-1.json` et validé en CI contre toutes les definitions du dépôt ; chaque version suivante l'est de même (`definition-2.json`, `definition-3.json`, amendement A10 ; `definition-4.json` et sa section `tuning` — `ranges`, dont chaque plage contient la base et s'exprime dans l'unité de son paramètre, et `modifiers` (R-1087) —, puis `vehicle.controllers`, au plus huit contrôleurs qu'un mod enregistre, sur une definition qui a des roues, amendement A15 ; `definition-5.json`, ses `cameras` et son `dashboard`, R-1112, R-1114 et R-1115, amendement A20 ; `definition-6.json` et ses sockets en objets, ADR-171 D2, amendement A21 ; `definition-7.json` et les actions d'une interaction, ADR-174 D3, amendement A25 ; sa `revision`, ses `migrations` de renommage et ses `replaces`, ADR-175 D3, amendement A26). `definition-8.json`, ses réserves d'énergie nommées et typées, ses moteurs électriques et son prolongateur, ADR-182, amendement A33. `definition-10.json`, le `custom` d'une pièce (R-1784), les sources (R-1451) et les canaux (R-1452) d'addon, amendement A42. `definition-11.json`, les nodes de détail et d'intérieur de `render.detail_nodes` (R-847, ADR-192, amendement A44). `definition-12.json`, où `kind` fait le véhicule (R-1096, ADR-204, amendement A89) et ses propulseurs, `propulsion` (R-1097, amendement A90), et où les sources d'un corps et d'un joint s'étendent (R-1098, amendement A103). `definition-13.json`, la section `item` d'un véhicule (R-707, ADR-206, amendement A104). `definition-14.json`, les axes d'un siège et la source `input` (R-719, ADR-208, amendement A111), puis `pitch`, `roll` et `yaw` dans `controls` et la cible d'un axe, seize commandes génériques et les sources `vehicle.pitch`, `roll`, `yaw` (R-1116, amendement A112). `definition-15.json`, l'`attitude` d'une vue (R-1118, ADR-209, amendement A118), les sources de l'air (ADR-214, amendement A120) et les moteurs de joints commandés, `max_speed` et `command` (R-636, amendement A122). `definition-16.json`, la catégorie d'une assembly, `category` (`type` et `subtype`, des mots `[a-z0-9_]{1,32}` précédés au besoin de `<ns>:`, sans sens pour le moteur), et sa vitesse maximale, `physics.max_speed` en m/s (R-180, ADR-211, amendement A125), et l'équilibre d'un deux-roues, `vehicle.balance`, avec les sources `balance.*` (R-1101, ADR-215, amendement A130), ainsi que les poses d'un occupant et `ride` (R-1122, R-1123, ADR-209 D4, amendements A134 et A135). `definition-17.json`, les charges portées, `loads` (R-1102, ADR-217, amendements A137 et A139), les chenilles, `vehicle.tracks` (R-1103, amendement A139), les véhicules sur rails, `vehicle.rail` (R-1104 à R-1106, ADR-218, amendement A141), les voies des modèles, `rail_tracks` et `rail_switches` (amendement A142), et les pattes d'un marcheur, `vehicle.legs` (R-1124, ADR-219, amendement A146). `definition-18.json`, l'eau, `water` (flotteurs, traînée et amortissement dans l'eau, R-642), et l'échelle de gravité, `physics.gravity_scale` et `bodies[].gravity_scale` (ADR-213, amendement A152), puis ses ballasts, `water.ballasts`, le siège étanche, `seats[].sealed`, et les sources `body.depth`, `body.fluid_density`, `thruster.<n>.immersion` et `ballast.<n>.level` (amendement A154). `definition-18.json`, les surfaces portantes à incidence, nommées, leur profil `foil` et leur gouverne `control`, et les sources `surface.*` (R-1004, ADR-214 D4, amendement A158). `definition-18.json`, les enveloppes plus légères que l'air, `envelopes` (gaz porteur ou air chaud), et les sources `envelope.*` (R-1005, ADR-214 D7, amendement A159). `definition-18.json`, les surfaces mobiles, `moving_surfaces`, et les sources `surface.<n>.speed`, `surface.<n>.travel` et `joint.<n>.command` (R-638, ADR-216, amendement A167). `definition-18.json`, les bogies moteurs, `vehicle.rail.bogies[].driven`, et la traction, `vehicle.rail.traction` (R-1105, ADR-218, amendement A215). `definition-18.json`, les maillons de la bande, `band.link`, `band.pitch`, `band.link_distance`, `band.scroll_distance`, et la course du tendeur, `idler.travel` (R-1103, ADR-217 D6, amendement A305).  `definition-18.json`, l'hélice d'air et le rotor, `inlet_curve`, `rotor` (R-1006, ADR-214 D5, amendement A185) ; la température du moteur et des propulseurs, `thermal`, et l'aspiration d'un propulseur, `intake` (R-1007, ADR-214 D6, D9, amendement A186) ; le sillage d'un véhicule, `aero.wake`, et la source `body.wake` (R-1008, ADR-214 D8, amendement A187) ; la compensation d'un axe de siège, `axes[].mode` `trim` et `reset` (R-719, ADR-223 D1, amendement A360), et les sources `thruster.<n>.collective`, `.tilt_pitch`, `.tilt_roll` (R-1006, ADR-223 D5, amendement A364) ; le versement d'une réserve dans l'assembly attachée, `energy.stores[].feed` (R-1079, ADR-229, amendement A380) ; la souris d'un siège, libre ou dans un cercle, `seats[].mouse` (R-1132, ADR-230, amendement A393).
- R-1784 : **une section d'extension appartient au mod que sa clé nomme** (ADR-190 D4). `custom`, à la racine d'une definition et, au schéma 10, dans chaque pièce, reste libre ; la clé `<modId>` ou `<modId>:<nom>` est au mod `<modId>`. Un mod enregistre au plus un `SectionValidator` (`ContentRegistrar.registerDefinitionSection`, un second est un doublon consigné) : au chargement d'une definition, il juge chacune de ses sections, racine puis pièces, quel que soit le mod qui la livre ; un refus, une exception ou une réponse nulle refuse la definition en nommant le chemin, le mod et la cause. Les sections d'une definition chargée se relisent par `ContentQuery.sections(definition, modId)`. Hors jeu, chacune est dite non vérifiée (R-1757).
- R-1785 : **la section `render` d'une definition** (ADR-192, amendement A44). `max_distance` : une assembly dont la boîte est tout entière au-delà de cette distance de la caméra n'est pas dessinée ; elle se compose avec `render.max_distance` du joueur par la plus courte des deux. `lod_bias` : il s'ajoute au biais du joueur et à celui de la dégradation, la somme bornée de -2 à 3 ; il traverse la frontière dans trois bits des drapeaux du candidat de `RENDER_IN` (schéma 4, ABI 48). `shadow` (`map`, `contact`) et `decals` sont acceptés et pas encore livrés (M9) : la definition le dit en avertissement ; `none` et `false` n'avertissent pas. Au schéma 18, `water_mask_nodes` (ADR-213 D8, amendement A153) : les maillages de ces nodes et de leurs descendants ne se dessinent pas, ils écrivent la seule profondeur (le masque d'eau de Minecraft) après les surfaces opaques, quel que soit le backend : l'eau ne traverse pas l'intérieur d'une coque.
- R-1786 : **une assembly règle son dessin** (ADR-194, amendement A48, CAP-11, CAP-34). `renderDistance` (de 0 à 100 000 blocs) et `lodBias` (de -2 à 3), optionnels, remplacent chacun **sa** valeur de la section `render` de la definition (R-1785), l'une sans l'autre ; la composition avec le joueur ne change pas — la distance la plus courte, le biais en somme bornée. Posés au serveur par `Assembly.setRenderDistance` / `setLodBias` (23.2) ou `/axion view` (5.58), répliqués par deux données d'entité (-1 et 127 : absents ; protocole 23), sauvés dans `axion:render_distance` et `axion:lod_bias` (22.2). Ni la physique, ni la collision, ni le suivi n'en changent : une assembly n'est vue au plus qu'à la portée de suivi de son type d'entité (96 blocs, ou la distance de vue du serveur).

## 23.5 Contenu de démonstration

- R-1790 : le mod embarque **exactement vingt-sept** definitions de démonstration (cinq jusqu'à l'amendement A67, six jusqu'à l'amendement A90, sept jusqu'à l'amendement A115, huit jusqu'à l'amendement A147, neuf jusqu'à l'amendement A146, onze jusqu'à l'amendement A152, douze jusqu'à l'amendement A153, treize jusqu'à l'amendement A154, quatorze jusqu'à l'amendement A158, quinze jusqu'à l'amendement A159, seize jusqu'à l'amendement A169, dix-neuf jusqu'à l'amendement A201, vingt et un jusqu'à l'amendement A215, vingt-cinq jusqu'à l'amendement A185, vingt-six jusqu'à l'amendement A260), désactivables (`content.examples`, défaut `false` en release), sous `axion/` à la racine de son JAR, qu'il enregistre comme un addon (amendement A8) :  1. `axion:example/crate` — caisse physique déformable (bois)
  2. `axion:example/buggy` — véhicule 4 roues minimal, carrosserie déformable, capot détachable
  3. `axion:example/flag` — drapeau (particules `VISUAL`)
  4. `axion:example/barrier` — barrière métallique déformable et cassable (structure)
  5. `axion:example/winch_rope` — treuil et corde (`SERVER_SIMPLE`, attache)
  6. `axion:example/gearbox` — réducteur à deux étages de rapport 1/3, mené par un moteur (couplages `gear`, schéma 9 ; ADR-201, amendement A67)
  7. `axion:example/jet_sled` — luge à réaction sans roue : une tuyère que l'accélérateur et le frein mènent, un propulseur de lacet lié à `vehicle.steer`, sa flamme suivant `thruster.tuyere.ratio` (schéma 12 ; ADR-204, amendement A90)
  8. `axion:example/control_post` — poste de manœuvre : un levier à cinq crans qui mène une variable lue par une charge, et une tourelle qui suit le regard de l'opérateur (schéma 14 ; ADR-208, amendement A115)
  9. `axion:example/moto` — deux-roues tenu par son équilibre déclaré (`vehicle.balance`), une fourche qui braque avec la roue avant, posture de pilote `ride`, poids du pilote mené par `pitch` (schéma 16 ; ADR-215, amendement A147, T-388)
  10. `axion:example/quadruped` — marcheur à quatre pattes : marche et trot, équilibre d'appui, pattes posées au sol (schéma 17 ; ADR-219, amendement A146)
  11. `axion:example/biped` — marcheur à deux pattes, tenu debout par son équilibre (schéma 17 ; ADR-219, amendement A146)
  12. `axion:example/raft` — radeau sur deux flotteurs déclarés, qui se redresse posé de travers, sa traînée dans l'eau déclarée par axe (schéma 18 ; ADR-213, amendement A152, T-508)
  13. `axion:example/canoe` — canot à moteur sur quatre flotteurs, hélice à l'eau sous la coque, orientable par la direction (`gimbal`, amendement A247), intérieur en masque d'eau (schéma 18 ; ADR-213, amendements A153 et A247, T-510)
  14. `axion:example/submarine` — sous-marin : deux ballasts que les axes du pilote remplissent et vident, une hélice d'arbre menée par un moteur électrique, deux barres de plongée au tangage et un gouvernail à la direction (surfaces à incidence dans l'eau), deux sièges étanches (schéma 18 ; ADR-213, amendements A154 et A246, T-513)
  15. `axion:example/plane` — avion monoplace sur patins : deux demi-ailes qui servent d'ailerons au roulis, une profondeur au tangage, une dérive au lacet, toutes surfaces à incidence, et une hélice au nez (schéma 18 ; ADR-214, amendement A158, T-501)
  16. `axion:example/balloon` — montgolfière : une nacelle sous une enveloppe d'air chaud dont le brûleur suit l'accélérateur, sans roue ni propulseur (schéma 18 ; ADR-214 D7, amendement A159, T-514)
  17. `axion:example/excavator` — pelleteuse à bras : flèche, balancier et godet, trois servos commandés chacun par une variable que mène un axe `progressive` du siège du conducteur, prédits avec lui ; ni roulante ni creusante (schéma 18 ; ADR-216, amendement A169, T-975)
  18. `axion:example/ferris_wheel` — grande roue : un moteur en vitesse démarré et arrêté par une manette à trois crans, quatre nacelles en joints libres, un siège d'opérateur et quatre sièges de passager ; arrêtée, elle tient sa position (schéma 18 ; ADR-216, amendement A169, T-975)
  19. `axion:example/conveyor` — convoyeur : une surface mobile commandée par une variable que trois boutons posent, deux tambours qui tournent avec son parcours ; les items, les mobs et les joueurs qui y sont posés la suivent (schéma 18 ; ADR-216, amendement A169, T-975)
  20. `axion:example/mine_cart` — wagonnet de mine : un bogie à deux essieux captifs, un siège de passager ; les rails motorisés le poussent, et il roule sur la voie du grand huit (schéma 18 ; ADR-218, amendement A216, T-521)
  21. `axion:example/rail_locomotive` — locomotive : deux bogies à un essieu moteur (`driven`), la traction déclarée (`vehicle.rail.traction`), un siège de conducteur que l'accélérateur et le frein mènent, un socket d'attelage arrière (schéma 18 ; ADR-218, amendement A216, T-521)
  22. `axion:example/rail_car` — voiture de voyageurs : deux bogies sans moteur, deux sièges, des sockets d'attelage à chaque bout ; attelée derrière la locomotive, elle suit sur ses bogies (schéma 18 ; ADR-218, amendement A216, T-521)
  23. `axion:example/coaster_module` — grand huit : une voie fermée de 241 blocs tracée par les nodes du modèle (chaîne de montée, grande descente, boucle verticale, frein, relance), quatre sections dont la gare, tenue par une variable que deux boutons posent (schéma 18 ; ADR-218, amendement A216, T-522)
  24. `axion:example/crawler_excavator` — pelleteuse chenillée à tourelle et godet : deux chenilles (bande qui défile, rouleaux de retour), une tourelle qui tourne (`azimut`), flèche, balancier et godet menés par des axes `progressive`, un godet qui se remplit (`loads[godet]`, 1 200 kg) ; chaque bande est une surface mobile sans contact au sol (`ground_contact: false`) menée par `track.<nom>.speed` : ce qui est posé sur une chenille avance avec elle (schéma 18 ; ADR-217, amendement A202, T-1016)
  25. `axion:example/crawler_dumper` — tombereau chenillé : une benne qui bascule (`bascule`) et se charge (`loads[benne]`, 3 000 kg, `chargement`), deux chenilles de même facture (schéma 18 ; ADR-217, amendement A202, T-1017)
  26. `axion:example/helicopter` — hélicoptère à rotor principal et rotor de queue : un rotor d'air dont l'accélérateur est le collectif, le tangage et le roulis le cyclique, un effet de sol ; un rotor de queue que le lacet commande (schéma 18 ; ADR-214 D5, amendement A185, T-1030)
  27. `axion:example/loading_dock` — quai de chargement `static` : une plateforme qui monte de trois blocs, un portillon qui tourne et une rampe qui s'incline, trois joints commandés chacun par une variable que deux boutons posent ; chacun emporte le joueur, le mob ou la caisse qui se tient dessus (schéma 18 ; ADR-216, amendement A260, T-1034)

  Elles servent de tests vivants et de documentation exécutable, et couvrent l'ensemble des systèmes de la révision 2.

**Tests.** T-630..T-637, T-388, T-383, T-508, T-501, T-510, T-513, T-514, T-975, T-970, T-521, T-522, T-1016, T-1017, T-1018, T-1030, T-1034 (les 27 exemples fonctionnent de bout en bout).

---

# PARTIE 24 : MODULARITÉ, NIVEAUX DE QUALITÉ ET CONFIGURATION

## 24.1 Modules

| Module | Obligatoire | Côté | Désactivable | Effet si désactivé |
|---|---|---|---|---|
| `core` (C-01..C-16) | ✔ | both | ✘ | — |
| `assets` (C-20..C-28) | ✔ | both | ✘ | — |
| `scene` (C-30) | ✔ | both | ✘ | — |
| `physics` (C-31, C-32, C-38, C-39, C-40) | ✔ | both | ✘ | — |
| `vehicles` (C-33) | ✘ | server | ✔ | definitions `kind: vehicle` refusées avec message |
| `joints` (C-34) | ✘ | server | ✔ | joints ignorés avec avertissement |
| `damage` (C-35, C-41) | ✘ | server | ✔ | aucun dégât appliqué ; les parts restent INTACT |
| `deformation` (C-42, C-45, C-68) | ✘ | both | ✔ | équivaut à `Q-0` : variantes de mesh seules |
| `structure` (C-43, C-44) | ✘ | server | ✔ | pas de rupture ni de détachement |
| `repair` (C-46) | ✘ | server | ✔ | API de réparation inopérante, message clair |
| `wear` (C-47, C-69) | ✘ | both | ✔ | pas d'usure ni de décalques |
| `particles` (C-36) | ✘ | both | ✔ | ensembles figés en pose de repos |
| `animation` (C-37) | ✘ | both | ✔ | poses de repos |
| `attachments` (C-48) | ✘ | server | ✔ | attaches refusées avec message |
| `render` (C-60..C-69, C-80..C-83) | ✔ (client) | client | ✘ | — |
| `blocks` (C-54) | ✘ | both | ✔ | blocs AXION non enregistrés |
| `items` (C-55) | ✘ | client | ✔ | modèle vanilla de secours |
| `integration_rfx` (C-76) | ✘ | both | ✔ | aucune intégration |

- R-1800 : un module désactivé n'est pas initialisé, ne crée aucun thread, n'alloue rien et n'apparaît pas dans les budgets.
- R-1801 : la désactivation n'empêche jamais le chargement du monde et **ne détruit aucune donnée persistée** : désactiver `deformation` conserve les champs en NBT, qui redeviennent actifs à la réactivation.
- R-1802 : la liste des modules actifs est affichée par `/axion status` et incluse au dump.

## 24.2 Niveaux de qualité

| Sous-système | Q-0 | Q-1 | Q-2 (défaut) | Q-3 | Q-4 |
|---|---|---|---|---|---|
| `deformation` | variantes de mesh | plastique ≤ 6³ | + élastique, ≤ 10³ | + résidus, ≤ 14³ | + masse-ressort, ≤ 16³, déchirure |
| `particles` | figé | 4 itérations, proxies | + collision monde | + auto-collision, déchirure | + sous-pas doublés |
| `shadows` | aucune | contact | carte 1024, PCF 3×3 | carte 2048, PCF 5×5 | + cascade unique affinée |
| `decals` | aucun | 16 par assembly | 32 | 64 | 64 + haute résolution |
| `occlusion` | off | off | 256×144 | 320×180 | 384×216 |
| `lighting` | vanilla-compat | PBR sans sonde | PBR + sonde SH | + préfiltrage spéculaire | + clearcoat/sheen/aniso |
| `skinning` | CPU plafonné | GPU 16 instances | 32 | 64 | 128 |
| `collider_refit` | variantes | seuil d'étape | seuil 4 cm | seuil 2 cm | seuil 1 cm |
| `reflections` | off | off | sonde | sonde | + SSR (EXPERIMENTAL) |
| `parallax` | off | off | off | off | activé |

- R-1810 : chaque niveau est **implémenté et testé**. Un niveau n'est jamais un placeholder.
- R-1811 : le gouverneur (C-77) choisit et ajuste ; l'utilisateur peut forcer par sous-système.
- R-1812 : les niveaux serveur (`deformation` refit, `particles`, `collider_refit`) n'affectent jamais la correction de la simulation (R-841).

## 24.3 Chargement à la demande

- R-1820 : le code client n'est jamais chargé sur serveur dédié (R-040), par séparation de packages et `DistExecutor`.
- R-1821 : assets chargés à la demande, déchargés après `assets.unload_delay_s`.
- R-1822 : les ressources GPU de déformation (pages, TBO) sont allouées à la première assembly déformée visible, jamais au démarrage.

## 24.4 Fichiers de configuration

```text
<configDir>/axion-common.toml     simulation, budgets, limites, dommage, déformation
<configDir>/axion-client.toml     rendu, qualité, debug, overlay
<configDir>/axion-server.toml     réseau, limites globales, autorisations
```

Contenu complet, défauts et plages : **ANNEXE A.3**.

- R-1830 : les options devant être cohérentes entre client et serveur sont imposées par le serveur au handshake ; la valeur locale du client est ignorée et un message le signale.

---
# PARTIE 25 : PERFORMANCE — THREADING, BUDGETS, DÉGRADATION

## 25.1 Position de principe

Aucun chiffre de performance n'est affirmé dans ce document. Les valeurs ci-dessous sont des **budgets de conception** que le système s'impose et surveille, pas des mesures. Les mesures sont produites par la PARTIE 30 et archivées.

- R-1840 : **la performance ne se résout jamais par la suppression d'une fonctionnalité.** Elle se résout par : LOD, culling, occlusion, sommeil, budgets, batching, SIMD, multithreading, GPU, cache, pooling, chargement à la demande, dirty tracking, **niveaux de qualité** et dégradation progressive. Toute proposition de suppression d'une fonctionnalité pour raison de performance est refusée en revue et remplacée par un niveau de qualité supplémentaire.

## 25.2 Budgets par défaut

La surcharge est ce que le moteur fait quand le budget est dépassé ; le repli, ce qui reste quand elle ne suffit pas. La mention « M6 », « M8 » ou « M9 » désigne un budget dont le sous-système arrive avec ce jalon.

| Budget | Clé | Défaut | Portée | Surcharge | Repli |
|---|---|---|---|---|---|
| Simulation physique par tick | `budgets.sim_ns_per_tick` | 3 000 000 | serveur | paliers `DEGRADED_1` à `DEGRADED_3` (25.6) | `SAFE` : seules les assemblies pilotées par un joueur sont simulées (R-1893) |
| Chaîne de dommage par tick | `budgets.damage_ns_per_tick` | 1 000 000 | serveur | report des impacts de moindre énergie, file bornée (13.6), M6 | agrégation forcée au-delà de `damage.pending_queue_max` (R-1190) |
| Déformation par tick | `budgets.deformation_ns_per_tick` | 1 500 000 | both | traitement par lots avec report borné (14), M6 | niveau de déformation abaissé par C-77 |
| Particules par tick | `budgets.particles_ns_per_tick` | 1 000 000 | both | moins d'itérations, puis moins d'ensembles (17.4), M8 | ensembles écartés figés en pose de repos, repris sans saut (R-1390) |
| Préparation de rendu par frame | `budgets.render_prep_ns` | 2 000 000 | client | à l'échéance, résultat partiel : les candidats non examinés reprennent leur décision d'avant (R-300) | un cran de la chaîne de dégradation du rendu (R-847) |
| Occlusion logicielle | `budgets.occlusion_ns` | 800 000 | client | résolution réduite (R-1531), M9 | occlusion désactivée et journalisée (R-1531) |
| Assets par tick | `budgets.asset_ns_per_tick` | 1 000 000 | both | les compilations restantes attendent les ticks suivants | boîte de remplacement tant que l'asset n'est pas prêt |
| Hooks à vide | `budgets.idle_hook_ns` | 50 000 | both | un tick sans rien à simuler n'appelle ni les fournisseurs ni le natif (R-403) | rien d'autre à différer : le dépassement se dit une fois au journal |
| Soumission FFI | `budgets.submit_ns` | 200 000 | both | les créations d'assemblies s'étalent sur les ticks suivants (R-280) | quatre créations par tick au moins ; les autres commandes partent toujours |
| Mémoire native | `budgets.native_mem_bytes` | 512 MiB | both | l'arène persistante refuse l'asset qui la dépasserait | boîte de remplacement à sa place |
| Mémoire de déformation | `budgets.deform_mem_bytes` | 128 MiB | both | sous-échantillonnage, puis éviction LRU des assemblies lointaines (14), M6 | refus avec `E-8001` |
| Mémoire GPU | `budgets.gpu_mem_bytes` | 512 MiB | client | déchargement LRU des assets non visibles, puis LOD et mips réduits (R-750) | le dépassement restant se dit au journal ; la qualité de déformation s'y ajoute en M6 |
| Bodies actifs | `budgets.max_active_bodies` | 2048 | serveur | les plus éloignés et les plus anciens s'endorment, un ensemble attaché en entier (R-613) | ils restent endormis, jamais supprimés |
| Assemblies déformées | `budgets.max_deformed_assemblies` | 256 | both | les excédentaires gardent leur champ sans nouveaux impacts déformants (14), M6 | elles reçoivent toujours le dommage structurel |
| Refits de collider par tick | `budgets.max_collider_refits_per_tick` | 8 | serveur | les refits en trop attendent, par ordre de priorité (14.9), M6 | le collider garde sa forme (R-1271) |
| Instances visibles | `budgets.max_visible_instances` | 512 | client | toute la frame descend d'un niveau de détail | les retenus les plus lointains sont écartés |
| Triangles par frame | `budgets.max_triangles_frame` | 3 000 000 | client | un cran de la chaîne de dégradation du rendu (R-847) | au dernier cran, plus rien à réduire : le dépassement reste compté |
| Décalques par frame | `budgets.max_decals_frame` | 512 | client | les plus lointains sont ignorés (20), M9 | passe des décalques désactivée au niveau `Q-1` |
| Instances d'ombre | `budgets.max_shadow_instances` | 128 | client | les instances en trop ne projettent pas dans la carte d'ombre (19.8), M9 | ombre de contact, dès `Q-1` |
| Rayons des mods par tick | `budgets.query_ns_per_tick` | 1 000 000 | both | mode approché : les rayons suivants du tick ne testent que les boîtes (R-1775) | aucun rayon n'est refusé, `RayHit.approximate()` dit la réponse approchée |
| Journal latéral par tick | `persistence.journal_ns_per_tick` | 200 000 | serveur | la copie est différée, la plus récente remplaçant la précédente (R-1744) | en fin de tick, une copie au moins, pour que le journal avance toujours |
| Débit réseau par joueur | `net.max_bytes_per_second_per_player` | 32 768 | serveur | dégradation par priorité (R-1664) | ce qui attend part en premier au tick suivant, compté, jamais omis en silence |

- R-1850 : **tout sous-système possède un budget déclaré, une métrique de consommation, une métrique de dépassement, un comportement en surcharge et un fallback** (INV-19). L'absence de l'un des cinq est un défaut bloquant, vérifié par T-007 qui compare le registre de budgets à l'inventaire des composants.

## 25.3 Techniques retenues

| Technique | Où | Statut |
|---|---|---|
| Multithreading (pool dédié) | simulation, dommage, déformation, particules, animation, culling, occlusion, assets | ✔ |
| Job system avec deadline et vol de travail | C-12 | ✔ |
| Parallélisation par îlot physique | C-31 | ✔ |
| Parallélisation par assembly | scene graph, déformation, animation, particules | ✔ |
| Structures SoA | scene graph, champs, culling, animation | ✔ |
| SIMD explicite | culling, gradients, nœuds de lattice, occlusion | ✔ |
| Dirty tracking | scene graph, champs (tranches), pages GPU | ✔ |
| Batching et instancing | C-65 | ✔ |
| Multi-draw indirect | C-65, si GL 4.3 | ✔ optionnel |
| Compute shaders | C-68, si GL 4.3 | ✔ optionnel |
| Réduction des allocations (arènes, pools) | partout | ✔ |
| Réduction des copies (mémoire partagée) | FFI | ✔ |
| Réduction des appels FFI (1 par phase) | INV-04 | ✔ |
| Séparation simulation / rendu (double tampon) | C-40 | ✔ |
| Sommeil agressif | bodies, particules, champs élastiques | ✔ |
| Cache de compilation d'assets et de shaders | C-25, C-63 | ✔ |
| LOD géométrique, de déformation, de particules, d'ombre | C-64, 14.7, 17.4, 19.8 | ✔ |
| Culling distance / frustum / section / occlusion | C-64, C-82 | ✔ |
| Chargement et allocation à la demande | assets, champs, pages GPU | ✔ |
| Niveaux de qualité gouvernés | C-77 | ✔ |
| Compilation JIT de comportements | — | ✘ hors périmètre |
| Physique GPU | — | ✘ hors périmètre |

## 25.4 Double tampon et interpolation

- R-1860 : la simulation écrit dans un tampon ; le rendu lit le précédent. Aucun verrou côté render thread. L'échange a lieu en `TICK_COLLECT`.
- R-1861 : côté client, deux états consécutifs sont conservés pour l'interpolation.

## 25.5 Détection de dépassement

```text
mesure par phase -> fenêtre glissante de 100 ticks (ou frames)
p50, p95, max     -> dépassement déclaré si p95 > budget sur 3 fenêtres
```

- R-1870 : la décision est prise sur le **p95**, jamais sur un pic isolé.

## 25.6 Machine de dégradation (SM-02)

```text
NORMAL -> DEGRADED_1 -> DEGRADED_2 -> DEGRADED_3 -> SAFE
remontée d'un palier à la fois, au plus un toutes les 10 s, après 30 s sous seuil
```

**Paliers, simulation serveur :**

```text
DEGRADED_1  velocity_iterations -1 (min 2) ; max_substeps -1 (min 1) ;
            seuil de refit de collider relevé ; fréquence d'usure divisée par 2
DEGRADED_2  rayon de simulation -25 % ; sommeil des bodies lointains ;
            niveau de déformation -1 pour les assemblies non visibles
DEGRADED_3  particules serveur réduites au minimum ; snapshot_rate -1 cran ;
            plafond de bodies actifs -50 % ; refits limités à 2 par tick
SAFE        seules les assemblies pilotées par un joueur sont simulées ;
            les autres sont figées (kinematic) et signalées ;
            la chaîne de dommage est mise en file et traitée à débit réduit
            (les impacts ne sont PAS perdus)
```

**Paliers, rendu client :** voir 19.12.

- R-1880 : chaque transition est journalisée avec sa cause (métrique, valeur, budget) et émise comme `DegradationEvent` ; l'overlay et `/axion status` l'affichent.
- R-1890 : la dégradation ne modifie jamais le résultat de la simulation d'une façon non observable : elle endort, elle diffère, elle réduit la finesse — elle ne supprime ni ne téléporte.
- R-1891 : en mode `SAFE`, les impacts en attente sont **conservés** et traités progressivement. Aucun dommage n'est perdu à cause d'une surcharge (T-848).
- R-1892 : le mode `SAFE` reste jouable.
- R-1893 : **qui reste simulé en `SAFE`** (ADR-192 D5, amendement A44). Une assembly est pilotée quand **un joueur tient son siège `driver`**, avec ou sans roues ; un mob ou un mod qui conduit ne compte pas. Java le dit au natif à chaque changement par `SET_PILOTED` (opcode 34, ABI 47) ; le véhicule qu'un client prédit y est toujours piloté. Un ensemble attaché se simule dès qu'une de ses assemblies est pilotée, et se fige entier sinon. Une assembly figée est cinématique et à l'arrêt, ses vitesses ou son sommeil gardés puis rendus ; elle porte `SLEEPING` et `SUSPENDED`, émet `SLEEP` et un `CLAMPED` de code 2, et `axion.sim.safe_held` la compte ; les impulsions, forces et couples qu'elle reçoit sont perdus. Une assembly figée par l'API (ADR-183) reste à l'API (T-642).

- R-1894 : **ce que la dégradation endort reste endormi** (ADR-192, précision du 2026-12-11, amendement A83). Un véhicule qu'un palier a endormi — hors du rayon réduit du palier 2, au-delà du plafond réduit du palier 3 — le reste quelle que soit la commande de son conducteur, joueur, mob ou mod : seule la gestion d'activité le réveille, avec la vitesse qu'elle a mise de côté (R-1890). Il signale son sommeil une fois, `SLEEP` et `CLAMPED` de code 2, à l'instant où il s'endort. Le rayon et le plafond **nominaux** (R-612, R-613) ne sont pas changés par cette règle ; ils sont dits ouverts pour un véhicule qu'un mod conduit, qui reçoit un couple ou qui charge sa réserve (ADR-192, questions).

## 25.7 Modes SAFE et DISABLED

```text
SAFE      runtime actif, simulation minimale, rendu minimal.
          Déclencheurs : dépassement persistant, panic récupérée, watchdog,
          H-06 invalidée.
DISABLED  runtime natif inutilisé. Assemblies inertes et préservées.
          Déclencheurs : natif absent, ABI incompatible, contexte POISONED,
          configuration.
```

## 25.8 Watchdog

- R-1900 : vérification toutes les 500 ms : jobs actifs au-delà de `watchdog.job_timeout_ms` (5000), mémoire native et de déformation sous budget, croissance anormale des panics, progression du thread autoritatif.
- R-1901 : le watchdog **ne tue jamais de thread** : il déclenche des dégradations, des annulations coopératives, puis `SAFE`, puis `DISABLED`.

## 25.9 Tests

```text
T-640  dégradation déclenchée par surcharge, paliers dans l'ordre
T-641  remontée avec hystérésis, sans oscillation
T-642  mode SAFE : jeu jouable, assemblies pilotées fonctionnelles
T-643  watchdog : job bloqué -> annulation, pas de deadlock
T-644  scaling mesuré 1..N workers (B-01, B-18)
T-645  aucune allocation dans la boucle chaude après échauffement
T-646  INV-04 : appels FFI par tick sous le seuil
T-007  registre de budgets complet : chaque composant a ses cinq éléments
T-847b impacts conservés en mode SAFE
```

---

# PARTIE 26 : COMPATIBILITÉ GÉNÉRALE

## 26.1 Principe

- R-1910 : AXION n'utilise **aucun** Mixin sur du code de mod tiers ; sa liste de cibles est fermée, minimale et documentée.
- R-1911 : AXION ne modifie ni ne remplace aucun système vanilla (rendu du monde, éclairage, physique d'entité, pathfinding, réseau vanilla, sauvegarde de chunk).
- R-1912 : en cas de conflit détecté, AXION **se retire** de la fonctionnalité concernée et le journalise.

## 26.2 Empreinte Mixin (liste fermée)

| Cible | Type | Motif | Échec toléré |
|---|---|---|---|
| `net.minecraft.client.renderer.LevelRenderer` | `@Inject` | état de visibilité des sections (culling C-64, occluders C-82) | ✔ culling de section désactivé |
| `net.minecraft.client.renderer.GameRenderer` | `@Inject` | détection d'un pipeline de shaders tiers | ✔ backend natif conservé, détection par `ModList` seule |
| `net.minecraft.world.entity.Entity` | `@Inject` sur `positionRider` / `getDismountLocationForPassenger` | occupants sur socket, sortie sûre | ✔ position d'occupant par tick classique |
| `net.minecraft.client.renderer.LightTexture` | `@Inject` (lecture seule) | accès à la texture de lightmap pour le PBR | ✔ facteur de lightmap approché par `getLightColor` |
| `net.minecraft.world.entity.Entity` | `@Inject` à `RETURN` de `collide` (client et serveur), `cancellable` : un déplacement raccourci, jamais allongé | les colliders d'une assembly dans le déplacement des entités : un joueur debout porté par elle (CAP-14, ADR-177 D4, amendement A28 ; injection exacte fixée par ADR-178 D1, `dev.axion.mixin.EntityCollideMixin`, R-714) | ✔ l'entité traverse l'assembly, comme avant |
| `net.minecraft.client.model.HumanoidModel` | `@Inject` à `TAIL` de `setupAnim(LivingEntity, float×5)` (SRG `m_6973_`), client seul | la posture de pilote d'un occupant (`ride`) : bras et jambes posés sur le modèle de l'occupant entre `RenderLivingEvent.Pre` et `Post` (CAP-80, ADR-209 D4, amendement A135, `dev.axion.mixin.HumanoidModelPostureMixin`, R-1123) ; la tête de tout occupant dessiné, au lacet de son regard dans le repère du siège (amendement A149) | ✔ l'occupant garde la pose assise de Minecraft, la tête l'angle de Minecraft |

- R-1920 : toutes les cibles sont du **code Minecraft**, jamais du code de mod (T-024).
- R-1921 : aucune injection n'annule le comportement vanilla ; toutes sont non bloquantes en cas d'échec (colonne « échec toléré »). Une injection Mixin obligatoire au démarrage est interdite.

## 26.3 Interactions avec le vanilla

| Système | Interaction | Garantie |
|---|---|---|
| Entités | `AxionEntity` normale ; entités vanilla en proxies cinématiques | aucun changement de comportement vanilla |
| Blocs | lecture des `VoxelShape` pour les tuiles | aucun bloc modifié, aucun chunk chargé |
| Chunks | suivi du chargement | aucun chargement forcé, hors la trajectoire bornée d'un véhicule piloté ou d'un engin dont un mod la demande (R-646, amendements A5, A173) |
| Dimensions | un monde physique par dimension | cycle de vie suivi |
| Capabilities | AXION n'attache rien à des objets tiers | additif |
| Événements Forge | abonnement seul, jamais d'annulation | R-400 |
| Dégâts vanilla | **observés** et convertis en impacts pour les seules `AxionEntity` | comportement vanilla inchangé pour les autres entités |
| Réseau | canal dédié | aucun paquet vanilla modifié |
| Sauvegarde | NBT d'entité et de BlockEntity + répertoire dédié | INV-10 |
| Pathfinding | non modifié | limite documentée (26.4) |
| Redstone, tick de bloc, météo | non touchés | — |

## 26.4 Limites documentées

- R-1930 : les mobs vanilla ne contournent pas les assemblies AXION (le pathfinding vanilla ignore les entités non bloquantes). Injecter des obstacles dans le pathfinding serait non additif et coûteux. **Atténuation fournie** : une definition peut déclarer `"pathfinding_blocker": true`, ce qui fait poser par AXION des `VoxelShape` temporaires **uniquement via l'API d'entité vanilla `canBeCollidedWith` et une entité de blocage dédiée**, sans toucher au pathfinding lui-même. Cette atténuation est `EXPERIMENTAL`, désactivée par défaut, et son coût est budgété.

## 26.5 Mods tiers

| Catégorie | Risque | Mesure |
|---|---|---|
| Shaders (Iris, Oculus) | prise du pipeline | bascule automatique `VANILLA_CONSUMER` |
| Optimisation de rendu (Sodium/Embeddium, Rubidium) | remplacement du renderer de terrain | AXION n'en dépend pas ; la visibilité de section utilise l'API publique quand elle existe, sinon culling de section et occluders de terrain désactivés, journalisé |
| Optimisation de tick | modification du tick d'entité | AXION n'en dépend pas (R-701) |
| Physique tierce | double simulation | aucune interaction : AXION ne touche pas aux entités des autres mods |
| Transformation de bytecode | conflit de classes | AXION n'instrumente aucun code tiers |
| Mods natifs | conflit de bibliothèque | nom unique, `System.load` absolu, symboles préfixés |
| Protection de zone | destruction de blocs | AXION ne casse aucun bloc par défaut ; si activé, passe par les événements Forge |

- R-1940 : la détection d'un mod tiers sert **uniquement** à choisir un chemin de compatibilité, jamais à modifier la logique métier.
- R-1941 : `/axion compat` affiche la liste des mods détectés et l'effet de cette détection.

## 26.6 Tests

```text
T-650  Forge + AXION seul (client, serveur)
T-651  + mod de shaders : bascule, rendu correct
T-652  + mod d'optimisation de rendu : pas d'erreur, culling dégradé
T-653  + 100 mods synthétiques : démarrage, aucune interférence
T-654  + mod natif tiers simulé : deux natifs chargés
T-655  + mod transformateur de bytecode simulé : démarrage normal
T-024  aucune cible Mixin hors du code Minecraft
T-656  échec simulé de chaque Mixin -> démarrage et dégradation propre
```

---

# PARTIE 27 : COMPATIBILITÉ RUSTFORGE-X

## 27.0 Position fondamentale

```text
AXION ENGINE est un projet INDÉPENDANT :
  dépôt, mod, build, installation, code, architecture, tests, releases propres,
  fonctionnel sans RUSTFORGE-X, sans dépendance obligatoire.

ET il est CONÇU POUR COEXISTER correctement avec RUSTFORGE-X installé
simultanément dans la même instance.

Configuration A : Minecraft + Forge + AXION                -> fonctionnement complet
Configuration B : Minecraft + Forge + RUSTFORGE-X + AXION  -> fonctionnement complet
```

- **INV-06** : aucun système d'AXION ne référence RUSTFORGE-X hors de C-76, et aucun ne le nécessite.
- R-1950 : relation **unidirectionnelle et optionnelle**. AXION peut détecter RUSTFORGE-X ; AXION ne suppose **jamais** que RUSTFORGE-X modifie ou remplace son fonctionnement interne. Aucune dépendance circulaire n'existe ni ne peut exister.

```text
                 ┌─────────────────┐
                 │    Minecraft    │
                 │      Forge      │
                 └────────┬────────┘
             ┌────────────┴────────────┐
      RUSTFORGE-X                AXION ENGINE
       indépendant                indépendant
   runtime / optimisation    3D / physique / déformation
             └──────────┬──────────────┘
                   Compatibles
```

## 27.1 Détection

```java
boolean present = ModList.get().isLoaded("rustforgex");
Optional<String> version = ModList.get().getModContainerById("rustforgex")
        .map(c -> c.getModInfo().getVersion().toString());
```

- R-1960 : détection **une seule fois**, à `FMLLoadCompleteEvent`, résultat immuable pour la session.
- R-1961 : la détection ne charge **aucune** classe de RUSTFORGE-X, n'utilise pas `Class.forName` et ne scanne pas ses fichiers.
- R-1962 : le résultat est affiché par `/axion compat` et inclus au dump.

## 27.2 Ce que la détection change (et ne change pas)

**Ne change jamais :** le comportement de la simulation, du dommage, de la déformation, du rendu, les formats d'asset, de réseau et de persistance, l'API publique, ni aucun résultat de jeu.

**Peut changer (mesures de coexistence, toutes désactivables) :**

| Mesure | Effet | Clé | Défaut |
|---|---|---|---|
| Partage de budget CPU | réduction du nombre de workers AXION | `integration.rustforgex.cpu_share` | `auto` |
| Journalisation enrichie | version de RUSTFORGE-X dans les dumps | — | toujours |
| Marquage de non-transformation | annotation des méthodes de frontière | `integration.rustforgex.hint_no_transform` | `true` |
| Bridge d'information | activation si une API compatible est présente | `integration.rustforgex.bridge` | `auto` |

- R-1970 : `integration.rustforgex.mode = off` désactive **toutes** ces mesures ; AXION se comporte alors exactement comme en configuration A (T-663).

## 27.3 Coexistence : analyse des points de contact

### 27.3.1 Classloading

| Risque | Analyse | Mesure |
|---|---|---|
| Collision de packages | `dev.rustforgex.**` vs `dev.axion.**` | impossible |
| Collision de ressources | `rustforgex.mixins.json` vs `axion.mixins.json` | noms distincts |
| Chargement forcé | AXION ne scanne ni ne force le chargement d'aucune classe tierce | — |
| Dépendance croisée | aucune : C-76 n'utilise que `ModList` | — |

- R-1980 : AXION **ne déclare pas** RUSTFORGE-X dans `mods.toml`, ni en dépendance obligatoire, ni en dépendance optionnelle versionnée. Une dépendance déclarée créerait un ordre de chargement et une contrainte de version inutiles.

### 27.3.2 Instrumentation et bytecode

| Risque | Analyse | Mesure |
|---|---|---|
| Deux transformateurs sur la même classe | RUSTFORGE-X instrumente potentiellement de nombreuses classes ; AXION en touche 4, toutes Minecraft | surface minimale documentée, échec toléré (R-1921) |
| Ordre de transformation | ModLauncher chaîne les transformateurs | AXION n'utilise que Mixin, jamais un `ILaunchPluginService` ni un `ITransformer` propre |
| Stabilité des empreintes de bytecode | les runtimes adaptatifs dépendent de la stabilité du bytecode | R-1990 |

- R-1990 : AXION **ne génère aucune classe à l'exécution** : pas de `ClassWriter` runtime, pas de proxy dynamique dans un chemin chaud, pas de `LambdaMetafactory` custom. Cela préserve la stabilité des empreintes dont dépendent les runtimes adaptatifs.

### 27.3.3 Threads et scheduler

| Risque | Analyse | Mesure |
|---|---|---|
| Sursouscription CPU | chaque mod a son pool | partage de budget (27.4) |
| Pool global partagé | `rayon` global, `ForkJoinPool.commonPool()` | AXION n'utilise **ni l'un ni l'autre** (R-470) |
| Priorités | conflit | workers NORM-1, watchdog MAX, assets MIN |
| Identification | RUSTFORGE-X observe les threads tiers | threads AXION nommés `axion-*`, daemon |
| Blocage du thread autoritatif | les deux ajoutent des hooks | budgets et deadlines des deux côtés |

- R-2000 : AXION n'utilise ni `ForkJoinPool.commonPool()`, ni le pool global de `rayon`, ni `CompletableFuture` sans exécuteur explicite dans un chemin chaud.

### 27.3.4 Tick et événements Forge

- R-2010 : AXION ne suppose **jamais** être le premier ou le dernier gestionnaire d'un événement. Ses hooks sont idempotents par tick et robustes à l'ordre (T-668). L'appariement `submit`/`collect` est auto-réparateur (R-282).

### 27.3.5 Mémoire native et bibliothèques

| Risque | Mesure |
|---|---|
| Collision de nom de bibliothèque | `axion_native` vs `rfx_native` |
| Collision de symboles | préfixe `axion_` exclusif |
| Chemin d'extraction partagé | `<gameDir>/axion/native/<hash>/` vs `<gameDir>/rustforgex/native/<hash>/` |
| `java.library.path` | `System.load` sur chemin absolu |
| Dépendances Rust dupliquées | liaison statique, aucun symbole non préfixé exporté |
| Budget mémoire natif | budgets séparés, total visible dans `/axion status` |

- R-2020 : le binaire natif est **lié statiquement** (hors libc système et CRT Windows) et n'exporte que les symboles `axion_*` (script de version sur Linux/macOS, `.def` sur Windows). Vérifié par T-661.

### 27.3.6 Rendu

- R-2030 : AXION respecte strictement la discipline d'état GL (19.3) et restaure FBO et état après chaque passe, y compris la passe d'ombre. Si un autre mod ajoute une préparation de rendu, elle n'entre pas en conflit tant qu'elle ne détourne pas le contexte GL. AXION ne réserve jamais le framebuffer principal ni ne modifie sa configuration.

### 27.3.7 Réseau, monde, sauvegarde

- R-2040 : canal `axion:main` distinct ; données hors du monde dans `<gameDir>/axion/` ; aucun couplage d'ordre de sauvegarde.

### 27.3.8 Cycle de vie et arrêt

- R-2050 : AXION libère toutes ses ressources natives à `ServerStoppedEvent` et à la fermeture du client, sans dépendre de l'ordre d'arrêt des autres mods.
- R-2051 : AXION n'installe aucun `Runtime.addShutdownHook` bloquant ni finaliseur.

## 27.4 Partage du budget CPU

```text
si RUSTFORGE-X détecté et integration.rustforgex.cpu_share == "auto" :
    workers_axion = clamp(floor((cores - 2) * 0.5), 1, config.max_workers)
sinon :
    workers_axion = clamp(cores - 2, 1, config.max_workers)
```

- R-2060 : heuristique **documentée**, pas une négociation. Journalisée, visible dans `/axion status`, surchargeable (`full | half | auto | <n>`).
- R-2061 : AXION ne suppose pas connaître le nombre de threads de RUSTFORGE-X et ne tente jamais de le modifier.
- R-2062 : la réduction du nombre de workers **ne réduit aucune fonctionnalité** : elle allonge le temps de calcul, ce que le gouverneur de qualité absorbe en ajustant les niveaux. Les fonctionnalités restent toutes disponibles.

## 27.5 Bridge d'interopérabilité optionnel (C-76)

```java
final class RfxBridge {
    private static final String[] CANDIDATE_ENTRY_POINTS = { "dev.rustforgex.api.RustForgeXApi" };

    static Optional<RfxBridge> tryCreate() {
        if (!ModList.get().isLoaded("rustforgex")) return Optional.empty();
        if (!config.integration.rustforgex.bridge) return Optional.empty();
        for (String cn : CANDIDATE_ENTRY_POINTS) {
            try {
                Class<?> c = Class.forName(cn, false, RfxBridge.class.getClassLoader());
                MethodHandle get = lookupOptional(c, "get");
                if (get == null) continue;
                return Optional.of(new RfxBridge(c, get));
            } catch (Throwable t) {
                LOG.debug("Bridge RUSTFORGE-X indisponible ({}) : {}", cn, t.toString());
            }
        }
        return Optional.empty();
    }
}
```

- R-2070 : bridge **entièrement réflexif** ; aucun type de RUSTFORGE-X référencé à la compilation, aucune dépendance Gradle, même `compileOnly`.
- R-2071 : toute exception, tout `NoClassDefFoundError`, toute signature inattendue est capturée, journalisée en `DEBUG`, et désactive le bridge pour la session, **sans aucun impact** sur le reste d'AXION.
- R-2072 : le bridge n'est **jamais** sur un chemin chaud : au plus un échange par seconde, plus les transitions d'état.
- R-2073 : le bridge ne délègue **aucune** fonctionnalité. Il échange des **informations** :
  1. AXION publie son état (workers, budgets, niveaux de qualité, mode de dégradation, mémoire native) ;
  2. AXION peut lire une information d'environnement (par exemple le nombre de threads utilisés par l'autre runtime) pour affiner son heuristique de partage CPU.
- R-2074 : si le bridge est absent ou inactif, AXION fonctionne **exactement** de la même manière, aux heuristiques de partage CPU près.
- R-2075 : **aucun test d'acceptation d'AXION ne dépend du bridge.** Le bridge a ses propres tests, tous exécutables sans RUSTFORGE-X (par simulation).

## 27.6 Indication de non-transformation

- R-2080 : AXION expose une annotation `@AxionNativeBoundary` (rétention `CLASS`, dans `axion-api`) sur les méthodes qui traversent la frontière FFI ou qui doivent s'exécuter sur le thread autoritatif sans réordonnancement.
- R-2081 : cette annotation est **purement informative**. AXION ne suppose pas qu'un autre mod la lit, la comprend ou la respecte. Son ignorance n'a aucune conséquence sur la correction d'AXION, qui repose sur ses propres invariants (INV-03, INV-04, R-282).
- R-2082 : `COMPATIBILITY.md` la décrit pour tout mod d'optimisation, sans désigner RUSTFORGE-X comme destinataire privilégié.

## 27.7 Comment RUSTFORGE-X pourrait optimiser AXION (sans qu'AXION en dépende)

Cette section est **informative** et ne crée aucune obligation ni aucune dépendance.

```text
- le code Java d'AXION dans les chemins chauds est un passe-plat vers le natif :
  il est court, sans allocation, sans réflexion, et annoté @AxionNativeBoundary.
  Un runtime adaptatif y trouvera peu à optimiser, ce qui est voulu : le travail
  lourd est déjà natif.
- les hooks d'AXION sont peu nombreux, bornés en temps et idempotents : un
  runtime qui les mesure obtiendra des profils stables.
- AXION ne génère aucune classe à l'exécution (R-1990) : les empreintes de
  bytecode restent stables, ce qui évite les invalidations en cascade.
- AXION expose ses budgets et ses niveaux de qualité par le bridge : un runtime
  qui libère du CPU peut le signaler, et AXION relèvera naturellement ses
  niveaux par son propre gouverneur, sans logique dédiée.
- réciproquement, si RUSTFORGE-X consomme davantage de CPU, les budgets d'AXION
  seront dépassés et son gouverneur baissera ses niveaux : la coexistence
  s'autorégule par les mesures, pas par une négociation.
```

## 27.8 Ce qu'AXION ne fera jamais

```text
- déclarer une dépendance (obligatoire ou optionnelle) dans mods.toml
- importer, compiler contre, ou embarquer du code de RUSTFORGE-X
- supposer une version, une API, un comportement ou une présence
- déléguer une fonctionnalité, un calcul ou une décision
- désactiver une de ses fonctionnalités parce que RUSTFORGE-X est présent
  (hors partage de budget CPU, qui n'enlève aucune fonctionnalité)
- modifier ses formats, ses protocoles ou son API selon sa présence
- charger une de ses classes
- l'empêcher de fonctionner
```

## 27.9 Fallback

```text
RUSTFORGE-X absent  -> AXION : fonctionnement normal, complet, sans dégradation
RUSTFORGE-X présent -> AXION : fonctionnement normal, complet
                              + heuristique de partage CPU (désactivable)
                              + bridge d'information optionnel (réflexif)
                              + journalisation enrichie
```

## 27.10 Stratégie de test de coexistence

### 27.10.1 Mod de simulation (obligatoire, toujours exécuté)

`axion-testmod-coexist`, écrit par le projet AXION, reproduit les comportements de coexistence d'un runtime adaptatif natif :

```text
- charge sa propre bibliothèque native (stub Rust, symboles cx_*)
- crée un pool de workers (cores/2), un thread d'analyse, un watchdog
- s'abonne à ServerTickEvent en HIGHEST (PRE) et LOWEST (POST)
- installe un ILaunchPluginService instrumentant des classes Minecraft,
  y compris celles ciblées par les Mixins d'AXION
- alloue et libère de la mémoire native en continu
- expose une classe dev.rustforgex.api.RustForgeXApi factice, activable,
  pour exercer le chemin du bridge (présence, absence, exceptions)
- peut simuler : hook lent, exception dans un hook, absence de POST,
  consommation CPU variable
```

- R-2090 : ce mod est **obligatoire** dans la matrice de CI et rend le scénario de coexistence testable sans dépendre d'un tiers. Il n'est **jamais** distribué.

### 27.10.2 Test avec l'artefact réel (obligatoire quand disponible)

- R-2100 : la CI cherche `rustforgex-<version>.jar` (variable `RUSTFORGEX_JAR` ou dépôt d'artefacts). Présent → matrice complète. Absent → job `SKIPPED_UNAVAILABLE`, et `COMPATIBILITY.md` de la release indique « coexistence avec RUSTFORGE-X : vérifiée par simulation, non vérifiée avec l'artefact réel pour cette version ». Il est **interdit** de déclarer la coexistence vérifiée sans exécution réelle.

### 27.10.3 Matrice

| ID | Configuration | Vérifications |
|---|---|---|
| T-660 | Forge + AXION | tous les tests de base |
| T-661 | Forge + AXION | table de symboles : seuls `axion_*` |
| T-662 | Forge + testmod seul | le simulateur fonctionne |
| T-663 | + AXION, `mode = off` | aucune différence de comportement mesurable |
| T-664 | + AXION, `mode = auto` | heuristique CPU appliquée et journalisée ; **toutes les fonctionnalités restent disponibles** |
| T-665 | API factice activée | bridge actif, échange de métriques, aucune régression |
| T-666 | API factice absente | bridge inactif, log DEBUG, aucune régression |
| T-667 | API factice levant des exceptions | bridge désactivé proprement |
| T-668 | priorités d'événements inversées | aucun effet |
| T-669 | hook tiers lent (50 ms) | dégradation propre, sans blâmer ni bloquer |
| T-670 | hook tiers absent au POST | appariement implicite, état sain |
| T-671 | instrumentation tierce sur les classes Mixin d'AXION | démarrage, Mixins appliqués ou fonctionnalité désactivée proprement |
| T-676 | testmod consommant 50 % du CPU | gouverneur baisse les niveaux, jeu jouable, déformation toujours présente à Q-1 |
| T-672 | + RUSTFORGE-X réel (si disponible) | 30 min de jeu, sauvegarde, rechargement, arrêt propre |
| T-673 | idem, serveur dédié + 4 clients | 30 min, aucune désynchronisation |
| T-674 | retrait d'AXION après T-672 | monde chargeable, RUSTFORGE-X fonctionne |
| T-675 | retrait de RUSTFORGE-X après T-672 | monde chargeable, AXION identique |

**Acceptance.** T-660 à T-671 et T-676 passent inconditionnellement. T-672 à T-675 passent si l'artefact est disponible, sinon sont rapportés `SKIPPED_UNAVAILABLE`, jamais déclarés réussis.

---

# PARTIE 28 : SÉCURITÉ, STABILITÉ, CONFINEMENT

## 28.1 Surface d'attaque

```text
- assets (resource packs, y compris server resource pack)
- definitions, matériaux, profils, règles, enregistrés par les mods installés (ADR-162)
- paquets réseau reçus, dont les lots d'ImpactDesc et les instantanés de champ
- NBT d'entités et de BlockEntity (mondes partagés)
- entrées de contrôle des joueurs
- fichiers de cache sur disque
```

- R-2110 : toute donnée de ces sources est traitée comme hostile : validée, bornée, incapable de provoquer une allocation non bornée, une boucle infinie, un accès hors limites ou une exécution de code.

## 28.2 Code `unsafe` en Rust

- R-2120 : `unsafe` confiné à `ax-ffi` (frontière JNI) et `ax-mem` (arènes et pool de pages). Tout autre crate déclare `#![forbid(unsafe_code)]`.
- R-2121 : chaque bloc `unsafe` porte un commentaire `// SAFETY:` ; `clippy::undocumented_unsafe_blocks` en `deny`.
- R-2122 : les crates contenant du `unsafe` sont couverts par Miri en CI sur leurs tests unitaires.

## 28.3 Limites dures

| Limite | Clé | Défaut |
|---|---|---|
| Taille de source d'asset | `assets.max_source_bytes` | 128 MiB |
| Taille d'asset compilé | `assets.max_compiled_bytes` | 256 MiB |
| Données de déformation par asset | `assets.max_deform_bytes` | 4 MiB |
| Vertices / indices par asset | — | 2e6 / 6e6 |
| Nodes / bones / matériaux / parts / régions / liaisons | — | 4096 / 128 / 256 / 64 / 32 / 256 |
| Nœuds de lattice par région | — | 4096 (16³) |
| Champ par assembly | `deformation.max_field_bytes_per_assembly` | 256 KiB |
| Résidus par assembly | `deformation.max_residual_vertices` | 4096 |
| Impacts par tick | `damage.max_impacts_per_tick` | 512 |
| Énergie d'un impact | `damage.max_impact_energy` | 1 GJ (A398) |
| Détachements par tick | `damage.max_detach_per_tick` | 4 |
| Débris par dimension | `damage.max_debris` | 96 |
| Génération de débris | `damage.max_debris_generation` | 2 |
| Particules par ensemble | — | 4096 |
| Assemblies par dimension | `limits.max_assemblies_per_dimension` | 4096 |
| Paquets C→S par seconde | `net.max_packets_per_second` | 40 |
| Taille d'un paquet | — | 32 KiB |
| Persistance par assembly | `persistence.max_bytes_per_assembly` | 64 KiB |
| Blob personnalisé | `persistence.max_custom_bytes` | 16 KiB |
| Durée de compilation d'un asset | `assets.max_compile_ms` | 30 000 |

- R-2130 : chaque limite est vérifiée **avant** l'allocation correspondante.
- R-2131 : le franchissement produit une erreur nommée, jamais une dégradation silencieuse.
- R-2132 : `limits.max_assemblies_per_dimension` vaut pour **toute création par AXION** — `/axion spawn` (les assemblies que son NBT porte en passagers comptées), `AssemblyService.spawn` et l'objet des véhicules. Une demande qui ferait dépasser le plafond aux assemblies **chargées** de la dimension est refusée entière, rien n'est créé, et le refus dit la limite (`IllegalStateException` pour l'API). Relire une assembly sauvegardée, la changer de dimension ou la rendre depuis le journal latéral n'en crée aucune et n'est jamais refusé (R-704, R-1710) (ADR-206, précision).

## 28.4 Confinement des pannes

```text
Asset défaillant        -> cet asset marqué FAILED, fallback visuel
Definition défaillante  -> refusée individuellement
Assembly défaillante    -> figée (kinematic) et signalée
Champ de déformation
  incohérent            -> région remise à zéro, instantané demandé au serveur
Panic Rust récupérée    -> compteur, log ; contexte incohérent -> POISONED -> DISABLED
Erreur GL               -> passe abandonnée ; 3 frames en erreur -> backend vanilla
Extension tierce        -> isolée, désactivée après 5 échecs
Dépassement de budget   -> baisse de niveau puis dégradation
```

- R-2140 : aucun de ces chemins ne provoque l'arrêt du serveur, la fermeture du client, la perte du monde ou la corruption d'une sauvegarde.

## 28.5 Vie privée

- R-2150 : aucune donnée personnelle collectée, stockée ou transmise ; aucune connexion sortante ; contenu du dump documenté exhaustivement.

## 28.6 Reproduction d'incident

- R-2160 : si `debug.record_incidents = true` (défaut faux), AXION enregistre la séquence d'entrées de simulation et d'impacts permettant de rejouer un scénario hors ligne via `axion-cli replay`. Aucune donnée de monde ni de joueur.

## 28.7 Tests

```text
T-680  fuzzing des importeurs : 10 M d'exécutions, aucun crash
T-681  fuzzing du lecteur A3D : idem
T-682  fuzzing du décodeur de paquets, incluant ImpactDesc et instantanés : idem
T-683  asset annonçant des tailles absurdes : refus sans allocation
T-684  definition récursive ou cyclique : refus
T-685  NBT malformé, champ de déformation corrompu : entité inerte, pas de crash
T-686  cache altéré : rejeté et recompilé
T-687  100 000 paquets/s d'un client : rate limiting, serveur stable
T-688  compilation dépassant le temps limite : annulée proprement
T-689  aucun accès disque hors des répertoires autorisés
T-690  lot d'impacts hostile (énergie 1e30, indices invalides) : borné, ignoré
T-691  instantané de champ hostile (taille annoncée énorme) : refus sans allocation
```

---
# PARTIE 29 : STRATÉGIE DE TEST

## 29.1 Principes

- R-2170 : un test qui échoue n'est **jamais** désactivé pour faire passer la CI.
- R-2171 : un test instable est traité comme un défaut réel.
- R-2172 : tout composant `STABLE` a ses tests, ses métriques, son fallback et sa documentation.
- R-2173 : tout défaut corrigé donne lieu à un test de non-régression portant son identifiant.
- R-2174 : **toute fonctionnalité `EXPERIMENTAL` est testée comme une fonctionnalité `STABLE`**, avec des tolérances plus larges ; elle n'est simplement pas activée par défaut.

## 29.2 Pyramide

```text
                    /\
                   /  \      Compatibilité & coexistence     ~40 tests
                  /----\
                 /      \    Stress & endurance              ~30 tests
                /--------\
               /          \  Gameplay & bout en bout        ~140 tests
              /------------\
             /              \ Intégration (Java<->Rust,
            /                \ Forge, client/serveur, réseau) ~170 tests
           /------------------\
          /                    \ Unitaires (Rust + Java)      ~900 tests
         /______________________\
```

Objectifs de couverture fonctionnelle, pas quotas de remplissage.

## 29.3 Tests unitaires

**Rust :**

```text
ax-math      quaternions, rebasage, conversions, propriétés (proptest)
ax-model     encodage/décodage repr(C), tailles et alignements figés, parité Java
ax-mem       arènes, pool de pages de déformation, bilans, dépassements
ax-jobs      ordonnancement, annulation, deadlines, absence de pool global
ax-core      handles, générations, contexte
ax-det       NOYAU DÉTERMINISTE : vecteurs d'or, absence de transcendantes,
             stabilité inter-plateformes, quantification
ax-asset     importeurs, validateur (une erreur par règle), optimizer,
             compilateur de déformation et de structure, lecteur/écrivain A3D
ax-scene     propagation, dirty tracking, ordre topologique, états de node
ax-physics   intégration analytique, contacts, joints, sommeil, requêtes,
             tuiles monde, flottabilité
ax-impact    masse effective, énergie, aire, agrégation, tri déterministe
ax-damage    répartition, propagation, étapes, hystérésis, actions déclaratives
ax-deform    noyau d'application, élastique/plastique, saturation, ancrages,
             gradient, quantification, LOD, sérialisation, réparation
ax-struct    graphe, propagation, rupture, composante connexe, détachement
ax-refit     déformation de points d'enveloppe, re-hull, bornes, budget
ax-vehicle   suspension, pneus, transmission, différentiels, couplage dommage
ax-anim      échantillonnage glTF, blending, palettes, sources procédurales
ax-cloth     convergence XPBD, contraintes, ancrages, déchirure, modes d'autorité
ax-render-prep culling, occlusion logicielle, LOD, tri, palettes, pages
ax-net       quantification, delta, ImpactDesc compact, empreintes, bornes,
             décodage hostile
ax-wear      canaux, seuils, décroissance, décalques
```

**Java :** configuration, NBT, encodage de paquets, ressources, registries, cycle de vie des handles, API publique (contrats, threads, erreurs, validation de `ImpactSpec`), règles ArchUnit (isolation Forge, client/serveur, absence de cycle, absence de nom de mod, absence de `commonPool`).

- R-2180 : les tailles et alignements `repr(C)` sont vérifiés par assertions statiques en Rust **et** par un test Java lisant les offsets générés (T-005).

## 29.4 Tests d'intégration

```text
Java <-> Rust    chaque contrat IF-01..IF-07, données réelles et hostiles,
                 comptage des traversées FFI
Bootstrap        nominal, natif absent, ABI incompatible, disque non inscriptible
Assets           compilation, cache, reload, fallback, déformation compilée
Forge            client, serveur dédié, cycle de vie complet, échecs de Mixin
Client/serveur   connexion, spawn, mouvement, impact, déformation, détachement,
                 réparation, déconnexion, reconnexion
Networking       perte, latence, désordre, corruption, rate limiting,
                 reconstruction de déformation, divergence et resynchronisation
Persistance      sauvegarde, rechargement, migration, retrait du mod
Rendu            backends, bascule, ressources GPU, shaders, ombres, occlusion
```

## 29.5 Tests de gameplay et scénarios déclaratifs

GameTest de Minecraft 1.20.1 + scénarios JSON :

```json
tests/gameplay/damage/frontal_crash.json
{
  "structure": "axion:test/flat_32",
  "setup":  [ { "spawn": "axion:example/buggy", "at": [16,4,8], "rot": [0,0,0,1] },
              { "fill": { "from": [12,4,20], "to": [20,8,20], "block": "minecraft:stone" } } ],
  "inputs": [ { "tick": 20, "assembly": 0, "throttle": 1.0 } ],
  "asserts":[ { "tick": 120, "assembly": 0, "part": "bumper_front",
                "deform_max": { "min": 0.05 } },
              { "tick": 120, "assembly": 0, "part": "hood",
                "stage": { "in": ["DAMAGED","HEAVY","DESTROYED"] } },
              { "tick": 200, "assembly": 0, "structure": { "hood_to_body":
                { "integrity_max": 0.5 } } },
              { "tick": 200, "debris_count": { "min": 0 } } ],
  "tolerance": { "position": 0.5, "deform": 0.02 }
}
```

Domaines couverts : physique, empilements, véhicules, joints, **impacts**, **déformation**, **structure et détachement**, **réparation**, **usure et décalques**, sièges, interactions, sockets, attaches, animations, particules, blocs, items, persistance, réseau.

- R-2190 : chaque scénario est reproductible sur une même machine ; sa tolérance est déclarée et jamais élargie pour faire passer un test.

## 29.6 Test de bout en bout obligatoire (T-970)

```text
BLENDER
  scène de référence tests/fixtures/blender/reference_vehicle.blend
  (carrosserie en panneaux, portes sur charnières, capot, vitres BRITTLE,
   compartiment moteur INTERNAL, roues, sièges, sockets, vertex groups de
   déformation, liaisons structurelles annotées)
   ↓ export GLB par l'addon
IMPORT               C-21, sans erreur
VALIDATION           C-22, zéro erreur, avertissements listés et attendus
COMPILATION A3D      C-23 + C-28 : régions, poids, ancrages, graphe structurel
DEFINITION JSON      tests/fixtures/definitions/reference_vehicle.json
CHARGEMENT MINECRAFT serveur dédié + client
SPAWN                /axion spawn
PHYSIQUE             le véhicule repose, roule, tourne, freine
COLLISION            impact frontal contre un mur de blocs à 12 m/s
IMPACT               C-41 produit des impacts cohérents en énergie
DÉFORMATION          l'avant s'enfonce visiblement et progressivement
DÉGÂTS STRUCTURELS   intégrités décroissantes, capot en HEAVY
DÉTACHEMENT          le capot se détache et devient un débris physique
RÉVÉLATION           le compartiment moteur devient visible
COLLIDER             la collision reflète l'avant enfoncé (écart <= seuil)
RENDU                déformation, décalques et usure visibles dans les deux backends
RÉSEAU               un second client voit exactement la même déformation
SAUVEGARDE           arrêt du serveur
RECHARGEMENT         état identique bit à bit (champ, structure, usure)
RÉPARATION           /axion repair --level full restaure progressivement
VÉRIFICATION FINALE  aucun code Java spécifique au véhicule n'a été écrit
```

- R-2200 : ce scénario est **obligatoire** et exécuté en CI à chaque build de `main`. Son échec bloque la fusion.
- R-2201 : une variante `T-971` exécute le même scénario avec `deformation` désactivé (`Q-0`) et vérifie que le fallback par variantes de mesh produit un résultat cohérent, persisté et synchronisé.

## 29.7 Tests de stress et d'endurance

```text
S-01  2000 corps rigides, 10 min
S-02  200 véhicules pilotés par script, 10 min
S-03  assets à 2e6 vertices, 50 assemblies visibles
S-04  10 000 collisions/s soutenues
S-05  500 joints en chaînes et grilles
S-06  compilation de 500 assets à froid
S-07  spawn/despawn de 100 000 assemblies (fuites de handles, mémoire, GPU)
S-08  20 joueurs simulés, 1 h, serveur dédié
S-09  100 changements de resource pack
S-10  chargement/déchargement de chunks en continu, 1 h
S-11  alternance de dimensions, 30 min
S-12  dégradation forcée puis relâchement, 100 cycles
S-13  1000 assemblies déformables recevant 10 impacts/s chacune, 10 min
S-14  500 détachements et 5000 débris sur 10 min, avec éviction
S-15  déformation + réparation en boucle sur 1000 objets, 30 min
S-16  1000 ensembles de particules VISUAL, 10 min
S-17  saturation du budget mémoire de déformation, éviction et récupération
```

- R-2210 : tout test d'endurance mesure la mémoire (JVM, native, déformation, GPU) au début et à la fin ; une croissance monotone non expliquée est un échec.

## 29.8 Infrastructure

```text
./gradlew test | integrationTest | gameTest | stressTest
cargo nextest run --workspace
fixtures : tests/fixtures/{models,a3d,definitions,packets,worlds,renders,blender,det}
corpus de fuzzing versionné : fuzz/corpus/<cible>/
graines fixes pour tout PRNG de test
```

- R-2220 : aucun test ne dépend du réseau, d'un service externe, de l'horloge murale, ni de l'ordre d'exécution des autres tests.

---

# PARTIE 30 : BENCHMARKS

## 30.1 Position de principe

- R-2230 : **aucun chiffre de performance publié sans fichier de résultats généré** par le harnais. Documentation, README, notes de version et sorties de `/axion` ne citent que des valeurs issues de `benchmarks/results/`.
- R-2231 : tout résultat archivé porte date, commit, plateforme (OS, CPU, GPU, pilote, JVM), configuration, niveaux de qualité, version du harnais, et données brutes par itération.

## 30.2 Ce qui est mesuré

| ID | Benchmark | Mesure |
|---|---|---|
| B-01 | Simulation N corps | temps de pas vs N et workers |
| B-02 | Scene graph | propagation vs nombre de nodes |
| B-03 | Requêtes spatiales | raycasts/s, sweeps/s |
| B-04 | Véhicules | temps par véhicule, scaling |
| B-05 | Animation | échantillonnage par assembly et par bone |
| B-06 | Particules | temps par particule et par itération, par mode d'autorité |
| B-07 | FFI | aller-retour vide, coût par élément en lot |
| B-08 | Télémétrie | surcoût de l'instrumentation |
| B-09 | Compilation d'asset | par format, taille, options |
| B-10 | Chargement A3D | temps et mémoire par masque de sections |
| B-11 | Préparation de rendu | culling + LOD + tri vs instances |
| B-12 | Rendu GPU | draw calls, triangles, temps GPU (timer queries) |
| B-13 | Réseau | octets/s par assembly et par joueur, coût CPU d'encodage |
| B-14 | Collision monde | construction de tuile, tuiles/s |
| B-15 | Mémoire | empreinte par assembly et par asset |
| B-16 | Tick complet | coût AXION dans le tick, à vide et en charge |
| B-17 | Frame complète | coût AXION dans la frame, à vide et en charge |
| **B-18** | **Solveur d'impacts** | impacts/s, coût par impact, scaling |
| **B-19** | **Déformation** | coût par impact et par nœud, par niveau de qualité, scaling |
| **B-20** | **Mémoire de déformation** | octets par assembly déformée, par région, après compression |
| **B-21** | **Refit de collider** | coût par refit vs nombre de points, re-hull |
| **B-22** | **Propagation structurelle et détachement** | coût par détachement, par taille de composante |
| **B-23** | **Réseau de déformation** | octets par impact, par instantané, trafic vs nombre d'impacts |
| **B-24** | **Persistance de déformation** | octets écrits, temps de sérialisation et de restauration |
| **B-25** | **Déformation GPU** | coût par sommet déformé, chemins UBO/TBO/compute |
| **B-26** | **Décalques et usure** | coût de la passe, par décalque |
| **B-27** | **Ombres AXION** | coût de la passe, par résolution et par instance |
| **B-28** | **Occlusion logicielle** | coût de rastérisation, taux de rejet |
| **B-29** | **Sonde d'environnement** | coût de reconstruction et de préfiltrage |
| **B-30** | **Scénario de bout en bout** | coût total d'un crash complet (impact → réseau → rendu) |

## 30.3 Méthodologie normative

```text
1. échauffement 30 s non mesuré
2. au moins 5 exécutions indépendantes de 60 s
3. rapporter p50, p95, p99, min, max, écart-type ; jamais la moyenne seule
4. configuration figée et journalisée (fréquence CPU, alimentation, VSync off,
   niveaux de qualité explicites)
5. comparaisons uniquement au sein d'une même session de mesure
6. toute comparaison "avec / sans" utilise la même scène, la même graine,
   le même matériel
```

- R-2240 : `criterion` pour Rust, `JMH` pour les micro-benchmarks Java, harnais C-72 en jeu (monde déterministe, entrées scriptées, sortie JSON).
- R-2241 : B-01..B-10, B-13..B-16, B-18..B-24 et B-30 sont exécutables en serveur dédié headless.
- R-2242 : les benchmarks GPU utilisent `GL_TIME_ELAPSED` et séparent le temps CPU de préparation du temps GPU.
- R-2243 : chaque benchmark de déformation est exécuté **à chaque niveau de qualité** et le résultat archivé par niveau, ce qui documente le coût réel de chaque graduation.

## 30.4 Format de résultat

```json
{ "schema": 2, "benchmark": "B-19", "commit": "…", "date": "…",
  "platform": { "os":"…","cpu":"…","cores":8,"gpu":"…","driver":"…","jvm":"…" },
  "config": { "workers":4, "fixed_dt":0.0166667, "quality": { "deformation": 3 } },
  "parameters": { "assemblies":100, "impacts_per_second":10, "lattice":"10x8x10" },
  "runs": [ { "samples_ns": [ … ] } ],
  "stats": { "p50_ns":0,"p95_ns":0,"p99_ns":0,"min_ns":0,"max_ns":0,"stddev_ns":0 } }
```

## 30.5 Non-régression

- R-2250 : la CI exécute un sous-ensemble rapide (B-01, B-02, B-07, B-09, B-11, **B-18, B-19, B-21, B-23**) et compare au dernier résultat archivé de la même plateforme.
- R-2251 : une régression supérieure à 20 % sur le p95 **bloque la fusion** jusqu'à explication documentée.
- R-2252 : les résultats de CI servent à détecter les régressions grossières ; les chiffres publiés proviennent de mesures sur matériel de référence documenté.

---

# PARTIE 31 : PROFILING ET DEBUGGING

## 31.1 Domaines profilés

```text
CPU Java    hooks, encodage réseau, persistance, extensions tierces
CPU natif   par phase de simulation, par étape de la chaîne de dommage,
            par job, par assembly, par région de déformation
GPU         par passe, par matériau, passe d'ombre, passe de décalques
Mémoire     JVM, native par catégorie, arène de déformation, GPU par arène
FFI         appels, octets, temps
Assets      par étape du pipeline, y compris compilation de déformation
Réseau      octets par type de paquet, dont impacts et instantanés
```

## 31.2 Outils

- R-2260 : `/axion metrics export` produit un JSON complet.
- R-2261 : `-Daxion.profile=chrome` produit une trace Chrome Trace Event ouvrable dans Perfetto, incluant les spans natifs (phase → job → sous-tâche → région).
- R-2262 : les spans natifs sont désactivés par défaut, avec un surcoût mesuré (B-08).
- R-2263 : AXION est compatible avec async-profiler et JFR ; aucun agent propriétaire ; symboles natifs en debug info dans les builds de développement.

## 31.3 Mode développeur

`-Daxion.dev=true` : assertions (threads, invariants, état GL, bornes de champ), sommes de contrôle des tampons FFI, validation renforcée au chargement, overlays disponibles, traces détaillées, cache d'assets désactivable, **vérification systématique de l'empreinte de champ client/serveur à chaque tick**.

- R-2270 : le mode développeur est **totalement inerte** en production (T-702).

## 31.4 Overlays de debug

```text
colliders, aabb, bodies, contacts, normals, joints, limits, raycasts, wheels,
suspension, bones, nodes, pivots, sockets, damage_zones, subzones,
impacts (points et vecteurs d'énergie), deform_lattice (nœuds, déplacements,
ancrages), deform_heat (carte de déformation par couleur), strain,
structure (liaisons colorées par intégrité), parts, wear, decals, lod, culling,
occluders, occlusion_buffer, shadow_map, probe, world_tiles, center_of_mass,
network (interpolé vs autoritatif, divergence de champ), budgets, quality,
sensors (le volume de chaque capteur déclaré, ADR-174),
seats (l'occupant de chaque siège : sa boîte à l'échelle, sa boîte de collision, son œil, ADR-177),
supports (du joueur porté à l'origine du corps qui le porte, ADR-178),
forces (la poussée de chaque propulseur et les forces des contrôleurs du dernier tick, du mod qui les a posées, ADR-204 D10),
clusters (la zone de rebasage, l'étendue et les axes de l'origine de chaque grappe de simulation, ADR-207 D6),
trajectory (les colonnes du couloir des véhicules : prêtes, demandées, laissées vides sans leur chunk, ADR-212 D8),
rails (les voies du monde et des mods que la simulation tient, un repère à chaque bout, chaque bogie à son point de voie, ADR-218 D10),
legs (le pied de chaque patte d'un marcheur, vert s'il porte et orange en l'air, et le polygone d'appui des pieds qui portent, ADR-219 D9)
```

- R-2280 : chaque overlay est activable indépendamment ; éteint, il ne produit aucune donnée, ne remplit aucun tampon et n'émet aucun draw call. Le coût résiduel est un test de drapeau par frame, mesuré (T-551).

## 31.5 Reproduction

`axion-cli replay <incident.json>` rejoue une séquence d'entrées et d'impacts hors du jeu, avec le même code natif. `axion-cli deform` applique une séquence d'impacts sur un `.a3d` et exporte le résultat en OBJ pour inspection.

**Tests.** T-700..T-703, T-984 (empreinte vérifiée en mode dev).

---

# PARTIE 32 : DÉPENDANCES ET LICENCES

## 32.1 Licence du projet

**Apache-2.0.** Compatibilité avec les dépendances retenues, clause de brevet explicite, licence usuelle de l'écosystème.

- R-2290 : un fichier `NOTICE` généré et vérifié en CI liste dépendances, licences et attributions.
- R-2291 : AXION ne redistribue ni Minecraft, ni Forge, ni leurs assets, ni aucun mod tiers, ni aucun asset dont la licence ne le permet pas.
- R-2292 : les assets d'exemple sont créés par le projet, publiés sous CC0, avec leurs sources Blender dans `tools/examples/`.

## 32.2 Dépendances Rust

| Crate | Rôle | Licence | Maturité | Risque | Alternative |
|---|---|---|---|---|---|
| `rapier3d` | physique (bodies, joints, CCD, sleeping) | Apache-2.0 | mature | moyen (structurant) | implémentation propre (coût majeur), `physx-rs` (build C++) |
| `parry3d` | collision, requêtes, décomposition convexe, **QuickHull pour le refit** | Apache-2.0 | mature | faible | inclus avec rapier |
| `nalgebra` | algèbre requise par rapier | Apache-2.0 | mature | faible | non substituable sans changer rapier |
| `glam` | maths du moteur (SIMD) | MIT OR Apache-2.0 | mature | faible | `nalgebra` seul |
| `rayon` | vol de travail | MIT OR Apache-2.0 | mature | faible | pool propre |
| `gltf` | parsing glTF/GLB | MIT OR Apache-2.0 | mature | faible | parseur propre |
| `tobj` | parsing OBJ/MTL | MIT | mature | faible | parseur propre |
| `stl_io` | parsing STL | MIT | stable | très faible | parseur propre |
| `zstd` | compression (sections A3D, instantanés, persistance) | BSD-3-Clause | mature | faible | `lz4_flex` (MIT) |
| `crc32c` | intégrité | Apache-2.0 | stable | très faible | propre |
| `xxhash-rust` | empreintes de champ (`digest64`) | BSD-2-Clause | stable | très faible | propre |
| `serde` + `ciborium` | CBOR (config, blobs) | MIT OR Apache-2.0 | mature | faible | encodage propre |
| `meshopt` | optimisation de cache de sommets | MIT | mature | faible | Forsyth propre |
| `mikktspace` | tangentes | Zlib | référence | très faible | propre |
| `half` | `f16` (champs élastiques, quantification réseau) | MIT OR Apache-2.0 | stable | très faible | propre |
| `log` + `tracing` | journalisation et spans | MIT / dual | mature | très faible | — |
| `thiserror`, `bitflags` | erreurs, drapeaux | dual | mature | très faible | — |
| `jni` | bindings JNI | MIT OR Apache-2.0 | mature | faible | `extern "C"` brut |

**Non adoptés et motifs :**

| Écarté | Motif |
|---|---|
| `bevy_ecs`, `hecs`, `legion` | besoins couverts par des SoA et des tables de handles ; une dépendance structurante en moins (ADR-013) |
| `wgpu` | le rendu passe par le contexte GL de Minecraft (ADR-006) |
| `physx-rs`, bindings Bullet/Jolt | build C++, cross-compilation fragile, distribution lourde |
| `assimp` | dépendance C++ massive pour des formats hors périmètre |
| bibliothèque FEM ou de fracture tierce | aucune ne cible le temps réel contraint ni le déterminisme requis ; l'architecture retenue (14.1) est plus adaptée et sans dépendance |
| `serde_json` en runtime jeu | le JSON est parsé côté Java par Gson, déjà présent |

- R-2300 : toute nouvelle dépendance exige justification, licence compatible, maturité, alternative évaluée, ajout au SBOM et au `NOTICE`, et un ADR si structurante.
- R-2301 : `cargo-deny` en CI **bloque** : licence non allowlistée, avis RustSec, doublon non justifié, source hors `crates.io`.
- R-2302 : `Cargo.lock` versionné ; mises à jour délibérées.

## 32.3 Dépendances Java

| Dépendance | Rôle | Licence | Note |
|---|---|---|---|
| Minecraft + Forge 47.x | plateforme | non redistribuables | fournis par l'utilisateur |
| Mixin (via Forge) | injections minimales | MIT | déjà présent |
| Gson (via Minecraft) | JSON | Apache-2.0 | déjà présent |
| SLF4J / Log4j (via Minecraft) | journalisation | Apache-2.0 / MIT | déjà présents |
| JUnit 5, AssertJ, ArchUnit, JMH | tests et benchmarks | EPL-2.0 / Apache-2.0 | tests seulement |

- R-2310 : AXION n'embarque (shade) **aucune** bibliothèque Java tierce.

## 32.4 Outillage et SBOM

```text
Gradle 8.x, ForgeGradle 6.x, JDK 17 (Temurin)
Rust stable épinglé (rust-toolchain.toml), cargo, cross (optionnel)
Python 3.10+ et Blender 3.6+ pour l'addon (outil)
cargo-deny, cargo-fuzz, cargo-nextest, cargo-miri (CI)
```

- R-2320 : chaque release publie un SBOM CycloneDX couvrant Java et Rust, généré automatiquement.

---

# PARTIE 33 : ARBORESCENCE DU DÉPÔT

```text
axion-engine/
├── settings.gradle, build.gradle, gradle.properties, gradle/
├── Cargo.toml, Cargo.lock, rust-toolchain.toml, deny.toml
├── LICENSE (Apache-2.0), NOTICE, CHANGELOG.md, README.md (plan du dépôt)
├── .runs/                       ignoré : un dossier de jeu par tâche (amendement A7)
├── local/                       ignoré : contenu personnel (amendement A7)
├── docs/
│   ├── AGENT.md                 contrat de l'agent de développement
│   ├── guides/                  ARCHITECTURE.md, BUILDING.md, INSTALLATION.md,
│   │                            CONFIGURATION.md, COMPATIBILITY.md, ASSETS.md,
│   │                            PHYSICS.md, DAMAGE.md, DEFORMATION.md, RENDERING.md,
│   │                            NETWORKING.md, API.md, BENCHMARKS.md,
│   │                            TROUBLESHOOTING.md, RELEASING.md, SECURITY.md,
│   │                            CONTRIBUTING.md (amendement A7 : hors de la racine)
│   ├── spec/                    copie versionnée de ce cahier des charges
│   ├── decisions/               ADR-001.md ... ADR-026.md
│   ├── schema/                  definition-1.json, a3d-1.md, packets-1.md,
│   │                            deform-field-1.md, persistence-2.md
│   └── diagrams/
├── crates/
│   ├── ax-core/                 C-10
│   ├── ax-math/                 C-11
│   ├── ax-det/                  C-16  NOYAU DÉTERMINISTE (+ vecteurs d'or)
│   ├── ax-mem/                  C-13
│   ├── ax-jobs/                 C-12
│   ├── ax-model/                DM-* + génération Java + config par défaut
│   ├── ax-telemetry/            C-15
│   ├── ax-ffi/                  C-14 (cdylib, points d'entrée JNI)
│   ├── ax-asset/                C-21..C-25
│   ├── ax-deform-compile/       C-28 (régions, poids, ancrages, structure)
│   ├── ax-scene/                C-30
│   ├── ax-physics/              C-31, C-32, C-38, C-39, C-40
│   ├── ax-vehicle/              C-33
│   ├── ax-impact/               C-41
│   ├── ax-damage/               C-35, C-47
│   ├── ax-deform/               C-42  (application, champ, LOD, sérialisation)
│   ├── ax-struct/               C-43, C-44
│   ├── ax-refit/                C-45
│   ├── ax-repair/               C-46
│   ├── ax-anim/                 C-37
│   ├── ax-particles/            C-36
│   ├── ax-attach/               C-48
│   ├── ax-render-prep/          C-64, C-82 (culling, occlusion, LOD, pages)
│   ├── ax-net/                  C-51 (sérialisation, quantification, empreintes)
│   ├── ax-persist/              C-52 (sérialisation des blobs)
│   ├── ax-cli/                  C-74
│   └── ax-bench/                C-72 (criterion)
├── java/
│   ├── axion-api/               C-70, module publié séparément
│   │   └── src/main/java/dev/axion/api/**
│   └── axion-mod/
│       ├── src/main/java/dev/axion/
│       │   ├── AxionMod.java
│       │   ├── forge/           C-01 (SEUL package important net.minecraftforge)
│       │   ├── bootstrap/       C-02, C-03
│       │   ├── bridge/          C-14 côté Java (NativeBridge, buffers)
│       │   ├── config/          C-04
│       │   ├── diag/            C-05, C-71
│       │   ├── quality/         C-77 côté Java
│       │   ├── asset/           C-20, C-26 (partie commune), C-27
│       │   ├── entity/          C-50, C-53
│       │   ├── damage/          conversion des dégâts vanilla en impacts
│       │   ├── net/             C-51 côté Java
│       │   ├── persistence/     C-52 côté Java
│       │   ├── block/           C-54
│       │   ├── integration/rustforgex/   C-76 (réflexif, isolé)
│       │   └── client/          tout le code client-only
│       │       ├── render/      C-60..C-66, C-68, C-69
│       │       ├── shadow/      C-80
│       │       ├── probe/       C-81
│       │       ├── effects/     C-83
│       │       ├── debug/       C-67, C-73
│       │       └── item/        C-55
│       ├── src/main/resources/
│       │   ├── META-INF/mods.toml, axion.mixins.json, pack.mcmeta
│       │   ├── assets/axion/shaders/**       (PBR, déformation, décalques,
│       │   │                                  ombre, occlusion, brdf_lut.png)
│       │   ├── assets/axion/axion/models/builtin/**
│       │   ├── assets/axion/decals/**
│       │   └── data/axion/axion/{definitions,physics_materials,
│       │                          block_materials,wear_profiles,
│       │                          repair_rules,damage_sources}/**
│       └── src/test/java/**
├── testmods/
│   └── axion-testmod-coexist/   27.10.1 (java + stub natif cx_*)
├── tools/
│   ├── blender/                 C-75 (addon + rules.json généré)
│   ├── codegen/                 génération Java depuis ax-model
│   ├── bench/                   harnais, agrégation, comparaison
│   ├── ci/
│   └── examples/                sources Blender des exemples (CC0)
├── tests/
│   ├── integration/  gameplay/  stress/  compat/
│   └── fixtures/
│       ├── models/ a3d/ definitions/ packets/ renders/ worlds/
│       ├── blender/             reference_vehicle.blend et variantes
│       └── det/                 vecteurs d'or du noyau déterministe
├── fuzz/
│   ├── fuzz_targets/            gltf, obj, stl, a3d, packets, impacts,
│   │                            deform_snapshot, nbt
│   └── corpus/
└── benchmarks/
    └── results/                 résultats archivés (JSON), par version
```

- R-2330 : **aucun fichier, module ou artefact de RUSTFORGE-X n'est présent ni requis**. La seule mention hors documentation est la chaîne `"rustforgex"` dans C-76 et dans les tests de coexistence.
- R-2331 : `axion-testmod-coexist` n'est jamais inclus dans la release.

## 33.2 Contenu de l'artefact final

```text
axion-<version>-mc1.20.1-forge47.jar
├── META-INF/{MANIFEST.MF, mods.toml}
├── dev/axion/**/*.class          (dont dev/axion/api/**)
├── axion.mixins.json, axion.refmap.json, pack.mcmeta
├── assets/axion/**               shaders, LUT BRDF, décalques, modèles de
│                                 secours, langues
├── data/axion/**                 definitions d'exemple, matériaux, profils,
│                                 règles, mappages de sources de dégâts
└── natives/
    ├── windows-x86_64/axion_native.dll        (+ .sha256)
    ├── linux-x86_64/libaxion_native.so        (+ .sha256)
    ├── linux-aarch64/libaxion_native.so       (+ .sha256)
    ├── macos-x86_64/libaxion_native.dylib     (+ .sha256)
    └── macos-aarch64/libaxion_native.dylib    (+ .sha256)
```

---

# PARTIE 34 : BUILD, CI/CD, RELEASE, INSTALLATION

## 34.1 Chaîne de build

```text
./gradlew build
  ├── :codegen           classes Java de modèle depuis ax-model (échec si divergence)
  ├── :buildNatives      cargo build --release -p ax-ffi par cible + SHA-256
  ├── :compileJava       axion-api puis axion-mod
  ├── :test              cargo test/nextest + JUnit
  ├── :packageNatives    copie dans resources/natives/
  ├── :jar               assemblage
  └── :validateJar       natifs et .sha256 présents, aucune dépendance shadée,
                         mods.toml valide, aucune classe client dans le chemin
                         serveur, table de symboles native (R-2020),
                         présence de la LUT BRDF et des shaders requis
```

```bash
./gradlew clean build
```

```bash
./gradlew buildNatives -Paxion.targets=windows-x86_64,linux-x86_64
```

```bash
cargo test --workspace --all-features
```

```bash
./gradlew runGameTest
```

- R-2340 : build réussi **sans réseau** après un premier `--refresh-dependencies`.
- R-2341 : cible native indisponible → production ignorée avec avertissement, JAR marqué `partial` ; un JAR `partial` ne peut pas être publié (bloqué par `validateJar`).
- R-2342 : build **reproductible** : horodatages normalisés, ordre déterministe, versions verrouillées (T-710).

## 34.2 Plateformes

| Plateforme | Statut | Natif |
|---|---|---|
| Windows x86_64 | supporté | `axion_native.dll` (CRT statique) |
| Linux x86_64 (glibc ≥ 2.28) | supporté | `libaxion_native.so` |
| macOS aarch64 | supporté | `libaxion_native.dylib` |
| macOS x86_64 | supporté | `libaxion_native.dylib` |
| Linux aarch64 | best effort | non bloquant |
| Autres | non supporté | `DISABLED` avec message clair |

## 34.3 CI/CD

```text
PR       lint + build + unitaires + intégration + gametest + benchs rapides
main     idem + T-970 bout en bout + stress court + matrice de compatibilité
nightly  stress complet + fuzzing (1 h/cible) + endurance 1 h + Miri
tag      release complète (toutes plateformes) + SBOM + signature + publication
```

**Jobs obligatoires :**

```text
lint-java              spotless + ArchUnit
lint-rust              cargo fmt --check + clippy -D warnings
lint-no-fiction        aucun TODO/FIXME/todo!()/unimplemented!()/placeholder
                       dans un module STABLE ou EXPERIMENTAL
lint-no-mod-names      INV-01 (exception listée : "rustforgex" dans C-76 et tests)
lint-no-global-pool    absence de commonPool / rayon global
lint-budgets           T-007 : chaque composant a budget, métriques, surcharge,
                       fallback
lint-units             vérification dimensionnelle : chaque formule normative du
                       document et du code porte son annotation d'unité, et les
                       tests T-xxxb correspondants existent et passent (11.5)
deps                   cargo-deny + SBOM
codegen-parity         T-005
det-vectors            T-820 : vecteurs d'or du noyau déterministe, 3 plateformes
build-natives          matrice de plateformes
test-unit              cargo nextest + JUnit
test-integration       Java<->Rust, Forge headless
test-gametest          serveur dédié
test-render            client automatisé, comparaison d'images
test-e2e               T-970 et T-971
test-compat            matrice 29.x, coexistence obligatoire
test-rustforgex        si RUSTFORGEX_JAR fourni, sinon SKIPPED_UNAVAILABLE
bench-quick            B-01, B-02, B-07, B-09, B-11, B-18, B-19, B-21, B-23
fuzz-short             10 min par cible sur les PR
docs                   génération de CONFIGURATION.md, API.md, NOTICE, rules.json
validate-jar           R-2341 et contrôles d'artefact
```

- R-2350 : échec de `lint-*`, `codegen-parity`, `det-vectors`, `deps`, `test-*` ou `validate-jar` **bloque** la fusion.
- R-2351 : régression > 20 % (p95) bloque jusqu'à justification documentée.
- R-2352 : `test-rustforgex` en `SKIPPED_UNAVAILABLE` ne bloque pas la fusion mais **bloque la publication d'une release déclarant la coexistence vérifiée**.

## 34.4 Versionnement et release

```text
Version du mod       : MAJOR.MINOR.PATCH
Version de l'API     : indépendante (axion-api)
Version du protocole : entier
Version de l'ABI     : entier
Version A3D          : major.minor
Schémas              : entier par schéma (definition, persistance, paquets,
                       champ de déformation)
Artefact             : axion-<version>-mc1.20.1-forge47.jar
```

```text
1. CHANGELOG   2. version figée   3. tag annoté   4. CI complète
5. génération : JAR, axion-api (jar + sources + javadoc), SBOM, SHA-256, NOTICE
6. validateJar + installation propre (34.6)
7. publication  8. archivage des benchmarks sous benchmarks/results/<version>/
```

- R-2360 : les notes de version indiquent l'état réel de la vérification de coexistence avec RUSTFORGE-X.
- R-2361 : aucune release ne contient de fonctionnalité `EXPERIMENTAL` activée par défaut.

## 34.5 Installation

```text
1. Minecraft 1.20.1 + Forge 47.x
2. déposer le JAR dans mods/
3. lancer, vérifier avec /axion status
```

Aucun runtime externe, aucune bibliothèque système à installer.

## 34.6 Test d'installation propre (obligatoire avant release)

```text
- machine ou conteneur vierge, aucune donnée AXION préexistante
- installation par le seul dépôt du JAR
- client : monde créé, assembly d'exemple spawnée, endommagée, déformée,
  sauvegardée, sortie
- serveur dédié : connexion d'un client, même scénario, second client vérifiant
  la déformation
- redémarrage : état restauré à l'identique (champ inclus)
- retrait du JAR : le monde se charge, aucune erreur bloquante
- réinstallation : assemblies et déformations retrouvées
```

**Tests.** T-710..T-714.

---
# PARTIE 35 : DÉCISIONS D'ARCHITECTURE (ADR)

Chaque ADR est repris dans `docs/decisions/ADR-xxx.md` avec contexte, options, décision, conséquences et date. Toutes sont **prises et gelées** pour la V1.0.

## ADR-001 — glTF 2.0 / GLB comme format d'échange principal
Spécification ouverte, export Blender natif, couverture complète, conteneur autonome, `extras` par node permettant de transporter toute la métadonnée AXION (déformation, structure, dommage). OBJ et STL supportés avec périmètre réduit et **génération automatique** des régions et du graphe structurel. FBX exclu (licence du SDK). Collada, USD, PLY hors périmètre, contournement par Blender.

## ADR-002 — Rapier3D comme moteur physique
`rapier3d` + `parry3d` (Apache-2.0). Écartés : moteur propre (coût), PhysX/Bullet/Jolt (build C++). `parry3d` fournit aussi le QuickHull utilisé par le refit de collider. Les types Rapier ne fuient jamais dans l'API publique, ce qui garde un remplacement possible.

## ADR-003 — Modèle de véhicule par raycast
Stabilité sur géométrie en blocs, coût constant, pas de tunneling, contrôle du modèle de pneu. Les roues par corps rigides restent hors périmètre V1.0.

## ADR-004 — JNI + DirectByteBuffer pour la frontière Java/Rust
Java 17 sans FFM stable ; zéro copie ; un lot par phase et par tick. Panama reste possible derrière `NativeBridge`.

## ADR-005 — Autorité serveur, sans déterminisme physique inter-plateformes
Le lockstep est inutile en autorité serveur ; l'exiger interdirait parallélisation et SIMD. Reproductibilité garantie **sur une même machine**. Complété par ADR-018 pour la chaîne de dommage.

## ADR-006 — Rendu piloté depuis Java sur le contexte GL de Minecraft
Tous les appels OpenGL depuis Java, sur le render thread ; Rust prépare les données. Le contexte appartient à la JVM ; le partager avec du code natif multiplierait les risques de corruption d'état et d'incompatibilité de pilotes.

## ADR-007 — Deux backends de rendu maintenus, équivalence fonctionnelle et non pixellaire
`NATIVE_GL` et `VANILLA_CONSUMER` livrés et testés. Les shaderpacks sont massivement utilisés ; un mod de rendu sans chemin compatible est inutilisable pour une grande partie des joueurs. Coût de maintenance doublé, accepté et budgété.

**Précision (révision 2.1).** L'équivalence exigée entre les deux backends est
**fonctionnelle et géométrique**, définie et bornée en 19.2bis : mêmes instances,
mêmes transforms, mêmes LOD, même géométrie déformée, mêmes pièces visibles,
silhouette sous tolérance déclarée. Les **capacités visuelles** diffèrent selon
une matrice publiée et exposée par l'API ; une capacité indisponible est
désactivée proprement et signalée. Aucune équivalence pixel à pixel n'est exigée
ni promise, et le basculement de backend ne touche jamais la simulation, la
persistance, le réseau ni le gameplay (R-1494).

## ADR-008 — PBR avec environnement synthétisé *(révisé en révision 2)*
**Décision.** PBR metallic-roughness complet (Cook-Torrance GGX + Smith + Fresnel), alimenté par une sonde d'environnement synthétisée à partir du ciel, du brouillard, du soleil, de la météo et du lightmap vanilla, plus clearcoat/sheen/anisotropie, parallax et tone mapping en shader.
**Ce qui a changé.** La révision 1 concluait « pas de PBR, Minecraft ne fournit pas d'irradiance ». C'était une limitation artificielle : l'irradiance peut être **synthétisée** de façon cohérente et peu coûteuse. Le modèle `VANILLA_COMPAT` reste le chemin du backend vanilla, où le shaderpack fournit l'éclairage.
**Conséquences.** Une sonde dynamique 32² × 6 avec préfiltrage, une LUT BRDF embarquée, un `lightmapFactor` qui accorde le résultat au monde. Coût gradué par niveau de qualité. Pipeline HDR de sortie hors périmètre (framebuffer LDR en 1.20.1).

## ADR-011 — Déformation continue par champ de lattice *(révisé en révision 2)*
**Décision.** Champ de déformation FFD trilinéaire par région, avec composantes **élastique** et **plastique**, complété par un résidu épars par sommet (Q-3+), un solveur masse-ressort sur les nœuds (Q-4), et des compléments déclaratifs (bones de déformation, morph targets). Les variantes de mesh deviennent le **fallback Q-0**, plus la solution principale.
**Ce qui a changé.** La révision 1 excluait la déformation continue au motif de son coût. C'était contraire à la vision : une voiture doit pouvoir être réellement cabossée. Le coût est résolu par le choix de représentation, pas par l'abandon : le nombre de degrés de liberté est celui du lattice (au plus 4096 nœuds), pas celui du maillage (jusqu'à 2 000 000 de sommets).
**Conséquences.** Stockage compact (3 octets par nœud), normales par gradient analytique en vertex shader, réplication par événements, persistance de quelques centaines d'octets par région, refit de collider budgété, aucune reconstruction de mesh. Un objet intact n'alloue aucun champ et n'exécute aucun pas de simulation de déformation ; un objet déformé paie un coût GPU par sommet, mesuré, budgété et gradué (14.11bis).

## ADR-012 — Solveur de particules unifié à trois modes d'autorité *(révisé)*
**Décision.** Un solveur XPBD unique pour tissus, cordes, câbles, filets et corps souples, avec `VISUAL` (client), `SERVER_SIMPLE` (proxy serveur + visuel client) et `SERVER_FULL` (EXPERIMENTAL).
**Ce qui a changé.** La révision 1 limitait le tissu à un effet purement visuel. Le mode `SERVER_SIMPLE` apporte l'effet gameplay au coût d'un proxy de quelques dizaines de particules, ce qui couvre remorquage, treuils et sangles sans mettre le TPS en danger.

## ADR-013 — Pas d'ECS tiers, structures SoA propres
Besoins restreints, contrôle du layout mémoire, une dépendance structurante en moins.

## ADR-014 — Job system dédié au-dessus de rayon, jamais le pool global
Le pool global est une ressource partagée du processus. Coexistence saine avec tout autre mod.

## ADR-015 — Indépendance vis-à-vis de RUSTFORGE-X, compatibilité par conception
Aucune dépendance, aucune déclaration `mods.toml`, détection par `ModList`, bridge réflexif optionnel, coexistence limitée au partage de ressources. Testée par un mod de simulation détenu par AXION, et avec l'artefact réel quand il est disponible.

## ADR-016 — Empreinte Mixin fermée et minimale
Quatre cibles, toutes dans le code Minecraft, toutes non bloquantes en cas d'échec.

## ADR-017 — Persistance du seul état non dérivable
Rien de reconstructible n'est sauvegardé, à l'exception du **champ plastique** qui est un état autoritatif irremplaçable. Taille proportionnelle au dommage réel, jamais à la complexité géométrique.

## ADR-018 — Réplication de la déformation par événements et reconstruction déterministe
**Décision.** Le serveur envoie des `ImpactDesc` compacts ; le client les rejoue avec un noyau déterministe partagé (C-16) et obtient le même champ quantifié, bit à bit. Une empreinte périodique détecte toute divergence, corrigée par un instantané compact de la seule région concernée.
**Options écartées.** Envoi du champ à chaque changement (coût réseau proportionnel à la géométrie et à la fréquence), envoi par sommet (prohibitif), calcul client libre (non autoritatif, trichable).
**Conséquences.** Le trafic est proportionnel au nombre d'impacts, pas à la complexité. Le noyau impose une discipline arithmétique (opérations IEEE-754 exactes, pas de transcendantes, FMA désactivée, ordre et largeur SIMD fixés), vérifiée par des vecteurs d'or sur chaque configuration de la **matrice de validation déterministe** (5.12bis). Hors matrice, ou en cas de divergence constatée, le mode `SNAPSHOT` prend le relais : la garantie de correction ne dépend jamais de H-14, seul le coût réseau varie.

**Portée de la garantie (révision 2.1).** « Bit-identique » signifie : identique
pour les triplets cible, chaînes de compilation et jeux d'instructions
**officiellement supportés et validés par les vecteurs de référence de la version
courante**. Aucune garantie n'est donnée sur une architecture ou un compilateur
non testés ; le comportement y est explicitement défini (bascule `SNAPSHOT`,
signalée), et AXION n'y refuse jamais de fonctionner (R-514, R-515).

## ADR-019 — Refit de collider par déformation des points d'enveloppe
**Décision.** Les colliders convexes sont refités en appliquant le champ à leurs points d'enveloppe conservés (≤ 256), puis en recalculant l'enveloppe convexe. Budgété à N refits par tick, avec seuil de déclenchement et écart toléré documenté.
**Options écartées.** Trimesh dynamique (instable et coûteux, interdit par INV-13), recalcul complet du compound (coût), aucune mise à jour (collision incohérente avec le visuel).
**Conséquences.** La collision suit la déformation avec un retard borné et mesuré. La physique reste stable car la forme reste convexe. Des variantes de collider déclarées servent de secours et de chemin `Q-0`.

## ADR-020 — Graphe structurel pour la rupture et le détachement
**Décision.** Un graphe acyclique de parts et de liaisons porteuses d'une capacité énergétique et de seuils de force ; la rupture d'une liaison peut déconnecter une composante, qui devient une assembly de débris héritant de sa déformation, de son usure et de ses décalques.
**Options écartées.** Fracture Voronoï dynamique (coût prohibitif, réseau impossible), détachement par simple seuil de santé (ne modélise ni la propagation ni les charges statiques).
**Conséquences.** La découpe en parts par l'auteur devient la granularité de destruction, ce qui donne une géométrie propre et sans coût de génération. Les liaisons non déclarées sont générées automatiquement.

## ADR-021 — Carte d'ombre dédiée aux objets AXION
**Décision.** Une passe de profondeur dans un FBO propre, couvrant les seules instances AXION, appliquée aux seuls objets AXION (auto-ombrage et inter-ombrage), plus une ombre de contact aux niveaux bas.
**Motif.** Ombrer le monde vanilla exigerait de modifier son shading : non additif et incompatible avec les shaderpacks. Une carte limitée à nos objets est peu coûteuse et apporte l'essentiel.
**Conséquences.** Désactivée en backend vanilla (le shaderpack fournit ses ombres) et au niveau `Q-0`.

## ADR-022 — Occlusion culling logiciel plutôt que requêtes GPU
**Décision.** Rastériseur de profondeur logiciel en Rust, SIMD, résolution graduée, conservatif.
**Motif.** Les requêtes GPU introduisent une latence d'au moins une frame, produisent du pop et s'intègrent mal au culling vanilla. Le rastériseur logiciel répond dans la même frame et se parallélise.
**Conséquences.** Budget dédié, désactivation propre, garantie de conservatisme testée.

## ADR-023 — Niveaux de qualité et gouverneur
**Décision.** Chaque sous-système coûteux est gradué de `Q-0` à `Q-4`, tous les niveaux étant implémentés et testés. Un gouverneur ajuste les niveaux à partir des budgets mesurés, avec hystérésis, journalisation de la cause, et respect absolu des niveaux forcés par l'utilisateur.
**Motif.** Remplacer définitivement la logique « c'est trop coûteux, donc on retire » par « c'est coûteux, donc on gradue ».
**Conséquences.** Côté serveur, seuls des paramètres explicitement sans effet sur la correction sont gouvernés.

## ADR-024 — Décalques en espace objet, suivant la déformation
**Décision.** Décalques projetés en espace objet, avec dé-déformation approchée du fragment avant le test d'appartenance, ce qui fait qu'une rayure reste sur la tôle même déformée. Atlas dédié, plafonds, éviction.
**Options écartées.** Décalques en espace monde (glissent sur l'objet), géométrie de décalque (coût), textures uniques par instance (mémoire).

## ADR-025 — Système d'attache entre assemblies
**Décision.** Un composant générique reliant deux sockets par un joint, avec types `RIGID`, `HITCH`, `ROPE`, `WINCH`, `MAGNET`, `SEATED`, transfert optionnel de dommage et de couple, graphe acyclique, persistance par identifiant.
**Motif.** Remorquage, attelage, modules de machines et équipements portés relèvent tous du même mécanisme ; les traiter séparément aurait produit des cas particuliers.

## ADR-026 — Chemins accélérés GL 4.x optionnels sur une base GL 3.3
**Décision.** Multi-draw indirect et compute shaders sont des chemins d'optimisation détectés à l'exécution ; le chemin GL 3.3 est obligatoire, complet et testé, et produit une image identique.
**Motif.** Minecraft n'exige que GL 3.2 ; exiger GL 4.3 exclurait une partie du parc. Refuser les chemins accélérés priverait le reste du parc d'un gain réel.

---

# PARTIE 36 : PÉRIMÈTRE V1.0 / V1.x / HORS PÉRIMÈTRE

## 36.1 V1.0 — obligatoire

```text
INFRASTRUCTURE
  mod Forge client + serveur dédié, bootstrap, natif, configuration,
  diagnostics, commandes, API publique versionnée, télémétrie, watchdog,
  budgets, niveaux de qualité, gouverneur, dégradation, noyau déterministe,
  tests, benchmarks, fuzzing, CI, release, documentation

ASSETS
  import GLB/glTF/OBJ/STL, validation, optimisation, LOD, décomposition convexe,
  points d'enveloppe, compilation des régions de déformation et du graphe
  structurel, format A3D, cache, textures, matériaux, atlas de décalques,
  definitions et registres data-driven, addon Blender, CLI

SIMULATION
  scene graph et états de node, sockets avec désalignement, corps rigides,
  colliders primitifs/convexes/compound/trimesh statique/heightfield,
  matériaux physiques à propriétés mécaniques complètes, collision monde par
  tuiles avec matériaux, flottabilité, requêtes spatiales, joints (7 types)
  avec grippage et rupture, événements

VÉHICULES
  roues par raycast, suspension, pneus déclaratifs, moteur, transmission,
  différentiels, direction, freinage, aérodynamique, télémétrie, entrées
  validées, couplage complet avec le dommage et la déformation

DOMMAGE
  solveur d'impacts énergétique, conversion des sources vanilla, distribution
  déclarative, zones et sous-zones, santé et étapes, propagation, dommage
  continu et thermique, actions déclaratives

DÉFORMATION CONTINUE
  champs élastique et plastique par région, 5 niveaux de qualité tous
  implémentés, résidus épars, solveur masse-ressort, bones et morphs
  déclaratifs, normales par gradient analytique, déformation GPU, LOD de
  déformation, refit de collider budgété, déchirure (EXPERIMENTAL),
  réplication par événements, persistance compacte, fallback Q-0

STRUCTURE
  graphe de liaisons, propagation, charges statiques, rupture, détachement,
  débris avec héritage de déformation, révélation des éléments internes

RÉPARATION
  5 niveaux, règles data-driven, restauration progressive, remplacement,
  rattachement, persistance de l'avancement

USURE ET SURFACE
  4 canaux quantifiés, profils déclaratifs, décalques en espace objet suivant
  la déformation, matériaux de dommage

ANIMATION
  squelettique, node, procédurale déclarative, joint-driven, déformation-driven,
  4 couches, couplage complet animation/physique/dégâts

EFFETS (M9b, amendement A91)
  effets spéciaux réglables (feu, fumée, explosions, particules, gouttes,
  saleté, brouillard), sur un véhicule ou dans le monde, créables par
  d'autres : réglages, code Java, shaders avec repli obligatoire

PARTICULES
  solveur XPBD unifié, tissu, cordes, câbles, filets, corps souples,
  3 modes d'autorité, collisions proxy et monde, auto-collision et déchirure
  (EXPERIMENTAL), LOD de simulation

ATTACHES
  6 types, transfert de dommage et de couple, persistance, graphe acyclique

RENDU
  deux backends, format de vertex unique, PBR avec environnement synthétisé,
  clearcoat/sheen/anisotropie, parallax, décalques, ombres AXION,
  occlusion culling logiciel, tone mapping, SSR (EXPERIMENTAL), instancing,
  batching, multi-draw indirect optionnel, skinning et déformation GPU,
  compute optionnel, culling, LOD, transparence, debug renderer, overlay

RÉSEAU
  autorité serveur, snapshots delta quantifiés, priorités adaptatives,
  interpolation, prédiction du véhicule piloté sans plastique prédit,
  réconciliation, réplication de la déformation par impacts, empreintes,
  instantanés de resynchronisation, validation, rate limiting

PERSISTANCE
  état non dérivable, champ plastique, structure, usure, décalques marquants,
  attaches, réparations en cours, versionnement, migration, réversibilité

INTÉGRATION
  blocs 3D déformables, items 3D avec état de dommage, sièges, interactions

COMPATIBILITÉ
  Forge, vanilla, shaderpacks, mods de rendu, mods natifs, mods de bytecode,
  coexistence RUSTFORGE-X (détection, partage CPU, bridge, matrice de tests)
```

## 36.2 V1.x — extensions futures

```text
- machine à états d'animation (arbres de blend, conditions)
- import Collada et PLY
- pneus déformables (les chenilles sont passées en M5b, CAP-61, amendement A22)
- pathfinding vanilla prenant réellement en compte les assemblies
- éditeur en jeu de definitions et de régions
- streaming d'assets depuis le serveur
- support Fabric / NeoForge (l'abstraction C-01 le rend possible)
- support d'autres versions de Minecraft
- API de scripting sandboxée
- fracture procédurale précalculée (découpe automatique en parts à la compilation)
- déformation volumétrique multi-région couplée (propagation inter-régions
  physiquement fondée)
- ombres en cascade couvrant une zone étendue
```

## 36.3 Hors périmètre — exclu de la V1

| Élément | Motif technique |
|---|---|
| Import FBX natif | licence du SDK Autodesk incompatible avec Apache-2.0 ; réimplémentations libres incomplètes |
| Simulation FEM volumétrique complète | coût incompatible avec 20 Hz et des dizaines d'objets ; l'architecture par champ atteint l'objectif visuel à une fraction du coût |
| Fracture Voronoï dynamique | coût CPU, coût réseau, et impossibilité de répliquer ou de persister le résultat de façon compacte ; remplacée par la découpe en parts précompilée |
| Simulation de fluides | hors sujet du moteur, coût prohibitif, aucune intégration possible avec les fluides vanilla |
| Pipeline HDR de sortie et post-processing plein écran | framebuffer LDR en 1.20.1 ; tout post-processing modifierait l'image entière, donc le rendu vanilla, et entrerait en conflit avec les shaderpacks |
| Global illumination, ray tracing | hors des capacités de GL 3.3 et du budget d'un mod |
| Physique sur GPU | portabilité, complexité de synchronisation avec la logique serveur, gain incertain |
| Déterminisme physique bit-à-bit inter-plateformes | inutile en autorité serveur ; interdirait parallélisation et SIMD (le noyau de **déformation** est, lui, déterministe) |
| Remplacement du renderer de terrain ou de l'éclairage vanilla | non additif, incompatible avec les mods d'optimisation et de shaders |
| Modification de la collision de blocs vanilla | structurante pour tout le jeu et pour le pathfinding |
| Redistribution de Minecraft, Forge, mods ou assets tiers | interdit |
| Connexion réseau sortante, télémétrie distante | vie privée |

- R-2370 : chaque élément hors périmètre est répété dans la documentation utilisateur avec son motif.

## 36.4 Audit des limitations de la révision 1

| Limitation (révision 1) | Verdict | Traitement en révision 2 |
|---|---|---|
| Pas de déformation continue ; dégâts par variantes de mesh | **contraire à la vision, levée** | système complet de déformation continue (PARTIE 14), variantes reléguées au fallback `Q-0` |
| Pas de PBR (« Minecraft ne fournit pas d'irradiance ») | **limitation artificielle, levée** | PBR complet avec environnement synthétisé (ADR-008) |
| Pas d'ombres portées | **limitation artificielle, partiellement levée** | carte d'ombre dédiée aux objets AXION (ADR-021) ; ombrer le monde vanilla reste hors périmètre, motivé |
| Pas d'occlusion culling (« gain incertain ») | **limitation artificielle, levée** | rastériseur logiciel conservatif (ADR-022) |
| Cloth purement visuel, sans effet gameplay | **réductrice, levée** | trois modes d'autorité (ADR-012) |
| Cordes réduites à une contrainte de distance | **réductrice, levée** | contrainte **plus** chaîne de particules serveur en `SERVER_SIMPLE` |
| Pas de déchirure de tissu | **levée en EXPERIMENTAL** | rupture de contrainte implémentée, `Q-3`+ |
| Pas d'auto-collision de tissu | **levée en EXPERIMENTAL** | hachage spatial, `Q-3`+ |
| Pas de filets | **levée** | mode `SERVER_FULL` (EXPERIMENTAL, implémenté) |
| Dommage lié à une variable abstraite `health -= X` | **contraire à la vision, levée** | solveur d'impacts énergétique (C-41), chaîne complète |
| Pas de propriétés mécaniques de matériau | **levée** | modèle de matière complet (PARTIE 11) |
| Pas de sous-zones de dommage | **levée** | `parent_zone` (DM-11) |
| Pas d'éléments internes révélés | **levée** | `INTERNAL` + `REVEALED_ON_DAMAGE` |
| Pas de réparation graduée | **levée** | 5 niveaux data-driven (PARTIE 16) |
| Pas d'usure ni de décalques | **levée** | C-47, C-69, PARTIE 20 |
| Pas d'attaches entre assemblies | **levée** | C-48 (ADR-025) |
| Pas de bones de déformation ni de morph targets | **levée** | compléments déclaratifs (14.8) |
| Pas de multi-draw indirect ni de compute | **levée** | chemins accélérés optionnels (ADR-026) |
| Blocs AXION purement visuels | **levée partiellement** | blocs déformables et destructibles, `VoxelShape` déclarée par étape ; la collision reste vanilla, motivé |
| Items 3D sans état | **levée** | état de dommage et champ compact en NBT |
| Mobs vanilla ne contournent pas les assemblies | **conservée**, atténuation ajoutée | `pathfinding_blocker` EXPERIMENTAL (R-1930) ; modifier le pathfinding reste non additif |
| Flottabilité approchée par échantillonnage | **conservée**, motivée | un solveur de fluides est hors périmètre ; le modèle est documenté |
| Section de chunk non chargée traitée comme solide | **conservée**, motivée, puis amendée (A5) | choix conservateur ; seul un véhicule piloté charge sa trajectoire, borné |
| Pas de tri intra-mesh des translucides | **conservée**, motivée | coût prohibitif ; recommandation d'auteur documentée |
| Client obligatoire pour rejoindre | **conservée**, motivée | des entités non représentables produiraient des fantômes |
| FBX, Collada, USD, PLY non importés | **conservée**, motivée | licence (FBX) et coût (autres) ; contournement Blender documenté |
| Pas de déterminisme physique inter-plateformes | **conservée**, motivée | inutile en autorité serveur ; le noyau de déformation est déterministe |
| Pas de HDR ni de post-processing | **conservée**, motivée | framebuffer LDR, conflit systématique avec les shaderpacks |

- R-2380 : aucune limitation n'est conservée au seul motif qu'elle figurait dans la révision précédente. Chacune est ré-justifiée ou levée.

---

# PARTIE 37 : JALONS ET DEFINITION OF DONE

## 37.1 Règles

- R-2390 : chaque jalon se termine par un **JAR installable et jouable**.
- R-2391 : chaque jalon **préserve intégralement** les fonctionnalités des précédents.
- R-2392 : chaque jalon a des critères d'acceptation vérifiables mécaniquement.
- R-2393 : aucune fonctionnalité `STABLE` ni `EXPERIMENTAL` n'est introduite sans tests, métriques, budget, fallback et documentation.
- R-2394 : un jalon n'est pas prononcé tant qu'une capacité `CAP-xx` qui lui est affectée en ANNEXE A.7 reste ouverte ; l'ADR d'un chantier relit l'annexe et dit lesquelles il tient (ADR-160).

## 37.2 Jalons

### M0 — Squelette et frontière native
```text
C-01..C-05, C-10, C-11, C-13, C-14 (contrôle)
Livrable : chargement client et serveur, natif chargé, handshake ABI,
           /axion status, arrêt propre, DISABLED sûr.
Acceptance : JAR installable ; boot READY sur les plateformes ; natif absent ou
             ABI incompatible -> DISABLED, jeu jouable ; bilan d'allocations nul.
Tests : T-100..T-103, T-110..T-114, T-120..T-124, T-130..T-133, T-150..T-152
```

### M1 — Assets, noyau déterministe, jobs
```text
C-12, C-15, C-16, C-20, C-21, C-22, C-24, C-71
Livrable : compilation GLB/OBJ/STL -> A3D, inspection, noyau déterministe validé.
Acceptance : fixtures compilées, golden files stables ; asset corrompu refusé ;
             fuzzing 1 h sans incident ; vecteurs d'or déterministes verts sur
             les 3 plateformes de CI.
Tests : T-210..T-214, T-220..T-226, T-230..T-233, T-250..T-253, T-590, T-591,
        T-820..T-822, T-170..T-173
```

### M2 — Scene graph, cache, optimizer, entité, API
```text
C-23, C-25, C-27, C-30, C-50, C-70, C-72, C-74
Livrable : /axion spawn crée une AxionEntity persistante avec rendu de debug.
Acceptance : LOD générés, optimizer déterministe ; cache correct ; CLI identique
             au jeu ; API compile et documentée.
Tests : T-240..T-244, T-260..T-263, T-280..T-284, T-290..T-292, T-400..T-404,
        T-580, T-630..T-634
```

### M3 — Physique et premier rendu
```text
C-31, C-32, C-38, C-39, C-40, C-60..C-63, C-67, C-26
Livrable : un objet tombe, repose sur le sol, est rendu dans les deux backends.
Acceptance : chute libre à 1 % ; empilement stable 60 s ; aucune traversée du sol
             sur 10 min ; aucune erreur GL ; état restauré ; bascule sous shaderpack.
Tests : T-300..T-312, T-370..T-375, T-380..T-384, T-470..T-474, T-479, T-480,
        T-490..T-493, T-500..T-503, T-510..T-512, T-550, T-551
```

### M4 — Réseau, animation, culling/LOD, joints, persistance
```text
C-34, C-37, C-51, C-52, C-64, C-65, C-66
Livrable : multijoueur fonctionnel, objets animés, LODés, persistés.
Acceptance : bande passante sous plafond ; interpolation fluide à 200 ms et 20 %
             de perte ; joints conformes ; animation conforme glTF ; sauvegarde exacte.
Tests : T-330..T-334, T-360..T-368, T-410..T-425, T-430..T-437, T-520..T-524,
        T-530..T-533, T-540..T-542
```

### M5 — Véhicules, sièges, attaches, gouverneur, overlay
```text
C-33, C-48, C-53, C-73, C-77
Livrable : véhicule pilotable en multijoueur avec prédiction ; remorquage.
Acceptance : 10 tests véhicules ; montée/descente sûres ; entrées validées ;
             attaches persistées ; gouverneur baisse et remonte les niveaux avec
             cause affichée.
Tests : T-320..T-329, T-415..T-417, T-440..T-444, T-570, T-890..T-894,
        T-980..T-984
Et les capacités de l'ANNEXE A.7 affectées à M5 (R-2394).
```

### M5b — Véhicules hors roues (amendement A5)
```text
C-33 (propulsion hors roues, flottabilité, deux-roues, rails, chenilles,
pattes, entrées progressives ; joints commandés, surfaces mobiles)
Livrable : bateaux, sous-marins, avions, hélicoptères, dirigeables et
           montgolfières, deux-roues, véhicules sur rails, à chenilles et
           marcheurs pilotables en multijoueur avec prédiction (amendement A22) ;
           engins articulés et attractions (amendement A52).
Acceptance : toutes les capacités de l'ANNEXE A.7 affectées à M5b, sa colonne
             jalon faisant foi, précisions M5b de CAP-11 et de CAP-34
             comprises (amendement A87, R-2394), à la grille transversale
             d'ADR-160 D7.
```

### M6 — Impacts et déformation continue *(jalon central)*
```text
C-28, C-35, C-41, C-42, C-45, C-68, module deformation complet
Livrable : un objet frappé se déforme réellement, visuellement et en collision,
           de façon persistante, à tous les niveaux de qualité.
Acceptance :
  - énergie d'impact cohérente avec la perte d'énergie cinétique (10 %)
  - profondeur monotone en fonction de la vitesse sur 5 vitesses
  - accumulation puis saturation sur impacts répétés
  - élastique sous seuil, plastique au-dessus
  - normales par gradient cohérentes (2 %)
  - assembly intacte : zéro octet d'arène DEFORM, zéro pas de simulation,
    variante de shader non déformée (14.11bis)
  - aucune allocation dans la boucle chaude
  - Q-0 à Q-4 tous fonctionnels et benchmarkés séparément (B-19)
  - refit budgété, collision cohérente à l'écart déclaré, jamais de trimesh
  - axion-cli deform identique au jeu
  - les capacités de l'ANNEXE A.7 affectées à M6 (R-2394 ; amendement A394)
À juger en M7, faute de C-43, C-44 et C-46 : la réparation de 808b, la rupture
           de 838, `break_joint`, `detach_part` et `spawn_debris` de 845
Tests : T-800..T-828, T-895, T-830..T-849, T-851..T-858, T-431, T-493, T-908,
        T-910..T-913, T-950, T-963, B-18, B-19, B-21, B-24, B-25
```

### M7 — Structure, rupture, détachement, réparation
```text
C-43, C-44, C-46
Livrable : les pièces cassent, se détachent en débris déformés, et se réparent.
Acceptance : rupture au seuil ; débris valides héritant de la déformation et de
             l'usure ; masse et compound mis à jour ; générations bornées ;
             réparation progressive et persistée ; révélation des internes.
Tests : T-850, T-859..T-869, T-880..T-889, T-951..T-953, B-22
```

### M8 — Particules unifiées
```text
C-36 complet (3 modes d'autorité)
Livrable : capes, drapeaux, cordes de remorquage, filets ; le son (CAP-07,
           CAP-109, CAP-110).
Acceptance : 8 tests de base + collisions monde, auto-collision, déchirure,
             modes d'autorité, plafonds et transitions sans scintillement.
Tests : T-350..T-357, T-930..T-945, B-06
```

### M9 — Rendu avancé
```text
C-69, C-80, C-81, C-82, C-83, C-75 (addon), C-47
Livrable : PBR, ombres, décalques, usure, occlusion, tone mapping, SSR
           expérimental, addon Blender complet.
Acceptance : PBR stable et cohérent avec le monde ; ombres sans scintillement ;
             occlusion conservative (0 faux positif sur 10 000 cas) ;
             tone mapping calibré à 2 LSB ; décalques suivant la déformation ;
             addon validant comme C-22/C-28 et prévisualisant via axion-cli.
Tests : T-870..T-879, T-900..T-929, T-600..T-602, T-940, T-941, B-25..B-29
```

### M9b — Effets spéciaux (amendement A91)
```text
Composants à fixer par l'ADR du chantier, à l'ouverture du jalon (ADR-205)
Livrable : feu, fumée, explosions, particules de véhicule, gouttes et
           ruissellement, saleté, nappes de brouillard ; posés sur une assembly
           ou dans le monde, réglables, et créables par d'autres à trois
           niveaux : réglages, code Java, shaders maison.
Acceptance : les capacités de l'ANNEXE A.7 affectées à M9b (CAP-08, CAP-23,
             CAP-84 à CAP-87, R-2394), à la grille transversale d'ADR-160 D7 ;
             un shader maison sans repli est refusé ; sous shaderpack, chaque
             effet garde une version visible ; aucun coût annoncé sans mesure.
```

### M10 — Blocs, items, bout en bout
```text
C-54, C-55, scénario T-970/T-971
Livrable : blocs et items 3D déformables ; scénario complet Blender -> réparation.
Acceptance : T-970 et T-971 verts en CI ; aucun code Java spécifique au contenu.
Tests : T-450..T-452, T-460..T-462, T-876, T-877, T-970, T-971, B-30
```

### M11 — Compatibilité, coexistence, durcissement
```text
C-76, axion-testmod-coexist, fuzzing complet, matrice de compatibilité
Acceptance : T-660..T-671 et T-676 inconditionnels ; T-672..T-675 si artefact
             disponible sinon SKIPPED_UNAVAILABLE ; fuzzing 10 M/cible sans
             incident ; matrice verte.
Tests : T-650..T-656, T-660..T-676, T-680..T-691
```

### M12 — Optimisation client et serveur (amendement A22)
```text
Tous les composants (ADR-172)
Livrable : TPS, FPS, temps d'image, RAM et mémoire native mesurés sous charge
           réelle, avant et après chaque amélioration ; les plafonds par
           assembly de R-190 relevés sur mesure ; chaque goulot mesuré
           interrogé : plus vite, ou autrement.
Acceptance : les capacités de l'ANNEXE A.7 affectées à M12 (CAP-72 à CAP-75,
             R-2394), à la grille transversale d'ADR-160 D7 ; aucun chiffre
             sans sa mesure.
```

### M13 — Espace (amendements A22, A117)
```text
C-33 (six degrés de liberté, gravité par zone, transitions), C-48 (amarrage,
étagement) (ADR-172, ADR-221)
Livrable : vaisseaux et fusées pilotables en multijoueur avec prédiction :
           vol à six degrés de liberté, gravité par zone et joueur en
           apesanteur, étagement, amarrage, grands vaisseaux habitables, du sol
           à l'espace, grandes distances et grandes vitesses. Le monde spatial
           lui-même (astres, orbites, secteurs) n'est pas d'AXION : un mod à
           part peut le bâtir sur cette API (ADR-221).
Acceptance : les capacités de l'ANNEXE A.7 affectées à M13 (CAP-65 à CAP-71, CAP-115,
             R-2394), à la grille transversale d'ADR-160 D7.
```

### M14 — Release 1.0.0 (amendement A117)
```text
Documentation complète, benchmarks archivés (B-01..B-30), SBOM, packaging.
La 1.0 contient tous les jalons qui la précèdent, l'espace compris.
Acceptance : checklist PARTIE 38 intégralement cochée ; build reproductible ;
             installation propre validée ; aucune fonctionnalité EXPERIMENTAL
             activée par défaut ; documentation générée sans divergence.
```

## 37.3 Definition of Done

**Composant terminé**
```text
[ ] fiche PARTIE 5 respectée
[ ] aucun TODO/FIXME/placeholder si STABLE ou EXPERIMENTAL
[ ] tests unitaires et d'intégration listés, tous verts
[ ] métriques exposées et vérifiées
[ ] budget déclaré, mesuré, avec comportement en surcharge
[ ] modes de défaillance implémentés et testés
[ ] fallback implémenté et testé
[ ] niveaux de qualité implémentés et testés le cas échéant
[ ] documentation à jour (fichier .md + Javadoc/rustdoc)
[ ] aucune allocation non comptée, aucun handle non libéré
[ ] conformité aux invariants INV-01..INV-19
```

**Fonctionnalité terminée**
```text
[ ] composants concernés terminés
[ ] scénario de gameplay écrit et vert
[ ] comportement client/serveur défini et testé
[ ] persistance et réseau couverts si applicable
[ ] budget mesuré et documenté ; dégradation testée
[ ] entrées de configuration documentées avec défaut et plage
```

**Jalon terminé**
```text
[ ] critères d'acceptation vérifiés mécaniquement
[ ] JAR installable et jouable produit par la CI
[ ] aucune régression sur les jalons précédents
[ ] benchmarks du périmètre exécutés et archivés
[ ] CHANGELOG mis à jour
```

**Release candidate**
```text
[ ] tous les jalons terminés
[ ] matrice de compatibilité exécutée
[ ] endurance 1 h sans fuite ; fuzzing complet sans incident
[ ] installation propre validée sur les plateformes supportées
[ ] SBOM, NOTICE, licences vérifiés
[ ] documentation complète, générée sans divergence
[ ] aucun défaut bloquant ou critique ouvert
```

## 37.4 Sévérités

| Sévérité | Définition | Effet |
|---|---|---|
| Bloquante | crash, corruption de monde, perte de données, faille | bloque la release |
| Critique | fonctionnalité majeure inutilisable, régression > 50 % | bloque la release |
| Majeure | fonctionnalité dégradée, contournement existant | bloque le jalon |
| Mineure | défaut cosmétique ou marginal | documenté, planifié |

---
# PARTIE 38 : CRITÈRES D'ACCEPTATION ET AUDIT FINAL

## 38.1 Checklist principale de la V1.0

```text
FONCTIONNEL — BASE
[ ] le JAR se charge sur Minecraft 1.20.1 + Forge 47.x, client et serveur dédié
[ ] un objet 3D physique complet est créé avec un GLB + un JSON, sans Java
[ ] cet objet tombe, repose, glisse, entre en collision et s'endort correctement
[ ] un véhicule à roues est pilotable en solo et en multijoueur
[ ] les animations squelettiques, de nodes, procédurales et joint-driven marchent
[ ] tissus, cordes, câbles et filets fonctionnent selon leur mode d'autorité
[ ] les blocs et items 3D fonctionnent
[ ] sièges, montées, descentes, interactions et attaches fonctionnent
[ ] les sockets sont exposés, désalignés par la déformation, invalidés à la perte
[ ] l'API publique permet de créer, endommager, déformer et réparer une assembly

FONCTIONNEL — DOMMAGE ET DÉFORMATION
[ ] un impact physique produit une énergie cohérente avec la physique réelle
[ ] un choc cabosse réellement et progressivement la géométrie visible
[ ] la déformation est locale, orientée, et dépend du matériau
[ ] sous le seuil plastique elle est élastique et revient ; au-dessus elle reste
[ ] des impacts répétés s'accumulent puis saturent
[ ] la déformation modifie la collision, avec un écart borné et mesuré
[ ] aucun collider dynamique n'est un trimesh, même après déformation
[ ] l'intégrité structurelle se dégrade, les liaisons rompent, les pièces se détachent
[ ] une pièce détachée devient un débris physique conservant sa déformation
[ ] les éléments internes deviennent visibles quand ce qui les couvre est détruit
[ ] l'usure (rayures, saleté, brûlure, rouille) s'accumule et se voit
[ ] la réparation restaure, à cinq niveaux, de façon progressive et persistée
[ ] tout cela fonctionne sur n'importe quel objet, sans code spécifique

FONCTIONNEL — RENDU
[ ] PBR cohérent avec le monde, métaux et vernis crédibles
[ ] normal, roughness, metallic, AO, emissive, parallax pris en compte
[ ] déformation rendue sans reconstruction de mesh, normales correctes
[ ] décalques suivant la déformation
[ ] ombres AXION et ombres de contact
[ ] occlusion culling conservatif, instancing, batching, LOD
[ ] les deux backends produisent la même géométrie déformée

QUALITÉ DE SERVICE
[ ] chaque sous-système a un budget mesuré, une surcharge définie, un fallback
[ ] les niveaux de qualité Q-0..Q-4 sont tous implémentés, testés et benchmarkés
[ ] le gouverneur baisse et remonte les niveaux avec hystérésis et cause affichée
[ ] la dégradation est réversible, journalisée et expliquée
[ ] le mode SAFE reste jouable et ne perd aucun impact
[ ] le mode DISABLED laisse le jeu et le monde intacts
[ ] aucun crash causé par un asset, une definition, un paquet ou un NBT hostile
[ ] aucune fuite (JVM, native, déformation, GPU) après les campagnes d'endurance
[ ] une assembly intacte n'alloue aucune mémoire de champ, n'exécute aucun pas
    de simulation de déformation et n'emprunte aucune variante de shader déformée
[ ] le coût GPU de la déformation d'un mesh déformé est mesuré et budgété (B-25)

INTÉGRITÉ
[ ] aucune écriture hors du NBT AXION et de <gameDir>/axion/
[ ] un monde créé avec AXION se charge sans AXION
[ ] retrait puis réinstallation restaure les assemblies et leur déformation
[ ] aucun comportement vanilla modifié

RÉSEAU
[ ] la déformation est répliquée par événements, sans donnée par sommet ni par nœud
[ ] le client reconstruit exactement le champ du serveur
[ ] une divergence est détectée par empreinte et corrigée par instantané
[ ] le client ne produit jamais de déformation plastique de sa propre initiative
[ ] le trafic est budgété et mesuré

COMPATIBILITÉ
[ ] rendu correct avec et sans shaderpack
[ ] démarrage et jeu avec mods d'optimisation de rendu, mods natifs, 100 mods
[ ] échec simulé de chaque Mixin -> démarrage et dégradation propre
[ ] coexistence RUSTFORGE-X simulée : tous les tests verts
[ ] coexistence RUSTFORGE-X réelle : verte ou explicitement non vérifiée

INDÉPENDANCE
[ ] aucun fichier, module ou dépendance de RUSTFORGE-X dans le dépôt
[ ] aucune déclaration de dépendance dans mods.toml
[ ] aucune classe de RUSTFORGE-X chargée ou référencée hors de C-76 (réflexif)
[ ] AXION identique avec integration.rustforgex.mode = off
[ ] aucune dépendance circulaire

PROCESSUS
[ ] build reproductible bit à bit depuis un dépôt propre
[ ] CI verte sur tous les jobs obligatoires, dont det-vectors et lint-budgets
[ ] tous les benchmarks B-01..B-30 exécutés et archivés
[ ] aucun chiffre non mesuré publié
[ ] SBOM, NOTICE et licences complets
[ ] documentation complète, générée sans divergence
[ ] aucune fonctionnalité EXPERIMENTAL activée par défaut
[ ] aucun TODO/FIXME/placeholder dans un module STABLE ou EXPERIMENTAL
[ ] scénario de bout en bout T-970 et son variant T-971 verts
```

## 38.2 Critères de correction (bloquants) — identifiants `AC-xx`

```text
AC-01  aucune mutation d'état Minecraft hors du thread autoritatif      (INV-03)
AC-02  aucun appel OpenGL hors du render thread                         (INV-12)
AC-03  aucune panic Rust traversant la frontière FFI                    (INV-05)
AC-04  aucun accès à un handle libéré                                   (INV-09)
AC-05  aucune allocation native non comptée                             (INV-08)
AC-06  aucune donnée AXION dans les fichiers de région du monde          (INV-10)
AC-07  aucune confiance accordée au client                              (INV-02)
AC-08  aucun nom de mod ou de contenu dans la logique du moteur          (INV-01)
AC-09  aucune dépendance à RUSTFORGE-X hors de C-76                     (INV-06)
AC-10  aucun JNIEnv attaché sur un worker natif                         (INV-07)
AC-11  aucun collider dynamique en trimesh, même déformé                (INV-13)
AC-12  noyau déterministe bit-identique client/serveur dans la matrice de
       validation ; hors matrice, bascule SNAPSHOT signalée              (INV-14)
AC-13  aucune donnée de déformation par sommet sur le réseau            (INV-15)
AC-14  assembly intacte : aucune mémoire de champ, aucun pas de simulation de
       déformation, aucune variante de shader déformée                  (INV-16)
AC-15  aucune déformation plastique créée par le client                 (INV-17)
AC-16  toute déformation bornée par max_disp et par le budget mémoire   (INV-18)
AC-17  aucun sous-système sans budget déclaré et mesuré                 (INV-19)
```

## 38.3 Critères de performance — identifiants `PF-xx`

```text
PF-01  coût des hooks à vide mesuré et sous budgets.idle_hook_ns
PF-02  appels FFI par tick mesurés et sous le seuil                     (INV-04)
PF-03  aucune allocation dans les boucles chaudes après échauffement,
       y compris la boucle de déformation
PF-04  scaling multithread mesuré et publié pour B-01, B-04, B-18, B-19
PF-05  budgets respectés, ou baisse de niveau puis dégradation, journalisées
PF-06  aucune régression > 20 % (p95) sur les benchmarks de référence
PF-07  tous les chiffres publiés proviennent de benchmarks/results/
PF-08  coût de la déformation mesuré et archivé pour chacun des 5 niveaux
PF-09  trafic réseau de déformation mesuré et proportionnel aux impacts,
       jamais à la complexité géométrique
PF-10  taille de persistance mesurée et proportionnelle au dommage réel
```

## 38.4 Critères d'extensibilité — identifiants `EX-xx`

```text
EX-01  un mod tiers crée un objet physique déformable complet sans modifier AXION
EX-02  retiré le 2026-11-10 (amendement A6) : le contenu passe par un mod Java
       et l'API, le JSON en option chargé par ce mod (ADR-160 D9)
EX-03  un GLB SANS AUCUNE ANNOTATION devient déformable et destructible
       grâce aux générations automatiques de C-28
EX-04  un mod tiers enregistre matériau, profil d'usure, règle de réparation,
       source de dégât, source procédurale, contrôleur, distributeur de dommage,
       noyau de déformation, hook de rendu, importer
EX-05  l'API publique est versionnée, documentée, binaire-compatible en 1.x
EX-06  un point d'extension défaillant est isolé et sa cause nommée
EX-07  un noyau de déformation tiers non déterministe bascule automatiquement
       sur l'envoi d'instantanés, sans casser le jeu
```

## 38.5 Audit final obligatoire — résultats

| # | Point d'audit | Résultat |
|---|---|---|
| 1 | Relecture intégrale | **fait** |
| 2 | Contradictions | **corrigées** — 38.6 |
| 3 | Dépendances | cohérentes, licences compatibles, alternatives évaluées ; graphe acyclique |
| 4 | Java / Rust | frontière exhaustive (4.1), aucun chevauchement |
| 5 | FFI | ABI, propriété, durée de vie, erreurs, panics, threading, nouveaux contrats de déformation (IF-04) |
| 6 | Client / serveur | responsabilités séparées, serveur sans code client, autorité serveur y compris pour le plastique et la structure |
| 7 | Rendu | cadre réel établi, PBR justifié, ombres, occlusion, décalques, déformation, deux backends, discipline d'état GL |
| 8 | Physique | générique, sans cas particulier, limites dures, déterminisme cadré, refit sans trimesh |
| 9 | Assets | pipeline complet, compilation de déformation et de structure, validation défensive, cache, fuzzing |
| 10 | Formats 3D | évalués et arbitrés ; FBX exclu avec motif juridique ; OBJ rendu déformable par génération automatique |
| 11 | Blender | workflow, `extras`, addon avec visualisation, validation partagée et aperçu d'impact via le même code |
| 12 | Networking | protocole, quantification, delta, priorités, réplication par événements, empreintes, instantanés, sécurité |
| 13 | Performance | budgets, niveaux de qualité, gouverneur, dégradation ; aucun chiffre inventé |
| 14 | Tests | pyramide, catalogue étendu, scénario de bout en bout obligatoire, interdiction de désactivation |
| 15 | Benchmarks | méthodologie, 30 benchmarks dont 13 nouveaux, mesure par niveau de qualité |
| 16 | Build | chaîne, plateformes, reproductibilité, JAR partiel bloqué, job de vecteurs déterministes |
| 17 | Sécurité | entrées hostiles dont impacts et instantanés, limites dures, `unsafe` confiné, confinement |
| 18 | Critères d'acceptation | par composant, par jalon, globaux, avec AC/PF/EX étendus |
| 19 | Périmètre V1.0 | fermé ; audit complet des limitations en 36.4 |
| 20 | Indépendance du projet | INV-06, R-1980, R-2330, ADR-015 |
| 21 | Compatibilité RUSTFORGE-X | PARTIE 27 dédiée, y compris section informative sur l'optimisation possible |
| 22 | Installation simultanée | testée (T-663..T-671, T-676 sans artefact ; T-672..T-675 avec) |
| 23 | Dépendance circulaire | impossible par construction |
| 24 | Absence de RUSTFORGE-X | fonctionnement complet, aucune dégradation |
| 25 | Présence de RUSTFORGE-X | fonctionnement complet ; seules des heuristiques de ressources changent, désactivables, et **aucune fonctionnalité n'est retirée** |
| 26 | Aucune référence à un composant inexistant | vérifié : C-01..C-83 tous définis et référencés |
| 27 | Aucun test référençant une fonctionnalité non spécifiée | vérifié : chaque plage T-xxx correspond à une partie spécifiée |
| 28 | Aucune fonctionnalité STABLE sans fallback | vérifié (fallbacks listés par fiche) |
| 29 | Aucun système sans budget | INV-19 + job `lint-budgets` |
| 30 | Aucune fonctionnalité réseau sans stratégie client/serveur | vérifié (2.7 et PARTIE 21) |
| 31 | Aucune fonctionnalité physique sans autorité définie | vérifié (2.7) |
| 32 | Aucune fonctionnalité de rendu sans stratégie de compatibilité | vérifié (19.2, 26.5) |
| 33 | Aucune fonctionnalité de persistance sans schéma | vérifié (PARTIE 22, `docs/schema/`) |
| 34 | Déformation : stratégie mémoire, CPU et GPU | vérifié (14.11, 14.6) |
| 35 | Dommage : synchronisation | vérifié (21.6) |
| 36 | Destruction : gestion des ressources | vérifié (15.4, 15.6) |
| 37 | Cohérence dimensionnelle de toutes les équations | vérifié : table normative 11.5, modèle d'indentation 13.3bis, aire de liaison 15.1bis, job CI `lint-units`, tests T-830b..h, T-806b..e, T-810b..c, T-840b |
| 38 | Portée des termes « coût nul », « identique », « déterministe », « autoritatif », « fallback » | bornée explicitement : 14.11bis (coût), 5.12bis (déterminisme), 19.2bis (équivalence de rendu), 17.2bis (autorité), 22.5 (retrait du mod) |
| 39 | Autorité en présence d'une simulation visuelle client plus fine | vérifié : 17.2bis, R-1373, R-1374, T-938b..f |
| 40 | Survie et récupérabilité des données après retrait du mod | vérifié : journal latéral 22.5.2, matrice 22.5.3, T-713b..f |

## 38.6 Contradictions détectées et résolutions

| # | Contradiction potentielle | Résolution |
|---|---|---|
| 1 | « Rust fait le rendu » vs contexte GL détenu par la JVM | ADR-006 : Rust prépare, Java soumet |
| 2 | Instancing/compute/indirect acquis vs GL 3.2 minimal | H-03, H-05 : chemins accélérés optionnels, base GL 3.3 obligatoire et testée |
| 3 | Pipeline GL dédié vs shaderpacks | ADR-007 : deux backends, bascule automatique |
| 4 | Physique serveur vs réactivité du pilote | prédiction du seul véhicule piloté, **sans plastique prédit** (R-1681) |
| 5 | Tout simuler vs budget de tick partagé | budgets, niveaux de qualité, gouverneur, mode SAFE jouable |
| 6 | Collision monde précise vs interdiction de charger des chunks | section non chargée = solide, conservateur et documenté |
| 7 | **Déformation continue vs coût** | ADR-011 : degrés de liberté du lattice, pas du maillage ; 5 niveaux ; coût de simulation et de mémoire nul si intact, coût GPU explicitement comptabilisé et budgété (14.11bis) |
| 8 | **Déformation visuelle vs stabilité physique** | P-14, INV-13, ADR-019 : refit convexe budgété, écart toléré déclaré |
| 9 | **Déformation vs réseau** | ADR-018 : réplication par événements, empreinte, instantané de secours |
| 10 | **Déformation vs persistance** | champ i8 quantifié compressé, jamais de géométrie |
| 11 | **Déformation vs skinning** | ordre figé skinning → déformation (R-1461), avec avertissement de validation |
| 12 | **Déformation vs LOD** | le plastique reste appliqué à toute distance (R-1250) |
| 13 | **Déformation vs déterminisme physique non exigé** | le déterminisme est exigé du seul noyau de déformation (fonction pure), pas de la physique (ADR-005 + ADR-018) |
| 14 | Déchirure vs absence de retopologie | 14.10 : séparation par déplacement et matériau de bord ; la vraie séparation passe par les parts précompilées |
| 15 | PBR vs éclairage non physique de Minecraft | ADR-008 : environnement synthétisé + `lightmapFactor` |
| 16 | Ombres vs non-altération du monde vanilla | ADR-021 : ombres appliquées aux seuls objets AXION |
| 17 | SSR vs LDR et shaderpacks | EXPERIMENTAL, Q-4, désactivé sous shaderpack, repli sur la sonde |
| 18 | Cloth avec effet gameplay vs coût serveur | ADR-012 : proxy `SERVER_SIMPLE` de quelques dizaines de particules |
| 19 | Contenu puissant vs sécurité | ADR-009 : données déclaratives, listes fermées, aucune exécution ; depuis A8, le contenu vient de mods installés des deux côtés |
| 20 | Un `EntityType` unique vs richesse du contenu | ADR-010 : contenu porté par la definition |
| 21 | Générique vs bibliothèque de matériaux fournie | la bibliothèque est du **contenu** qu'AXION enregistre comme un addon, le moteur en ignore les noms |
| 22 | Extension tierce du noyau de déformation vs déterminisme | EX-07 : bascule automatique sur instantanés, avertissement nommant le mod |
| 23 | Gouverneur de qualité vs correction serveur | R-841 : liste fermée de paramètres sans effet sur la correction, testée (T-983) |
| 24 | Partage CPU avec RUSTFORGE-X vs non-réduction de fonctionnalités | R-2062 : le temps s'allonge, le gouverneur ajuste les niveaux ; rien n'est retiré |
| 25 | Test de coexistence obligatoire vs artefact tiers indisponible | 27.10 : mod de simulation toujours exécuté + test réel quand disponible, statut publié honnêtement |
| 26 | Scale non uniforme utile en rendu vs invalide en collision | R-120 |
| 27 | Compilation d'assets en jeu vs démarrage rapide | barrière bornée + `.a3d` précompilés recommandés |
| 28 | Blocs déformables vs collision vanilla structurante | R-722 : géométrie déformable, `VoxelShape` déclarée par étape |
| 29 | Débris récursifs vs risque d'explosion combinatoire | générations bornées, plafonds, éviction FIFO |
| 30 | Mode SAFE vs perte de dommage | R-1891 : impacts conservés et traités à débit réduit |
| 31 | **Énergie × aire pour une capacité de rupture** | corrigé : `fracture_energy` est une énergie **spécifique** en J/m² ; `capacity [J] = fracture_energy [J/m²] × A_link [m²]` (11.5, C-28) |
| 32 | **Intersection d'AABB décrite comme une aire** | corrigé : l'intersection est un volume ; l'aire de liaison est une **section** explicitement définie, ou une **intersection de projections** (15.1bis) |
| 33 | **Aire de contact en puissance 2/3 dimensionnellement fausse** | corrigé : modèle d'indentation plastique, `A = 2·sqrt(pi·R_eff·V_ind)` (13.3bis) — au passage, `powf` disparaît d'un chemin déterministe, ce qui levait aussi une contradiction avec R-510 |
| 34 | **`deformation_resistance` nommée « résistance » mais utilisée en multiplicateur** | corrigé : c'est un **diviseur** sans dimension (11.3, 14.4, T-810c) |
| 35 | **« Coût nul » de la déformation vs coût GPU réel du vertex shader** | corrigé : quatre coûts distingués en 14.11bis ; la garantie porte sur l'état, la mémoire et la simulation, jamais sur le rendu, qui est mesuré et budgété (B-25) |
| 36 | **Garantie déterministe formulée comme universelle** | corrigé : bornée à la matrice de validation ; hors matrice, mode `SNAPSHOT` explicite et signalé (5.12bis) |
| 37 | **Client plus détaillé que le serveur vs autorité** | corrigé : 17.2bis définit l'autorité par domaine, la reconstruction visuelle et l'interdiction absolue de rétroaction (T-938b..f) |
| 38 | **Chargement sans AXION vs préservation des données** | corrigé : le comportement vanilla est nommé, un journal latéral hors monde rend la perte récupérable, matrice de 6 cas (22.5) |
| 39 | **Équivalence des backends formulée comme visuelle** | corrigé : équivalence fonctionnelle et géométrique, matrice de capacités, désactivation propre et signalée (19.2bis) |

Aucune contradiction non résolue ne subsiste.

## 38.7 Registre des changements de la révision 2

```text
AJOUTÉS   C-16 noyau déterministe, C-28 compilateur de déformation et structure,
          C-41 solveur d'impacts, C-42 moteur de déformation, C-43 intégrité
          structurelle, C-44 rupture et détachement, C-45 refit de collider,
          C-46 réparation, C-47 usure de surface, C-48 attaches, C-68
          déformation GPU, C-69 décalques, C-77 gouverneur de qualité,
          C-80 ombres, C-81 sonde d'environnement, C-82 occlusion logicielle,
          C-83 effets intégrés
ÉTENDUS   C-22/C-23 (validation et LOD de déformation), C-31 (données de contact
          enrichies), C-32 (points d'enveloppe), C-33 (couplage dommage),
          C-34 (grippage), C-35 (modèle complet), C-36 (solveur unifié,
          3 autorités), C-37 (couplage), C-38 (matériaux de bloc), C-50
          (conversion des dégâts vanilla), C-51 (réplication de déformation),
          C-52 (persistance de champ), C-54/C-55 (déformables), C-61
          (déformation CPU), C-63 (variantes), C-64 (LOD de déformation),
          C-66 (ordre skinning/déformation), C-67 (overlays), C-74 (deform,
          replay), C-75 (visualisation, aperçu d'impact)
ÉTENDUS   DM-05 (matériaux avancés), DM-07 (modèle de matière complet),
 (données) DM-11 (parts, sous-zones, structure), DM-12 (régions et champs),
          DM-13 (impacts), DM-14 (liaisons), DM-15 (usure et décalques),
          DM-16 (particules), DM-17 (attaches), DM-18 (qualité et budgets),
          Vertex (region, def_w sans changer la taille)
AJOUTÉS   INV-13..INV-19
AJOUTÉS   ADR-018..ADR-026 ; ADR-008, ADR-011, ADR-012 révisés
AJOUTÉS   PARTIE 11 (matière), 13 (impacts), 14 (déformation), 15 (structure),
          16 (réparation), 20 (surfaces) ; PARTIE 17, 19, 21, 22, 23, 24, 25
          fortement étendues
AJOUTÉS   B-18..B-30 ; T-800..T-999 ; S-13..S-17 ; jobs CI det-vectors,
          lint-budgets, lint-no-global-pool, test-e2e
LEVÉES    toutes les limitations artificielles listées en 36.4
SUPPRIMÉ  rien
```

## 38.8 Registre des corrections de la révision 2.1

Cette révision ne corrige que des **incohérences internes**. Elle n'ajoute ni ne
retire aucune fonctionnalité, aucun composant, aucun jalon.

### Problèmes corrigés

| # | Problème | Nature | Correction |
|---|---|---|---|
| 1 | `capacity = break_energy [J] × aire [m²]` | dimension fausse | `break_energy` devient `fracture_energy` en **J/m²** ; `capacity [J] = fracture_energy × A_link [m²]` |
| 2 | « aire d'intersection des AABB » | une intersection de boîtes est un **volume** | méthode explicite 15.1bis : section du recouvrement (cas 1) ou intersection de projections (cas 2), avec bornes et priorité à la valeur déclarée |
| 3 | `A = (E / (stiffness · penetration_ref))^(2/3)` | dimension fausse (m^4/3) **et** `powf` interdit en chemin déterministe | modèle d'indentation plastique 13.3bis : `V = E/H`, `A = 2·sqrt(pi·R·V)`, en `+ - * / sqrt` seulement |
| 4 | `deformation_resistance` nommée « résistance », utilisée en multiplicateur | sémantique contradictoire | devient un **diviseur** sans dimension, borné [0.01, 100] |
| 5 | « coût nul » de la déformation | portée trop large : ignore le coût GPU par sommet | 14.11bis : quatre coûts distingués (état/simulation, mémoire, compilation, rendu GPU) ; la garantie porte sur les trois premiers |
| 6 | garantie déterministe formulée comme universelle | portée non bornée | 5.12bis : matrice de validation déterministe, `det_profile` échangé au handshake, bascule `SNAPSHOT` hors matrice, jamais de refus de fonctionner |
| 7 | client visuellement plus fin que le serveur | autorité insuffisamment explicite | 17.2bis : table d'autorité par domaine, reconstruction visuelle normative, interdiction absolue de rétroaction, dérive bornée et mesurée |
| 8 | « monde chargeable sans AXION » | vrai mais incomplet : vanilla peut perdre les entités inconnues | 22.5 : constat technique nommé, **journal latéral** hors monde, matrice de 6 cas, restauration idempotente |
| 9 | « les deux backends produisent la même image » | promesse intenable | 19.2bis : équivalence **fonctionnelle et géométrique**, matrice de capacités, désactivation propre et signalée |

### Sections ajoutées

```text
11.5     Cohérence dimensionnelle (table normative de toutes les grandeurs)
13.3bis  Modèle d'indentation plastique (hypothèses, formulation, bornes)
14.11bis Modèle de coût : portée exacte des garanties
15.1bis  Estimation de l'aire de liaison
17.2bis  Autorité et reconstruction visuelle
19.2bis  Portée de l'équivalence entre backends
5.12bis  Portée de la garantie déterministe (dans la fiche C-16)
22.5.1 à 22.5.3   Constat technique, journal latéral, matrice de comportement
38.8     Le présent registre
```

### Équations modifiées

```text
capacity, tensile, shear, torque        C-28 étape 11        -> dimensions correctes
A (aire de contact d'impact)            C-41 étape 4         -> modèle d'indentation
depth (profondeur de déformation)       14.4 étape 1         -> cohérent avec C-41
A_link, r_link                          15.1bis              -> nouvelles, définies
```

### Exigences ajoutées ou modifiées

```text
AJOUTÉES   R-1035..R-1038 (dimensions), R-1155..R-1158 (indentation),
           R-1296..R-1299 (coût), R-1315..R-1317 (aire de liaison),
           R-1373..R-1377 (autorité visuelle), R-1493..R-1496 (backends),
           R-514..R-517 (portée déterministe), R-1743..R-1749 (retrait du mod)
MODIFIÉES  R-510, R-511, R-513 (discipline arithmétique et matrice),
           R-740, R-1492 (équivalence de rendu), R-1242, R-1260, R-1294 (coût),
           R-1372 (autorité SERVER_SIMPLE), R-1740..R-1742 (retrait du mod)
```

### Invariants modifiés

```text
INV-14  portée bornée à la matrice de validation ; comportement hors matrice défini
INV-16  portée précisée : état, simulation et mémoire, jamais le rendu GPU
Aucun invariant supprimé ; aucun invariant affaibli sur le fond.
```

### Tests ajoutés

```text
T-830b..h  dimensions, pénétration nulle, faible, croissante, bornes, stabilité
           numérique, SHARP/BLUNT
T-840b     unités et plages physiques des matériaux
T-806b..e  dimensions de liaison, aire cas 1, aire cas 2, bornes et priorité
T-810b..c  cohérence C-41/C-42, deformation_resistance en diviseur
T-808b     libération du champ après réparation complète
T-820b..d  hors matrice, det_profile divergents, divergence injectée
T-938b..f  audit statique de non-rétroaction, divergence visuelle sans divergence
           gameplay, dérive plafonnée, gel visuel, correspondance précompilée
T-713b..f  restauration depuis le journal, journal absent ou corrompu,
           idempotence, definition absente, asset absent
T-491b..d  basculement sans effet sur simulation/persistance/réseau/gameplay,
           silhouette sous tolérance, matrice de capacités signalée
Aucun test supprimé ; T-491, T-808, T-901, T-910 reformulés.
```

### ADR modifiés

```text
ADR-007  précision : équivalence fonctionnelle et géométrique, non pixellaire
ADR-018  précision : portée de la garantie bit-identique
Aucun ADR annulé, aucune décision d'architecture renversée.
```

### Vérification de non-régression

```text
[x] aucune fonctionnalité supprimée
[x] aucun composant supprimé (68 composants, inchangés)
[x] aucune ambition fonctionnelle réduite
[x] aucune partie déplacée vers V2 ou vers V1.x
[x] aucune nouvelle dépendance obligatoire introduite
[x] aucune contradiction introduite
[x] unités physiques cohérentes (11.5, job CI lint-units)
[x] autorité serveur/client cohérente (17.2bis)
[x] persistance cohérente (22.5, journal latéral hors monde, INV-10 respecté)
[x] déterminisme correctement borné (5.12bis)
[x] fallback renderer correctement défini (19.2bis)
[x] R-1630 inchangée : AXION reste obligatoire côté client en réseau
[x] INV-10 inchangé : le journal est hors du monde
```

## 38.9 Registre des amendements postérieurs au gel

Le document reste gelé : un amendement ne s'y inscrit que ratifié, avec la décision qui le
porte. Il ajoute ce qui manquait à une exigence existante. Depuis le 2026-11-10, Killian peut aussi retirer,
assouplir ou reporter une règle qui ne sert pas le projet : l'amendement le dit et nomme sa décision.

| # | Date | Décision | Amendement |
|---|---|---|---|
| A1 | 2026-10-04 | ADR-123, ratifié par le mainteneur | ANNEXE A.3, `[physics]` : `entity_push` et `entity_damage`, booléens, vrais par défaut — le réglage que R-614 exige (« l'effet d'une collision sur une entité vanilla … est configurable ») et que l'annexe ne portait pas |
| A2 | 2026-10-14 | ADR-134, tranché par le mainteneur | ANNEXE A.3, `axion-common.toml`, nouvelle section `[content]` : `examples`, booléen, faux par défaut — l'option que R-1790 nomme (« désactivables (`content.examples`, défaut `false` en release) ») et que l'annexe ne portait pas |
| A3 | 2026-11-10 | ADR-159, décidé par Killian | R-142 : l'import reprend les UV lointains et retire les triangles nuls au lieu de refuser l'asset ; textures par asset portées de 128 à 256 |
| A4 | 2026-11-10 | ADR-160, accepté par Killian | 0.4 : famille `CAP-xx` ; 37.1 : R-2394 ; ANNEXE A.7 : capacités exigées, trouvées par trois audits ; chaque jalon s'ouvre par un audit qui rejoue les visions prises et en ajoute une (ADR-160 D3, D8) |
| A5 | 2026-11-10 | ADR-160 Q2, Q5, Q6, Q7, tranchés par Killian | 10.8 : un joueur debout sur une assembly est porté par elle ; R-640, 26.3 et A.5 : un véhicule piloté charge les chunks de sa trajectoire, borné ; 37.2 : M5 scindé, M5b pour les véhicules hors roues ; R-1680 : l'ensemble attaché au véhicule piloté est prédit, les rivaux proches extrapolés |
| A6 | 2026-11-10 | ADR-160 D9, décidé par Killian | le contenu passe par un mod Java et l'API, le JSON en option chargé par ce mod ; le chargement par datapack est supprimé (sa conception suit l'audit « développeur d'addon Java ») ; EX-02 et CAP-32 retirés |
| A7 | 2026-11-10 | ADR-161, décidé par Killian | PARTIE 33 : les guides de documentation passent de la racine à `docs/guides/` ; la racine garde README (avec le plan du dépôt), LICENSE, NOTICE, CHANGELOG et le build ; dossiers de jeu sous `.runs/`, contenu personnel sous `local/`, tous deux ignorés |
| A8 | 2026-11-11 | ADR-162, accepté par Killian | Le contenu vient des mods, qui l'enregistrent par l'API (C-27, 23.3, R-171, R-1030, R-1640, R-1790, 28.1, conflits 19 et 21) ; aucun datapack n'est lu, hormis les registres de Minecraft lui-même ; la façade publiée ne porte que le réel (23.2) |
| A9 | 2026-11-11 | ADR-163 D1, accepté par Killian | ANNEXE A.4 en V1.1 : les sources du monde `world.time`, `world.sky_light` et `world.rain` (CAP-43, R-2410) |
| A10 | 2026-11-11 | ADR-163 D2, accepté par Killian | Les variables de contenu : schéma de definition 3 (`variables`, commandes liées des sièges, `set_variable` effectif, R-1783) ; 22.2 : `axion:v` 4 et `axion:vars` ; C-71 : `/axion variables` (CAP-01, CAP-02) |
| A11 | 2026-11-11 | ADR-164, accepté par Killian | R-570 : le filtrage anisotrope des textures d'AXION suit `render.anisotropy` (16 par défaut, 1 l'éteint), et non un « réglage vanilla » que Minecraft n'offre pas ; ANNEXE A.3 : la clé. Inscrit avec A12 : l'inscription avait été oubliée à l'acceptation |
| A12 | 2026-11-11 | ADR-165, accepté par Killian | 21.3 : protocole 7, les addons propriétaires de contenu et leurs versions dans `S2C_Handshake`, celles du client dans `C2S_Handshake` ; R-1640 : un addon absent ou d'une autre version refuse la connexion en le nommant ; ANNEXE A.3 : `axion-server-overrides.toml` (CAP-40, CAP-46, CAP-51) |
| A13 | 2026-11-11 | ADR-162 D9, accepté par Killian | C-71 : `/axion dev reload`, qui rappelle l'enregistrement de chaque mod, relit son dossier depuis le disque quand il tourne depuis ses sources, et renvoie le registre aux clients ; ANNEXE A.3 : `content.dev_reload`, faux par défaut (CAP-50) |
| A14 | 2026-11-12 | ADR-166, accepté par Killian | 23.1 : R-1756 (version d'API exigée dans le `mods.toml` d'un addon, avertissement et contenu non chargé) et R-1757 (validateur hors jeu, `AxionApi.content()`, aides aux GameTests) ; 23.2 : `ContentQuery content()` ; ANNEXE A.7 : CAP-42 tenue pour sa part de validation par le validateur Java (CAP-48, CAP-49) |
| A15 | 2026-11-12 | ADR-167, accepté par Killian (sous-tranches 5a, 5b et 5c) | 12.5 : R-1084 (paramètres d'une instance, bornes, composition des causes), R-1085 (réglage à chaud), R-1086 (sauvegarde et réplication), R-1087 (une variable règle un paramètre, 5b) ; R-1171 précisée : ses contrôleurs déclaratifs sont les modificateurs déclarés ; 21.5 : descripteur 6 et protocole 8 ; 22.2 : `axion:v` 5 et `axion:params` ; 23.2 : `parameters()` ; 23.4 : `tuning.ranges` et `tuning.modifiers`, schéma de definition 4 ; A.1 : `E-7011`, un modificateur gardé inactif plutôt que perdu, et `E-7010`, une écriture de variable refusée (5b) ; A.7 : CAP-39 et la masse variable de CAP-34 tenues, CAP-03 tenue sauf la prédiction. 5c (étapes B et C) : A.1 : `E-1011`, un contrôleur de véhicule désactivé ; A.3 : `vehicle.controller_budget_ns` et `vehicle.controller_strikes`, défauts tirés d'une mesure au banc ; 5c (étape D) : R-1086, 21.5 et 22.2 : les contrôleurs attachés par l'API, sauvegardés (`axion:ctrls`) et répliqués ; A.1 : `E-7011` couvre un contrôleur relu sans son mod. 5c (étape E) : 23.2 : `vehicle()` ; 23.3 : `VehicleController` et le paramètre d'addon, R-1770 précisée ; 23.4 : `vehicle.controllers` ; 5c (Q7, Killian, 2026-11-12) : 21.3 et R-1640 : les contrôleurs nommés annoncés au handshake, un client à qui l'un manque refusé en le nommant |
| A16 | 2026-11-13 | ADR-168, accepté par Killian (sous-tranche 6c) | ANNEXE A.3 : `net.prediction_replay_budget_ns`, la durée qu'un rejeu de la prédiction ne dépasse pas (R-1682), son défaut mesuré au banc (ADR-168 D10) ; `net.prediction_tolerance_position_m`, `_rotation_rad`, `_velocity_ms`, l'écart en deçà duquel le client ne rejoue pas (D5, précision 6c-B) ; `net.prediction_proxy_radius`, le rayon des proxies du monde prédit (précision 6c-C2) |
| A17 | 2026-11-14 | ADR-169, accepté par Killian | ANNEXE A.3 : `net.connection_read_rescue`, le rattrapage côté client de la course de connexion de Forge 47 |
| A18 | 2026-11-14 | ADR-168 précision 6e, décisions de Killian | R-1683 : une prédiction coupée par sa latence se rétablit sous `net.prediction_reenable_ratio` × `net.prediction_max_ping` ; ANNEXE A.3 : `net.prediction_reenable_ratio` (0,9) ; 21.4 : protocole 10, la cadence des entrées réglée par le client (D3 révisé) |
| A19 | 2026-11-14 | ADR-168 précision 6e (preuves) | R-1642 : `prediction_enabled` du handshake ; 21.4 : la fréquence et le contenu de `S2C_Correction` et de `C2S_Input` tels que livrés ; R-1682 : le lissage de la reprise ; R-1683 : le taux de corrections sur 100 et son nouvel essai ; R-1684 : la file des entrées au serveur ; ANNEXE A.3 : `net.prediction_max_corrections`, son défaut tiré d'une mesure (D10) |
| A20 | 2026-11-15 | ADR-170, accepté par Killian | 12.10 : R-1111 à R-1115, les vues du véhicule, le tableau de bord et ses widgets ; R-910 : le rôle `camera` ; 5.25 : renvoi de C-33 ; R-1640 : le mod d'un widget nommé exigé des clients ; R-1770 : le budget d'un widget ; 23.3 : le widget du tableau de bord ; 23.4 : schéma de definition 5, `cameras` et `dashboard`, R-1783 ; A.1 : `E-1011` couvre un widget ; A.3 : section `[hud]` ; A.7 : CAP-10 tenue, CAP-11 tenue pour les widgets du tableau de bord ; CAP-37 : le cadrage de l'ensemble par la poursuite ; C-71 : `/axion defs info` dit les vues et le tableau de bord |
| A21 | 2026-11-15 | ADR-171, accepté par Killian (tranches 8a à 8e, close le 2026-11-18) | 5.40 et DM-17 : `SEATED` retiré ; la definition déclare ses sockets au schéma 6 ; R-1783 : `definition-6.json` ; T-895 passe en M6 (8a) ; DM-17 : la commande `ATTACH`, `DETACH`, `SET_ATTACHMENT_LENGTH`, la section `AttachmentReport` de `SIM_OUT` (schéma 7) et les causes de `DETACH_ATTACHMENT` (8b) ; R-691 : le plus long chemin ; 23.2 : `Attachments attachments()` ; 23.3 : l'écouteur des attaches ; ANNEXE A.3 : `attachment.snap_distance` (8c) ; 22.2 : `axion:atts` ; R-692 précisée (8d) ; 21.5 : descripteur 7 et protocole 11, les attaches répliquées ; A.4 : `attach.<n>` et `socket.<n>` nomment un socket (8d) ; R-613 : l'ensemble attaché, unité d'activité (8e1) ; R-692 : l'ensemble se décharge entier (8e2) ; 21.5 : descripteur 8 et protocole 12, les réglages des attaches répliqués et la correction de l'ensemble (8e4) ; C-71 : les commandes des attaches (`attach`, `anchor`, `detach`, `attaches`), `/axion defs info` dit les sockets ; 31.4 : l'overlay `sockets` ; A.7 : CAP-15 et CAP-37 tenues (clôture) |
| A22 | 2026-11-18 | ADR-172, accepté par Killian | ANNEXE A.7 : CAP-60 à CAP-75 ; 37.2 : M5b reçoit chenilles, sous-marins, plus léger que l'air, marcheurs et entrées progressives ; M12 Optimisation client et serveur et M13 Espace, la Release passe en M14 ; 36.2 : les chenilles quittent les extensions V1.x ; R-190 : les plafonds se relèvent sur mesure en M12 ; CAP-36 complète en M14 |
| A23 | 2026-11-18 | audit de M5 (ADR-160 D8), constat sans règle changée | ANNEXE A.7 : CAP-01, CAP-40 (registres existants), CAP-44, CAP-46 à CAP-51 tenues, preuves vérifiées au code ; CAP-42 n'est **pas** tenue malgré A14 : `ContentCheck` refusait une definition qui nomme un contrôleur d'addon sans dire ce qu'il n'avait pas pu juger — corrigé le même jour, R-1757 précisée, CAP-42 tenue ; CAP-04 n'est pas tenue malgré ADR-163 : `hide_node`, `show_node`, `swap_mesh` et `set_material_param` ne s'exécutent pas |
| A24 | 2026-11-18 | ADR-173, accepté par Killian (tenu le 2026-11-18) | les sources procédurales de l'ANNEXE A.4 se lisent par l'API, des deux côtés (`source(String)` sur `VehicleView` et `Assembly`, CAP-43) ; la phase d'enregistrement du client naît avec son premier registre (CAP-45) ; ANNEXE A.4 : la lecture par l'API ; A.7 : CAP-43 et CAP-45 tenues |
| A25 | 2026-11-18 | ADR-174, accepté par Killian (en cours, tranche par tranche ; 9a1, 9a2, 9c, 9b et 9d1 le 2026-11-18, 9d2, 9e, 9f, 9g1 et 9g2 le 2026-11-19, close ce jour : C-71 `/axion events`, `/axion defs info` dit événements et capteurs, 31.4 l'overlay `sensors`, A.7 CAP-02, CAP-04, CAP-05 et CAP-16 tenues ; `registerAction`, `registerInteraction`, `open_container` délégué, `sensorOccupants` au 23.3, R-1782 étendue ; `sensors` au schéma 7, `SET_SENSOR` et ABI 29, descripteur 12 au 21.5, `sensor.<n>.count` en A.4 ; variables `scope: "seat"`, descripteur 11 au 21.5, `axion:vars` au 22.2, `var.<n>.<siège>` en A.4 ; R-1440, la grammaire de `trigger`, `weight_source` et `mask`, descripteur 10 au 21.5, `SET_WEIGHT` et ABI 28 ; schéma 7 et ses `events`, R-1782 avec `swap_mesh` par node et `emit_event`, R-1783, descripteur 9 au 21.5, `S2C_Event` et protocole 13 au 21.4, `axion:nodes` au 22.2 ; 23.3 : les écouteurs des sièges, des interactions et des événements, `Assembly.emit`, `E-1012` ; A.3 : `content.listener_strikes`, `net.events_per_player_tick`) | événements de contenu déclarés, message `EVENT` (protocole 13), écouteurs typés et refusables, état des nodes sauvegardé et répliqué, `trigger` à grammaire fermée, poids et masque d'une couche, capteurs déclarables, registres des actions et des interactions (CAP-02, CAP-04, CAP-05, CAP-11, CAP-16) |
| A26 | 2026-11-18 | ADR-175, accepté par Killian (en cours, tranche par tranche ; 10b et 10c le 2026-11-19 : 22.2 `axion:rev` et `axion:sha`, schéma de definition 7 `revision`, `migrations` et `replaces`, R-1783 ; 22.2 `axion:v` 6, `axion:body_names` et `axion:joint_names` ; A.1 `E-7012` ; 10e le 2026-11-20 : A.3 `content.rebind_per_tick`) | corps et joints sauvegardés par nom (NBT 6), restauration partielle nommée (`E-7012`), `revision`, `migrations` et `replaces`, une instance tient sa definition, reliure à chaud après une recompilation (CAP-38, CAP-33) |
| A27 | 2026-11-18 | ADR-176, accepté par Killian (tranche par tranche, clos le 2026-11-24 ; 11a le 2026-11-20 : 12.5 R-1088, 12.8 R-1110 et `native_flags`, schéma 7 `starter`, ABI 30 ; 11b1 le 2026-11-20 : 12.5 R-1089, schéma 7 `energy`, `SET_ENERGY`, rapport à 32 octets, bloc d'état v2, ABI 31 ; 11b2 le 2026-11-20 : 22.2 `axion:energy`, cause `axion:energy` sur `mass` ; 11b3 le 2026-11-20 : descripteur 13, protocole 14, A.3 `prediction_tolerance_energy`, A.4 `energy.*` ; 11b4 le 2026-11-20 : `Assembly.energy()`, `/axion energy`, action `refuel`, buggy d'exemple à contact et réservoir ; 11c1 le 2026-11-20 : 12.4 R-1072, profil de pneu `wear`, `SET_WEAR`, rapport de roue à 40 octets, bloc d'état v3, ABI 32 ; 11c2 le 2026-11-24 : 22.2 `axion:wheels` ; 11c3 le 2026-11-24 : descripteur 14, protocole 15, A.3 `prediction_tolerance_wear`, A.4 `wheel.<n>.wear` ; 11c4 le 2026-11-24 : `VehicleControl.setWear`, `/axion wear`, action `set_wear`, overlay des roues, guide « Pneus et usure » ; 11d1 le 2026-11-24 : 12.4 R-1073, DM-07 `wet`, `wet_grip` du pneu, `SET_WET`, bloc d'état v4, ABI 33 ; 11d2 le 2026-11-24 : A.3 `physics.wet_rise_seconds`, `physics.wet_dry_seconds`, lecture de la pluie par véhicule ; 11d3 le 2026-11-24 : descripteur 15, protocole 16, A.3 `prediction_tolerance_wet`, A.4 `vehicle.wet` ; 11d4 le 2026-11-24 : neige au contenu, GameTest de freinage, films, guide « Pluie, neige et adhérence », clôture d'ADR-176) | état natif du moteur et démarreur (`IGNITION`), énergie déclarée et simulée, usure des pneus par roue, mouillé par véhicule et facteur par matériau et par pneu, causes `axion` du moteur ouvertes (CAP-12, CAP-20) |
| A28 | 2026-11-18 | ADR-177, accepté par Killian (en cours, tranche par tranche ; 12c le 2026-11-24 : `axion.mixins.json` non obligatoire ; 12a1 le 2026-11-24 : 5.44 R-713, schéma 7 `seats[].occupant`, rendu à l'échelle et œil, pose debout, guide « Mettre un siège à l'échelle » ; 12a2 le 2026-11-25 : 31.4 l'overlay `seats`, le film des occupants, l'œil mesuré dans le jeu ; 12b le 2026-11-25 : 5.61 R-831, le mannequin du joueur, `axion-cli mannequin`, `./gradlew genMannequin`) | `seats[].occupant` (pose, échelle, œil), mannequin du joueur généré et vérifié, `axion.mixins.json` non obligatoire (R-1921) ; 26.2 : la cible `Entity.collide`, acceptée pour CAP-14 (ADR-177 D4), son injection exacte décidée par l'ADR de CAP-14 (CAP-13, CAP-56, CAP-14) |
| A29 | 2026-11-25 | ADR-178, accepté par Killian, Q1 à Q7 comme recommandé (en cours, tranche par tranche ; 13a le 2026-11-25 : le balayage d'une boîte contre les colliders d'une definition posée, `axion_collide_box_definition`, ABI 34 ; 13b le 2026-11-25 : 5.44 R-714, la cible Mixin `Entity.collide`, `physics.player_carry`, §10.8 ; 13c le 2026-11-25 : 5.44 R-715, le support et le transport du joueur au client ; 13d le 2026-11-25 : 5.44 R-716, transport au serveur, access transformer, A.3 `net.carry_tolerance`, `physics.carry_max_entities` ; 13e le 2026-11-25 : 5.44 R-717, poussée, masse finie du proxy d'un joueur (ABI 35), A.3 `physics.player_proxy_mass`, `physics.push_speed_max`, `/axion carry` ; 13f le 2026-11-25 : 5.44 R-718, `carry` au schéma 7, `Assembly.carried`, `CarryListener`, overlay `supports`, guide, deux défauts corrigés ; 13g le 2026-11-25 : essai réseau à deux processus, proxy des entités portées, pente sans glissement, retard mesuré sur les acquittements ; CAP-14 ouverte : deux joueurs et mesure de coût) | un joueur debout sur une assembly : collision par `Entity.collide`, support, transport au client puis au serveur, poussée, masse finie du proxy ; 10.8 et R-1680 s'amendent aux tranches 13c et 13d (CAP-14) |
| A30 | 2026-11-25 | ADR-179, accepté par Killian, Q1 comme recommandé (tenu le 2026-11-25) | 22.2 : `axion:atts` garde `other_rev`, la révision à laquelle le socket de l'autre est nommé ; R-692 : le nom suit les migrations de l'autre ; schéma NBT inchangé (6) |
| A31 | 2026-11-25 | ADR-180, accepté par Killian, Q1 à Q3 comme recommandé (en cours, tranche par tranche ; 14a le 2026-11-25 : la frontière native, ABI 36 ; 14b le même jour : R-643, la palette envoyée par le serveur et le client ; 14c : R-1040, schéma 2 des correspondances, `cover` ; 14d : la mesure, puis les contacts des corps sur champ de hauteurs, R-643 ; les correspondances en Java le 2026-11-26, 23.3) | 5.30 et C-38 : palette d'au plus 16 matériaux par tuile dans `SET_WORLD_COLLISION` et `SET_WORLD_HEIGHTFIELD` ; la roue lit le matériau qu'elle touche ; R-643 amendé à la tranche 14b |
| A32 | 2026-11-26 | ADR-181, accepté par Killian, Q1 à Q3 comme recommandé | R-1074 : le matériau touché dans le rapport de roue (ABI 37, `SIM_OUT` au schéma 8), `WheelView.surface()`, `/axion wear` ; aucun changement de protocole ni de sauvegarde |
| A33 | 2026-11-26 | ADR-182, accepté par Killian, Q1 à Q6 comme recommandé (tranche par tranche) | ANNEXE A.7 : CAP-76, affectée à M5 ; chaque tranche (14a à 14d) précise 12.5, 23.2, 23.4, 21.5, 22.2 et A.4 ; 14a1 le 2026-11-26 : 12.5 R-1092, ABI 38, `SIM_OUT` 9, descripteur 16 et AXION-17 au 21.5 ; 14a2 le 2026-11-26 : 12.5 R-1093, schéma de definition 8 (R-1783), 22.2 `axion:energy` par nom, A.4 `energy.<réserve>.amount|ratio`, A.1 `E-7012` ; 14b le 2026-11-26 : 12.5 R-1094, 12.8 `native_flags`, ABI 39, `SIM_OUT` 10, descripteur 17 et AXION-18 au 21.5 (les descripteurs 15 et 16, omis alors, y entrent avec lui), A.4 `motor.<n>.rpm|power` ; 14c le 2026-11-26 : 12.5 R-1095, `motor.<nom>.torque` à R-1084, ABI 40, AXION-19 ; F le 2026-11-27 : R-1084 `motor.<nom>.regen`, ABI 42, `SET_PARAMETERS` de 104 octets |
| A34 | 2026-11-26 | ADR-183, accepté par Killian, Q1 à Q4 comme recommandé (tranche par tranche) | forces et couples d'un tick, `MOVE_ASSEMBLY`, assembly figée et `setKinematicTransform`, `/axion tp|freeze|rename` (CAP-34, CAP-11) ; chaque tranche précise 22.2, 23.2, C-71 et l'ABI ; tranche 1 le 2026-11-27 : D5 et D1, ABI 41, `APPLY_FORCE` tenue et `APPLY_TORQUE`, C-71 `/axion rename` ; tranche 2 le 2026-11-27 : D2, `MOVE_ASSEMBLY`, ABI 43, `Assembly.teleport`, C-71 `/axion tp` ; tranche 3 le 2026-11-27 : D3 et D4, `SET_FROZEN`, `SET_KINEMATIC`, ABI 44, `axion:frozen`, `setFrozen`, `setKinematicTransform`, C-71 `/axion freeze`, 21.4 ; corrections le 2026-11-27 : `Entity#teleportTo` (donc `/tp`) suit D2 dans son monde ; 22.2, les corps sauvegardés suivent le `Pos` de l'entité |
| A35 | 2026-11-26 | ADR-184, accepté par Killian, Q1 et Q2 comme recommandé ; mis en œuvre le jour même | 21.5 : le serveur réplique les entités qu'une assembly porte, le corps et leur place dans son repère ; le client les dessine sur le corps qu'il dessine (CAP-14) ; descripteur 18, protocole 20, R-1665, R-1662 précisée |
| A36 | 2026-11-26 | ADR-185, accepté par Killian ; mis en œuvre le jour même | 21.4 : `C2S_Carried`, protocole 21 ; 21.5 : R-1665 précisée, R-1666 ; 21.9 : R-1690, les places portées comptées à part (CAP-14) |
| A37 | 2026-12-02 | ADR-186, accepté par Killian (Q1 comme recommandé) ; mis en œuvre le jour même | 21.9 : R-1690, chaque genre de message du client (entrées, places portées, reste) a son compte sous le même plafond ; ni le protocole, ni la configuration, ni la sauvegarde ne changent |
| A38 | 2026-12-02 | ADR-183 (question K), accepté par Killian, option 1 comme recommandé ; mis en œuvre le jour même | 22.2 : `axion:freeze_causes` ; 23.2 : `freeze`, `unfreeze`, `freezeCauses` ; C-71 : `/axion freeze <cible> causes`, `on|off` pose et retire `axion:admin` (CAP-34) ; l'assembly est figée tant qu'une cause tient |
| A40 | 2026-12-02 | ADR-188, accepté par Killian (Q1 à Q4 comme recommandé) ; mis en œuvre tranche par tranche ; tranche 1 le 2026-12-02 : couplage natif, `CouplingDesc` de 16 octets, `DEFN` 7, ABI 45 ; tranche 2 le 2026-12-02 : schéma de definition 9, `couplings`, R-633 ; tranche 3 le 2026-12-02 : rapport réglable par instance (`coupling.<nom>.ratio`, valeur absolue), `SET_PARAMETERS` de 168 octets, ABI 46 ; tranche 4 le 2026-12-02 : échelle d'une definition (`scale`, option d'asset `definition_scale`, R-634), `COMPILER_VERSION` 16 | joints engrenage et crémaillère par couplage de deux joints (`CouplingDesc`, ABI 45, `DEFN` 7), schéma de definition 9 (`couplings`, `scale`), `coupling.<nom>.ratio` réglable par instance, échelle d'une definition sur la géométrie seule (CAP-34) ; chaque tranche précise 5.26, 22.2, 23.2 et l'ABI |
| A41 | 2026-12-02 | ADR-189, accepté par Killian (Q1 à Q4 comme recommandé) ; mis en œuvre tranche par tranche ; tranche 1 le 2026-12-02 : variantes de definition, plafond ; tranche 2 le 2026-12-02 : facteur d'instance, `axion:scale`, API, reliure à l'échelle, réseau et client (R-635) ; tranche 3 le 2026-12-02 : `/axion scale`, `defs info`, `AssemblyListener.scaled` | échelle d'une instance : facteur d'instance de 0,1 à 10 (arrondi au millième), variante de definition `<id>#scale=<f>` à la demande plafonnée par `content.max_scale_variants` (64), reliure d'ADR-175 pour recréer le corps, clé de sauvegarde optionnelle `axion:scale`, champ d'entité synchronisé, `/axion scale` (niveau 2) et `Assembly.setScale` (CAP-34) ; chaque tranche précise 5.26, 22.2, 23.2 et A.3 |
| A39 | 2026-12-02 | ADR-187, accepté par Killian (Q1 à Q4 comme recommandé) ; mis en œuvre le jour même | 23.2 : `AssemblyListener`, `ContactListener`, `DriverInputListener` ; `ContentRegistrar.registerAssemblyListener`, `registerContactListener`, `registerDriverInputListener` ; R-1760 et R-1761 valent pour eux (CAP-11) |
| A42 | 2026-12-03 | ADR-190, accepté par Killian (Q1 à Q4 comme recommandé) ; mis en œuvre tranche par tranche | sources et canaux d'addon, données d'un mod envoyées aux clients (`S2C_CustomData`, protocole), sections d'extension par pièce (schéma de definition 10), nodes par l'API (tranche 1, le 2026-12-03 : `Assembly.nodes()`, 23.2) ; tranche 2 le 2026-12-03 : schéma 10, `registerDefinitionSection`, `ContentQuery.sections`, R-1783 et R-1784, 23.3 ; tranche 3 le 2026-12-03 : `AddonSource`, `registerSource`, R-1451, R-1640, R-1757, R-1783, 23.3, A.1 `E-1012`, A.3 `content.listener_strikes`, A.4 ; tranche 4 le 2026-12-03 : `ChannelSink`, `ChannelOutput`, `registerChannel`, R-1452, R-1640, R-1757, R-1783, 23.3, A.1 `E-1012`, A.3 `content.listener_strikes` ; tranche 5 le 2026-12-03 : `SyncedDataListener`, `registerSyncedData`, `S2C_CustomData` et protocole 22 au 21.4, R-1667, 23.2, 23.3, A.3 `net.max_synced_custom_bytes` ; tranche 6 le 2026-12-04 : grille D7 en précision d'ADR-190 et film ; les axes de siège analogiques de plus partent avec M5b (CAP-11, CAP-17) ; chaque tranche précise 21.4, 23.2, 23.4 et A.3 |
| A43 | 2026-12-03 | ADR-191, accepté par Killian (Q1 à Q4 comme recommandé) ; mis en œuvre tranche par tranche | 23.2 : l'`EventBus` retiré, les événements arrivent comme écouteurs typés ; A.7 : CAP-11 le dit ; chaque tranche précise 23.2 et 23.3 pour `state`, `diagnostics`, `physics`, `quality`, les sockets d'une assembly, et `ContentQuery` qui réunit `assets`, `definitions` et `registries` | services de l'API que M0 à M5 devaient encore, avant la DoD de M5 (CAP-11) ; tranche 1 le 2026-12-03 : `state`, `stateCauses` et `diagnostics`, R-1763 et R-1764, 23.2 ; tranche 2 le 2026-12-04 : `ContentQuery.describe`, `materials`, `tires`, `collisionGroups`, R-1765 et R-1766, 23.2 ; tranche 3 le 2026-12-04 : `physics()`, `PhysicsService`, `RayHit`, `Assembly.socketNames` et `socket`, R-1767 et R-1768, 9.3, 23.2 ; R-714 et le rang du collider dans la réponse du balayage, ABI 49 ; D7 le 2026-12-04, après le gouverneur (C-77) : `quality()` et `QualityListener`, R-1769, 23.2 ; grille D7 en précision d'ADR-191 le 2026-12-04, points ouverts nommés |
| A44 | 2026-12-03 | ADR-192, accepté par Killian (Q1 à Q3 comme recommandé) ; mis en œuvre tranche par tranche (tranche 5 le 2026-12-04 : 5.1 R-403, le tick à vide ; R-845 et R-847, le budget de triangles ; R-280 et R-1730, les créations étalées, quatre par tick au moins ; le 2026-12-05 : T-007, la table 25.2 dit surcharge et repli et gagne le journal latéral) | arborescence : la crate `ax-quality` retirée, la logique de C-77 est en Java (`dev.axion.quality`) et le natif reçoit le profil par `axion_set_quality` ; chaque tranche précise 5.60, 5.64, 19.12, 24.2, 25.6 et 23.2, l'annotation des nodes de détail au schéma des definitions et `render.max_skinned_instances` porté à 128 ; R-300 : un budget nul veut dire sans limite (D9, le 2026-12-04), et `budgets.asset_ns_per_tick` nul laisse aussi les definitions sans limite ; `budgets.sim_ns_per_tick` nul veut dire sans limite, la simulation ne se dégrade plus (décision de Killian) | gouverneur de qualité et overlay, derniers chantiers de M5 ; aucune option `quality.*` n'était lue ; section `render` le 2026-12-04 : R-1785, `max_distance` et `lod_bias` par definition, `shadow` et `decals` avertis, `RENDER_IN` 4 et ABI 48 ; `/axion diag dump` le 2026-12-04 : R-442 précisée |
| A45 | 2026-12-04 | ADR-193, accepté par Killian (questions M à O, Q et R) ; mis en œuvre tranche par tranche | 5.58 : `/axion registry`, R-1773 ; 23.2 : `RayExclusion`, R-1774, `RayHit.approximate`, R-1775 ; table 25.2 et annexe : `budgets.query_ns_per_tick` | trois points ouverts de la grille D7 d'ADR-191 qui tiennent à M5 |
| A46 | 2026-12-05 | ADR-192 D10, décision de Killian (priorité au joueur) ; mis en œuvre le jour même | 5.64 : R-848 ; 23.2 : `AxionApi.forceQuality`, `QualityHold`, `QualityForceResult` | un mod ne pouvait forcer aucun niveau (grille D7 d'ADR-192, axe API) |
| A47 | 2026-12-05 | ADR-192 D11, décision de Killian ; mis en œuvre le jour même | 5.60 : R-1776 ; A.3 : `overlay.key` retirée, la touche passe aux Contrôles du jeu | l'overlay et `/axion render quality` ne parlaient que français, et la touche de l'overlay était une option (grille D7 d'ADR-192, axe présentation) |
| A48 | 2026-12-05 | ADR-194, accepté par Killian ; mis en œuvre le jour même | 23.4 : R-1786 ; 5.58 : `/axion view` ; 22.2 : `axion:render_distance`, `axion:lod_bias` ; 23.2 : `renderDistance`, `lodBias` et leurs écritures ; protocole 23 | la section `render` ne se réglait que par definition (grille D7 d'ADR-192, axe instance) |
| A49 | 2026-12-05 | ADR-195, accepté par Killian ; mis en œuvre le jour même | 21.8 : R-1685 | la première prise du volant d'un lancement payait l'échauffement de la JVM au fil du jeu (CAP-53) |
| A50 | 2026-12-08 | ADR-196, décision de Killian | 37.2 : la Release 1.0.0 passe en M13, l'espace en M14, après la 1.0 ; ANNEXE A.7 : CAP-65 à CAP-71 en M14, CAP-36 complète en M13 ; 36.2 : l'espace entre aux extensions V1.x | Killian sortira la 1.0 avant l'espace ; le monde spatial sera un mod à part, bâti plus tard sur l'API d'AXION |
| A51 | 2026-12-08 | ADR-197, proposé et mis en œuvre par Claude, ratifié par Killian le jour même | 5.30 : R-644 | un corps créé pendant une longue file de tuiles naissait sur une tuile absente ou périmée et traversait son sol (cent assemblies posées d'un coup, essai du 2026-12-08) |
| A52 | 2026-12-08 | ADR-160 D8, audit 7 (visions V4 et V5, du 2026-12-05), inscrit sur décision de Killian du 2026-12-08 (« comme recommandé ») | ANNEXE A.7 : CAP-77 (joints commandés) et CAP-78 (surface mobile), affectées à M5b ; précisions de CAP-11 (API des sièges, en M5 ; corps nommé, en M5b), CAP-17, CAP-19 et CAP-34 ; 37.2 : M5b les reçoit | l'audit 7 a lu le code sans rien lancer ; ses preuves sont à refaire à la mise en œuvre |
| A53 | 2026-12-08 | ADR-171, précision du 2026-12-08, sur décision de Killian du même jour (« comme recommandé », Q-2026-12-08-B) | 22.2 : `axion:atts` garde `target`, la consigne d'un treuil donnée par `setWinchLength` ; R-692 : un treuil suspendu ou rechargé repart vers elle ; schéma NBT inchangé (6) ; DM-17 inchangé | — |
| A54 | 2026-12-08 | ADR-198, sur décision de Killian du 2026-12-08 (« comme recommandé », Q-2026-12-08-D) | R-1088 : un moteur qui tournait tourne encore au corps recréé ; 22.2 : bit 1 de `axion:flags` ; ABI 50 : drapeau `ENGINE_RUNNING` de `CreateAssembly` ; schéma NBT inchangé (6) | ni la boîte ni la direction ne se gardent : elles se retrouvent en quelques pas (ADR-198 D4) |
| A55 | 2026-12-08 | ADR-199, l'API des sièges entrée en M5 par décision de Killian du 2026-12-08 (audit 7, A52), forme recommandée | 23.2 : `Assembly.occupant`, `seat` et `eject`, `SeatResult` ; A.7 : CAP-11, l'API des sièges tenue | la force, le couple et la pose sur un corps nommé restent en M5b |
| A56 | 2026-12-09 | décision de Killian du 2026-11-26 (ADR-182, question E), relue à l'inventaire de clôture de M5 | A.7 : CAP-12 tenue pour M5, la réserve sur un objet sans roue renvoyée hors de M5 | un petit ADR quand un contenu en aura besoin |
| A57 | 2026-12-09 | décision de Killian du 2026-12-09 (clôture de M5, CAP-20) ; ADR-176, précision | 12.4 R-1073 : `VehicleView.wet()`, la vue prédite rend le mouillé et l'usure de chaque pneu ; A.7 : CAP-20 | l'enquête sur le coût du pas natif sur un monde plat |
| A58 | 2026-12-09 | ADR-180, précision : l'enquête sur le pas natif sur monde plat (clôture de M5, CAP-20) | A.7 : CAP-20 tenue pour M5, la cause du surcoût établie | la réduction, piste de M12 |
| A59 | 2026-12-09 | ADR-175, précision : l'ancien modèle reste affiché pendant la reliure (décision de Killian du 2026-12-09) | A.7 : CAP-33, le dessin pendant la reliure | — |
| A60 | 2026-12-09 | ADR-175, précision : un GameTest dédié à l'ordre du registre rechargé et des états reliés | A.7 : CAP-33, ce qui reste ouvert | — |
| A61 | 2026-12-09 | ADR-190, précision : les commandes de diagnostic des extensions de mods, des nodes et des données | 5.58 : bloc des commandes, R-1773 ; A.7 : CAP-11 | — |
| A62 | 2026-12-10 | ADR-190, précision : un node caché par causes (décision de Killian du 2026-12-10, « par causes ») | 5.58 : `/axion nodes <selector> show` ; 23.2 : `Nodes.hide` et `show` par cause, `hiddenBy` ; R-1782 ; A.7 : CAP-39 | — |
| A63 | 2026-12-10 | ADR-193, précision : la commande du rayon et le budget par mod ; ADR-190, précision : le dernier geste sur un node | 5.58 : `/axion raycast`, R-1773 ; R-1775 | — |
| A64 | 2026-12-11 | ADR-158 et ADR-183, précisions : les clés écrites chez un joueur assis entrent dans R-1711 ; le retrait d'une cause de gel nommée | R-1711 ; 5.58 : `/axion freeze <selector> off <cause>` ; schéma publié `persistence-6.md` : `axion:atts`, `axion:frozen`, `axion:freeze_causes`, les clés du joueur ; A.7 : CAP-11 | réversible avant la 1.0 |
| A65 | 2026-12-10 | ADR-201, proposé et mis en œuvre comme recommandé (questions à Killian) : l'état des couplages et la cause d'une échelle | R-633 : liste des types fermée, écart de chaque couplage dans le bloc d'état (version 7), section `CouplingState` de `SIM_OUT` (schéma 11), ABI 51 ; R-635 : cause d'une échelle ; 22.2 : `axion:scale_cause` ; 23.2 : `setScale(double, String)`, `scaleCause()` ; 5.58 : `/axion couplings` ; A.7 : CAP-34 | réversible avant la 1.0 |
| A66 | 2026-12-10 | ADR-183, ADR-188, ADR-189 : grilles D7 refaites sur le code (restes de CAP-34) | 5.58 : `/axion freeze list` ; A.7 : CAP-34, ce qui reste ouvert | — |
| A67 | 2026-12-10 | ADR-201, axe Créateur d'ADR-188 : un exemple de couplage livré avec le moteur | 23.5 : R-1790, six definitions de démonstration, `axion:example/gearbox`, T-635 | — |
| A68 | 2026-12-10 | ADR-175, précision : la médiane d'une reliure à chaud en jeu et l'essai à deux clients ; la grille D7 close | A.7 : CAP-33 et CAP-38 tenues | — |
| A69 | 2026-12-11 | ADR-178, précision : ce qu'une assembly porte dans le monde prédit, la poussée entre deux portés, le coût client ; la grille D7 close | R-717 : le proxy d'une entité portée au serveur comme dans le monde prédit ; A.7 : CAP-14 tenue | — |
| A71 | 2026-12-11 | ADR-189, précision : la prédiction d'un conducteur suit la variante d'une échelle ; essai à deux processus d'un véhicule à couplage (ADR-188) | A.7 : CAP-34, ce qui reste ouvert (couplage sous charge) | — |
| A72 | 2026-12-11 | ADR-190, précision : l'audit « ce qu'une definition déclare se fait par l'API, et inversement » ; le poids d'une couche et la bascule d'un clip par l'API | 23.2 : `AnimationControl.setWeight` et `toggle` ; A.7 : CAP-11 | — |
| A73 | 2026-12-11 | ADR-191, précision : le choix du rayon et les sockets passés à la mutation ; CAP-11 tenue pour M5 | A.7 : CAP-11 | — |
| A74 | 2026-12-11 | ADR-202 : le contact fantôme à la jointure de deux tuiles du sol, dont l'existence suivait l'ordre de pose | 5.30 : R-645, T-376 | la résolution des contacts réels d'un corps sur plusieurs tuiles suit l'ordre de leurs paires (question à Killian) |
| A75 | 2026-12-11 | ADR-202 : un événement de contact ne lit que les points que le solveur a vus au sous-pas | 5.23 : R-615 | — |
| A76 | 2026-12-11 | ADR-168, précision : ce que T-415 mesure ; critère recommandé par le lot regpred, appliqué par la consigne « trancher avec l'option recommandée », réversible | 21.11 : T-415 — la réponse au déplacement horizontal seul, 0,25 mm au moins, au plus un tick après l'appui | l'ancien critère de l'essai (1 mm, toutes directions) ne mesurait pas la réponse : un véhicule endormi passait par le rebond de son réveil, un véhicule éveillé rougissait pour la même avance |
| A78 | 2026-12-11 | ADR-203, proposé et mis en œuvre comme recommandé (questions à Killian) : un couplage se résout dans le solveur de `rapier`, en bloc avec ses deux joints (correctif P5 du paquet vendorisé, ADR-152) | R-633 : le couplage n'a plus de sous-pas de retard, une charge sur la pièce menée passe à la menante ; ni ABI, ni DM, ni schéma | réversible : P5 et son appel se retirent ensemble |
| A79 | 2026-12-11 | ADR-188, précision du 2026-12-11 corrigée par ADR-203 ; grille D7 mise à jour | A.7 : CAP-34 tenue pour M5, la précision de l'audit 7 restant en M5b | — |
| A80 | 2026-12-11 | CAP-53 : la passe de performance du serveur répétée avec des joueurs connectés, trois courses par série, deux sans gouverneur (`docs/mesures/CAP-53-serveur-joueurs-2026-12-11.md`) ; outil `tools/campagne/mesure.py` étendu (`--clients`, `--vehicule`, `--corps`, `--budget-sim`, `--agreger`, `--autres-max`), tests `tools/campagne/test_mesure.py` ajoutés à la CI | A.7 : CAP-53 tenue pour M5 | le dépassement relevé n'est pas corrigé : question à Killian |
| A81 | 2026-12-11 | correction de R-1711, relevée en A64 et vérifiée au code (`AxionRegistryData`, `AssemblyTags.ATTACHMENTS`) | 22.2 : R-1711 — `axion_registry` ne tient que le jeton du journal latéral (ADR-153, précision) ; les attaches sont dans le NBT des entités (`axion:atts`). Aucun format ni comportement changé | la phrase annonçait un registre des attaches qu'ADR-171 n'a pas écrit |
| A82 | 2026-12-11 | clôture documentaire de M5 : constat sur le dépôt, sans règle changée | A.7 : CAP-76 tenue pour M5 ; CAP-36 non tenue pour M5, ce qui manque nommé | R-2394 demande un état pour chaque capacité de M5 |
| A83 | 2026-12-11 | T-329 (100 véhicules) écrit et prouvé par mutation ; ce qu'il a trouvé, corrigé : un véhicule endormi par la dégradation était réveillé par la commande de son conducteur (ADR-192, précision ; option corrigée par défaut, réversible) | 25.6 : R-1894 ; T-329 renvoie à R-1870..R-1894 ; ADR-192 : précision, questions sur le rayon nominal et sur l'oscillation de `SAFE` | un mod qui conduit un véhicule hors du rayon réduit ou au-delà du plafond réduit ne le simule plus tant que la dégradation dure ; réversible : retirer la garde de `step_vehicles` |
| A84 | 2026-12-11 | précision de CAP-36 : option recommandée posée à Killian le 2026-12-11, appliquée faute de réponse | A.7 : CAP-36 tenue pour M5 — guide « déclarer un véhicule à roues », `ASSETS.md` (R-850), `API.md` et `INSTALLATION.md` écrits, en français et en anglais ; `TROUBLESHOOTING.md`, `ARCHITECTURE.md`, `BUILDING.md`, `BENCHMARKS.md`, `CONTRIBUTING.md` et `SECURITY.md` renvoyés à M13. Aucune règle ni aucun comportement changés | un créateur lit ces quatre guides à M5 ; réversible : écrire les six autres plus tôt |
| A85 | 2026-12-11 | constat sur les buggys d'exemple, relevé par lecture le 2026-12-11 ; le clic droit confirmé en jeu (quatre GameTests rouges puis verts), le sens des roues par le calcul de la rotation que chaque piste donne (`VehiculesDuDepotTest`, rouge puis vert) et à l'image (`runFilmBuggys` : un repère peint sur chaque roue tourne dans le sens inverse des aiguilles avant le correctif, dans le sens des aiguilles après, le véhicule allant vers la droite de l'image) : le sens de `spin_angle` n'était écrit nulle part, et l'exemple de 18.3 le laissait à l'envers | 18.3 : l'exemple de la roue porte `"scale": -1.0` ; ANNEXE A.4 : l'angle croît à la marche avant, la piste de rotation autour de `x` porte `-1.0` ; les buggys d'exemple (`axion:example/buggy` et les trois de l'addon témoin) portent ce `scale` et une interaction `sit` sur `chassis` : aucun de leurs sièges n'a de collider, un clic droit ne les montait pas |
| A86 | 2026-12-12 | réponses de Killian aux questions de clôture de M5 (posées à choix le 2026-12-12) | ADR-201, 202 et 203 **acceptés** ; A.7 : CAP-52 tenue pour M5, la surface nouvelle reste `@Experimental` (le choix `@Stable` en M13) ; T-415 : critère d'A76 ratifié ; `SAFE` et son cycle de 45 s jugés propres pour M5 (ADR-192), R-612 et R-613 restent non appliquées à un véhicule commandé par un mod jusqu'à un lot postérieur au prononcé ; les bancs B-04, B-13 et B-16 « exécutés et archivés » suffisent à la DoD de M5, leur publication reste sur le matériel de référence (R-2252) ; buggys d'exemple : un repère sur les roues, le capot reste non cliquable | aucun contrat changé ; réversible avant la 1.0 |
| A87 | 2026-12-12 | ADR-160 D8, audit 8 (ouverture de M5b, avant tout code : vision V6 nouvelle, V1 à V5 rejouées) | ANNEXE A.7 : CAP-79 à CAP-83, précisions de CAP-17, CAP-18, CAP-19, CAP-35 et CAP-61 ; 37.2 : M5b les reçoit et nomme les précisions M5b de CAP-11 et CAP-34 | audit par lecture du code, rien d'exécuté ; le jalon des cinq capacités nouvelles est proposé, à confirmer par Killian |
| A88 | 2026-12-12 | réponses de Killian à l'ouverture de M5b (posées à choix) | CAP-79 à CAP-83 confirmées en M5b ; CAP-35 : le chargement de la trajectoire d'un véhicule piloté avancé en M5b ; M5b reste un seul jalon ; ordre des chantiers : socle sans roues, origine flottante, entrées, assiette, chargement de trajectoire, eau, air, deux-roues, joints commandés et surface mobile, chenilles et charge portée, rails, marcheurs | aucun contrat changé |
| A89 | 2026-12-12 | ADR-204, accepté par Killian (questions posées à choix, Q1 à Q4 comme recommandé) ; mis en œuvre tranche par tranche | le véhicule sans roues (CAP-17 socle, CAP-79, CAP-11 corps nommé) : propulseurs directs et menés par le moteur dans ce chantier ; les definitions des schémas 1 à 11 chargent avec un avertissement nommant chaque bloc ignoré ; le serveur n'envoie que les valeurs que la definition affiche ; un corps nommé n'est posé cinématiquement que sur une assembly figée. 12.9 : T-335 à T-339 |
| A90 | 2026-12-13 | ADR-204, tranche 2 (précision du 2026-12-13) | 12.1 : R-1052 (0 à 32 roues), R-1096 (le véhicule sans roue simulé), R-1097 (les propulseurs) ; R-1783 : `propulsion` au schéma 12 ; 22.2 : `axion:thrusters`, NBT 7 ; A.4 : `thruster.<n>.thrust | ratio` ; 23.5 : R-1790, sept definitions de démonstration, `axion:example/jet_sled`, T-636 ; 12.9 : T-327 à 0 roue ; frontières : `DEFN` 8, ABI 52, `SIM_OUT` 12, bloc d'état 8, protocole AXION-24 | un moteur électrique ne mène pas encore de propulseur (refusé sans roue) ; le niveau d'un propulseur mené par l'arbre ne se sauve pas (il suit le moteur) |
| A91 | 2026-12-13 | demande de Killian (« 3 avec repli, inscris le jalon M9b au cahier des charges »), ADR-205 | PARTIE 37 : jalon **M9b — Effets spéciaux** entre M9 et M10 ; 36.1 : bloc EFFETS ; ANNEXE A.7 : CAP-84 à CAP-87 ; CAP-08 (M8) et CAP-23 (M7) passent en M9b | aucun contrat, format ni code changé |
| A92 | 2026-12-13 | demande de Killian (« oui inscris-le en M9 », variantes d'Embeddium comprises) | ANNEXE A.7 : CAP-88, la page des réglages graphiques en jeu, au jalon M9 | aucun contrat, format ni code changé |
| A93 | 2026-12-13 | demande de Killian (« oui inscris-les en M5b »), sur ses exemples d'aérodynamique | ANNEXE A.7 : CAP-89 à CAP-93 en M5b, au chantier de l'air ; CAP-94 (dégâts d'ingestion) en M7 | aucun contrat, format ni code changé |
| A94 | 2026-12-13 | demande de Killian (« oui inscris-les en M5b »), pour que des mods de la communauté (météo et autres) ne soient pas limités | ANNEXE A.7 : CAP-95 (environnement fourni par un mod) et CAP-96 (portance réglable) en M5b, au chantier de l'air | aucun contrat, format ni code changé |
| A95 | 2026-12-13 | demande de Killian (« oui inscris-les en M5b »), sur le scénario d'un véhicule militaire lance-missiles | ANNEXE A.7 : CAP-97 (un véhicule autonome charge sa trajectoire) et CAP-98 (lancer depuis un porteur) en M5b | aucun contrat, format ni code changé |
| A96 | 2026-12-13 | demande de Killian (« oui inscris les sept, et pour les blocs A »), sur ses histoires de créateurs | ANNEXE A.7 : CAP-99, CAP-103 à CAP-105 en M9 ; CAP-100 à CAP-102 en M5b ; CAP-106 (objets posables, voie A) en M10 | aucun contrat, format ni code changé |
| A97 | 2026-12-13 | demande de Killian (« oui inscris-les »), sur la lumière et le son | ANNEXE A.7 : CAP-107 (vitesse maximale réglable) en M5b ; CAP-108 (cabine et lumière traversante) en M9 ; CAP-109 et CAP-110 (son) en M8 | aucun contrat, format ni code changé |
| A98 | 2026-12-13 | demande de Killian (« oui ajoute l'item et l'onglet créatif en M5b et corrige l'ordre »), sur le point par jalon | CAP-111 en M5b, reprise de la promesse « dès M5 » de CAP-27 ; réparation de CAP-11 et CAP-16 en M7 avec C-46 ; C-45 en M6 dans la table des composants comme dans la fiche M6 ; CAP-34 sans renvoi à CAP-67 ; CAP-66 renvoie à l'ADR de M14 ; l'intérieur de CAP-109 précède CAP-108 ; fiches M5b et M8 alignées sur l'ANNEXE A.7 | aucun contrat, format ni code changé |
| A99 | 2026-12-13 | précision demandée par Killian : Mach 2, Mach 10, les missiles et l'espace vont bien plus vite que Mach 1 | CAP-107 nomme sa portée : Mach 10 et au-delà, et les vitesses spatiales de M14 | aucun contrat, format ni code changé |
| A100 | 2026-12-13 | décision de Killian : raisonnable sur terre, quasi illimité dans l'espace | CAP-107 : plafond par dimension réglé par le serveur, vers Mach 2 par défaut avec terrain, quasi aucun dans l'espace | aucun contrat, format ni code changé |
| A101 | 2026-12-13 | demande de Killian (« oui inscris le vol sans terrain en M5b ») | CAP-112 en M5b, avec le chargement de trajectoire ; R-640 à amender au chantier | aucun contrat, format ni code changé |
| A102 | 2026-12-13 | remarque de Killian : une vitesse réelle ne doit pas valoir autant de blocs sur une carte de taille limitée (« oui inscris l'échelle des distances ») | CAP-113 en M5b, avec l'origine flottante ; R-102 (1 bloc = 1 mètre) à amender au chantier | aucun contrat, format ni code changé |
| A103 | 2026-12-13 | ADR-204, tranche 3 (précision du 2026-12-13) | 12.1 : R-1098 (les sources d'attitude et de joint) ; A.4 : `body.vertical_speed | altitude | immersion`, `body.<corps>.<champ>`, `joint.<n>.torque | broken`, leurs conventions de signe ; R-1783 : ces sources au schéma 12 ; frontières : `JointState` de 32 octets, `TOUCHING_GROUND` posé, section `BodyEnvironment`, `SIM_OUT` 13, ABI 53, protocole AXION-25 (descripteur d'états 19, section des lectures) ; `/axion sources` (ADR-204 D10) | `altitude` est celle de l'origine du corps, non de son centre de masse, que Java et les passagers ne connaissent pas ; chez un passager, une source de corps ou de joint que la definition n'affiche pas reste sans état |
| A104 | 2026-12-13 | ADR-206 (proposé) | 5.41 : R-706 à R-709 et T-405 à T-408 (l'objet des véhicules et leur onglet créatif) ; 23.4 : schéma de definition 13, section `item`, R-1783 ; A.7 : CAP-111 |
| A105 | 2026-12-13 | constat fait en écrivant ADR-206 (D5) : deux des trois voies de création ignoraient le plafond par dimension ; précision d'ADR-206 | 28.3 : R-2132 ; 5.58 : R-811 ; 5.41 : T-409 |
| A106 | 2026-12-13 | ADR-204, tranche 4 (précision du 2026-12-13) | 12.1 : R-1099 (pousser, tourner et mener un corps nommé, par l'API et par un contrôleur) ; 31.4 : overlay `forces` ; frontières : le rang du corps dans `ApplyForce` (40 octets) et `SetKinematic` (56 octets), opcode `SET_BODY_FORCES`, ABI 54 ; API : `Assembly.bodies()` et les formes nommées, `ControllerOutput.force`, `torque` et `Frame` (`@Experimental`, méthodes `default`) | le rang 0, premier de `bodies`, désigne aussi le corps racine ; le point d'une force `WORLD` est un point du monde au début du tick, qui suit ensuite le corps ; l'overlay montre les forces calculées par ce client, ou en partie solo celles du serveur : un spectateur d'un serveur dédié ne les reçoit pas |
| A107 | 2026-12-13 | défaut constaté à la tranche 4 d'ADR-204, précision d'ADR-178 du 2026-12-13 | 5.44 : R-717, le proxy d'une entité portée a la forme de sa boîte, et sa place est posée sur le corps qui la porte | aucun format, ABI ni protocole changé ; un support se reconnaît jusqu'à `net.carry_tolerance` + 0,1 bloc sous les pieds, et un proxy reposé sans vitesse ne tombe que de 1,2 cm par tick : une place qui flottait de plus, ou une capsule au-dessus d'un corps qui penche de quelques centièmes de radian, ne pesait rien |
| A108 | 2026-12-13 | défaut constaté à la tranche 4 d'ADR-204, seconde précision d'ADR-178 du 2026-12-13 | 5.44 : R-717, le proxy d'une entité portée va à la vitesse du point où sa boîte s'appuie | aucun format, ABI ni protocole changé ; la boîte reste droite et s'appuie sur un corps penché par son coin d'amont, qu'un corps qui tourne fait descendre moins vite que les pieds, de ω·demi-largeur : lancé à la vitesse des pieds, le proxy frappait le corps qui s'abaissait et le quittait quand il remontait, un amortissement négatif qui, sous le bras d'essai, dépassait celui de son régulateur |
| A109 | 2026-12-13 | ADR-204, tranche 5 (grille d'ADR-160 D7) | 12.1 : R-1097, `rename.thrusters` porte aussi le réglage de poussée d'une instance | aucun format, ABI ni protocole changé ; le niveau suivait le propulseur renommé, le modificateur `thruster.<ancien>.max_thrust` restait sous son ancien nom et ne réglait plus rien (CAP-38) |
| A110 | 2026-12-13 | ADR-207, accepté sur l'accord général de Killian du 2026-12-13 (« pour ce genre de proposition n'attend pas mon accord ») : les options recommandées de Q1 à Q3 s'appliquent, sans réponse question par question ; tranche 1 | 3 : R-102, l'échelle des distances ne divise que le déplacement d'un ensemble éloigné de tout ; 5.7 : R-462, l'origine flottante de chaque grappe, son rebasage entre deux ticks sur une section, la naissance d'une grappe vide sur son premier contenu lointain, les altitudes comparées au monde ; 5.23 : R-610, une ou plusieurs grappes par dimension ; 10.7 : le point de `PhysicsEvent` en `f64` du monde, 88 octets, `data` avant lui ; ANNEXE A.3 : les réglages par dimension de l'échelle des distances dans `axion-server-overrides.toml`, l'API et un fichier de données ; frontières : `SIM_OUT` 14, ABI 55 ; tranche 2 | 5.23 : R-610 et R-613, les grappes multiples d'une dimension (formation, fusion, séparation, migration d'une assembly, tuiles et fluides posés dans la grappe la plus proche, téléportation lointaine), l'ancienneté comptée sur la dimension ; 5.7 : R-462 borné au centre de la zone ; aucune frontière ne change ; tranche 3 (2026-12-16) : 5.7 : R-462 tenu par le monde prédit d'un client, une grappe autour du joueur local, rebasé entre deux ticks et jamais pendant un rejeu (drapeau `REPLAY` de `SET_VEHICLE_INPUT`, `Prediction.World.step` à trois arguments) ; ni l'ABI, ni `SIM_OUT`, ni le protocole ne changent de numéro ; tranche 4, pièce native (2026-12-16) : 3 : R-102 tenu par le natif — après le dernier sous-pas d'un tick, un ensemble attaché éloigné de tout est reculé de `1 − 1/s_eff` de son déplacement sur les axes réglés, vitesses inchangées, `s_eff` à 1 près de tout collider et fondu lisse en logarithme jusqu'à l'échelle ; frontières : opcode `SET_DISTANCE_SCALE` (37, 24 octets), `BodyEnvironment` de `SIM_OUT` porte `s_eff` (schéma 15), ABI 56 ; pièce Java : trois sources par dimension, le fichier du serveur `[dimensions."<ns>:<chemin>"]` avant l'API `PhysicsService.setDistanceScale` avant le contenu de mod `axion/dimensions/<chemin>.json` (`ContentKind.DIMENSION`), `Assembly.distanceScale()` ; pièce réseau : protocole 26, `S2C_DimensionScale` (genre 12, la dimension du joueur et son réglage), snapshot 20 qui porte `s_eff` de chaque assembly où il n'est pas de 1 en fin de message (code logarithmique de deux octets), monde prédit réglé comme le serveur, interpolation et extrapolation à la vitesse de chemin `v/s_eff` | tranche 4, diagnostic (2026-12-16) : IF-03 `axion_sim_clusters` (ABI 57, lecture seule), `/axion dimension [<dimension>]` et `/axion info <cible>` | tranche 5, clôture (2026-12-16) : aucune règle ne change ; R-462 essayé au bord du monde (3·10⁷, deux signes, au bit près), coûts de R-462 et R-102 mesurés, essais de jeu à plus de 1 024 blocs et à deux joueurs éloignés ; CAP-82 et CAP-113 relues à la grille D7 | l'échelle des distances (tranche 4) vient avec ses pièces : jusque-là, sans réglage, elle vaut 1 ; un rebasage translate `rapier` par un correctif (P6, ADR-152), `set_position` réveillant tout corps qui touche un collider déplacé |
| A111 | 2026-12-17 | ADR-208, accepté sur l'accord général de Killian du 2026-12-13 ; tranche 1 | 5.44 : R-719, les axes d'un siège, T-445 à T-448 ; 23.4 : schéma de definition 14, `seats[].axes`, R-1783 ; A.4 : `input.<n>` | aucun format NBT, ABI ni protocole changé ; une entrée de véhicule ne savait valoir que ce que la touche vaut à l'instant (CAP-60) |
| A112 | 2026-12-17 | ADR-208, tranche 2 | 5.44 : R-719 (cibles `pitch`, `roll`, `yaw`, commandes 1 à 16) ; 12.8 : R-1116, tangage, roulis, lacet et seize commandes génériques, `VehicleInput` de 36 octets, R-1110 ; 23.4 : schéma 14 (`controls`, `target`, `bindings`, `command`, `up`, `down`), R-1783 ; A.4 : `vehicle.pitch`, `roll`, `yaw` ; frontières : `SetVehicleInput` de 48 octets, bloc d'état 9, ABI 58 ; protocole 27 (`C2S_Input` porte les trois axes et un mot de seize commandes), descripteur d'états 21 ; API : `DriverInput` à neuf valeurs (`@Experimental`, l'ancien constructeur gardé) | ni `DEFN` ni NBT ne changent ; le natif n'exécute pas les trois axes de lui-même : il s'en réveille, un propulseur les lit par sa commande, les gouvernes au chantier 7 ; le contact et les moteurs électriques, que `flags` porte côté Java au-dessus des commandes, montent aux bits 16 à 20 et ne passent jamais le réseau |
| A113 | 2026-12-17 | ADR-208, tranche 3 | 5.44 : R-719, la prédiction des axes du conducteur et leur annonce à la montée, T-449 ; 12.8 : R-1116, les touches des commandes 9 à 16 et des trois axes, et leurs signes | aucun format NBT, schéma, ABI ni protocole changé : tout est au client ; une variable par siège et les axes d'un passager ne se prédisent pas |
| A114 | 2026-12-17 | ADR-208, tranche 4 | 5.44 : R-719 (la `source` à la souris d'un axe) ; 12.8 : R-1117, le regard et la souris, T-450 à T-454 ; A.4 : `seat.<n>.look_yaw`, `look_pitch` ; 23.4 : schéma 14 (`seats[].look`, `axes[].source`, `sensitivity`), R-1783 ; protocole 28 (`C2S_Input` porte quatre `i16` de plus) ; API : `Assembly.look`, `SeatLook` (`@Experimental`) | aucun format NBT ni ABI changé ; le protocole monte une seconde fois dans ADR-208, qui disait une : tranche 2 l'a monté à 27 sans ce que D4 ajoute, et un message changé sans version nouvelle serait accepté à tort (R-1631) ; sans cible Mixin |
| A115 | 2026-12-17 | ADR-208, tranche 5 (clôture, grille d'ADR-160 D7) | 5.44 : R-719, `seats[].axes[].label` et la réplication d'un regard lu par une commande de propulseur ; 23.5 : R-1790, huit definitions de démonstration, `axion:example/control_post`, T-637 | aucun schéma, ABI, protocole ni format persistant changé : `label` est une clé facultative de plus au schéma 14, qu'aucune version publiée ne porte |
| A116 | 2026-12-17 | ADR-220 (demandes d'un mod tiers, découpage validé par Killian) | A.7 : CAP-35, CAP-41 et CAP-95 précisées, CAP-114 (M5b) et CAP-115 (M14) ajoutées ; 36 : acceptation de M14 ; versions publiées d'`axion-api` (ADR-220 D7) | aucun code |
| A117 | 2026-12-17 | ADR-221 (Killian : la 1.0 doit tout contenir) | 37.2 : M13 devient l'Espace, M14 la Release 1.0.0 ; A.7 : CAP-65 à CAP-71 et CAP-115 à M13, CAP-36 complète à M14 ; 36.2 : l'espace quitte les extensions V1.x | aucun code ; de A50 à A116, « M13 » désigne la Release et « M14 » l'espace |
| A118 | 2026-12-17 | ADR-209, accepté (choix recommandés, sous l'autonomie donnée par Killian) ; tranche 1 | 12.10 : R-1118, l'assiette d'une vue, T-455 à T-457 ; 23.4 : schéma de definition 15, `cameras[].attitude`, R-1783 ; A.3 : section `[camera]`, `level_horizon` | aucun format NBT, ABI ni protocole changé : tout est au client ; la caméra ne penchait jamais (CAP-80) ; le modèle des occupants et les postures restent ouverts ; sans cible Mixin |
| A119 | 2026-12-17 | ADR-210, choix recommandé sous l'autonomie donnée par Killian ; défaut mesuré le 2026-12-17 (un cheval posé sur la route fait pivoter un véhicule de 90°) | 5.23 : R-614, un être vivant a une masse finie tirée de son volume ; 5.44 : R-717, le poids d'un être vivant porté, ce qui est porté n'est pas poussé ; A.3 : `physics.entity_density` | aucun format, ABI ni protocole changé ; ce qui n'est pas vivant, le solide, le fixé et les boss restent des murs ; `physics.entity_density = 0` rend le jeu d'avant |
| A120 | 2026-12-17 | ADR-214, tranche 1 (choix recommandés, sous l'autonomie donnée par Killian) | 5.23 : R-611 ; 10.6 : R-1001, l'environnement d'une dimension (gravité, vent, air selon l'altitude), ses trois sources et ses bornes ; 21.3 : la gravité du handshake devient le défaut du monde prédit, plus une condition de la prédiction ; A.4 : `env.*`, `body.airspeed`, `angle_of_attack`, `sideslip` (schéma 15) ; frontières : `SetDimensionEnv` de 64 octets (`AIR_PRESENT`), ABI 59 ; protocole 29 (`S2C_DimensionScale` porte l'environnement) ; API : `DimensionEnvironment`, `DimensionEnvironmentSetting`, `PhysicsService.environment`, `setEnvironment` (`@Experimental`) | ni `DEFN`, ni bloc d'état, ni NBT ne changent : l'environnement n'est pas un état d'assembly ; les sources entrent au schéma 15, qu'aucune version publiée ne porte (comme A115) ; rafales, zones d'un mod (et leur gravité, ADR-220 D1) à la tranche 2 |
| A121 | 2026-12-17 | ADR-215, accepté (choix recommandés de Q1 à Q4, sous l'autonomie donnée par Killian) ; tranche 1 | 12.6 : R-1101, l'équilibre d'un deux-roues ; 12.9 : T-331 à T-333 ; frontières : bloc d'état natif version 10 (l'octet « tombé ») | aucun schéma, ABI, protocole ni format persistant changé : le bloc `balance` n'existe qu'au natif jusqu'à la tranche 2 ; rien ne tenait un véhicule debout (CAP-19) |
| A122 | 2026-12-17 | ADR-216, accepté sur les choix recommandés (autonomie donnée par Killian) ; tranche 1 | 5.26 : R-636, les moteurs de joints commandés, T-964 à T-966 ; 23.4 : schéma de definition 15 (`motor.max_speed`, `motor.command`), R-1783 ; 22.2 : `axion:v` 8, `axion:joint_motors` ; frontières : `SET_JOINT_MOTORS` (38), `JointState` de 40 octets, `SIM_OUT` 16, bloc d'état 10, ABI 60, protocole 30 | `speed` et `target` ensemble passaient Java et se refusaient au natif ; `drives_joint` était accepté et lu par personne (R-932), désormais dit au chargement |
| A123 | 2026-12-17 | défaut mesuré le 2026-12-17 (deux GameTests de contrôleurs rouges sur une pile de lots) ; précision d'ADR-167 D9 | 23.3 : R-1770, `VehicleView.hasVariable` | aucun format, ABI ni protocole changé ; un contrôleur à variable optionnelle n'avait que l'exception de `variable` pour savoir si elle existe, et cet appel, de 15 à plus de 100 µs en jeu, dépassait le budget de 50 µs |
| A124 | 2026-12-17 | ADR-213, accepté sur l'autonomie donnée par Killian (choix recommandés de Q1 à Q4, Q4 proposant CAP-116 en A.7) ; tranche 1 | 10.6 : flottabilité continue par huit cellules, traînée et amortissement relatifs à l'eau ; 5.30 : R-642 (immersion continue, densité par fluide et ses trois sources, réveil à l'eau qui change), T-378, T-379, T-385 à T-387 ; A.3 : `[fluids."<ns>:<chemin>"]` ; frontières : `SET_WORLD_FLUID` à boîtes de sept `f32`, la densité en septième, ABI 61 ; protocole 31 (`S2C_FluidDensities`, genre 13) ; contenu : famille `FLUID` (`axion/fluids/<chemin>.json`, schéma 1) ; API : `PhysicsService.fluidDensity`, `setFluidDensity`, `FluidDensitySetting` (`@Experimental`) | ni schéma de definition, `DEFN`, `SIM_OUT`, bloc d'état ni NBT ne changent ; tout corps dans un fluide flotte au niveau de sa densité relative et s'amortit (Q1), un corps hors de l'eau garde ses bits ; le bloc `water` d'une definition (flotteurs, résistances déclarées) est la tranche 2 |
| A125 | 2026-12-17 | ADR-211, accepté (choix recommandés ; ordre de priorité décidé par Killian le 2026-12-17) ; tranches 1 à 3 | 3.8 : R-180, la vitesse maximale réglable, ses quatre sources et le plafond de dimension ; 23.4 : schéma de definition 16, `category` et `physics.max_speed`, R-1783 ; 21.5 : descripteur 22 et protocole 32, les vitesses larges dans leur entrée ; ABI 62, `SET_SPEED_LIMIT` ; A.3 : `[vehicle_speeds]` et `max_speed` des réglages de dimension ; 22.2 : `axion:vmax` ; A.7 : CAP-107 en cours | aucun schéma NBT : `axion:vmax` est une clé optionnelle (R-1710) |
| A126 | 2026-12-17 | ADR-211 D10, sur ADR-220 D2 (CAP-114, décidé par Killian) | 23.2 : `AssemblyService.byId(UUID)`, `AssemblyService.all(Level)`, `Assembly.setLinearVelocity`, `setAngularVelocity`, bornées par R-180 ; ABI 62, `SET_ASSEMBLY_VELOCITY` (40 octets) ; masse et inertie restent à faire | aucun format NBT, réseau ni schéma |
| A127 | 2026-12-17 | ADR-211, relecture de la fusion (précision du même jour) | 3.8 : R-180, une vitesse maximale positive en `f32`, le plafond interne de `rapier` recalculé avant chaque pas ; 23.2 : `Assembly.massProperties`, lue sur le thread autoritatif ; `speedLimit()` au serveur sur le thread autoritatif ; ABI 62 : `axion_assembly_mass` ; 21.5 : une vitesse large non finie ne s'écrit pas large ; le monde prédit reçoit la vitesse maximale de chaque membre de l'ensemble ; A.7 : CAP-114 tenue | aucun format de plus |
| A128 | 2026-12-17 | ADR-212, accepté sous l'autonomie donnée par Killian ; tranche 1 | 5.30 : R-640 précisée (« chargée » : le chunk complet, pas le ticket), R-646, T-463 à T-465 ; 26.3 et A.5 ; A.3 : `[world.trajectory]` | aucun format NBT, schéma, ABI ni protocole changé ; la tuile jugeait un chunk par `hasChunk`, vrai dès le ticket, et pouvait attendre sa génération sur le thread du serveur |
| A129 | 2026-12-17 | ADR-214, tranche 2 (choix recommandés, sous l'autonomie donnée par Killian ; ADR-220 D1) | 10.6 : R-1002, les rafales d'une dimension et leur horloge, le tick du serveur ; R-1003, les zones d'environnement d'un mod (vent, gravité, air, adhérence, rafales, pluie, mouillé), leur ordre, leur fondu, leurs bornes et leur plafond ; A.3 : `physics.environment_max_zones` ; A.4 : `env.*` et `body.airspeed` comptent rafales et zones ; frontières : `SetDimensionEnv` de 80 octets (`GUSTS_PRESENT`), opcodes `SET_ENV_CLOCK` (38) et `SET_ENV_ZONES` (39), ABI 62 ; protocole 32 (`S2C_DimensionScale` porte les rafales, `S2C_EnvironmentZones`, genre 14) ; API : `DimensionEnvironment.Gusts`, `EnvironmentZone`, `EnvironmentZones`, `EnvironmentSample`, `PhysicsService.environmentZones`, `environmentAt`, `VehicleView.environment()` (`@Experimental`) | ni `DEFN`, ni bloc d'état, ni NBT ne changent : l'environnement et les zones ne sont pas un état d'assembly, et une zone se repose par son mod ; toutes les zones d'une dimension partent à ses joueurs (bornées par le plafond), non les seules qui couvrent ce qu'ils prédisent |
| A130 | 2026-12-17 | ADR-215, tranche 2 | 12.6 : R-1101 (`vehicle.balance` au schéma 16, paramètres, sources, avertissement) ; A.4 : `balance.fallen`, `balance.lean_target` ; 23.4 : schéma de definition 16, R-1783 ; frontières : `DEFN` 9, `SetParameters` de 240 octets, `VehicleReport` (drapeau `FALLEN`, inclinaison de consigne `i16`), ABI 62 ; API : `Parameters.BALANCE_ASSIST`, `BALANCE_MAX_TORQUE`, `VehicleView.balance()`, `BalanceView` (`@Experimental`) | aucun format NBT ni protocole changé : « tombé » se relit par l'angle, et les sources partent par les lectures d'ADR-204 D6 |
| A131 | 2026-12-17 | ADR-167, précision du 2026-12-17 : la masse réglée d'une assembly d'un seul corps (CAP-34, ADR-176) | 12.5 : R-1084 précisée (la masse atteint la physique quel que soit le nombre de corps ; à sa base elle ne touche pas au corps ; le monde prédit règle tout l'ensemble) | aucun format, ABI, schéma ni protocole changé ; défaut : la compilation d'une definition à un seul corps ne donnait aucune masse d'assembly, et `mass` — carburant compris — restait sans effet physique |
| A132 | 2026-12-17 | ADR-192, précision du 2026-12-17 : la file des créations garde l'ordre de ce qui attend | 37 : R-1730 précisée (ce qui attend son sol ou sa definition garde son tour) | aucun format, ABI, schéma ni protocole changé ; défaut : ce qui attendait repartait en fin de file, et une assembly pouvait naître après une plus jeune posée sur elle (jusqu'à 23 ticks relevés à un passage des GameTests) |
| A133 | 2026-12-17 | ADR-209, tranche 2 | 12.10 : R-1119, le dessin d'un occupant penche avec son siège, nom droit, T-458 ; 5.44 : le lacet d'un siège à la verticale se lit sur son haut, le joueur local tourne avec son siège | aucun format NBT, schéma, ABI ni protocole changé : tout est au client ; le corps d'un occupant restait droit dans un siège penché (CAP-80) ; les postures restent ouvertes ; sans cible Mixin |
| A134 | 2026-12-17 | ADR-209, tranche 3 | 12.10 : R-1122, les poses d'un occupant et l'inclinaison de leur buste, T-459 ; 23.4 : schéma de definition 16, `seats[].occupant.poses`, R-1783 | aucun format NBT, ABI ni protocole changé : la pose prise est une variable par siège, répliquée comme les autres ; un siège n'avait qu'une pose (CAP-101) ; sans cible Mixin |
| A135 | 2026-12-17 | ADR-209, tranche 4 | 12.10 : R-1123, la posture de pilote `ride`, T-466 ; 23.4 : schéma 16, `ride` ; 26.2 : la cible `HumanoidModel.setupAnim`, client ; API : `Seat.Pose.RIDE` (`@Experimental`) | aucun format NBT, ABI ni protocole changé ; une cible Mixin de plus, cliente, sans effet hors d'un siège qui déclare la pose |
| A136 | 2026-12-17 | ADR-215, précisions de la tranche 1 (T-323 sur le deux-roues, cause mesurée : la force latérale dépendait de l'ordre des roues) ; ADR-159 précisé | 12.4 : R-1075, la force latérale des contacts d'un corps résolue ensemble ; 12.9 : T-323 étendu au deux-roues et aux deux ordres de déclaration, T-331 | aucun schéma, ABI, protocole ni format persistant changé ; le comportement de tous les véhicules à roues change (aucune version publiée) : sur la berline d'essai, rayon de T-323 −3,0 % puis −2,8 % de l'attendu, slalom de 10 s 0,57 m plus loin, freinage droit identique ; T-320 à T-329 verts, aucun seuil changé |
| A137 | 2026-12-17 | ADR-217, accepté (choix recommandés, sous l'autonomie donnée par Killian) ; tranche 1 | 12.3 : R-1060 précisée (la masse de référence des suspensions est celle du corps sans ses charges), R-1102 (les charges portées) ; 12.9 : T-341, T-342 ; 23.4 : `loads` au schéma de definition 15 (17 depuis A139), R-1783 ; 22.2 : `axion:loads`, clé optionnelle du NBT 8 ; frontières : `SET_LOADS` (43), `LoadEntry` de 48 octets, ABI 63 ; API : `Assembly.loads()`, `Loads` (`@Experimental`), `DefinitionBuilder.load` | ni `DEFN`, ni bloc d'état, ni protocole ne changent ; restent à la tranche 1 : le paramètre `load.<nom>.max_mass`, les sources `load.<nom>.mass` et `level`, la réplication de la masse tenue par l'API et le monde prédit d'un client (un client qui prédit un véhicule chargé le pèse à vide) |
| A138 | 2026-12-17 | ADR-217, tranche 2 | 12.3 : R-1103, les chenilles au natif ; 12.9 : T-343, T-344 | aucun schéma, `DEFN`, ABI, bloc d'état ni protocole changé : tout est au natif, posé par `attach_tracks` ; écarts dits dans la précision d'ADR-217 (ressort propre des échantillons intermédiaires, transfert de somme nulle, `pivot_speed`) |
| A139 | 2026-12-17 | ADR-217, fin de la tranche 1 et tranche 3 | 12.3 : R-1103 précisée (`vehicle.tracks` au schéma 17, `DEFN` 10, bloc d'état 11, ABI 63) ; 12.9 : T-345, T-346 ; R-1102 précisée (schéma 17, paramètre `load.<nom>.max_mass`, masses annoncées aux clients, monde prédit) ; 23.4 : schéma de definition 17, `loads` y passe, R-1783 ; A.4 : `load.<n>.mass | level` | ni protocole ni message : la masse passe par la donnée synchronisée de l'entité, comme la vitesse maximale (ADR-211 D7) ; le genre de message 15 et le protocole 33 réservés n'ont pas servi à ce lot ; restent à la tranche 3 : les sources `track.*`, `trackTorque` et l'API des chenilles |
| A140 | 2026-12-17 | ADR-218, accepté (choix recommandés de Q1 à Q4, sous l'autonomie donnée par Killian) ; tranche 1, et de la tranche 2 la lecture des rails de Minecraft en voies (Java pur) | 12.1 : R-1104 à R-1106, la voie, le guidage d'un bogie, retenue et déraillement ; 12.9 : T-393 à T-396 ; Rapier vendorisé : correctif P7 (ADR-152) | aucun schéma, `DEFN`, ABI, bloc d'état, protocole ni format persistant changé : voies et bogies n'existent qu'au natif jusqu'à la tranche 2 ; rien ne tenait un véhicule à une voie (CAP-19) |
| A141 | 2026-12-17 | ADR-218, tranche 2 (la pose depuis Java, choix recommandés sous l'autonomie donnée par Killian) | 12.1 : R-1104 à R-1106 précisées (voies du monde numérotées et tenues, recherche de voie, rails motorisés, bloc d'état, rapports, sources, API) ; 23.4 : schéma de definition 17 (`vehicle.rail`), R-1783 ; A.4 : `rail.on_track`, `bogie.<n>.*` ; 12.9 : T-397, T-398 ; frontières : ABI 63, `DEFN` 10, opcodes 47 à 50, `SIM_OUT` 17, bloc d'état natif 11, protocole `AXION-33` | la voie se tient des sections que la collision du monde tient ; rien n'est sauvegardé de plus que l'état de l'entité (le bloc d'état ne se persiste pas) |
| A142 | 2026-12-17 | ADR-218, tranche 3 (les voies des modèles, choix recommandés sous l'autonomie donnée par Killian) | 12.1 : R-1104 à R-1106 précisées (voies des modèles, raccords, aiguillages, sections commandées, heurtoir sans rebond, `bogie.<n>.section`) ; 23.4 : schéma 17, `rail_tracks` et `rail_switches`, R-1783 ; A.4 : `bogie.<n>.section` ; 12.9 : T-399, T-494 à T-499 ; frontière : `SET_RAIL_TRACK` et ses drapeaux `EXTRA` et `CONTROLS`, sans numéro nouveau | la prédiction d'un véhicule sur la voie d'une autre assembly reste ouverte (tranche 4) |
| A143 | 2026-12-17 | ADR-219, accepté (choix recommandés de Q1 à Q4, sous l'autonomie donnée par Killian) ; tranche 1 | 12.1 : R-1107, les pattes d'un marcheur en fonctions pures (cinématique inverse, cycle, allure, placement, refus d'un appui) ; 12.9 : T-371, T-372 | aucun schéma, `DEFN`, ABI, bloc d'état, protocole ni format persistant changé : rien n'est encore déclaré ni exécuté au monde ; aucune cinématique inverse n'existait (CAP-64) |
| A144 | 2026-12-17 | ADR-219, tranche 2, première partie | 12.1 : R-1108, le soutien au pied d'un marcheur au natif ; 12.9 : T-373 | aucun schéma, `DEFN`, ABI, bloc d'état, protocole ni format persistant changé : `legs` n'existe qu'au natif (`VehicleDesc.legs`, `attach_legs`) jusqu'à la tranche 3 ; l'équilibre à moins de trois appuis, les colliders des pattes, les sols en mouvement et la sauvegarde restent à la tranche 2 |
| A145 | 2026-12-17 | ADR-219, tranche 2, fin | 12.1 : R-1109, équilibre, colliders des pattes, sols mobiles et état d'un marcheur ; 12.9 : T-374 à T-382 ; frontières : bloc d'état natif version 11 (les pattes) ; Java : `SimCommandStream.MAX_ASSEMBLY_STATE_BYTES` suit | aucun schéma, `DEFN`, ABI, protocole ni format NBT changé : `legs` n'est encore lu d'aucune definition (tranche 3) ; la sauvegarde d'un marcheur attend la tranche 3 |
| A146 | 2026-12-17 | ADR-219, tranche 3 | 12.1 : R-1124, les pattes déclarées, montées et montrées ; R-1096 : un véhicule à pattes n'a pas besoin de roues ; 12.9 : T-383 ; 23.4 : schéma de definition 17 (`vehicle.legs`) ; frontières : `DEFN` 10, `SIM_OUT` schéma 17 (`LegReport`), ABI 63, protocole `AXION-33` (genre de message 17) | ni bloc d'état (version 11, A145) ni NBT changés ; sources, paramètres, API, contrôleur, pas de côté, énergie et sauvegarde des pattes restent à faire |
| A147 | 2026-12-17 | ADR-215, tranche 3 (à vérifier « glissement latéral gonflé » : confirmé et isolé ; D1 précisée : aucune valeur par défaut ; D2 précisée : la direction ne demande que 70 % de l'adhérence) | 12.4 : R-1075, glissement d'essai et glissement rapporté ; 12.6 : R-1101, borne de la direction ; 12.9 : T-386, T-389, T-391 ; 23.5 : R-1790, neuf definitions de démonstration, `axion:example/moto`, T-388 | aucun schéma, `DEFN`, ABI, protocole ni format persistant changé ; aucune trajectoire ne change, seul le glissement latéral rapporté (dix fois plus petit sur un deux-roues penché) ; le cercle de friction rogne le freinage en virage de 13 % de plus que la force latérale portée ne le voudrait (mesuré, laissé ouvert) |
| A148 | 2026-12-17 | ADR-215, tranche 4 (clôture, grille d'ADR-160 D7 ; film `runFilmMoto`) | aucune règle nouvelle : la grille relève l'API, le JSON, l'instance, la sauvegarde, le réseau (`prediction.py --moto`), les bornes, le multijoueur, le créateur, la preuve, les côtés, l'évolution, le diagnostic et la présentation tenus | laissés ouverts : le cercle de friction en virage (A147), le véhicule à plusieurs corps, le coût (non mesuré), un contrôleur Java qui remplace l'équilibre (non essayé) |
| A149 | 2026-12-17 | ADR-209, tranche 5 (correction : le pilote de la moto d'exemple avait, vu de dos, une jambe à l'horizontale hors de la selle) | 12.10 : R-1119, le corps dessiné au lacet du siège ; R-1123, jambes de `ride` à 52°, ouvertes de 7° et de 13°, sans le buste, tête au regard ; 23.5 : `axion:example/moto`, `selle_pilote` à 0,49 ; 26.2 : la cible `HumanoidModel.setupAnim` pose aussi la tête ; T-466, T-458 | aucun schéma, `DEFN`, ABI, protocole ni format persistant changé ; client seul, le dessin seul ; ni l'entité ni le serveur ne changent |
| A150 | 2026-12-17 | Fusion des chantiers d'ADR-217, ADR-218 et ADR-219, qui avaient chacun écrit ABI 63, `DEFN` 10, bloc d'état 11, `SIM_OUT` 17, schéma 17 et `AXION-33` de leur côté | 12.9 : T-347 ; 23.4 : R-1783, le schéma 17 porte `loads`, `vehicle.tracks`, `vehicle.rail`, `rail_tracks`, `rail_switches` et `vehicle.legs` ; 23.5 : R-1790, onze definitions de démonstration (la moto, le quadrupède et le bipède) | une seule version de chaque format, qui porte les champs des trois : `DEFN` 10 — en fin de section véhicule l'équilibre, puis les rails (toujours présents, en-tête de 4 octets), puis les pattes ; la section chenilles (drapeau `TRACKS`) après la section véhicule ; bloc d'état 11 — en-tête de 24 octets (corps, joints, roues, couplages, propulseurs, chenilles, bogies, pattes, en `u16`, puis 4 octets à zéro ; drapeau 2 : marcheur), puis dans le véhicule les bandes des chenilles puis le marcheur et ses pattes, et les bogies en fin de bloc ; `SIM_OUT` 17 — après les environnements des corps, la section des bogies puis celle des pattes ; opcodes 43 (`SET_LOADS`) et 47 à 50 (rails), genre de message 17 (`S2C_Legs`) ; le générateur du builder nomme `leg` l'élément de `vehicle.legs.list` par son chemin, `vehicle.tracks.list` gardant `list` |
| A151 | 2026-12-17 | ADR-219, tranche 5 | 12.1 : R-1107 (placement tenu à portée de la foulée, reprise du cycle au départ et au changement d'allure), R-1108 (chemin de la hanche pendant le vol, placement refait en vol, arrêt sans pas d'un pied chez lui) ; 12.9 : T-401, T-402 ; contenu : siège du quadrupède et du bipède d'exemple 0,35 sous le dessus du tronc | ni schéma, `DEFN`, ABI, `SIM_OUT`, bloc d'état, protocole ni NBT changés ; un pied posé du quadrupède sautait de 0,58 à 0,65 m au départ et au passage au trot |
| A152 | 2026-12-17 | ADR-213, tranche 2 : la coque déclarée (D2) et l'échelle de gravité | 5.30 : R-642, le bloc `water` (flotteurs, traînée par axe, amortissement), paramètres d'instance `water.drag.side`, `water.drag.vertical`, `water.drag.forward`, `water.damping` ; 10.6 : flotteurs et traînée déclarée ; 12.9 : T-504 à T-508 ; 23.4 : R-1783, schéma de definition 18 (`water`, `physics.gravity_scale`, `bodies[].gravity_scale`) ; 23.5 : R-1790, douze definitions de démonstration, `axion:example/raft` ; frontières : opcode `SET_WATER` (55), en-tête de 28 octets, `FloatEntry` de 48 octets, ABI 64 | ni `DEFN`, `SIM_OUT`, bloc d'état, protocole ni NBT ne changent : les flotteurs passent par une commande, comme les charges portées ; un corps sans bloc `water` garde ses bits |
| A153 | 2026-12-17 | ADR-213, tranche 3 : l'hélice (D4) et le masque d'eau (D8, partie rendu) ; la loi `foil` des safrans (D5) laissée à la loi commune du chantier 7 | 12.x : R-1097, l'hélice d'un propulseur (`medium`, `diameter`, `advance_speed`, `reaction_torque`, `inertia`) ; R-1785 : `render.water_mask_nodes` ; 12.9 : T-509, T-510 ; 23.4 : schéma de definition 18 ; 23.5 : R-1790, treize definitions de démonstration, `axion:example/canoe` ; frontières : opcode `SET_PROPELLERS` (56), en-tête de 12 octets, `PropellerEntry` de 20 octets | ni `DEFN`, `SIM_OUT`, bloc d'état, protocole ni NBT ne changent ; un propulseur sans hélice déclarée garde ses bits ; le couplage d'un moteur électrique à un arbre sans roue (ADR-182 D3) n'est pas fait |
| A154 | 2026-12-17 | ADR-213, tranche 4 : les ballasts (D6), les sources de l'eau et la sauvegarde (D7), le siège étanche (D8), le moteur électrique à l'arbre (D4) | 5.30 : R-642, `water.ballasts` ; 12.x : R-1097, un moteur électrique couplé à la boîte mène l'arbre d'un véhicule sans roue, source `thruster.<n>.immersion` ; R-1117 : `seats[].sealed` ; 12.9 : T-511 à T-513 ; 22.2 : `axion:ballasts`, clé optionnelle du NBT 8 ; 23.4 : R-1783, schéma de definition 18 ; 23.5 : R-1790, quatorze definitions de démonstration, `axion:example/submarine` ; A.4 : `body.depth`, `body.fluid_density`, `thruster.<n>.immersion`, `ballast.<n>.level` ; frontières : `MAX_LOAD_ENTRIES` 32 | ni `DEFN`, `SIM_OUT`, bloc d'état, protocole ni opcode nouveaux : un ballast pèse par `SET_LOADS`, son niveau et sa masse s'annoncent par la donnée synchronisée de l'entité, comme une charge portée (écart avec D7, qui les mettait au bloc d'état) ; les opcodes 57-58 et le genre de message 18 réservés n'ont pas servi ; le safran et les barres de plongée (D5) attendent la loi `foil` du chantier 7 |
| A166 | 2026-12-17 | ADR-216, tranche 2 (précisions du 2026-12-17) | 5.26 : R-637, la commande des moteurs de joints par l'API et les contrôleurs, ses paramètres, sa prédiction ; T-967, T-972 ; 22.2 : `axion:joint_commands`, clé optionnelle du NBT 8 ; A.4 : `joint.<n>.command` |
| A167 | 2026-12-17 | ADR-216, tranche 3 (précisions du 2026-12-17) | 5.26 : R-638, les surfaces mobiles au solveur et sous les roues ; T-968, T-973 ; 23.4 : schéma de definition 18 (`moving_surfaces`), R-1783 ; A.4 : `surface.<n>.speed | travel`, `joint.<n>.command` déclarable ; frontières : `DEFN` 11, opcode 63 (`SET_MOVING_SURFACES`), bloc d'état natif 12, ABI 67 ; **agencement commun avec l'air d'ADR-214 (A158, A159), fixé à la fusion du 2026-12-18** : un seul `DEFN` 11 — drapeaux bit 0 `SELF_COLLISION`, bit 1 `VEHICLE`, bit 2 `TRACKS`, bit 3 `MOVING_SURFACES` ; après les parties, la section véhicule (à sa fin, les profils des surfaces à incidence puis les enveloppes), la section chenilles, la section des surfaces mobiles —, un seul bloc d'état natif 12 — en-tête de 32 octets : version, drapeaux, corps, joints, roues, couplages, propulseurs, chenilles, bogies, pattes (`u16` des octets 0 à 19), surfaces à incidence (20), enveloppes (22), surfaces mobiles (24), 6 octets à zéro (26 à 31) ; puis corps, joints, couplages, véhicule (roues, propulseurs, chenilles, marcheur et pattes, surfaces à incidence, enveloppes), bogies, surfaces mobiles ; `MAX_STATE_BYTES` et `MAX_ASSEMBLY_STATE_BYTES` comptent les trois —, opcodes `SET_SURFACES` (59, surfaces à incidence) et `SET_MOVING_SURFACES` (63) distincts ; ABI 66 → 67 ; dans A.4, `surface.<n>.*` sert les deux familles, que le champ départage (`deflection`, `alpha`, `lift`, `stalled` : surface à incidence ; `speed`, `travel` : surface mobile) | ni protocole ni message : la commande passe par la donnée synchronisée de l'entité ; ni NBT ni paramètre : la commande se relit à sa source ; le portage des entités par la surface (D7) reste à la tranche 4 |
| A168 | 2026-12-18 | ADR-216, tranche 4 (précisions du 2026-12-18) | 5.26 : R-639, le portage des joueurs, des mobs et des items par une surface mobile ; T-969, T-974 ; `/axion carry` dit l'entraînement | ni format, ni ABI, ni protocole, ni schéma : le rang du collider était déjà rendu par le balayage ; R-638 précisée : le crochet de contact n'écrit plus de vitesse de surface contre le proxy d'une entité (défaut de la tranche 3 : une entité que la bande n'entraînait pas y glissait et en était poussée), le proxy d'une entité portée ne suit que son point d'appui ; le balayage des entités ne bute plus sur un contact que le pas n'enfonce pas de plus de 10⁻⁴ bloc ; une assembly `static` d'un seul corps garde la boîte provisoire d'ADR-120 et ne porte qu'au-dessus de son bloc central (défaut antérieur, nommé, non corrigé ici) |
| A169 | 2026-12-18 | ADR-216, tranche 5 (clôture) | 23.5 : R-1790, dix-neuf exemples, trois de plus (`axion:example/excavator`, `ferris_wheel`, `conveyor`) ; T-975 ; A.7 : CAP-77 et CAP-78 tenues sauf les points ouverts que la grille D7 d'ADR-216 nomme ; guides PHYSICS, plateaux, vehicule (FR, EN) | ni règle, ni format, ni ABI, ni protocole de plus ; ni film, ni essai de prédiction à deux processus, mutation non jouée |
| A172 | 2026-12-17 | ADR-212, tranche 2 (choix recommandés sous l'autonomie donnée par Killian : Q1 (b), le sol estimé par le générateur) | 5.30 : R-640 précisée (vide dans les cas de R-647), R-647 (le vol sans terrain, ses trois cas et ses trois sources), R-646 (le couloir suit la course verticale, une colonne toute vide n'est pas demandée), T-467 à T-469 ; A.3 : `[world.terrain]` (`ground_estimate`, `ground_margin`), `terrain` des réglages de dimension ; 23.2 : `PhysicsService.dimensionTerrain`, `setDimensionTerrain`, `DimensionTerrain` ; fichier `axion/dimensions/*.json` au schéma 3 (`terrain`) ; protocole 34 (`AXION-34`) : `S2C_DimensionScale` porte le terrain de la dimension en dernier octet | aucun format NBT, schéma de definition, ABI ni bloc d'état changé ; vérifié à la tranche : une section au-dessus de la hauteur de construction, chunk chargé, est vide (T-468) ; `getBaseHeight` ne charge ni ne génère (T-468) |
| A173 | 2026-12-17 | ADR-212, tranche 3 (Q2 (b), Q3 (a), Q4 (a), recommandés) | 5.30 : R-648 (l'arrêt sans choc devant une section non prête), R-646 (la demande d'un mod, CAP-97 ; le siège quitté), T-486 à T-488 ; A.3 : `world.trajectory.allow_api` ; 23.2 : `Assembly.requestTrajectoryLoading`, `cancelTrajectoryLoading`, `MAX_TRAJECTORY_LOADING_TICKS` ; 31.4 : overlay `trajectory` (rang 40) ; 26.3 et A.5 | le mur sans dégât de Q2 se tient côté Java (vitesses imposées à zéro, ADR-211 D10) : ni ABI ni protocole |
| A174 | 2026-12-17 | ADR-212, tranche 4 (clôture) | A.7 : CAP-35 (part M5b), CAP-97 et CAP-112 tenues ; A.5 : limites du vol sans terrain et du client au bord de sa distance d'affichage ; guide des véhicules volants (FR, EN) et vitesses mesurées | aucune règle ni format de plus |
| A178 | 2026-12-17 | Défaut signalé par un mod qui se sert de l'API : ADR-207 promet l'échelle 1 à moins de `near` blocs de tout collider étranger, mais `s_eff` ne se jugeait que dans la grappe de l'ensemble (à `near` = 2 000, deux engins à 500 blocs avaient chacun l'échelle entière), et un sol que nulle tuile ne pose ne comptait pas (ADR-207, précision du 2026-12-17) | 3 : R-102, le jugement voit toutes les grappes de la dimension et le relief des chunks chargés, le monde prédit ce que le client connaît ; frontières : opcode `SET_TERRAIN_COLUMNS` (71 ; en-tête de 16 octets, colonnes de 16, 4 096 au plus par commande, drapeau `CLEAR`), ABI 64 | ni `SIM_OUT`, ni bloc d'état, ni protocole, ni schéma changés ; au-delà de ce que le client connaît (`net.sync_radius`, ses chunks), le monde prédit ne voit rien et la réconciliation rattrape |
| A179 | 2026-12-17 | Défaut signalé par un mod qui se sert de l'API : changer de siège dans la même assembly n'appelait aucun écouteur de siège ; un mod ne pouvait ni réserver un siège ni suivre qui l'occupe (ADR-174, précision du 2026-12-17) | 23.2 : `Assembly.seat` ; 23.3 : `SeatListener.allowSwitch` et `switched` (`axion-api`, méthodes `default`), le changement par le clic et par `Assembly.seat` jugé et dit, la reliure dite, l'arrivée tardive dite ; aucune commande `/axion` ne change un passager de siège, et `/ride` refuse une entité déjà montée | aucune frontière, aucun format changé |
| A158 | 2026-12-17 | ADR-214, tranche 3 (choix recommandés, sous l'autonomie donnée par Killian) | 10.6 : la portance au schéma 18, R-1004 (surfaces à incidence, profil par table ou par paramètres compilés en table, gouvernes par une entrée ou une source, facteurs d'instance) ; 12.7 : l'exemple d'une surface au schéma 18 ; 12.9 : T-501, T-502 ; 23.4 : R-1783, `definition-18.json` ; 23.5 : R-1790, quinze definitions de démonstration, `axion:example/plane` ; A.4 : `surface.<n>.deflection | alpha | lift | stalled` ; frontières : `DEFN` 11, opcode `SET_SURFACES` (59), bloc d'état natif 12, `SIM_OUT` 18, ABI 66 | ni protocole ni NBT : les sources affichées se répliquent par les lectures d'ADR-204 D6, le braquage n'est pas sauvegardé (il rejoint sa commande à sa vitesse) ; `aero` hors d'un véhicule reste refusé (D4, à faire) ; la loi est celle qu'ADR-213 D5 attend pour l'eau, écrite ici |
| A159 | 2026-12-18 | ADR-214, tranche 5 (choix recommandés, sous l'autonomie donnée par Killian) | 10.6 : la poussée d'une enveloppe, R-1005 (gaz porteur ou air chaud, au node, dans l'air de son altitude et des zones ; pas dans un fluide) ; 12.9 : T-514 ; 23.4 : R-1783, `definition-18.json` ; 23.5 : R-1790, seize definitions de démonstration, `axion:example/balloon` ; A.4 : `envelope.<n>.temperature | lift` ; A.7 : CAP-63 tenue pour l'enveloppe et l'air chaud (la densité selon l'altitude est celle de R-1001) ; frontières, aux numéros de la tranche 3 prolongés sans les changer : `DEFN` 11, opcode `SET_ENVELOPES` (60), bloc d'état natif 12, `SIM_OUT` 18, ABI 66 | ni protocole ni NBT : la température n'est pas sauvegardée, les sources affichées se répliquent par les lectures d'ADR-204 D6 ; une enveloppe hors d'un véhicule reste refusée, comme `aero` (D4) ; aucune clé de configuration nouvelle (A.3 inchangée) ; le dirigeable d'exemple n'est pas fait |
| A180 | 2026-12-17 | Défaut signalé par un mod qui se sert de l'API : `removed(…, UNLOADED)` n'était pas dit au déchargement ordinaire d'un tronçon — Minecraft cesse de suivre l'entité avant de poser la raison de son retrait, et ne dit rien ensuite ; ni à l'arrêt du serveur (ADR-187, précision du 2026-12-17) | 23.2 : R-1777, l'écouteur appelé depuis le retrait lui-même et à la fermeture d'un monde | aucune règle d'API, aucun format, ABI ni protocole changé |
| A181 | 2026-12-17 | Demande acceptée par Killian le 2026-12-17, ajoutée à M5b : une échelle des distances par assembly, en plus de celle de la dimension (ADR-207, précision du 2026-12-17) | A.7 : CAP-117 ; 3 : R-102, l'échelle propre d'une assembly remplace celle de sa dimension, la plus petite des causes et des membres d'un ensemble l'emporte ; 23.2 : `Assembly.setDistanceScale`, `clearDistanceScale`, `ownDistanceScale`, `distanceScaleCauses` ; 22.2 : `axion:dscale` ; frontières : opcode `SET_ASSEMBLY_DISTANCE_SCALE` (72, 24 octets, drapeaux `ALL_AXES` et `CLEAR`), ABI 65 ; protocole 35 (l'échelle propre dans les données d'entité) | ni `SIM_OUT`, ni bloc d'état, ni schéma de definition ; le schéma NBT garde sa version (clé optionnelle, R-1710) ; le réglage n'est pas dans l'état d'une assembly : un rejeu de prédiction applique celui du moment |
| A182 | 2026-12-18 | ADR-222, tranche 1 (choix recommandés) : demande de Killian du 2026-12-18 après la vidéo de la rame — se tenir debout dans le train et ne pas en sortir porte fermée | 5.44 : R-793, un joueur dans un véhicule fermé n'en sort que par une ouverture libre, `seats[].exit_when` ; 5.44 et 12.x : T-985 à T-988 ; 23.4 : R-1783, `definition-18.json` (le champ `exit_when`), `DefinitionBuilder.SeatExitWhen` ; A.7 : CAP-118 ; langues : `axion.seat.exit_blocked` | ni ABI, ni opcode, ni message réseau, ni protocole, ni `DEFN`, ni bloc d'état, ni `SIM_OUT` ; aucune clé de configuration (A.3 inchangée) ; la surface mobile (CAP-78) et le joueur pris dans une porte ne sont pas faits |
| A183 | 2026-12-18 | ADR-216, point ouvert 10 (précision du 2026-12-18) : la bande renversée du convoyeur d'exemple arrêtait l'item après 1,1 bloc (T-975) | 5.26 : R-639 précisée — le balayage des entités rend, sur la face d'un collider convexe, la normale de la face, et un contact que le pas longe n'arrête pas le pas, au contact comme à un rien de lui ; T-975 juge de nouveau le parcours entier de la bande renversée | ni format, ni ABI, ni protocole, ni schéma ; cause mesurée tick par tick en jeu : un contact rendu à la fraction 0 pour une boîte à 2·10⁻⁶ bloc au-dessus de la face qu'elle longe, quatre fois de suite dans la glissade ; un collider composé (`Compound`) garde la normale du calcul |
| A184 | 2026-12-23 | ADR-212, « la file des colonnes en attente » : mesuré, un véhicule lancé d'un coup vers un terrain jamais généré manque des colonnes que les quarante autres de son couloir retardent ; sans lien établi avec les échecs de T-465 à la CI | 5.30 : R-646, `world.trajectory.pending_per_dimension` (0 à 8 192, 16 par défaut, mesuré par `MesureTrajectoire`) ; A.3 : `[world.trajectory]` ; T-463 étendu | ni format, ni ABI, ni protocole, ni schéma ; une clé de configuration de plus |
| A215 | 2026-12-23 | ADR-218, tranche 4 (choix recommandés sous l'autonomie donnée par Killian) | 12.1 : R-1104 (une voie qu'un mod fournit, la trajectoire sur la voie), R-1105 (bogies moteurs et traction, rame attelée), R-1106 (écouteur des rails) ; 23.2 : `registerRailProvider`, `registerRailListener`, `RailProvider`, `RailListener` ; 23.4 : R-1783, `driven` et `traction` au schéma 18 ; 31.4 : l'overlay `rails` ; 12.9 : T-515 à T-519 ; frontière : aucun numéro nouveau (drapeau 2 de l'en-tête des rails, octet réservé du bogie) | le roulis d'une voie de modèle qui tourne vite, la prédiction d'un véhicule sur la voie d'une autre assembly, le coût mesuré, renommer un bogie |
| A216 | 2026-12-23 | ADR-218, tranche 5 (clôture, grille d'ADR-160 D7) | 23.5 : R-1790, vingt-trois exemples, quatre de plus (`axion:example/mine_cart`, `rail_locomotive`, `rail_car`, `coaster_module`) ; T-521, T-522 ; A.7 : CAP-19 tenue sauf les points ouverts que la grille D7 d'ADR-218 nomme ; guides vehicule (FR, EN) | ni règle, ni format, ni ABI, ni protocole de plus |
| A230 | 2026-12-23 | ADR-219, tranche 6 | 12.1 : R-1125, la commande d'un marcheur (avance, virage, pas de côté, hauteur, allure, pieds imposés), son énergie, son assiette selon la pente et son relèvement, au natif ; 12.9 : T-990 à T-994 ; frontières : ABI 68, `DEFN` 12, `SIM_OUT` 19, bloc d'état natif 13, opcode 91, `SetParameters` 248 octets, protocole `AXION-36` | ni schéma ni NBT changés : les clés `command`, `store`, `consumption`, `attitude`, `get_up` et les sources viennent à la tranche 7 ; le relèvement s'interrompait tant que le corps tournait encore, un marcheur tombé portait encore par ses pieds, et des pieds laissés derrière tiraient le corps penché après le relèvement : trois défauts trouvés par les essais de la tranche |
| A231 | 2026-12-23 | ADR-219, tranche 7 | 12.1 : R-1126, les clés, les sources, la commande, l'API et les avertissements des pattes d'un marcheur au schéma 18 ; 12.9 : T-995 à T-999 | aucune frontière natif ne change (ABI 68, `DEFN` 12) ; le schéma reste le 18, non publié : un 19 de plus n'aurait rien apporté à un auteur ; `rename.legs` et `rename.gaits` non déclarés : aucun état n'est gardé par nom de patte, la restauration se fait par rang |
| A232 | 2026-12-23 | ADR-219, tranche 8 | 12.1 : R-1127, le niveau de détail de pose, l'overlay `legs` (§31.4), la composition et le coût des marcheurs ; 12.9 : T-1000 à T-1011 | aucune frontière ne change (ABI 68, `DEFN` 12, `SIM_OUT` 19, bloc d'état 13, `AXION-36`) ; défaut corrigé au natif : un marcheur endormi sur un sol qui bouge ne le suivait pas ; D8 disait « rejoue le cycle depuis la phase » : le niveau de détail implémenté est un rythme de recomposition de la pose au client, la cinématique inverse n'ayant qu'un seul lieu (R-1107) |
| A335 | 2026-12-23 | ADR-219, tranche 9 | 12.1 : R-1128, le pied posé sur une contremarche, la prédiction à deux processus d'un marcheur, la sauvegarde dite telle qu'elle est ; 12.9 : T-1130 à T-1133 | aucune frontière ne change (ABI 74, `DEFN` 14, `SIM_OUT` 22, bloc d'état 15, `AXION-37`, schéma 18) ; défaut corrigé au natif : un pied posé que le corps éloigne sur une marche sautait de la hauteur de la marche ; défaut corrigé à Java : `AssemblyStateView.JOINT_BYTES` valait 8 pour 24 octets écrits ; défaut corrigé au client : le monde prédit lisait pour ses sources l'entrée du pas même et la direction brute, le serveur celle du pas d'avant et la direction du natif (une commande de marche lue à une source partait un tick trop tôt) ; la tranche 7 disait que le monde sauvegardé garde les pattes, il ne les garde pas : `rename.legs` et `rename.gaits` ne sont pas faits ; reste le dernier recours qui téléporte un pied d'un quadrupède sans `balance` au départ |
| A200 | 2026-12-23 | ADR-217, tranche 3 (suite) : ce que le moteur dit de chaque chenille | 12.3 : R-1103 précisée (`SIM_OUT` 20, opcode `SET_TRACK_TORQUES` 79, ABI 69, `trackTorque`, `VehicleView.tracks()`, pistes implicites du barbotin, du tendeur et des galets) ; 12.9 : T-1012, T-1013 ; A.4 : `track.<n>.*`, `road_wheel.<node>.compression` ; schéma de definition 18 | ni `DEFN`, ni bloc d'état, ni protocole changé ; l'écart d'ADR-217 D6 sur la compression des galets est consigné ; restent le dessin de la bande (tranche 4) et la bande en surface mobile (tranche 5) |
| A201 | 2026-12-23 | ADR-217, tranche 4 (en partie) : la bande dessinée qui défile | 12.3 : R-1103 précisée (`band`, `return_rollers`, canaux `texture_u` et `texture_v`) ; 12.9 : T-1014 ; 18.3 : canaux de pistes du schéma 18 | aucun `DEFN`, ABI, bloc d'état ni protocole changé ; `LOOK_FLOATS` passe de 5 à 7 (décalage de texture), uniforme `u_uv_scroll` du shader de surface, sommets décalés au backend vanilla ; restent les maillons le long d'un tracé et les niveaux de détail de D6 |
| A202 | 2026-12-23 | ADR-217, tranche 5 : la bande en surface mobile, deux exemples chenillés | 5.26 : R-638 précisée (`ground_contact`, mot de drapeaux du `DEFN`, bande de chenille menée par `track.<nom>.speed`) ; 23.5 : R-1790, vingt et un exemples (`axion:example/crawler_excavator`, `axion:example/crawler_dumper`) ; 12.9 : T-1015 à T-1019 ; A.7 : CAP-61 et CAP-34 (M5b), CAP-78 | aucun `DEFN` nouveau (le mot de 4 octets à zéro de la section surfaces devient le mot de drapeaux, bit 0 `GROUND_FREE`), aucune ABI, aucun bloc d'état, aucun protocole changé ; schéma 18 : `moving_surfaces[].ground_contact` ; au natif, `ContactHooks` retire les points d'un collider sans sol contre le monde ; restent les maillons le long d'un tracé, les niveaux de détail et `idler.travel` (D6) |
| A305 | 2026-12-23 | ADR-217, tranche 6 : les maillons en instances, les niveaux de détail, `idler.travel` | 12.3 : R-1103 précisée (`band.link`, `pitch`, `link_distance`, `scroll_distance`, `idler.travel`) ; 12.9 : T-1062 à T-1064 ; 23.4 : R-1783, schéma 18 | aucun `DEFN`, ABI, bloc d'état ni protocole changé ; le maillon se dessine à l'image sur le tracé de la bande (`TrackPath`), les distances de niveau sont portées par `band` (écart avec D6, qui les mettait à `render`) ; les deux exemples portent des maillons |
| A306 | 2026-12-23 | ADR-217, tranche 6 : diagnostics, remorquage, ballasts | 12.3 : R-1103 précisée (`/axion tracks`, overlay `wheels` étendu aux chenilles) ; 12.9 : T-1061, T-1065, T-1066 ; `rename.tracks` sans objet (aucune clé NBT indexée par un nom de chenille) | aucun `DEFN`, ABI, bloc d'état ni protocole changé ; le tombereau d'exemple gagne un socket `attelage` ; aucun nouvel overlay |
| A307 | 2026-12-23 | ADR-217, tranche 6 : le repos du tombereau chenillé (T-415) | 12.3 : R-1103 précisée (`TRACK_ROLLING_FRICTION`, 0,03) ; 12.9 : T-1060, T-1067, T-1068 | aucun `DEFN`, ABI, bloc d'état ni protocole changé ; `EssaiPrediction` juge un engin à chenilles comme un engin à roues ; le plancher de roulement tient une pente de 1,7° et reste une valeur d'ingénierie non mesurée ; T-415 réussit aux six passes sur le tombereau, T-416 à cinq sur six (bond du monde prédit au départ, non résolu) |
| A320 | 2026-12-23 | ADR-168, précision : le monde prédit attend le terrain du client (défaut ouvert d'ADR-217, tranche 6) | 21.8 : R-1683 précisée (coupée faute de chunk au client, première volée de tuiles complète) ; 21.11 : T-1104, T-1105 | ni format, ni ABI, ni protocole, ni schéma, ni clé de configuration (A.3 inchangée) ; tout véhicule était touché : écart au départ de 2,57 m (tombereau chenillé), 0,48 m (hélicoptère), 0,31 m (roues) quand le chunk arrive après le véhicule |
| A360 | 2026-12-24 | ADR-223 D1 (choix recommandés, sous l'autonomie donnée par Killian) | 5.44 : R-719, le mode `trim` d'un axe et sa commande `reset`, T-1180, T-1182, T-1185, T-1188 ; 23.4 : R-1783, `definition-18.json` | ni ABI, ni protocole, ni format de sauvegarde : la position est une variable ; CAP-17, CAP-60 |
| A361 | 2026-12-24 | ADR-223 D3 | 12.8 : R-1116, les touches par défaut des commandes 9 à 16, T-1184 | au client seul ; un `options.txt` déjà écrit garde ses touches vides |
| A362 | 2026-12-24 | ADR-223 D2 | 12.8 : R-1129, la manette ou le manche du joueur, T-1181 à T-1183, T-1188 ; A.3 : section `[input]` d'`axion-client.toml` | aucun protocole : l'entrée portait déjà des nombres continus ; ni Minecraft 1.20.1 ni Forge 47 n'appellent GLFW pour une manette |
| A363 | 2026-12-24 | ADR-223 D4, point ouvert d'ADR-217 | 12.3 : R-1103, aucun palier du gouverneur sur `samples_per_gap`, T-1186 | le moteur ne change pas : le palier aurait changé la conduite selon la charge du serveur, mesuré |
| A364 | 2026-12-24 | ADR-223 D5, point laissé par ADR-214 tranche 4 | A.4 et 10.6 (R-1006) : `thruster.<n>.collective`, `.tilt_pitch`, `.tilt_roll`, T-1187 ; 23.4 : R-1783 | ni ABI ni protocole ; `thruster.<n>.rpm` n'est pas livrée : aucun rapport du natif ne porte le régime d'un arbre |
| A365 | 2026-12-25 | ADR-225 D1, défaut ouvert d'ADR-217 (choix recommandés, sous l'autonomie donnée par Killian) | 12.3 : R-1103 précisée, l'appui d'une rampe de chenille ; 12.9 : T-1194 à T-1196 | ni ABI, ni `DEFN`, ni bloc d'état, ni schéma ; défaut corrigé : un engin chargé sur une rampe avançait seul (3,59 m en 5 s sous 3 t) ; aucun vecteur d'or changé, T-343 et T-344 à seuils inchangés |
| A366 | 2026-12-25 | ADR-225 D2, défaut ouvert d'ADR-168 (choix recommandés, sous l'autonomie donnée par Killian) | 21.7 et 21.8 : R-1682 précisée, le seuil de téléportation suit la vitesse ; 21.11 : T-1197, T-416 précisé | aucune clé nouvelle : `net.snap_threshold` devient le plancher, sa description est complétée ; ni protocole ni format ; rien ne change jusqu'à 20 m/s |
| A367 | 2026-12-25 | ADR-212, précision : un véhicule rapide disparaissait de son client en vol (choix recommandés, sous l'autonomie donnée par Killian) | 5.30 : R-649, T-486 étendu, T-1198 à T-1200 | ni ABI, ni protocole, ni format, ni schéma, ni clé de configuration ; défaut corrigé et reproduit : hors de la zone où les entités tournent, le conducteur n'était plus emmené, et rien ne repartait |
| A368 | 2026-12-25 | ADR-226 : un monde qui se ferme rend ses assemblies | 22.4 : « dimension déchargée » précisée ; 23.2 : R-2411, T-1201 à T-1203 | ni ABI, ni protocole, ni schéma, ni format de sauvegarde, ni clé de configuration ; défaut corrigé : un monde fermé en cours de partie où un véhicule avait roulé n'était jamais ramassé (registre des corps du pont, `WeakHashMap` de l'index et des portages dont la valeur tient la clé) ; le client n'est pas jugé |
| A369 | 2026-12-25 | Killian, 2026-12-24 (`CLAUDE.md` du projet, commits `9e1f4441` et `eebe7e53`), consigné par ADR-227 D5 | 2 (boucle de travail obligatoire) : 2.2 et 2.4 précisées (build et tests sans jeu à chaque chantier), 2.6 ajoutée (le jeu se lance une seule fois par jalon, en recette unique, corrections en une vague) | ni code, ni ABI, ni protocole, ni schéma, ni format de sauvegarde, ni clé de configuration ; aucune règle affaiblie : aucun test n'est désactivé, la Definition of Done exige toujours ses essais en jeu |
| A370 | 2026-12-25 | recette de M5b (ADR-219, ADR-217, ADR-212, ADR-178 et ADR-168, précisions) : un pied posé relit son sol, un joueur factice est emmené sans chunks à suivre, ce qu'une assembly prédite porte repart des poses du serveur après une correction, la bande d'une chenille ne bute plus aux marches par ses bouts, ce que l'essai à deux processus juge d'un engin sur l'eau et d'une hélice à arbre | 5.30 : R-649 précisée, T-1205 ; 12.1 : R-1131 précisée, T-1204 ; 5.44 : R-717 précisée, T-1206 ; 5.26 : R-638 précisée, T-1207 ; 21.11 : T-415 et T-1104 précisés | ni ABI, ni protocole, ni schéma, ni format de sauvegarde, ni clé de configuration ; quatre défauts corrigés, reproduits avant : un marcheur au repos restait debout sur un sol cassé, et l'exception levée pour un `FakePlayer` coupait l'application des poses de tout le serveur pendant ce tick ; un véhicule arrêté avec un passager tressautait chez son conducteur, 24 à 28 mm par tick, 2 depuis ; un engin dont la bande a un collider ne montait aucune marche, 0,25 bloc compris |
| A371 | 2026-12-25 | ADR-202 D4 et D5 : la collision continue d'un corps rapide s'arrêtait sur les faces enfouies du sol et sur ce que le véhicule emporte | 5.30 : R-645 précisée, T-1208 ; 5.23 : R-614 précisée, T-1209 | ni ABI, ni protocole, ni schéma, ni format de sauvegarde, ni clé de configuration ; Rapier embarqué : correctif P8 (ADR-152) ; trajets inchangés au bit près sur un sol d'une seule tuile ; T-416 de l'avion et `PASSAGER` verts à deux processus, sans seuil changé |
| A372 | 2026-12-25 | ADR-214, précision : le pilote d'essai de l'avion d'exemple battait autour de son assiette et se posait bien ou mal selon l'instant | 21.11 : T-1210 | ni moteur, ni ABI, ni protocole, ni schéma, ni clé ; le juge du vol (−3 m/s, 30° de roulis, sans capoter) est inchangé, joué de trois départs au lieu d'un |
| A373 | 2026-12-25 | ADR-178, précision du même jour : le porté suit son corps au pas même (rapport d'un utilisateur de l'API) | 5.44 : R-716 et R-717 précisées ; 21.11 : T-1211 | ni ABI, ni protocole, ni schéma, ni format de sauvegarde, ni clé de configuration, ni signature d'API ; régression d'A260 corrigée à sa cause : une entité portée avait un tick de retard sur son corps, et un corps en chute libre ou rapide la perdait ; une téléportation lâche toujours ce qui est porté, une seule fois ; le pas du portage s'arrête aux blocs, où il enfonçait son porté |
| A374 | 2026-12-26 | ADR-227, réponses de Killian aux questions Q1 à Q5 (décisions réelles du 2026-12-26) | A.7 : CAP-116 affectée à M12 ; CAP-121 (registre de périphériques d'axe) ajoutée et affectée à M12 ; chantier 13 de M5b ouvert pour CAP-100, CAP-102 et CAP-107 | ni ABI, ni protocole, ni schéma, ni format de sauvegarde, ni clé de configuration, ni signature d'API ; R-2394 : plus aucune capacité sans jalon ; ADR-222 et ADR-224 acceptés ; un lot de correctifs précède la recette finale de M5b |
| A375 | 2026-12-26 | ADR-215, précision du même jour : le cercle de friction comptait une force latérale promise, non exercée | 12.4 : R-1076 nouvelle ; 12.9 : T-386 précisé | ni ABI, ni protocole, ni schéma, ni format de sauvegarde, ni clé de configuration, ni signature d'API ; défaut ouvert depuis A147 : tout véhicule à roues qui freine ou accélère en glissant de côté y gagne ; le deux-roues penché de 0,318 rad freine à 7,32 m/s² au lieu de 5,90 au premier tick ; les autres essais natifs impriment les mêmes valeurs au dernier chiffre ; le témoin de T-386, fait pour garder le défaut, juge désormais le cercle |
| A376 | 2026-12-26 | ADR-206 D5 et ADR-218, précisions du même jour : l'objet d'un véhicule sur un rail qui monte | 12.1 : R-1105 précisée ; 21.11 : T-1212 | ni ABI, ni protocole, ni schéma, ni format de sauvegarde, ni clé de configuration, ni signature d'API ; défaut ouvert depuis A298, joué pour la première fois : l'objet était refusé « no_room » |
| A377 | 2026-12-26 | ADR-218 et ADR-207 D1, précision du même jour : l'inverseur d'une rame qui change de monde | 12.1 : R-1105 précisée ; 21.11 : T-1213 | ni ABI, ni protocole, ni schéma, ni format de sauvegarde, ni clé de configuration, ni signature d'API ; le défaut nommé « au transfert de dimension » était entre deux grappes d'une même dimension : le changement de dimension de Minecraft passe par la sauvegarde, qui garde l'inverseur depuis A299 |
| A378 | 2026-12-26 | ADR-212, précision du même jour : un engin autonome avance loin de tout joueur (CAP-97) | 5.23 : R-612 précisée ; 5.30 : R-646 précisée ; 21.11 : T-1214 à T-1217 ; A.7 : CAP-97 | ni ABI, ni protocole, ni schéma, ni format de sauvegarde, ni clé de configuration, ni signature d'API ; défaut mesuré : endormi à 128,6 blocs du seul observateur, sa route chargée devant lui ; et, très haut, tenu sans fin au bord du dernier chunk chargé |
| A379 | 2026-12-26 | ADR-183, précision du même jour : un conducteur ne perd plus son véhicule au chargement (`adr183_leConducteurSuitSonVehiculeAuLoin` intermittent) | 5.30 : R-646 précisée ; 21.11 : T-1218 | ni ABI, ni protocole, ni schéma, ni format de sauvegarde, ni clé de configuration, ni signature d'API ; défaut du moteur mesuré : le ticket de chunks du joueur arrive jusqu'à plus de 40 ticks après une téléportation, le ticket de Minecraft expire à 5, le chunk et l'assembly se déchargent et le conducteur descend ; une assembly qui porte un joueur renouvelle un ticket de rayon 2 sur son chunk à chaque tick |
| A380 | 2026-12-26 | ADR-229 (chantier 13 de M5b, ouvert par Killian ; choix recommandés, sous son autonomie) : le réservoir largable | 3.17 : `SET_ATTACHMENT_FEEDS`, `AttachmentFeed` ; 12.5 : R-1079, R-1084 précisée (`energy.<nom>.feed`) ; 21.11 : T-1220 à T-1223 ; 23.4 : R-1783, `energy.stores[].feed` au schéma 18 ; A.7 : CAP-102 tenue ; frontières : opcode 136, ABI 78 | ni protocole, ni `DEFN`, ni `SIM_OUT`, ni bloc d'état, ni sauvegarde, ni clé de configuration ; `max_fill_rate` borne séparément les attaches et l'API ; coût mesuré au natif (ADR-229) |
| A381 | 2026-12-26 | ADR-211, précision du 2026-12-26 (chantier 13 de M5b) : le compte exact de CAP-107 | 21.11 : T-1224 ; A.7 : CAP-107 reste en cours, avec ce qui est prouvé, mesuré et ce qui manque | aucun contrat, format, ABI, protocole ni code du moteur changé |
| A382 | 2026-12-26 | ADR-228 (chantier 13 de M5b, ouvert par Killian ; choix recommandés, sous son autonomie) : les roues escamotables, CAP-100 | 12.2 : R-1077 ; 12.9 : T-1225 à T-1232 ; 22.2 : `axion:retractions` ; A.4 : `wheel.<n>.retraction` ; A.7 : CAP-100 tenue ; ADR-173 D1 tenu aussi par un véhicule endormi (T-1232) | ABI 79 : opcodes `SET_WHEEL_RETRACTS` (134) et `SET_RETRACTIONS` (135) ; bloc d'état 16 ; `SIM_OUT` 24 ; protocole `AXION-40`, descripteur d'états 25 ; schéma 18 et NBT 9 vivants, clés facultatives ; aucun octet ni calcul de plus sans roue escamotable |
| A383 | 2026-12-27 | ADR-211, précision du 2026-12-27 (chantier 13 de M5b) : la grande vitesse jouée par un vrai client et le coût des bornes, CAP-107 ; ADR-229, précision : le film du largage en vol, CAP-102 | 21.11 : T-1233 à T-1235 ; A.7 : CAP-107 reste en cours, avec ce qui est mesuré (la prédiction tient à 100 m/s, se coupe de 160 à 350 m/s faute du chunk au client) ; CAP-102 filmée | aucun contrat, format, ABI, protocole ni code du moteur changé : un banc à deux processus, un banc JMH, un film et deux definitions de test |
| A384 | 2026-12-27 | ADR-212, précision du 2026-12-27 (le chunk prêt à partir et à faire tourner l'engin avant qu'il n'arrive) ; ADR-211, précision : CAP-107 instruite, le retard est au serveur | 12.2 : R-646 précisée ; 21.11 : T-1233 (résultats), T-1236 à T-1239 ; A.7 : CAP-107 reste en cours, la prédiction se coupant encore de 7 à 45 ticks par vol de 160 à 350 m/s | un joueur à bord, ticket du couloir au niveau 32 au lieu de 33, 31 pour les colonnes que l'engin traverse ; `requests_per_tick` et `pending_per_dimension` croissent avec la vitesse au-delà de 100 m/s ; ni format, ni ABI, ni protocole changés |
| A385 | 2026-12-27 | ADR-168, précision du 2026-12-27 : la prédiction se coupe sur la latence du lien, pas sur l'attente d'une rafale dans la file du siège (défaut intermittent T-415 de la citerne) | 21.8 : R-1683 précisée ; 21.11 : T-1240 | aucun contrat, format, ABI ni protocole changé : la correction portait déjà la profondeur de la file ; `net.prediction_max_ping` reste à 400 ms |
| A386 | 2026-12-27 | ADR-167, précision du 2026-12-27 : un contrôleur qui lit son corps n'est plus coupé pour le travail du moteur (défaut bimodal de `--luge --forces`) | 23.3 : R-1770 précisée ; 21.11 : T-1241 | aucun contrat, format, ABI ni protocole changé ; `vehicle.controller_budget_ns` reste à 50 µs |
| A387 | 2026-12-27 | ADR-183, précision du 2026-12-27 : le juge du verdict GEL confondait les rejeux du gel et ceux de la réouverture | 21.11 : T-1242 | aucun code du moteur changé ; le verdict exige maintenant zéro rejeu pendant le gel, au lieu d'un admis |
| A388 | 2026-12-27 | ADR-212 et ADR-168, précisions du 2026-12-27 (l'horloge du serveur et la cadence des entrées à grande vitesse) ; ADR-211, précision : CAP-107 | 5.30 : R-2412, R-646 précisée ; 21.8 : R-2413 ; 21.11 : T-1233 (résultats), T-1270 à T-1276 ; A.3 : défauts de `world.trajectory.chunks_per_vehicle` (64 → 192) et `chunks_per_dimension` (256 → 768) ; A.7 : CAP-107 reste en cours, 350 m/s ne tenant pas à chaque passe | ni format, ni ABI, ni protocole, ni schéma, ni signature d'API ; un fichier `axion-server.toml` déjà écrit garde ses valeurs ; deux ouvertures d'accès à des membres de Minecraft, sans rien y modifier |
| A389 | 2026-12-28 | ADR-212, précision du 2026-12-28 : un engin lent conduit par un joueur ne prend plus la génération aux autres engins | 5.30 : R-646 précisée, tests ; T-487 précisé (il attend tous les voisins de son départ avant de relever le bord du terrain) ; 21.11 : T-1277 à T-1279 ; A.7 : CAP-97 | ni format, ni ABI, ni protocole, ni schéma, ni clé de configuration, ni signature d'API ; au-delà de 100 m/s, les tickets d'un engin conduit ne changent pas (CAP-107) ; défaut corrigé, introduit par A384 ou A388 (non départagé) : ces niveaux se demandaient d'avance même pour un engin arrêté |
| A390 | 2026-12-28 | ADR-168, précision du 2026-12-28 : le juge de T-415 comparait deux mondes à deux instants, et lisait le balancement de l'eau comme une réponse (défaut intermittent T-415 du sous-marin) | 21.11 : T-415 précisé, T-1280 à T-1282 | aucun code du moteur changé ; aucun seuil changé (0,04 mm, 5 mm, un pas d'écart, un et deux ticks) ; un engin que l'eau balance est jugé sur vingt pas au lieu de deux |
| A391 | 2026-12-28 | ADR-212, précision du 2026-12-28 (suite) : une vitesse imposée par un mod ne rompt plus l'attente de R-649 | 5.30 : R-649 précisée, tests ; 21.11 : T-1290, T-1291, T-1278 joué à 20 ticks par seconde ; A.7 : CAP-97 | ni format, ni ABI, ni protocole, ni schéma, ni clé de configuration, ni signature d'API (la description de `setLinearVelocity` et de `setAngularVelocity` est complétée) ; défaut corrigé : la demande du mod écrasait l'arrêt, l'engin entrait dans un chunk absent, y perdait son corps et ne demandait plus sa trajectoire |
| A392 | 2026-12-28 | ADR-207, précision du 2026-12-28 : l'échelle effective rapportée d'une assembly retombe à 1 quand son réglage propre est retiré ou exempté dans un monde que plus rien ne juge, ou quand elle dort (défaut rapporté par un projet utilisateur, CAP-117, A181) | 3 : R-102 précisée ; 21.11 : T-1292 à T-1295 | aucun code du pas ne change : `effective_scales` ne se lit que pour le rapport (`BodyEnvironment`, `Assembly.distanceScale()`) ; ni format, ni ABI, ni protocole, ni schéma, ni clé de configuration, ni signature d'API ; défaut corrigé : après le retrait de la dernière échelle propre d'une dimension sans échelle, `Assembly.distanceScale()` gardait l'ancienne valeur (4 lu au lieu de 1) |
| A393 | 2026-12-29 | ADR-230 (demande de Killian du 2026-12-29 ; choix recommandés, sous son autonomie) : piloter à la souris, libre ou dans un cercle, à côté du clavier, au choix du créateur siège par siège | 12.8 : R-1132 ; 21.11 : T-1296 à T-1306 ; 23.4 : R-1783, `seats[].mouse` au schéma 18 ; A.3 : `[input]`, quatre clés `stick_*` ; A.7 : CAP-122 ajoutée et tenue | ni ABI, ni opcode, ni message, ni protocole, ni `DEFN`, ni bloc d'état, ni sauvegarde ; deux touches de plus (`Z`, `V`) ; aucun client réel n'a encore joué ces modes |
| A394 | 2026-12-29 | ADR-231, audit 9, ouverture de M6 (choix recommandés, sous l'autonomie donnée par Killian) | 37.2 : bloc M6 complété (C-35, que la table des composants y affecte déjà ; essais T-820 à T-828 et T-910 à T-913, renvois T-431, T-493, T-908, T-950 et T-963, B-24 et B-25), et les parts de ses essais qui attendent M7 nommées (T-808b, rupture de T-838, `break_joint`, `detach_part` et `spawn_debris` de T-845) ; bloc M7 : T-951 à T-953 ; 5.27 : les essais de C-35 sont T-836 à T-849 (T-340 à T-349 appartiennent à d'autres composants) ; A.7 : CAP-123 à CAP-131 inscrites, jalons proposés, CAP-21 précisée | aucun code, aucune frontière ; les règles que l'audit juge à corriger (5.33, R-673, R-1180, R-1211, R-1272, 14.4, 21.6, 22.3) le seront par l'ADR de leur chantier ; A393 et CAP-122 sont réservés à un autre lot |
| A395 | 2026-12-29 | ADR-232, chantier 0 de M6 (choix recommandés, sous l'autonomie donnée par Killian) : le contrat commun de l'impact et du champ | 3.12 : `last_seq` ; 3.13 : tangente, `E_def`, `sigma`, `R_eff` et auteur, R-221 précisée ; 4.4 : R-272, `DEFORM_IN` réservé ; 4.6 : R-291 (empreinte par région, signature d'`axion_deform_digest`), R-292 ; 5.33 : `seq` après l'agrégation, R-670 ; 14.4 : entrées ; 21.6 : format d'impact remplacé, R-1675 à R-1677 ; 21.9 : R-1693 ; 21.11 : T-1320 à T-1329 ; 22.2 et 22.3 : énergie et pas en `f32`, `last_seq` | aucun numéro vivant ne change (ABI 79, `AXION-40`, NBT 9, rien n'écrivant encore ces clés) ; schéma 1 pour `IMPACT_IN`, `DEFORM_OUT` et `DEFORM_NET` ; crate `ax-net` ; numéros de M6 réservés dans ADR-232 ; aucun comportement en jeu |
| A397 | 2026-12-29 | ADR-234 (chantier 1 de M6, CAP-128 ; choix recommandés, sous l'autonomie donnée par Killian) : le compilateur de déformation, les grandes pièces et le réseau structurel | 5.15 : plafond de `max_disp` d'une coque, hiérarchie de parts acyclique ; 5.21 : pavage (3b), formule de rigidité de bord corrigée, `no_deform`, octets compilés et `max_regions` (13), R-592 précisée, FM-12 ; 6.4 : options effectives ; 7.3 : disposition de `DEFM` et `STRC`, conteneur 1.2 ; 8.2 : annotations de déformation ; 14.3 : R-1211 pour une coque ; 15.1, 15.3, 15.7 : réseau à boucles, T-850 ; 21.11 : T-1330 à T-1339 ; A.7 : CAP-128 tenue côté compilation | compilateur 16 → 17 (les assets se recompilent) ; conteneur A3D 1.1 → 1.2 (sections `DEFM`, `STRC` écrites, jamais auparavant) ; `E-8010` et `E-8011` employés tels que l'annexe les déclare ; `VERSION_MINOR` 2 ; aucune ABI, aucun protocole, aucun schéma de definition ; `ax-model` : `HullBindingDesc`, `SeamNodeDesc`, `StructuralPartDesc`, drapeau `TILED` ; n'écrit ni moteur de déformation, ni rendu, ni réseau ; le test T-800 du validateur qui figeait le quart est corrigé avec sa raison ; A395, A393 et A396 sont d'autres lots |
| A396 | 2026-12-29 | ADR-233 (chantier 11 de M6, CAP-130 ; choix recommandés, sous l'autonomie donnée par Killian) | 5.30 : R-649 complétée (la lecture `terrainAhead`), tests T-1310 et T-1311 ; 21.11 : T-1310, T-1311 ; A.7 : CAP-130 tenue | API : `Assembly.terrainAhead`, `Assembly.MAX_TERRAIN_HORIZON`, `Assembly.MIN_TERRAIN_SPEED`, `TerrainAhead` (méthode `default`, `@Experimental`, rien de retiré) ; ni format, ni ABI, ni protocole, ni schéma, ni clé de configuration ; la garde de R-649 ne change pas d'un verdict (`TerrainGuard.leavesFollowed` interroge la marche que la lecture partage) ; le GameTest T-1311 n'est pas joué avant la recette de M6 ; A395 et A393 sont réservés à d'autres lots |
| A398 | 2026-12-29 | ADR-235 (chantier 2 de M6, C-41, CAP-125 et CAP-126 ; choix recommandés, sous l'autonomie donnée par Killian) | 5.33 : énergie = travail des impulsions sur le tick, partage entre les deux côtés, R-673 (1 GJ), appuis sans collider, auteur, métriques ; 13.5 : R-1180 (équilibre) ; 21.11 : T-1340 à T-1359 ; budgets et A.3 : `damage.max_impact_energy`, `damage.crush_speed`, `damage.author_memory_s` ; A.7 : CAP-125, CAP-126 | `SIM_OUT` 24 → 25 (section des impacts), `SIM_IN` 137 `SET_IMPACT_AUTHOR` (138 à 144 rendus) ; ABI laissée à 79 : aucun numéro n'était réservé ; ni format, ni protocole ; masse effective des événements corrigée ; `IMPACT_IN` se lit au chantier 3 ; contradiction avec R-1053 signalée, non tranchée ; rien n'est joué en jeu avant la recette de M6 |
| A336 | 2026-12-24 | ADR-219, tranche 10 (choix recommandés, sous l'autonomie donnée par Killian) : un marcheur garde ses pattes | 12.1 : R-1131, R-1128 précisée ; 12.9 : T-1133 précisé, T-1170 à T-1175 ; 22.2 : `axion:v` 9, `axion:legs`, `axion:leg_names`, `axion:leg_gait` ; `rename.legs`, `rename.gaits` | frontières : ABI 75, `SIM_OUT` 23, opcode 133 (`RESUME_LEGS`), protocole `AXION-39`, `persistence-9.md` ; ni `DEFN` (14), ni bloc d'état (15), ni numéro de schéma de definition (18, non publié, où entrent les deux renommages) ; défauts corrigés : un pied posé se reprenait sous la hanche au plat, le monde prédit lisait direction et pédales sans la quantification du serveur, et la vue du véhicule prédit n'avait pas ses pattes |
| A352 | 2026-12-24 | ADR-168, précision : ce que T-415 juge d'un hélicoptère, l'appui sur une machine chargée, la charge portée prédite | 21.8 : R-1683 précisée (une correction qui n'acquitte aucune entrée neuve ne compte pas) ; 21.11 : T-415 précisé, T-1190 à T-1193 ; A.7 : CAP-34 | ni format, ni ABI, ni protocole, ni schéma, ni clé de configuration (la description de `net.prediction_max_corrections` est complétée) ; défaut corrigé : des corrections reçues d'un coup après un calage du client coupaient la prédiction ; les seuils de T-415 ne changent pas |
| A351 | 2026-12-24 | ADR-209, tranche 7, décidée par Killian : l'azimut d'un occupant debout, relatif à son siège | 12.10 : R-1119 précisée ; 21.4 : `C2S_Azimuth` ; 21.5 : R-1668, R-1662 précisée, l'entrée porte les azimuts, ses drapeaux passent de u16 à varint ; 21.9 : R-1690, les azimuts comptés avec les places portées ; 21.11 : T-1150 à T-1155 | frontière : protocole `AXION-38`, descripteur 24 ; ni ABI, ni `DEFN`, ni bloc d'état, ni schéma, ni sauvegarde, ni clé de configuration ; défaut corrigé : vu d'un autre client, un occupant debout tournait de 143° en une image au passage d'un pôle |
| A350 | 2026-12-24 | ADR-212, précision : T-465 rouge par moments à la CI, cause trouvée (un coup de marteau que la garde de R-648 arrête ne repart pas) | 5.30 : R-646 (T-465 pédale tenue, T-1106), R-648 précisée (la vitesse perdue n'est pas rendue) | ni format, ni ABI, ni protocole, ni schéma, ni clé de configuration ; le moteur ne change pas : le rouge est reproduit à la décimale de la CI (JVM à 2 processeurs partagés, un fil de génération), l'arrêt de la garde est voulu, l'essai donnait la vitesse d'un coup et ne la rendait jamais |
| A245 | 2026-12-23 | ADR-213, tranche 6 (chantier 6 repris, défaut ouvert de la tranche 1 bis) | 5.30 : R-642 précisée — surface tenue à l'épaisseur que le pas résout ; T-378 et T-385 balaient des plaques légères à 1/30 s | ni format, ni ABI, ni protocole, ni schéma ; défaut mesuré : 0,365 m/s entretenus à 50 kg/m³ et divergence à 20 kg/m³ (3 × 0,1 × 3 m, 1/30 s), levé sans poussée implicite ; `κ` = 2, choisi par balayage natif de 120 cas |
| A246 | 2026-12-23 | ADR-213, tranche 6.2 : le safran et les barres de plongée dans l'eau (D5) | 5.30 : R-1004 précisée — la loi à incidence porte dans le fluide où elle est, à sa densité ; le sous-marin d'exemple a deux barres de plongée et un gouvernail | ni format, ni ABI, ni protocole, ni schéma ; le moteur ne change pas (la loi lisait déjà le milieu) : quatre essais natifs le jugent (portance à 5 % de la formule, rapport des densités à 10 %, décrochage) |
| A247 | 2026-12-23 | ADR-213, tranche 6.3 : la poussée vectorielle d'un propulseur sans second corps (D5), CAP-119 | 5.30 : R-1097 précisée — `propulsion.thrusters[].gimbal` (schéma 18), opcode `SET_GIMBALS` (97), ABI 70 ; A.7 : CAP-119 | ni bloc d'état, ni `SIM_OUT`, ni protocole, ni nouveau schéma (le 18 est vivant) ; le canot d'exemple perd son propulseur de lacet et vire par son hélice ; l'angle ne se mène que par une entrée du conducteur |
| A248 | 2026-12-23 | ADR-213, tranche 6.4 : le contact d'une coque avec l'eau, déclencheur des effets d'eau (CAP-84) | 23.2 : `AssemblyListener.fluidContact` et `FluidContact` (API `@Experimental`) | ni ABI, ni opcode, ni protocole, ni schéma ; le contact est le passage de la part immergée par 0, sans seuil ; l'effet, la gerbe et le sillage restent à M9b et après la 1.0 |
| A275 | 2026-12-23 | ADR-209, tranche 6 (clôture du chantier 4 de M5b : la grille D7, la tête et le roulis des étiquettes) | 12.10 : R-1118, l'orientation de la caméra (étiquettes, particules, écoute) est refaite des trois angles de la vue et le lacet d'un véhicule se lit sur son haut à la verticale, T-1102, T-1103 ; R-1119 et R-1123, la tête regarde le long du regard dans le repère du corps dessiné, un autre client voit un occupant assis passer les pôles, T-1100, T-1101 ; 23.5 : `axion:example/plane` et `axion:example/helicopter` déclarent une vue solidaire de cockpit et une de poursuite | aucun schéma, `DEFN`, ABI, opcode, protocole ni format persistant changé ; client seul, le dessin et la caméra seuls ; la définition des deux exemples gagne deux vues sans changer sa physique |
| A185 | 2026-12-23 | ADR-214, tranche 4 (choix recommandés, sous l'autonomie donnée par Killian) | 10.6 : l'hélice d'air et le rotor, R-1006 (densité de l'air au node, `inlet_curve`, cyclique, effet de sol, autorotation) ; 12.9 : T-1030 ; 23.4 : R-1783, `definition-18.json` (clés `rotor` et `inlet_curve` d'un propulseur) ; 23.5 : R-1790, vingt-quatre definitions de démonstration, `axion:example/helicopter` ; A.7 : CAP-91 tenue, CAP-17 tenue pour la propulsion hors roues ; frontières : opcode `SET_ROTORS` (73), ABI 71 ; `DEFN`, bloc d'état et `SIM_OUT` inchangés | ni protocole ni NBT : le rotor se relit de la definition et de la source de son cyclique ; les sources `thruster.<n>.collective`, `tilt_pitch`, `tilt_roll` et `rpm` ne sont pas faites (le collectif est `ratio`) ; aucune clé de configuration nouvelle (A.3 inchangée) |
| A186 | 2026-12-23 | ADR-214, tranche 6 (choix recommandés, sous l'autonomie donnée par Killian) | 10.6 : la température du moteur et des propulseurs et l'aspiration, R-1007 (`thermal`, `intake`, sauvegarde par nom, écouteur d'ingestion) ; 12.9 : T-1031 ; 23.4 : R-1783, `definition-18.json` (clés `thermal` d'un moteur ou d'un propulseur, `intake` d'un propulseur) ; A.3 : `physics.intake_max_entities` ; A.4 : `engine.temperature`, `thruster.<n>.temperature`, `thruster.<n>.ingested` ; A.7 : CAP-92 et CAP-93 tenues ; frontières : opcode `SET_TEMPERATURES` (74), ABI 72, `DEFN` 13, bloc d'état 14, `SIM_OUT` 21 | pas de protocole nouveau ; NBT : clé `axion:temperatures` (une montgolfière gardait sa température au natif sans l'écrire : défaut corrigé) ; pas de dégâts d'aspiration (CAP-94, M7) ; le renommage de CAP-38 ne migre pas les clés de températures |
| A187 | 2026-12-23 | ADR-214, tranche 7 (choix recommandés, sous l'autonomie donnée par Killian) | 10.6 : le sillage des corps qui traînent, R-1008 (`aero.wake`, plafond, composition) ; 12.9 : T-1032 ; 23.4 : R-1783, `definition-18.json` (clé `aero.wake`) ; A.3 : `physics.wake_max_per_body` ; A.4 : `body.wake` ; A.7 : CAP-90 tenue ; frontières : `DEFN` 14, `SIM_OUT` 22, ABI 73 | pas d'opcode, pas de bloc d'état, pas de protocole nouveau ; sillage par défaut sur tout véhicule qui traîne (Q5, recommandé) : 0,3 à son départ, valeur de départ non mesurée ; non prédit chez un client pour les véhicules voisins (point 2 non vérifié) |
| A188 | 2026-12-23 | ADR-214, tranche 8 (choix recommandés, sous l'autonomie donnée par Killian) | 10.6 : larguer et lancer depuis un porteur, R-1009 (`SET_PAIR_EXCLUSION`, `Release`, `Launch`) ; 12.9 : T-1033 ; 23.x : `Attachments.detach(socket, Release)`, `AssemblyService.spawn(…, Launch)` ; A.7 : CAP-98 tenue ; frontières : opcode 75, ABI 74, bloc d'état 15 | pas de `DEFN`, de `SIM_OUT` ni de protocole nouveaux ; marge 0,5, 5 ticks dégagés, 200 ticks au plus : valeurs de départ, non mesurées ; la vitesse du point part du repère du corps racine (l'écart avec le centre de masse n'est pas compté) ; l'impulsion d'un lancer est une vitesse ajoutée (m/s), la masse d'une assembly à naître n'étant pas connue |
| A260 | 2026-12-23 | ADR-216, précision du 2026-12-23 : les corps commandés qui portent, et le corps statique seul (points ouverts 2, 4, 6 et 9) | 5.41 : R-702 précisée, tout corps identifié est rapporté, statique seul compris ; R-1790 : vingt-sept exemples (`loading_dock`) ; 5.26 : T-1034 ; A.7 : CAP-77 et CAP-78 | ni ABI, ni opcode, ni `DEFN`, ni `SIM_OUT`, ni protocole, ni schéma : le corps rapporté a le format de tous les autres ; 5.44 : R-717 précisée, une entité ne reste plus enfoncée dans un corps qui descendait et s'arrête ; un joueur porté que l'on téléporte lâche son support (`net.carry_tolerance`) ; T-950 à T-953 (porte choquée, grippée, arrachée) attendent M6 et M7 |
| A261 | 2026-12-23 | ADR-216, essais à deux processus joués (point ouvert 1 clos) | A.7 : CAP-77 et CAP-78 | aucun format, ABI, protocole ni schéma : un relevé d'essais |
| A290 | 2026-12-23 | ADR-123 §10, précision ; défaut du film de la rame (FM-22 « assembly #0 agitée sur place », deux essais sur quatre) | 5.27 : FM-22 ne juge ni n'amortit un proxy (R-614) ; 12.9 : T-1035 | ni format, ni ABI, ni protocole ; cause prouvée : le proxy du joueur, reposé par position, marchait à 4,3 m/s contre une rame à 4,2 m/s — 5,5 blocs de chemin pour 2 cm de net —, et toute la rame était amortie ; un corps simulé agité reste jugé |
| A291 | 2026-12-23 | ADR-150 D6, précision ; défaut du film de la rame (pieds 3 cm sous le sol) | 21.5 : la rotation passe de 32 à 48 bits, zéro exact ; 12.9 : T-1036 ; frontière : descripteur 23, protocole `AXION-37` | deux octets de plus par rotation envoyée ; l'ancien codage ne savait pas dire zéro : une assembly à plat se lisait tournée de 1,4 mrad par axe, 3 cm à 20 blocs de l'origine |
| A292 | 2026-12-23 | ADR-218, tranche 6 (choix recommandés sous l'autonomie donnée par Killian) | 12.1 : R-1106 précisée, les voies des modèles au monde prédit ; 12.9 : T-1037 à T-1043 | ni ABI, ni opcode (`SET_RAIL_TRACK` suffit), ni message : une donnée d'entité de plus ; l'essai à deux processus n'est pas joué (EULA du serveur dédié non acceptée) |
| A293 | 2026-12-23 | ADR-218 D5, précision ; défaut trouvé par T-1043 (wagon `gravity` posé dans une pente, déraillé au premier sous-pas) | 12.1 : R-1106, plancher de charge du rapport de déraillement ; 12.9 : T-1044 | ni format, ni ABI, ni protocole ; mesuré au premier sous-pas : charge 3·10⁻¹⁰ N, effort de côté 0,012 N ; un essieu délesté sous un effort de côté réel déraille toujours |
| A294 | 2026-12-23 | ADR-154, précision ; T-478 rouge à la CI depuis A291 | 19.13 : T-478, les copies dorment et ne bougent plus avant la première image, et le banc juge aussi qu'aucune ne bouge entre les deux | essai seul, moteur inchangé ; cause mesurée : 200 cubes posés éveillés se tassent une cinquantaine de ticks, et 19 tournaient encore de 4,3·10⁻⁵ entre les deux images, un pas de la rotation sur 48 bits que l'ancien codage arrondissait |
| A295 | 2026-12-23 | ADR-218 D9, précision ; essai à deux processus `prediction.py --rails` | la voie qu'une autre assembly porte est au monde prédit dès la montée, avant que le serveur ait acquitté une entrée ; le monde prédit ne s'ouvre qu'une fois compilées les assemblies à portée des proxies (R-1683, ADR-168 D8 ; l'attente des chunks est à A320) ; T-415 d'un engin sur rails se juge sur l'avancée vers son avant | défaut mesuré : à la montée, 1,85 bloc et 0,34 rad d'écart à la première correction |
| A296 | 2026-12-23 | ADR-158 D2, ADR-178 D4, ADR-218, précision ; essais à deux processus `portage.py --rame` et `--rame-assis` | 5.44 R-794 : le serveur vise dans le monde que le joueur voit, l'œil d'un passager suit son siège ; T-1047 | défaut mesuré : à 6 m/s, aucun clic ne tombait sur son bouton, assis (œil un tick en arrière, 0,30 bloc) comme debout (poses du serveur en avance de 5 ticks) ; puis, assis dans une courbe à 100 ms, 3 clics manqués sur 10 : le retard estimé valait 7 ticks, le bouton n'était atteint qu'à 4, 5 ou 6 |
| A297 | 2026-12-23 | ADR-218, décision de Killian du 2026-12-23 (option 1) | 5.44 R-794, schéma 18 : `seats[].buttons` ; T-1045, T-1046 ; A.7 : CAP-120 | clé facultative, une definition sans elle se comporte comme avant ; ni ABI, ni protocole |
| A298 | 2026-12-24 | ADR-218, tranche 8 ; trois défauts ouverts de la tranche 7 (la pose sur une pente, le heurtoir d'un wagon court) | 12.1 : R-1105, `PLACE_ON_RAIL` aligne l'assembly sur la voie, le heurtoir pousse au centre de masse ; 12.9 : T-1160, T-1161, T-1163 | ni format, ni ABI : la pose et le heurtoir sont du natif seul ; la décélération du heurtoir reste 20 blocs/s², aucun seuil changé |
| A299 | 2026-12-24 | ADR-218, tranche 8 ; l'inverseur de la traction et le `rename` d'un bogie | 12.1 : R-1105, l'inverseur sauvegardé et `migrations[].rename.bogies` (schéma 18, sans nouvelle version) ; 12.9 : T-1162, T-1164 ; schéma de persistance 8 : `axion:bogies` | ABI 76 : opcode `SET_RAIL_REVERSE` (115), drapeau `REVERSE` du rapport d'un bogie ; clé facultative de la sauvegarde, un lecteur d'avant la réécrit et l'ignore (R-1710) ; ni `DEFN`, ni bloc d'état natif, ni protocole |

---

---

# ANNEXES

## ANNEXE A.1 — Codes d'erreur

| Code | Domaine | Cause | Effet | Remède |
|---|---|---|---|---|
| `E-1001` | bootstrap | Forge hors plage | `DISABLED` | installer Forge 47.x supporté |
| `E-1002` | bootstrap | ABI incompatible | `DISABLED` | réinstaller le JAR complet |
| `E-1003` | natif | SHA-256 invalide | `DISABLED` | retélécharger |
| `E-1004` | natif | double initialisation | refusé | défaut interne |
| `E-1010` | forge | hook désactivé après 5 échecs | fonctionnalité réduite | consulter le log |
| `E-1011` | véhicule | contrôleur de véhicule désactivé : `vehicle.controller_strikes` fautes consécutives, dépassements de `vehicle.controller_budget_ns` ou exceptions (ADR-167 D9) ; de même un widget du tableau de bord, vingt fautes au-delà de `hud.widget_budget_ns` (ADR-170 D6) | désactivé pour la session sur tous les véhicules, qui roulent sans ses sorties ou s'affichent sans lui ; le message le nomme ainsi que son mod | corriger le contrôleur ou le widget, ou relever le budget |
| `E-1012` | contenu | écouteur d'un mod (sièges, interactions, attaches, données envoyées), source ou canal d'un mod désactivés : `content.listener_strikes` fautes de suite (ADR-174 D1, amendement A25 ; attaches : précision d'ADR-171 du 2026-11-25 ; sources et canaux : R-1451 et R-1452, données : R-1667, amendement A42) | désactivé pour la session ; les gestes ont lieu sans l'écouteur, la source vaut 0, le puits du canal ne reçoit plus rien ; le journal nomme son mod |
| `E-1050` | arrêt | thread non terminé | abandon | rapporter avec le dump |
| `E-2000` | runtime | panic capturée | opération annulée | rapporter |
| `E-2001` | runtime | handle invalide | refusé | défaut interne |
| `E-2002` | ffi | tampon invalide ou périmé | refusé | défaut interne |
| `E-2003` | runtime | ressource réclamée par le GC sans libération | fuite comptée | rapporter |
| `E-2004` | mémoire | budget natif dépassé | déchargement puis refus | augmenter le budget ou réduire le contenu |
| `E-2010` | runtime | quaternion non normalisable | rejeté | corriger l'asset |
| `E-2020` | physique | trimesh sur body dynamique | assembly refusée | utiliser `auto_convex` |
| `E-2030` | physique | état non fini | body restauré, sommeil forcé | signaler le scénario |
| `E-3001` | assets | asset requis indisponible au démarrage | definitions désactivées | vérifier le resource pack |
| `E-3002` | assets | URI externe ou chemin sortant | refus | embarquer les ressources |
| `E-3003` | assets | extension glTF requise non supportée | refus | réexporter |
| `E-3004` | assets | format d'image non supporté | texture refusée | convertir en PNG |
| `E-3005` | assets | source trop volumineuse | refus | réduire |
| `E-3006` | assets | texture > 4096² | refusée | réduire |
| `E-3007` | assets | section A3D corrompue | asset invalidé | vider le cache |
| `E-3008` | assets | version majeure A3D inconnue | refus | recompiler |
| `E-3009` | assets | annotation incohérente | refus | corriger les `extras` |
| `E-3010` | assets | collision d'identifiant | refus | renommer |
| `E-3020..E-3060` | assets | violations de validation | refus | corriger le modèle |
| `E-4001` | rendu | échec de compilation de shader | bascule vanilla | rapporter le log GL |
| `E-4002` | rendu | pool de pages de déformation saturé | instances non déformées cette frame | réduire la qualité |
| `E-5001` | réseau | paquet invalide | ignoré | rapporter si récurrent |
| `E-5002` | réseau | lot d'impacts invalide | ignoré, instantané demandé | rapporter si récurrent |
| `E-6001` | persistance | blob personnalisé trop grand | non écrit | réduire |
| `E-6002` | persistance | blob d'assembly au-delà du plafond | sous-échantillonnage puis abandon d'usure/décalques | augmenter le plafond |
| `E-7001` | definitions | definition invalide | refusée | corriger le JSON |
| `E-7002` | definitions | node physique sous parent animé | refusée | revoir la hiérarchie |
| `E-7003` | definitions | schéma inconnu | refusée | mettre à jour |
| `E-7010` | paramètres | écriture de variable refusée : un paramètre qu'elle règle sortirait de ses bornes, ou un modificateur actif deviendrait inactif (ADR-167 D2, D4) | la variable garde sa valeur ; au journal, une par seconde au plus | retirer le modificateur en conflit, ou élargir `tuning.ranges` |
| `E-7011` | paramètres | modificateur relu ou repris que les bornes de la definition refusent, ou qui vise un paramètre qu'elle n'a plus ; contrôleur de véhicule relu qu'aucun mod n'enregistre plus (ADR-167 D7) | gardé posé mais inactif, journalisé | le retirer, élargir `tuning.ranges`, ou rendre le mod du contrôleur |
| `E-7012` | sauvegarde | état sauvegardé d'une assembly restauré en partie : un corps ou un joint que la definition n'a plus, ou qu'elle a de nouveau ; ou un état d'avant les noms (schéma 5) rapproché par ses index (ADR-175 D2) ; contenu gardé d'une réserve d'énergie ou usure d'une roue que la definition n'a plus (ADR-182 D6, ADR-176 D4) | le reste est restauré ; ce qui manque repart de sa pose de repos, ce qui a disparu est perdu, chacun nommé, une fois par assembly | rétablir l'élément nommé dans la definition, ou accepter la perte |
| `E-8001` | déformation | budget mémoire de déformation dépassé | nouvelle déformation refusée | augmenter le budget ou baisser la qualité |
| `E-8010` | déformation | région dégénérée | asset refusé | corriger la région |
| `E-8011` | structure | graphe structurel cyclique | asset refusé | corriger les liaisons |
| `E-8020` | dommage | impact non fini ou aberrant | rejeté | rapporter |
| `E-8030` | attaches | cycle d'attaches | refusé | revoir la chaîne |

## ANNEXE A.2 — Index des invariants

```text
INV-01  aucun nom de mod/contenu dans le moteur            (T-006, lint-no-mod-names)
INV-02  client jamais autoritatif                          (T-417, T-442, T-826)
INV-03  mutation Minecraft sur le thread autoritatif        (T-011)
INV-04  < 32 traversées FFI par tick                        (T-012)
INV-05  aucune panic traversant la FFI                      (T-013)
INV-06  aucune dépendance à RUSTFORGE-X hors C-76           (T-014)
INV-07  aucun JNIEnv sur un worker natif                    (T-015)
INV-08  toute allocation native comptée                     (T-016)
INV-09  handle libéré = handle invalidé                     (T-017)
INV-10  aucune donnée AXION dans les régions du monde       (T-018)
INV-11  retrait du mod = monde chargeable                   (T-435, T-713)
INV-12  aucun appel GL hors du render thread                (T-019)
INV-13  aucun collider dynamique en trimesh, même déformé   (T-855)
INV-14  noyau déterministe bit-identique DANS LA MATRICE
        de validation ; hors matrice -> mode SNAPSHOT      (T-820, T-820b, T-821)
INV-15  aucune donnée de déformation par sommet en réseau   (T-825)
INV-16  assembly intacte : ni mémoire de champ, ni simulation
        de déformation, ni variante de shader déformée      (T-808, T-808b)
INV-17  aucune déformation plastique côté client            (T-826)
INV-18  déformation bornée (amplitude et mémoire)           (T-809)
INV-19  aucun sous-système sans budget                      (T-007)
```

**Machines à états.** `SM-01` cycle de vie d'un asset (5.13) ; `SM-02` dégradation (25.6) ; `SM-03` états de node (9.2) ; états du runtime (`READY | DEGRADED | SAFE | POISONED | DISABLED`) ; cycle de vie de C-01 (5.1) ; étapes de part (13.3) ; niveaux de qualité (24.2).

## ANNEXE A.3 — Configuration complète (référence normative)

```toml
# axion-common.toml
[general]
enabled = true
maturity_allow_experimental = false

[sim]
fixed_dt = 0.0166667              # 0.0333333 | 0.0166667 | 0.0083333
max_substeps = 4                  # 1..8
simulation_radius = 128.0         # 16..512

[physics]
gravity = -9.81                   # -50..0
velocity_iterations = 4           # 2..16
position_iterations = 1           # 0..8
broadphase_cell_size = 2.0        # 0.5..16
contact_event_threshold = 0.5     # 0..100
max_events_per_tick = 4096        # 256..65536
environment_max_zones = 64        # 0..4096 ; zones d'environnement des mods par dimension (ADR-214 D3, A129)
wake_max_per_body = 4            # 1..64 ; sillages comptés au plus par corps (ADR-214 D8, A187)
intake_max_entities = 64         # 1..1024 ; entités qu'une aspiration de propulseur examine par tick et par assembly (ADR-214 D9, A186)
entity_push = true
entity_damage = true
wet_rise_seconds = 2.0            # 0.1..60 (ADR-176 D5)
wet_dry_seconds = 30.0            # 0.1..600 (ADR-176 D5)
player_carry = true               # ADR-178 D7, CAP-14
carry_max_entities = 64          # 0..1024 (ADR-178 D2)
player_proxy_mass = 80.0          # 0..6000, 0 = infinie (ADR-178 D6)
entity_density = 125.0            # 0..1000 kg/m3, 0 = un mur (ADR-210)
push_speed_max = 10.0             # 0..100 (ADR-178 D5)

[damage]
enabled = true
max_impacts_per_tick = 512        # 32..8192
min_impact_energy = 5.0           # 0..1000
max_impact_energy = 1000000000.0  # 1000..1e9 (A398)
crush_speed = 0.5                 # 0.01..10 m/s, charge tenue (R-1180, A398)
author_memory_s = 10.0            # 0..600 (ADR-235 D8, A398)
max_propagation_depth = 4         # 0..8
max_assemblies_per_tick = 64      # 4..1024
pending_queue_max = 4096
max_detach_per_tick = 4           # 0..64
max_debris = 96                   # 0..512
max_debris_generation = 2         # 0..4
debris_lifetime_s = 90            # 5..1200
debris_sleep_s = 5
persist_debris = false
explosion_sample_area = 0.5       # m² par point d'échantillonnage
default_sharp_factor = 8.0        # 1..64,  réduit R_eff (13.3bis)
default_blunt_factor = 2.0        # 1..16,  augmente R_eff
default_shear_ratio = 0.6         # 0..1,   shear = tensile * ce facteur

[struct]
max_gap = 0.05                    # m, 0..0.5 ; au-delà, aucune liaison générée
max_link_area = 4.0               # m², 0.01..64
auto_links = true

[deformation]
enabled = true
quality = "auto"                  # auto | off | low | medium | high | ultra
max_field_bytes_per_assembly = 262144
max_residual_vertices = 4096
collider_refit_threshold = 0.04   # m, 0.005..0.25
mass_update_threshold = 0.05      # fraction
elastic_release_s = 5.0
tear_enabled = false              # EXPERIMENTAL
tear_max_cells_per_region = 0.08  # fraction

[particles]
enabled = true
quality = "auto"
max_sets = 48                     # client ; serveur : max_sets_server
max_sets_server = 16
self_collide = false              # EXPERIMENTAL
tear = false                      # EXPERIMENTAL
visual_drift_max = 0.25           # m, 0.02..2 ; dérive visuelle maximale (17.2bis)
visual_freeze_ms = 500            # 100..5000 ; gel visuel sans état serveur

[budgets]
sim_ns_per_tick = 3000000
damage_ns_per_tick = 1000000
deformation_ns_per_tick = 1500000
particles_ns_per_tick = 1000000
render_prep_ns = 2000000
occlusion_ns = 800000
asset_ns_per_tick = 1000000
idle_hook_ns = 50000
submit_ns = 200000
native_mem_bytes = 536870912
deform_mem_bytes = 134217728
gpu_mem_bytes = 536870912
max_active_bodies = 2048
max_deformed_assemblies = 256
max_collider_refits_per_tick = 8
max_visible_instances = 512
max_triangles_frame = 3000000
max_decals_frame = 512
max_shadow_instances = 128
query_ns_per_tick = 1000000

[jobs]
max_workers = 0                   # 0 = automatique

[assets]
max_source_bytes = 134217728
max_compiled_bytes = 268435456
max_deform_bytes = 4194304
max_compile_ms = 30000
cache_max_bytes = 2147483648
startup_timeout_s = 120
unload_delay_s = 60

[world]
tiles_per_tick = 8                # 1..64
tile_radius = 3                   # 1..8

[vehicle]
debris_ignore_s = 1.0
max_suspension_misalignment = 0.15
controller_budget_ns = 50000
controller_strikes = 20

[attachment]
max_chain = 8
snap_distance = 2.0               # 0.1..16.0 ; où l'interaction attach cherche l'autre socket (ADR-171 D4)

[net]
snapshot_rate_hz = 10             # 2..20
sync_radius = 96.0
interpolation_delay_ms = 100
extrapolation_max_ms = 250
snap_threshold = 2.0
connection_read_rescue = true
prediction = true
prediction_max_ping = 400
prediction_reenable_ratio = 0.9
prediction_max_corrections = 0.5
prediction_replay_budget_ns = 8200000
prediction_tolerance_position_m = 0.01
prediction_tolerance_rotation_rad = 0.005
prediction_tolerance_velocity_ms = 0.2
prediction_tolerance_energy = 0.01
prediction_tolerance_wet = 0.05
prediction_tolerance_wear = 0.01
prediction_proxy_radius = 32.0
max_bytes_per_second_per_player = 32768
max_packets_per_second = 40
carry_tolerance = 0.25            # 0.05..1.0 (ADR-178 D4)
max_impacts_per_packet = 64
digest_interval_ticks = 40
max_deform_snapshots_per_second = 4
max_deform_snapshots_per_second_fallback = 16   # mode SNAPSHOT (5.12bis)
divergence_tolerance = 3          # 1..32 ; bascule RECONSTRUCT -> SNAPSHOT
events_per_player_tick = 16       # 1..256 ; événements de contenu par joueur et par tick (ADR-174 D2, amendement A25)
max_synced_custom_bytes = 1024    # 16..32768 ; un espace de noms envoyé aux clients (R-1667, ADR-190 D3, A42)

[persistence]
max_bytes_per_assembly = 65536
max_custom_bytes = 16384
max_persisted_decals = 16
max_load_ns_per_tick = 500000
journal_enabled = true            # journal latéral de récupération (22.5.2)
journal_ns_per_tick = 200000      # 0..2000000
journal_max_bytes = 268435456     # 16 MiB..8 GiB

[limits]
max_assemblies_per_dimension = 4096
max_spawn_per_command = 64

[watchdog]
job_timeout_ms = 5000

[modules]
vehicles = true ; joints = true ; damage = true ; deformation = true
structure = true ; repair = true ; wear = true ; particles = true
animation = true ; attachments = true ; blocks = true

[content]
examples = false
dev_reload = false                # /axion dev reload (ADR-162 D9, amendement A13)
listener_strikes = 20             # 1..1200 ; écouteurs d'un mod : sièges, interactions, attaches (ADR-174 D1, amendement A25) ; fautes de suite d'une source d'un mod (ADR-190 D1)
rebind_per_tick = 4               # 1..256 ; assemblies vivantes reliées par tick à leur definition rechargée (ADR-175 D5)
max_scale_variants = 64           # 1..4096 ; échelles différentes tenues à la fois pour les assemblies (ADR-189 D2)

[integration.rustforgex]
mode = "auto"                     # auto | off
cpu_share = "auto"                # auto | half | full | <entier>
bridge = true
hint_no_transform = true

[debug]
checksum_buffers = false
record_incidents = false
```

```toml
# axion-client.toml
[render]
backend = "auto"                  # auto | native | vanilla
max_distance = 128.0
lod_bias = 0                      # -2..3
anisotropy = 16                   # 1..16 ; filtrage anisotrope, borné par le GPU (ADR-164)
instancing_threshold = 4
indirect = true                   # utilisé seulement si GL 4.3
compute = true                    # idem
max_skinned_instances = 128
max_palette_bones = 128
max_deform_pages_per_frame = 256
max_decals_per_assembly = 64
max_morph_targets_per_asset = 8
max_shader_variants = 64
vanilla_max_skinned_vertices = 50000
vanilla_max_deformed_vertices = 100000
vanilla_max_decals = 64
per_node_lightmap = false
item_max_triangles = 20000
shadow = "map"                    # map | contact | none
shadow_ground_quad = true
shadow_ns = 1500000
probe_interval_frames = 20
ssr_max_roughness = 0.25
max_occluders = 512
backend_silhouette_tolerance = 0.01   # 0..0.05 ; tolérance d'équivalence (19.2bis)

[quality]
deformation = "auto" ; particles = "auto" ; shadows = "auto" ; decals = "auto"
occlusion = "auto"   ; lighting  = "auto" ; skinning = "auto"
reflections = "auto" ; parallax  = "auto"

[overlay]
enabled = false

[hud]
dashboard = true                  # le tableau de bord du véhicule conduit (ADR-170 D4)
dashboard_scale = 1.0             # 0.5..2.0
speed_unit = "kmh"                # kmh | mph
widget_budget_ns = 200000         # 10000..5000000 ; budget d'un widget d'addon par image (ADR-170 D6)

[camera]
level_horizon = false             # tient l'horizon sur les vues solidaires (ADR-209 D1)

[input]
device = true
device_rank = -1                  # -1..15
device_deadzone = 0.12            # 0.0..0.9
device_curve = 1.5                # 1.0..4.0
stick_radius = 0.25               # 0.05..0.5
stick_deadzone = 0.05             # 0.0..0.9
stick_sensitivity = 1.0           # 0.1..10.0
stick_invert = false
device_throttle = "right_trigger" # une source : voir R-1129
device_brake = "left_trigger"     # une source : voir R-1129
device_steer = "left_x"           # une source : voir R-1129
device_clutch = "none"            # une source : voir R-1129
device_handbrake = "none"         # une source : voir R-1129
device_pitch = "right_y"          # une source : voir R-1129
device_roll = "right_x"           # une source : voir R-1129
device_yaw = "left_x"             # une source : voir R-1129
device_button_a = 1               # 0..16
device_button_b = 2               # 0..16
device_button_x = 3               # 0..16
device_button_y = 4               # 0..16
device_button_left_bumper = 5     # 0..16
device_button_right_bumper = 6    # 0..16
device_button_back = 7            # 0..16
device_button_start = 8           # 0..16
device_button_dpad_up = 9         # 0..16
device_button_dpad_down = 10      # 0..16
device_button_dpad_left = 11      # 0..16
device_button_dpad_right = 12     # 0..16
device_button_left_thumb = 13     # 0..16
device_button_right_thumb = 14    # 0..16

[debug]
gl = false
```

```toml
# axion-server.toml
[server]
allow_client_prediction = true
kick_on_input_abuse = true
allow_experimental_authority = false   # SERVER_FULL pour les particules

[world.trajectory]
horizon_s = 10.0                  # 0.0..60.0
chunks_per_vehicle = 192          # 0..1024
chunks_per_dimension = 768        # 0..8192
requests_per_tick = 4             # 0..64
pending_per_dimension = 16        # 0..8192
allow_api = true

[world.terrain]
ground_estimate = true
ground_margin = 96                # 0..1024
```

- `axion-server-overrides.toml` : les surcharges de l'administrateur du serveur, des multiplicateurs bornés de 0,1 à 10 et des correspondances de blocs, sans nouveau contenu (ADR-165 D4, amendement A12). Ses sections nomment du contenu — matériaux, definitions, pneus, blocs —, que le registre de configuration ne connaît pas : son format est dans ADR-165 et dans `CONFIGURATION.md`, non dans cette annexe.
- Réglages par dimension (CAP-113, ADR-207 D5, amendement A110) : une table `[dimensions."<ns>:<chemin>"]` d'`axion-server-overrides.toml` règle l'échelle des distances d'une dimension — l'échelle (1 par défaut, de 1 à 10 000), ses axes (`horizontal` par défaut, `all` pour une dimension spatiale) et sa bande de fondu (`near` 16 et `far` 64 blocs par défaut, `near < far`), refusées et nommées hors de ces bornes. Le mod de la dimension la règle aussi par l'API, et une dimension de datapack par le fichier de données `axion/dimensions/<chemin>.json` ; le serveur l'emporte, puis l'API, puis le fichier de données. Comme le reste de ce fichier, ces sections nomment du contenu : leur format est dans ADR-207 et dans `CONFIGURATION.md`.
- Réglages par fluide (ADR-213 D3, amendement A124) : une table `[fluids."<ns>:<chemin>"]` d'`axion-server-overrides.toml` règle la masse volumique d'un type de fluide (`density`, en kg/m³, finie, de valeur absolue au plus 100 000 ; nulle ou négative, le fluide ne porte pas) ; une table fautive est refusée entière et nommée. Elle l'emporte sur l'API d'un mod, qui l'emporte sur le fichier `axion/fluids/<chemin>.json` qu'un mod enregistre.
- Vitesses (CAP-107, ADR-211, amendement A125) : la clé `max_speed` d'une table `[dimensions."<ns>:<chemin>"]`, seule ou avec l'échelle, règle le plafond de vitesse de la dimension, en m/s (680 sans réglage, dans ]0 ; 299 792 458]) ; ses trois sources sont celles de l'échelle des distances (fichier de données au `schema` 2). La section `[vehicle_speeds]` donne la vitesse maximale par type (`land = 90`) ou par sous-type (`"land/truck" = 30`) que les definitions déclarent dans `category` ; le sous-type l'emporte sur son type. Refusées et nommées hors de ces règles ; leur format est dans ADR-211 et dans `CONFIGURATION.md`.
- R-2400 : cette annexe est **générée** depuis la source unique et vérifiée en CI ; une divergence entre code, documentation et annexe casse le build.

## ANNEXE A.4 — Sources procédurales (liste fermée V1.1, amendement A9)

```text
VÉHICULE      vehicle.speed | forward_speed | throttle | brake | steer | handbrake |
              wet   (wet : schéma 7, ADR-176 D5, le mouillé de la route, de 0 à 1)
              vehicle.pitch | roll | yaw   (schéma 14, ADR-208 D3 : ce que le conducteur commande, de −1
              à 1, non l'attitude du corps, qui est body.pitch, roll, yaw)
              engine.rpm | load | running | transmission.gear | shifting
              energy.fuel | fuel_ratio | battery   (schéma 7, ADR-176 D3 : litres, puis rapports de 0 à 1)
              energy.<réserve>.amount | ratio   (schéma 8, ADR-182 D5 : dans son unité, puis de 0 à 1)
              motor.<n>.rpm | power   (schéma 8, ADR-182 D5 : tr/min, puis kW, négatifs en récupération)
              thruster.<n>.thrust | ratio   (schéma 12, ADR-204 D5 : N le long de son axe, négative en
              poussée inverse, puis |poussée| / max_thrust de 0 à 1)
              load.<n>.mass | level   (schéma 17, ADR-217 D7 : kg, puis masse / masse pleine réglée, de 0 à 1)
              thruster.<n>.immersion   (schéma 18, ADR-213 D7 : part immergée de son disque, de 0 à 1)
              thruster.<n>.collective | tilt_pitch | tilt_roll   (schéma 18, ADR-223 D5 : la commande appliquée, de
              −1 à 1, négative en poussée inverse, puis l'inclinaison du disque en radians, vers l'arrière et la droite)
              ballast.<n>.level   (schéma 18, ADR-213 D7 : de 0 à 1, tel que le serveur l'annonce)
              surface.<n>.deflection | alpha | lift | stalled   (schéma 18, ADR-214 D4 : rad, rad, N signée
              selon la normale, 0 ou 1)
              envelope.<n>.temperature | lift   (schéma 18, ADR-214 D7 : K, N positive vers le haut)
              engine.temperature | thruster.<n>.temperature   (schéma 18, ADR-214 D6 : K)
              thruster.<n>.ingested   (schéma 18, ADR-214 D9 : entités avalées au dernier tick, serveur)
              wheel.<n>.spin_angle | steer_angle | compression | slip_long |
              slip_lat | on_ground | damage | wear   (wear : schéma 7, ADR-176 D4, de 0 à 1)
              wheel.<n>.retraction   (schéma 18, ADR-228 : de 0, sortie, à 1, rangée)
CORPS         body.linear_speed | angular_speed | pitch | roll | yaw |
              on_ground | in_fluid
              body.vertical_speed | altitude | immersion   (schéma 12, ADR-204 D5)
              body.<corps>.<champ>   (schéma 12 : les dix champs pour un corps nommé de bodies)
              body.airspeed | angle_of_attack | sideslip   (schéma 15, ADR-214 D1 ; aussi pour un corps nommé)
              body.depth | fluid_density   (schéma 18, ADR-213 D7 : blocs de fluide au-dessus de l'origine du
              corps, puis kg/m³ ; 0 hors fluide ; lus des blocs du niveau, des deux côtés ; aussi pour un corps nommé)
              body.wake   (schéma 18, ADR-214 D8 : réduction de traînée subie dans le sillage d'autres, de 0 à 1 ;
              celle du véhicule, non d'un corps nommé)
ENVIRONNEMENT env.wind_x | wind_y | wind_z | wind_speed | air_density | air_temperature
              (schéma 15, ADR-214 D1 : au corps racine ; m/s, kg/m³, K)
ÉQUILIBRE     balance.fallen | lean_target   (schéma 16, ADR-215 D7 : 0 ou 1, puis radians, positif quand le
              côté droit descend ; inconnues sans vehicle.balance ; un passager les reçoit quand la definition les
              affiche)
CHENILLES     track.<n>.speed | travel | on_ground | slip | slip_lateral | load   (schéma 18, ADR-217 D6, A200 : m/s
              de la bande, chemin parcouru en blocs, 0 ou 1, glissements, charge en N ; inconnues sans
              vehicle.tracks ; un passager les reçoit) ; road_wheel.<node>.compression   (compression d'un galet, [−1 ; 1])
RAILS         rail.on_track ; bogie.<n>.speed | travel | grade | curvature | derailed | section   (schéma 17, ADR-218 D10 :
              0 ou 1, puis m/s vers son avant, blocs, sinus de la pente, 1/bloc, 0 ou 1, le genre de la section
              en marche — 0 aucune, 1 chaîne, 2 frein, 3 gare, 4 lanceur ; inconnues sans vehicle.rail ; un passager les reçoit quand la definition les affiche)
PART          part.<n>.health | integrity | stage | absorbed | jammed | revealed
DÉFORMATION   region.<n>.mean_disp | max_disp | max_strain | energy | version
              deform.<part>.mean_disp | max_disp | max_strain
STRUCTURE     link.<n>.integrity | broken
              structure.connected_parts_ratio
SURFACE       wear.<part>.scratch | soil | burn | rust
JOINT         joint.<n>.position | velocity | force | jammed
              joint.<n>.torque | broken   (schéma 12, ADR-204 D5)
              joint.<n>.command   (ADR-216 D4, A166 ; se déclare au schéma 18, A167)
SURFACE MOBILE surface.<n>.speed | travel   (schéma 18, ADR-216 D5, A167 : blocs/s signée par la commande, puis
              blocs parcourus, intégrés au tick sur la commande annoncée)
SOCKET        socket.<n>.misalignment                     (n : un socket ; ADR-171 D7)
ATTACHE       attach.<n>.length | tension | attached      (n : un socket ; ADR-171 D7)
SIÈGE         seat.<n>.occupied
              seat.<n>.look_yaw | look_pitch   (schéma 14, ADR-208 D4 : radians, repère du siège ; R-1117)
CAPTEUR       sensor.<n>.count     (n : un capteur déclaré, schéma 7 ; ADR-174 D5)
PARTICULES    particles.<n>.max_stretch | torn_ratio
TEMPS         time.seconds
MONDE         world.time | sky_light | rain                       (V1.1)
VARIABLE      var.<n>   (définie par l'API ou par une action déclarative) ; var.<n>.<siège> pour
              une variable par siège lue à un siège nommé, var.<n> la lisant au siège du lecteur (A25)
AXE           input.<n>   (schéma 14, ADR-208 : la position de l'axe <n> d'un siège ; par siège, à celui
              qui déclare l'axe)
```

- R-2410 : l'ajout d'une source est une évolution de schéma versionnée.
- Corps et joints (ADR-204 D5, R-1098, amendement A103). `body.<champ>` lit le corps racine ; `on_ground` et `in_fluid`
  y valent 1 si **un** corps de l'assembly touche une collision du monde (ou si une roue porte) ou est immergé.
  `body.<corps>.<champ>` lit le corps nommé seul. `linear_speed` et `angular_speed` sont des normes (m/s, rad/s) ;
  `vertical_speed` est la vitesse le long de `+Y` du monde ; `altitude` la coordonnée y de l'origine du corps, en blocs ;
  `immersion` la part immergée de 0 à 1. **Attitude** : angles de Tait-Bryan de l'orientation
  `Ry(yaw) · Rx(pitch) · Rz(−roll)` sur un modèle conforme au 6.5 ; `yaw` autour de `+Y` du monde, 0 quand l'avant regarde
  `−Z` (le nord), **positif en tournant vers l'ouest** ; `pitch` autour de `+X` du corps, **positif nez en haut** ; `roll`
  autour de l'avant, **positif quand le côté droit (`+X`) descend** ; `yaw` et `roll` dans ]−π ; π], `pitch` dans
  [−π/2 ; π/2] ; nez à la verticale, `roll` vaut 0 et `yaw` prend tout. Exemple : un nez qui monte de 0,25 rad donne
  `body.pitch = 0.25`. `joint.<n>.position` : angle d'une charnière (`revolute`) autour de son axe depuis la pose de la
  definition, rad, dans ]−π ; π], positif dans le sens direct autour de l'axe ; déplacement d'une glissière, blocs ;
  distance des ancrages d'une corde ou d'un ressort, blocs ; angle de la rotation relative d'une rotule ou d'un joint
  générique, [0 ; π] ; 0 pour un joint fixe. `velocity` est sa dérivée (signée, sauf rotule et générique : norme) ;
  `force` et `torque` ce que le joint transmet au dernier sous-pas, en norme ; `jammed` et `broken` 0 ou 1. `joint.<n>.command` est la consigne qu'applique le moteur commandé : la cible d'un
  servo, la vitesse d'un moteur en vitesse ; sans moteur commandé, ou rompu, pas d'état. L'API, les contrôleurs et les
  sources d'addon la lisent au serveur et chez le conducteur qui la prédit ; une definition la déclarera quand le
  schéma publié la listera parmi les champs de `joint.*` (R-2410), et les autres clients la recevront alors par la voie
  des lectures (ADR-204 D6).
- Air (ADR-214 D1, R-1001, amendement A120). `env.wind_*` est le vent de la dimension, `env.wind_speed` sa norme ;
  `env.air_density` la masse volumique de l'air à l'altitude du corps racine ; `env.air_temperature` celle de l'air
  déclaré (288,15 K sans). `body.airspeed` est `|v − vent|` ; `body.angle_of_attack` l'angle, dans le plan avant-haut du
  corps, entre son avant (`−Z`) et sa vitesse relative à l'air, **positif quand l'air vient de dessous** (nez au-dessus
  de la trajectoire) ; `body.sideslip` l'angle entre cette vitesse et ce plan, **positif quand le corps glisse vers sa
  droite** (`+X`) ; tous deux en radians, nuls sous 1 mm/s d'air. Le client les calcule de l'environnement annoncé.
  Depuis ADR-214 D2 et D3 (amendement A129), le vent compte les rafales au tick du serveur de la trame et les
  zones d'un mod, comme la densité et la température de l'air.
- Sens de `wheel.<n>.spin_angle` (amendement A85, 2026-12-11) : l'angle **croît quand la roue roule vers l'avant** (la
  vitesse de la bande de roulement, `spin × rayon`, est celle du véhicule vers l'avant). Sur un modèle conforme au 6.5
  (avant en `-Z`, `+X` à droite), une rotation positive autour de `x` fait reculer le haut de la roue : la piste de rotation
  d'une roue porte donc `"scale": -1.0`, comme celle du braquage autour de `y`. Sans lui, la roue se dessine à l'envers.
- V1.1 (amendement A9, ADR-163 D1) : `world.time` est l'heure du jour, de 0 à minuit à 0,5 à midi ; `world.sky_light`,
  la lumière du ciel au bloc de l'assembly, de 0 à 15, sans l'heure ; `world.rain`, la pluie, de 0 à 1. Le client et
  le serveur les lisent de même, depuis le niveau.
- Toute source de cette annexe se lit aussi par l'API, par son nom, des deux côtés : `VehicleView.source` pour un
  contrôleur, au serveur et chez le client qui prédit ; `Assembly.source` pour un mod, au serveur. Le même code que
  les pistes l'évalue ; un nom inconnu lève (ADR-173 D1, amendement A24).
- Au schéma de definition 10, les sources qu'un mod enregistre, `<modId>:<nom>`, se nomment et se lisent de même
  (R-1451, ADR-190 D1, amendement A42) ; cette liste reste celle d'AXION.

## ANNEXE A.5 — Limitations connues de la V1.0

```text
- la déformation est un champ de lattice, pas une simulation FEM : elle est
  plausible et progressive, pas physiquement exacte
- la déchirure ne re-maille pas la géométrie ; la vraie séparation passe par les
  parts précompilées
- la collision suit la déformation avec un retard borné (seuil de refit)
- les mobs vanilla ne contournent pas les assemblies (atténuation EXPERIMENTAL)
- la collision des blocs AXION reste une VoxelShape déclarée
- la flottabilité est approchée par échantillonnage
- une section de chunk non chargée est traitée comme solide, hors de la hauteur de construction, dans une dimension
  sans terrain et au-dessus du sol estimé (R-647) ; seule la trajectoire bornée d'un véhicule piloté, ou d'un engin dont
  un mod la demande, est chargée devant lui (R-646), et un véhicule qui devance la génération s'arrête devant elle
  (R-648)
- une construction plus haute que le sol estimé plus `world.terrain.ground_margin`, dans un chunk non chargé, n'est pas
  vue par le vol sans terrain (R-647)
- un joueur à bord fait charger et générer par Minecraft sa distance d'affichage à toute altitude : le vol sans terrain
  ne retient que ce qu'AXION charge (ADR-212 Q5)
- le monde prédit d'un client n'estime pas le sol : au bord de sa distance d'affichage, à moins de `world.tile_radius`
  sections du véhicule, il peut trouver plein ce que le serveur tient pour vide (ADR-212 D7)
- la physique n'est pas déterministe entre machines (le noyau de déformation l'est)
- le client doit posséder le mod pour rejoindre
- pas de pipeline HDR ni de post-processing plein écran
- SSR, déchirure, auto-collision, SERVER_FULL et le blocage de pathfinding sont
  EXPERIMENTAL : implémentés, testés, désactivés par défaut
- FBX, Collada, USD et PLY ne sont pas importés directement
- les performances dépendent du contenu ; seuls les budgets, les niveaux de
  qualité et la dégradation sont garantis, jamais un chiffre
- pas de support Fabric/NeoForge (l'abstraction C-01 le rend possible)
```

## ANNEXE A.6 — Glossaire complémentaire

| Terme | Définition |
|---|---|
| Assembly | instance runtime complète d'une definition |
| Part | pièce destructible : sous-arbre de nodes avec santé et intégrité |
| Région de déformation | volume paramétré (lattice) déformant la géométrie qu'il englobe |
| Champ | déplacements aux nœuds d'un lattice (plastique + élastique) |
| Élastique / plastique | temporaire / permanent |
| Liaison structurelle | arête du graphe de parts, avec capacité et seuils |
| Impact | événement physique enrichi (énergie, aire, masse effective) |
| Refit | recalcul d'un collider convexe après déformation |
| Débris | assembly issue d'un détachement |
| Usure | état de surface cumulatif à 4 canaux |
| Décalque | projection en espace objet d'une altération de surface |
| Sonde d'environnement | cubemap synthétisé servant d'IBL |
| Niveau de qualité | `Q-0` à `Q-4` |
| Gouverneur | composant ajustant les niveaux depuis les budgets mesurés |
| Noyau déterministe | opérations bit-identiques client/serveur dans la matrice de validation (5.12bis) |
| Empreinte de champ | hachage 64 bits détectant une divergence |
| Attache | liaison entre deux assemblies par sockets |

## ANNEXE A.7 — Capacités exigées hors du texte gelé (ADR-160)

Ajoutée le 2026-11-10 (ADR-160), à la demande de Killian : deux audits ont relevé ce que le moteur ne permettait
pas à un créateur de contenu. Chaque capacité est une exigence de la V1.0, au même titre qu'une `R-xxx`. Sa
preuve et son origine sont dans ADR-160. Le jalon est proposé, jusqu'à ce que Killian le confirme (ADR-160, Q1).
Un jalon n'est pas prononcé tant qu'une capacité qui lui est affectée reste ouverte (R-2394), et chaque
jalon s'ouvre par un audit qui rejoue les visions déjà prises et en ajoute une nouvelle (ADR-160 D8) ;
ses trouvailles s'ajoutent ici.

| CAP | Capacité exigée | Jalon |
|---|---|---|
| CAP-01 | Entrées libres vers un état : contrôles de siège ouverts, drapeaux de `VehicleInput`, touches déclarées par la definition (phares, klaxon, clignotants, sirène, contact) ; un jeu fixe de touches génériques réassignables, que la definition relie à ses actions, avec un libellé ; l'état basculé passe dans le flux d'entrées prédit ; débit plafonné par joueur — tenue (huit commandes génériques réassignables, `VehicleInput.flags` prédit, débit plafonné par joueur ; `AssemblyVariablesTest`, `VariablesGameTests` ; audit du 2026-11-18) | M5 |
| CAP-02 | Variables et événements de contenu : le système derrière `set_variable` et `emit_event`, lisible comme source (`var.*`) et par l'API ; portée (véhicule ou siège), sauvegarde déclarée, envoi aux clients dès leur arrivée, droits d'écriture et débit par joueur ; événements portés aux clients — tenue (ADR-163 D2, ADR-174 D2, amendements A10 et A25) | M5 |
| CAP-03 | Une variable règle un paramètre physique (couple, régime, rapports, freinage, adhérence, masse). Par l'API Java d'abord, le JSON en option chargé par le mod (Q3, D9) ; la contradiction R-1083/R-1170/R-1171 se règle dans l'ADR de l'API. Le réglage vaut pour une instance, s'applique à chaud, se sauvegarde et se réplique, prédiction comprise (D6) ; plages réglables déclarées par la definition et limites du moteur ; valeurs dérivées recalculées à chaud ; réglage sauvegardé revalidé quand la definition change ; composition avec les autres causes (CAP-39) — tenue (R-1084 à R-1087, amendement A15) ; la prédiction, laissée à la tranche 6 de C-33, est faite : le client recompose les paramètres sur ses variables prédites et les pousse au monde prédit (ADR-168, précision 6d-3, `AxionEntity.predictedParameters`, 2026-11-14) | M5 |
| CAP-04 | Canaux procéduraux de visibilité, d'intensité émissive et de couleur ; `set_material_param` piloté par une source ; les actions `swap_mesh`, `hide_node` et `show_node` exécutées, et pas seulement au schéma — tenue (ADR-163 D3, ADR-174 D3, amendement A25) | M5 |
| CAP-05 | Pistes dans le temps : cycles (clignotant, gyrophare), lissage et durées, poids pilotables, masque d'os, fondu, grammaire de `trigger` — tenue (ADR-163 D3, ADR-174 D4, amendement A25) | M5 |
| CAP-06 | Lumière qui éclaire le décor : sémantique du rôle `light` (phares, feux, gyrophare, éclairage intérieur) | M9 |
| CAP-07 | Son : sous-système data-driven (moteur selon régime et charge, contacts et roulement par matériau, klaxon, sirène, sons continus paramétrés, son 3D, Doppler) ; sons ponctuels entendus des autres joueurs | M8 |
| CAP-08 | Particules d'effet : échappement, poussière, éclaboussures, étincelles, fumée | M9b (M8 avant l'amendement A91) |
| CAP-09 | Traces au sol : décalques posés sur le monde (pneus, freinage) | M9 |
| CAP-10 | Caméra de véhicule (qui suit, cockpit) et tableau de bord à l'écran — tenue (12.10, R-1111 à R-1115, amendement A20) | M5 |
| CAP-11 | API d'addons utilisable et sans limite (D5) : fournisseur enregistré, écouteurs typés et accesseurs de leurs événements (ADR-191 Q4, amendement A43), contrats des interfaces que 23.2 nomme sans les spécifier ; tout ce qu'une definition déclare se fait aussi par l'API, et inversement ; chaque liste fermée du schéma (sources procédurales, actions, contrôles de siège, canaux, types d'interaction, de son et de lumière) s'étend par un registre de l'API ; événements refusables (siège, interaction, attache, réparation) ; données des mods (`CustomData`) envoyables aux clients ; sections JSON d'extension validées au niveau de la pièce ; précisions de l'audit 7 (ADR-160 D8, amendement A52) : **l'API des sièges** — l'occupant d'un siège, asseoir quelqu'un à un siège nommé, éjecter un siège — **en M5**, tenue le 2026-12-08 (ADR-199, amendement A55) ; force, couple et pose cinématique sur un **corps nommé**, pas seulement le corps racine, en M5b. Au 2026-12-10, rien d'ouvert au titre de M5 dans les grilles D7 d'ADR-190, ADR-191 et ADR-193 (la poussée prédite part en M12, les axes de siège en M5b, la réparation refusable en M7, avec C-46, les types de son et de lumière en M8 et M9)  ; l'audit « definition et API » est fait (ADR-190, A72) et le choix du rayon et les sockets ont passé la mutation (ADR-191, A73) | M5 — **tenue pour M5 le 2026-12-11** : grilles D7 d'ADR-190, ADR-191 et ADR-193 sans point ouvert au titre de M5 ; puis chaque jalon pour ses services |
| CAP-12 | Énergie (carburant, batterie, panne) et démarrage du moteur (`engine.running` produit) | M5 — **démarrage tenu** par ADR-176 11a (R-1088, 2026-11-20) ; énergie et panne : 11b1 à 11b4 (R-1089) ; ADR-176 clos le 2026-11-24 ; grille D7 : essai à deux joueurs le 2026-11-26 (`portage.py --valeurs`), les véhicules attelés ne se partagent rien et une remorque à roues porte sa réserve (ADR-182) ; **tenue pour M5 le 2026-12-09** : une réserve sur un objet sans roue est **renvoyée hors de M5** par décision de Killian du 2026-11-26 (ADR-182, question E) — elle attendra un petit ADR quand un contenu en aura besoin, et d'ici là la compilation la refuse en nommant son chemin (amendement A56) |
| CAP-13 | Pose et échelle des occupants, par siège, caméra à la première personne comprise ; les deux conventions restent possibles : agrandir le modèle, ou régler l'échelle des occupants (décision de Killian) | M5 — **tenue** par ADR-177 (2026-11-24 et 25), sièges dits par l'API ; grille D7 vérifiée le 2026-11-25, sans axe ouvert ; coût du dessin mesuré (un poste, sans critère) et essai à deux joueurs le 2026-11-26 (ADR-177, précisions). Reste hors de la grille : l'œil d'une vue déclarée, que le serveur ne connaît pas pour le rayon d'interaction (ADR-177, précision du 2026-11-25 ; un message de protocole, donc un ADR) |
| CAP-14 | Joueurs et entités sur une assembly : plateau, pont ou ascenseur qui porte un joueur debout, poussée sur le joueur, masse de son proxy. Un joueur debout est porté par l'assembly (Q2, amendement A5) | M5 — **tenue** : portage et poussée par ADR-178, ADR-184, ADR-185 et ADR-183 D4 ; coût au serveur (`docs/mesures/CAP-14-portage-2026-11-27.md`) et chez le client (`CAP-14-CAP-33-2026-12-10.md`), ensemble attaché en mouvement, mob porté vu par deux clients, passager debout dans la prédiction du conducteur (A69). Grille D7 d'ADR-178 close le 2026-12-11 |
| CAP-15 | Attaches déclarables (type accepté, force, transferts, seuil de désalignement) et ancrage au monde — tenue (5.40, R-690 à R-692, ADR-171) ; le transfert de dommage est déclaré, branché en M6 (T-895, ADR-171 Q3) | M5 (C-48) |
| CAP-16 | Paramètres des interactions (`attach`, `detach`, `repair`, `emit_event`, `set_variable`, `open_container`) et capteurs déclarables (`SENSOR`) — tenue (ADR-171 D4, ADR-174 D5 et D6, amendement A25) ; `repair` suit le dommage en M7, avec C-46 | M5 |
| CAP-17 | Propulsion hors roues (poussée, hélice, gouvernes, rotor) et entrées de tangage, roulis et lacet, axes de siège analogiques de plus compris (ADR-190 D6) ; précision de l'audit 7 (amendement A52) : plus de commandes génériques par siège que les huit de CAP-01, et des axes analogiques aux sièges passagers (opérateur de grue sur camion) ; précision de l'audit 8 (amendement A87) : la propulsion ne dépend pas de roues — une definition sans roue est un véhicule à part entière (groupe motopropulseur, énergie, aéro, contrôleurs, `VehicleControl`, prédiction, correction), et un bloc que le moteur n'exécute pas est refusé et nommé ; les surfaces portantes tiennent l'incidence et le décrochage, une surface symétrique ne pousse pas à incidence nulle, des gouvernes se braquent par une entrée, chaque surface traîne en son point et dans le fluide où elle est ; un contrôleur pousse et tourne un corps nommé, prédit ; la commande dosée d'un engin — manette, manche, compensation — est tenue par ADR-223 (amendements A360, A362) | M5b |
| CAP-18 | Flottabilité paramétrable : points de flottaison, `gravity_scale` au schéma, densité par fluide ; l'eau fait partie du monde prédit ; précision de l'audit 8 (amendement A87) : tirant d'eau continu, forme de coque qui redresse, résistance de côté distincte de la résistance à l'avance, amortissement dans l'eau sans roues, traînée relative à l'eau et non au vent, densité propre à chaque fluide | M5b |
| CAP-19 | Équilibre des deux-roues ; véhicules sur rails ; précision de l'audit 7 (amendement A52) : une voie tracée par une courbe du modèle, pas seulement par les rails de Minecraft ; inversions, la rame retenue par des roues dessus et dessous ; chaîne de montée et freins de station commandés par une variable ; précision de l'audit 8 (amendement A87) : l'équilibre est prédit et reste remplaçable par un contrôleur, qui lit l'attitude (CAP-79) | M5b |
| CAP-20 | Usure des pneus dans le temps ; la météo agit sur l'adhérence | M5 — usure (R-1072) et route mouillée (R-1073) par ADR-176 ; le matériau sous chaque roue et la première couche de neige par ADR-180 (R-643, R-1040, 2026-11-25) ; mouillé dit par `/axion wear` ; grilles D7 : essai à deux joueurs le 2026-11-26 (ADR-176, `portage.py --valeurs`) ; matériau sous la roue à l'API et à la commande (ADR-181, R-1074, 2026-11-26) ; coût du sol réduit le 2026-11-26 ; le mouillé à l'API, `VehicleView.wet()` (R-1073, A57, 2026-12-09) ; **tenue pour M5 le 2026-12-09** : les +11 à 14 % du pas natif sur un monde plat viennent du collider de plus par tuile (roche-mère sous la terre), mesuré par passes alternées avec une surcharge qui les réunit (précision d'ADR-180, amendement A58) ; le réduire est une piste de M12 |
| CAP-21 | Dégâts aux entités percutées réglables par definition et par part (aujourd'hui deux booléens globaux) ; vaut aussi pour les occupants et les joueurs portés, seulement si la definition le déclare (précisée par l'audit 9, amendement A394) | M6 |
| CAP-22 | Casse de blocs par une assembly, déclarée par la definition (10.8 l'annonce sans champ ni règle) | M7 |
| CAP-23 | Feu, fumée et explosion émis par le contenu | M9b (M7 avant l'amendement A91) |
| CAP-24 | Débris : ramassage, `consume_debris`, mode `dangling` déclarables | M7 |
| CAP-25 | Rendu de détail : textures animées, écrans avec texte, vrais miroirs | M9 |
| CAP-26 | Addon Blender pour les versions en usage (5.x ; R-920 s'arrête à 4.x) | M9 (C-75) |
| CAP-27 | Boucle de jeu : item et onglet créatif des véhicules (en M5b, CAP-111 ; l'item propre à une definition reste en M10), artisanat, coffre et inventaire, propriété et clés, livrées et variantes (`TINTABLE` au schéma), pièces modulaires (une pièce remplacée apporte ses caractéristiques et son modèle, aux garanties de D6), permissions par joueur ; pièce venue d'un autre asset avec sa masse et sa collision, repli quand le client n'a pas l'asset ; la partie visible d'une amélioration avance avec CAP-03 (M5) | M10 |
| CAP-28 | Blocs et items à modèle AXION : forme de collision déclarée (R-721), identité de bloc par contenu, multiblocs | M10 |
| CAP-29 | Équipement porté par un joueur, armes et outils physiques, créatures (déplacement, IA), ragdolls | M10 |
| CAP-30 | Effecteurs sur le monde (labour, forage, récolte) et capabilities Forge (items, fluides, énergie) | M10 |
| CAP-31 | Pilotage autonome et trajets | M10 |
| CAP-32 | ~~Logique sans Java~~ : **retirée** par Killian le 2026-11-10 — tout passe par un mod Java et l'API (D9) | — |
| CAP-33 | Rechargement à chaud des assemblies déjà au monde (elles gardent leur definition compilée, ADR-156) | M5 — **tenue** par ADR-175 : reliure à chaud des assemblies vivantes (tranches 10d et 10e, 2026-11-20 ; `content.rebind_per_tick`, `Assembly.revision()`) ; l'ancien modèle reste affiché pendant la reliure (A59) ; l'ordre du registre et des snapshots a son test dédié (A60) ; médiane de 0,3 à 0,4 ms par assembly et essai à deux clients (A68, `docs/mesures/CAP-14-CAP-33-2026-12-10.md`). Grille D7 d'ADR-175 close le 2026-12-10 |
| CAP-34 | Joints engrenage et crémaillère ; commandes d'administration (téléporter, échelle, renommer, figer) ; masse variable (aux garanties de D6 ; tenue par le paramètre `mass`, R-1084, amendement A15) ; échelle par definition ; précision de l'audit 7 (amendement A52), en M5b : une charge portée — godet plein, benne chargée — déplace la masse et le centre de masse du corps qui la porte | M5 — téléporter (`/axion tp`, API et `/tp` de Minecraft), figer, mener une figée et renommer tenus par ADR-183 (2026-11-27, grille D7 dans l'ADR ; le gel se tient par cause depuis le 2026-12-02, A38) ; joints engrenage et crémaillère et échelle d'une definition livrés par ADR-188 (tranches 1 à 4, 2026-12-02, A40), échelle d'une instance par ADR-189 (`/axion scale`, `Assembly.setScale`, 2026-12-02, A41). Restes repris le 2026-12-10 (ADR-201, A65 à A67) : écart des couplages dans l'état prédit, état des couplages dans `SIM_OUT` et `/axion couplings`, liste des types fermée par décision, rapport réglé sauvé, révision qui garde ses couplages, exemple `axion:example/gearbox`, coût mesuré (6,3 à 6,9 µs par couplage et par tick), mutations (20 sur 20 et 15 sur 15), client sans l'addon sans objet, assembly portée, cause d'un `setScale`, `/axion freeze list`. La prédiction d'un conducteur suit la variante d'une échelle (précision d'ADR-189 du 2026-12-11, A71 : le monde prédit ne l'avait jamais suivie, une coupure de latence avait verdi la course du 2026-12-03). L'axe Réseau est éprouvé le même jour par un véhicule à couplage conduit à deux processus (ADR-188) : les grilles d'ADR-183, 188 et 189 n'ont plus d'axe en partie. Un couplage qui ne tenait pas une pièce menée légère sous charge (frein, ressort, poids désaxé ; précision d'ADR-188 du 2026-12-11) se résout depuis le même jour dans le solveur, en bloc avec ses deux joints (ADR-203, A78, A79 ; coût remesuré, 44 à 72,5 µs par couplage et par tick) : **tenue** pour M5 ; la précision de l'audit 7 reste en M5b ; la charge portée (ADR-217 D7, D8, A137, A139) est **tenue sauf** : `loads` (schéma 17), masse et centre de masse recomposés au natif, `mass_ref` sans charges, `load.<nom>.mass` et `.level`, `Assembly.loads()`, annonce `LOAD_MASSES` ; exemples `crawler_excavator` (godet) et `crawler_dumper` (benne) joués en GameTest (T-1016, T-1017) ; prédiction à deux processus jouée benne chargée (ADR-168, A352, T-1193) ; ouverts : ballasts (ADR-213), charge d'un engin remorqué, aucun film de la charge |
| CAP-35 | Chunks non chargés (traversée, chargement par un véhicule) et changement de dimension (R-023). un véhicule piloté charge les chunks de sa trajectoire dans un rayon borné, au budget du gouverneur (Q5, amendement A5) ; audit 8 (amendement A87) : les avions et bateaux de M5b atteignent le bord du chargé, que R-640 rend solide — avancer en M5b le chargement de leur trajectoire a été tranché par Killian le 2026-12-12 (amendement A88) : le chargement, borné, de la trajectoire d'un véhicule piloté se fait en M5b, le changement de dimension reste en M11 ; précision (ADR-220 D4, A116) : au changement de dimension, l'ensemble attaché et ses occupants suivent, ce qui n'a pas suivi est rendu à l'appelant ; fait pour sa part M5b (ADR-212, A128, A172 à A174) : la trajectoire d'un véhicule piloté se charge (R-646), un véhicule qui devance le terrain s'arrête sans choc (R-648) | M5b (trajectoire d'un véhicule piloté), M11 (dimension) |
| CAP-36 | Documentation créateur : les fichiers de la PARTIE 33, chaque jalon pour ce qu'il livre | chaque jalon, complète en M14 (Release 1.0.0) ; M13 documente l'espace — **tenue pour M5** (2026-12-11, amendement A84). Livrés, en français et en anglais : les guides d'addon `docs/guides/addons` (premier addon, outils, tester, versions, déclarer un véhicule à roues, régler, caméras, attaches, écouter, évoluer, occupants, plateaux, moteur, pneus, météo, glossaire) et les guides `INSTALLATION`, `ASSETS` (R-850), `API` (sa liste des types est générée par `tools/docs/api_reference.py` et vérifiée par la CI), `CONFIGURATION`, `NETWORKING`, `PHYSICS`, `RENDERING`, `MATERIALS`. Renvoyés à la 1.0 (M14) : `TROUBLESHOOTING.md`, `ARCHITECTURE.md`, `BUILDING.md`, `BENCHMARKS.md`, `CONTRIBUTING.md`, `SECURITY.md` ; les fichiers dont le sujet n'est pas encore livré (`DAMAGE`, `DEFORMATION`, `COMPATIBILITY`, `RELEASING`) suivent leur jalon |
| CAP-37 | Ensemble attaché et périmètre de la prédiction : un ensemble attaché (remorque, voiture remorquée) se prédit, se cadence, s'endort et se décharge comme un tout ; les rivaux proches sont avancés au temps prédit, ou leurs contacts ne sont pas prédits (R-1680 amendé, Q7, A5) ; la vue de poursuite cadre l'emprise de l'ensemble, pas du seul véhicule (ADR-170 D1, amendement A20) — tenue (R-613, R-692, R-1680, ADR-171 D7) | M5 |
| CAP-38 | Le contenu évolue sous des assemblies sauvegardées : identités par nom (corps, joint, pièce, région), version de definition, migrations déclarées, restauration partielle et nommée plutôt que tout abandonner | M5 — **tenue** : identités par nom, `revision`, `migrations`, `replaces`, restauration partielle nommée (`E-7012`) par ADR-175 (tranches 10b et 10c, NBT 6, amendement A26) ; correctifs de l'audit du 2026-11-25 (renommages d'une migration tous à la fois, `PersistedStateTest.migrationEchangeEtChaine`) ; l'attache suit le crochet renommé de l'autre assembly (ADR-179, A30). Grille D7 d'ADR-175 close le 2026-12-10 (A68). Les pièces et les régions prendront leur nom dans la sauvegarde avec le jalon qui leur donne un état (M6) |
| CAP-39 | Plusieurs causes sur une même valeur (definition, amélioration, dommage, usure, météo, variable, addon) : ordre et opération définis, chaque cause retirable seule, valeur et origines lisibles — tenue (R-1084, amendement A15 ; le masquage d'un node : R-1782, amendement A62) ; les causes du moteur (dommage, usure, météo, énergie) s'y brancheront avec leur composant | M5 |
| CAP-40 | Addons présents d'un seul côté : les registres d'extension entrent dans l'empreinte du handshake ; une extension qui touche la physique est déterministe et rembobinable pour la prédiction, ajoutée comme étage du modèle plutôt qu'en le remplaçant — tenue (pour les registres existants : propriétaires, contrôleurs et widgets exigés au handshake, contrôleurs rejoués au client ; `ControllerHandshakeTest`, `RequiredAddonsTest`, `PredictedControlTest` ; chaque registre neuf s'y joint ; audit du 2026-11-18) | M5 |
| CAP-41 | Emporter une assembly avec tout son état (améliorations, dommage, données des mods) : item, copie, structure, transfert entre joueurs ; précision (ADR-220 D3 et D5, A116) : par l'API, capture et restauration d'une assembly entière, ni perte ni doublon quand le serveur s'arrête au milieu, coût mesuré et dit | M10 |
| CAP-42 | Valider une definition contre son modèle sans lancer le jeu (le validateur Java `ContentCheck`, R-1757, amendement A14 ; `ax-cli` pour les seuls fichiers de modèle), et voir en jeu les definitions refusées et pourquoi (commande `/axion`) — tenue (R-1757 ; ce que le validateur n'a pas pu juger faute du code de l'addon, il le dit : `ContentCheckTest`, amendement A23) | M5 |
| CAP-43 | Sources procédurales du monde (heure, lumière du ciel, pluie), lues de même au client et au serveur — tenue (A.4, ADR-173 D1 : `source(String)` sur `VehicleView` et `Assembly` ; `SourceReaderTest`, `ApiPubliqueGameTests.adr173_LesSourcesSeLisentAuServeur`) | M5 |
| CAP-44 | Ouvrir l'API d'enregistrement du contenu dès M5, sans attendre que tous les services soient réels : la règle d'ADR-137 et d'ADR-143 (fournisseur seulement quand tous ses accesseurs sont réels) est amendée — tenue (fournisseur ouvert, `AxionApi.get()` dans les GameTests ; audit du 2026-11-18) | M5 |
| CAP-45 | Une phase d'enregistrement propre à AXION, séquentielle : tout est collecté puis résolu en une passe, extensions avant definitions, partie client à part, placée avant le gel des registres Forge si une definition a son item — tenue (enregistrement séquentiel par IMC dans l'ordre des modId, collecte puis résolution en une passe, registrar fermé qui lève : `ContentRegistryTest` ; la phase du client naît avec son premier registre, l'item avant le gel des registres est en M10 : ADR-173 D2, ADR-162 D2) | M5 |
| CAP-46 | Propriété : chaque entrée connaît le mod qui l'a déclarée ; espace de noms, doublons refusés en nommant les deux mods, remplacement explicite de l'entrée d'un autre mod — tenue (`ContentRegistryTest` : doublon refusé en nommant les deux mods, `replace` explicite ; audit du 2026-11-18) | M5 |
| CAP-47 | Une forme canonique unique pour une definition : le builder Java et le JSON optionnel produisent le même document, validé par le même schéma, sérialisé de façon stable pour l'empreinte — tenue (`CanonicalJsonTest`, `DefinitionBuilderTest`, `parite_builder.rs` ; audit du 2026-11-18) | M5 |
| CAP-48 | Distribuer l'API : publication Maven, forme de l'artefact, interdiction documentée de l'embarquer, version de l'API déclarable comme dépendance d'un addon — tenue (publication Maven en CI, `compileOnly` documenté, `ApiRequirementsTest` ; audit du 2026-11-18) | M5 |
| CAP-49 | Kit de test d'addon (harnais GameTest publié, validateur Java hors jeu) et un addon témoin compilé contre `axion-api` seul, en CI — tenue (addon témoin compilé contre `axion-api` en CI, kit `dev.axion.api.testing`, `ContentCheck` ; audit du 2026-11-18) | M5 |
| CAP-50 | Recharger en développement : relancer l'enregistrement, relire JSON et GLB sans redémarrer, renvoyer le registre aux clients — tenue (`/axion dev reload` ; `DevReloadTest`, `RechargementDevGameTests` ; audit du 2026-11-18) | M5 |
| CAP-51 | Ce que les administrateurs et les modpacks réglaient sans code (matériaux, blocs d'un mod tiers, équilibrage) : une voie décidée, ou l'abandon assumé — tenue (`axion-server-overrides.toml`, ADR-165 ; `ServerOverridesTest` ; audit du 2026-11-18) | M5 |
| CAP-52 | Garde de compatibilité binaire de l'API : un outil en CI, des méthodes `default` sur toute interface qu'un addon implémente — outil en place (2026-12-04 : japicmp en CI contre un commit de référence, hors `@Experimental`, ADR-162 précision) ; **tenue pour M5** (A86) : la surface nouvelle reste `@Experimental` au prononcé, le choix de ce qui passe `@Stable` est renvoyé à M13 | M5 |
| CAP-53 | Parallélisme et fréquence mesurés puis étendus : part du travail sur le thread principal et sur le pool natif, usage réel des cœurs, mesurés avec le gouverneur ; chaque jalon sort du thread principal ce qu'il ajoute ; chaque sous-système choisit sa fréquence de sous-pas sur mesure (comme les 720 Hz des véhicules) — demande de Killian, 2026-11-10 — tenue pour M5 : première mesure du serveur le 2026-11-25 (`docs/mesures/CAP-53-serveur-2026-11-25.md`), du client le 2026-11-26 (`docs/mesures/CAP-53-client-2026-11-26.md`), fréquences de la physique et du groupe motopropulseur le même jour (`docs/mesures/CAP-53-sous-pas-2026-11-26.md`), attaches, corde et treuil selon le pas physique le 2026-12-03 (`docs/mesures/CAP-53-attaches-2026-12-03.md`), échantillonnage natif de l'animation le 2026-12-04 (`docs/mesures/CAP-53-animation-2026-12-04.md`), prédiction du client sur son fil principal le 2026-12-05 (`docs/mesures/CAP-53-prediction-2026-12-05.md`) ; l'extension proposée a été tranchée par ADR-195 (accepté le 2026-12-05, R-1685, amendement A49) : pas de parallélisme pour la prise du volant, la prédiction s'échauffe à la connexion ; la passe du serveur avec des joueurs connectés le 2026-12-11 (`docs/mesures/CAP-53-serveur-joueurs-2026-12-11.md`, amendement A80) montre le budget de simulation dépassé à partir de 32 véhicules à couplage accompagnés d'un corps posé chacun, le gouverneur descendant au palier `SAFE` ; aucune extension du parallélisme n'est décidée sur ce relevé | M5 (mesure), puis chaque jalon |
| CAP-54 | Écrans dans le monde : une surface d'un modèle déclarée écran, plusieurs par assembly, affiche une toile dessinée par une application enregistrée par l'API (référence 1280×720, adaptée aux proportions de la surface : ni coupée, ni déformée, toute la surface servie) ; affichage seul, ou interactif sans GUI — on vise au réticule, un curseur suit sur l'écran, clics et molette vont à l'écran et passent par le serveur ; zoom à la touche C tenue, comme OptiFine, réassignable ; démonstration sur le combiné et l'écran central de la Charger — demande de Killian, 2026-11-11 | M9 |
| CAP-55 | Anticrénelage des modèles AXION : leurs bords sont lissés sans toucher aux pixels de Minecraft (le CDC exclut tout post-traitement plein écran) — par exemple un MSAA limité à leurs pixels —, en option du client (éteint, ×2, ×4, ×8) ; repli dit au journal là où le backend ne le permet pas (shaderpack) — demande de Killian, 2026-11-11 | M9 |
| CAP-56 | Mannequin du joueur à l'échelle du jeu, pour Blender et les autres outils : ses vraies cotes, lues dans le code de Minecraft (modèles large et fin) ; articulé aux pivots du jeu ; poses debout, accroupi et assis tel qu'AXION assoit un joueur (posé au node `SEAT`, décalage de monture compris) ; un GLB à texture neutre rangée au format d'un skin, pas celle de Mojang ; généré par le moteur et vérifié par un test, pour ne jamais diverger du placement réel — demande de Killian, 2026-11-12 — **tenue pour M5** (fichier et guide) par ADR-177 12b (2026-11-25) : `joueur_large.glb` et `joueur_fin.glb` écrits par `./gradlew genMannequin`, chaque sommet jugé contre le dessin du jeu par le banc de rendu, `axion-cli mannequin` ; grille D7 d'ADR-177 vérifiée ; la part M9 reste | M5 (fichier et guide), M9 (« insérer le mannequin sur ce siège » dans l'addon Blender, C-75) |
| CAP-57 | Armure à modèle AXION, **en GLB obligatoirement** (elle suit les os du porteur : hiérarchie et articulations, qu'OBJ et STL ne portent pas — un autre format est refusé, la cause dite au journal) : pièces en haute définition venues de Blender, portées par le joueur et les entités humanoïdes, accrochées aux os de leur modèle aux cotes du mannequin (CAP-56), modèles large et fin ; elles **remplacent** le rendu de l'armure vanilla de la pièce ; état de dommage visible (R-732), LOD, plafond de triangles. **M10** : la fonction, de bout en bout. **M11** : la cohabitation — mods qui posent leur propre rendu d'armure ou du joueur (animations du joueur, calques de peau, armures GeckoLib), shaderpacks — dans la matrice de compatibilité, chaque conflit tranché par une règle dite au journal — demande de Killian, 2026-11-14 | M10 (fonction) et M11 (cohabitation), confirmé par Killian le 2026-11-14 |
| CAP-58 | Rendu AXION des objets existants, par données seules : un addon associe un item ou une armure de Minecraft ou d'un autre mod (outils, armes, armures) à un modèle AXION en haute définition qui en remplace le rendu, comme un pack de ressources en 3D ; transformations en main à la première et à la troisième personne, dans l'inventaire, posé au sol et dans un cadre, animations d'usage ; aucun nom d'objet dans le code ; repli sur le rendu d'origine quand le client n'a pas le modèle. Formats de C-21 : GLB pour une pièce animée ou une armure (CAP-57), OBJ et STL admis pour un item statique. Les items neufs d'un addon restent C-55. **M10** : la fonction. **M11** : deux addons qui remplacent le même objet (règle de priorité dite, comme les surcharges d'ADR-160 D5), un mod tiers qui rend déjà cet item lui-même, les packs de ressources — dans la matrice de compatibilité — demande de Killian, 2026-11-14 | M10 (fonction) et M11 (cohabitation), confirmé par Killian le 2026-11-14 |
| CAP-59 | Addon Blender (C-75) à la façon de Blockbench pour l'affichage des items et des armures : régler et voir en direct le rendu en main à la première et à la troisième personne, dans l'inventaire, sur la tête, au sol, dans un cadre, sur le mannequin (CAP-56) ; réglages exportés dans le GLB (`extras`) et lus par le moteur au même format, aperçu identique au jeu vérifié par un test. Et l'addon entier **pilotable par un agent** qui conduit Blender par un plugin MCP (BlenderMCP ou un autre) : chaque action est une opération Python documentée, appelable sans clic et sans fenêtre modale, qui rend un résultat lisible ; un test le pilote sans interface. **M9** : l'addon naît pilotable par script. **M10** : l'aperçu et le réglage des positions d'affichage, avec les items 3D (C-55, CAP-58) — demande de Killian, 2026-11-14 | M9 (addon pilotable par script) et M10 (aperçu et réglage de l'affichage), confirmé par Killian le 2026-11-14 |
| CAP-60 | Entrées progressives : une entrée de véhicule se déclare directe (la touche pose la valeur, relâchée elle revient), progressive (une touche la monte à une vitesse déclarée, une autre la descend, elle reste où on la laisse) ou à rappel (progressive, et revient d'elle-même vers un neutre) ; bornes, inversion, crans et vitesse déclarés ; dans le flux d'entrées prédit, lisible comme source et posée par l'API — manette des gaz, collectif, barre (ADR-172, demande de Killian) ; compensation (`trim`) et périphérique analogique du joueur par ADR-223 (amendements A360, A362) | M5b |
| CAP-61 | Chenilles : bande continue, barbotin, galets et tendeur ; adhérence sur toute la surface en contact ; pivot sur place par vitesses opposées ; la bande défile au rendu. Quitte les extensions V1.x de 36.2 (ADR-172) ; précision de l'audit 8 (amendement A87) : le défilement de la bande a sa primitive de rendu (texture qui défile, ou maillons qui suivent un tracé) avec cette capacité, sans attendre CAP-25 | M5b ; **tenue sauf** (ADR-217, A139, A200, A201, A202, tranches 1 à 5) : `vehicle.tracks` (schéma 17), sources `track.<nom>.*`, `trackTorque`, bande à texture défilante (`band`, `texture_u`, `texture_v`, schéma 18), bande qui porte (`ground_contact: false`), exemples `crawler_excavator` et `crawler_dumper` ; ouverts : maillons en instances, niveaux de détail et `idler.travel` (D6.2), prédiction à deux processus (T-416 réussi, T-415 échoué deux fois sur le tombereau), `rename.tracks`, diagnostic et overlay, palier du gouverneur, coût au calme (mesuré sur machine partagée : 0,0086 à 0,0195 ms par engin et par pas), mutation |
| CAP-62 | Sous-marins : flottabilité pilotée par des ballasts (une variable les remplit et les vide), plongée, assiette et profondeur ; densité du fluide et profondeur lisibles comme sources ; prolonge CAP-18 (ADR-172) | M5b |
| CAP-63 | Plus léger que l'air : flottabilité dans l'air d'une enveloppe déclarée (volume, densité du gaz porteur ; température pilotée pour une montgolfière) ; densité de l'air selon l'altitude ; prolonge CAP-18 et 10.6 (ADR-172) | M5b |
| CAP-64 | Marcheurs : locomotion à pattes pilotée — pieds en contact avec le sol, placement des pieds par cinématique inverse, cycle de marche piloté par les entrées, équilibre du corps porté ; un véhicule, pas une créature à IA (CAP-29) (ADR-172) ; **tenue** (ADR-219, A143 à A336) : pattes déclarées, commandées, prédites, sauvegardées par nom, lues et écoutées, exemples `quadruped` et `biped` | M5b |
| CAP-65 | Vol à six degrés de liberté : translation sur trois axes et rotation sur trois ; propulseurs de manœuvre déclarés, chacun sa poussée et son repère ; stabilisation assistée débrayable, en contrôleur (ADR-167) ; s'appuie sur CAP-17 et CAP-60 (ADR-172) | M13 |
| CAP-66 | Gravité par zone : champs déclarés, nuls, uniformes ou centrés sur un astre, par dimension et par volume, et leurs transitions ; les assemblies les subissent, et les joueurs aussi : un joueur en apesanteur flotte et se déplace, dans un vaisseau ou dehors (cible Mixin acceptée dans son principe, décidée dans l'ADR de M14) (ADR-172 Q4) | M13 |
| CAP-67 | Étagement : un étage se sépare (une attache qui se défait, ou une pièce détachée, M7) et devient une assembly à part ; masse et centre de masse suivent le carburant brûlé (CAP-12, CAP-34) (ADR-172) | M13 |
| CAP-68 | Amarrage : deux vaisseaux en mouvement s'amarrent par un sas ou un port déclaré, avec un guidage d'alignement, puis une attache (C-48) ; l'ensemble amarré se prédit et se cadence comme un tout (CAP-37) ; on passe à pied de l'un à l'autre (CAP-14) (ADR-172) | M13 |
| CAP-69 | Grands vaisseaux habitables : un vaisseau ou un avion de ligne avec intérieur où l'on marche (CAP-14), portes, sièges et consoles ; plafonds de R-190 relevés pour lui (CAP-72) ; collisions intérieures fiables à toute vitesse ; niveaux de détail de l'intérieur vu de dehors (R-950) (ADR-172) | M13 |
| CAP-70 | Du sol à l'espace : la densité de l'air décroît avec l'altitude (traînée et portance de 10.6) ; on passe de l'atmosphère à l'espace et d'une dimension à l'autre (CAP-35) sans perdre le véhicule, ses occupants ni son ensemble ; la rentrée échauffe (CAP-23). L'espace n'est pas au-dessus du monde, que borne la hauteur de construction : il est une dimension, ou une zone déclarée spatiale (ADR-172) | M13 |
| CAP-71 | Grandes distances et grandes vitesses : l'origine flottante (R-462) éprouvée aux vitesses et distances spatiales — précision des poses, prédiction et réseau, CCD et sommeil à très haute vitesse (ADR-172) | M13 |
| CAP-72 | Plafonds par assembly relevés sur mesure : ce que coûtent 128, 256 et 512 corps (simulation, réseau, rendu, sauvegarde) est mesuré, puis Killian choisit les plafonds de R-190 ; chaque plafond relevé a son budget, son LOD ou son repli (ADR-172 Q6) | M12 |
| CAP-73 | Campagne de performance serveur : TPS sous charge réelle (assemblies, joueurs, attaches, corps actifs), part du thread principal, mémoire native et Java, débit réseau ; chaque amélioration mesurée avant et après, aucun chiffre inventé ; prolonge CAP-53 (ADR-172) | M12 |
| CAP-74 | Campagne de performance client : FPS et temps d'image, rendu (lots, instanciation, LOD, culling), interpolation et prédiction, mémoire GPU et RAM, chargement des assets, sous shaders comme sans (ADR-172) | M12 |
| CAP-75 | Changer de manière : pour chaque goulot mesuré, « faut-il le faire autrement ? » — autre algorithme, autre découpage entre threads ou entre natif et Java, autre fréquence (CAP-53) — et pas seulement plus vite ; rien n'est retiré pour raison de coût (ADR-172) | M12 |
| CAP-76 | Types d'énergie : réserves nommées et typées (un plein du mauvais type refusé, débit de recharge borné, réserve sans moteur), motorisation électrique avec récupération au freinage, motorisations multiples — hybride parallèle et prolongateur d'autonomie (ADR-182, demande de Killian) | M5 — **tenue pour M5 le 2026-12-11** (amendement A82) : livrée par ADR-182 14a à 14d le 2026-11-26 (R-1092 à R-1095) ; grille D7 vérifiée, avec une limite écrite (l'hystérésis d'un prolongateur n'est pas sauvegardée : relu entre ses seuils, il reprend au seuil bas) ; guides FR et EN (`docs/guides/addons/moteur`) et trois véhicules dans l'addon témoin ; une réserve sur un objet sans roue est renvoyée hors de M5 (A56) ; essais à deux joueurs le 2026-11-26 (réserves) et le 2026-11-27 (moteur électrique) ; `motor.<nom>.regen` le 2026-11-27 |
| CAP-77 | Joints commandés : la cible, la vitesse et la force maximale du moteur d'un joint se posent à chaud par une variable ou une entrée (CAP-60), une source, un contrôleur Java ou l'API (`Assembly.joints()`), par instance, bornées, sauvegardées et prédites — bras et godet de pelleteuse, flèche de grue, benne, grande roue qu'on démarre et arrête ; CAP-64 et CAP-17 s'en servent, R-932 peut s'y appuyer (audit 7, ADR-160 D8, amendement A52) ; **tenue sauf** (ADR-216, A166, A169, A260) : le moteur se commande par variable, source, contrôleur et API, borné, sauvegardé par nom, prédit chez le conducteur d'un véhicule, exemples `excavator`, `ferris_wheel` et `loading_dock` ; prédiction jouée à deux processus (`prediction.py --bras`, A261) ; ouverts : `drives_joint` (R-932) non exécuté, véhicule prédit à racine fixe impossible | M5b |
| CAP-78 | Surface mobile : un collider déclare une vitesse tangentielle, pilotable par une variable, qui entraîne joueurs, entités, items et assemblies sans que le corps bouge — tapis roulant, escalator, convoyeur, contact au sol d'une chenille (CAP-61) (audit 7, ADR-160 D8, amendement A52) ; **tenue** (ADR-216, A167, A168, A169, A260, A261) : `moving_surfaces` (schéma 18) entraîne caisses, véhicules à roues, mobs et items, commandée par une variable, exemple `conveyor` ; une plateforme, une porte et une rampe commandées portent joueur, mob et caisse (`loading_dock`, T-1034, film) ; portage joué à deux processus (`portage.py --quai`, `--bande`) | M5b ; la bande d'une chenille est une surface mobile (ADR-217 D5, A202) : `ground_contact: false` retire au natif les contacts du dessous, le sol restant tenu par les galets (T-1015, T-1016) |
| CAP-79 | Sources d'état lisibles : les familles `body.*` (vitesses, tangage, roulis, lacet, au sol, dans un fluide) et `joint.*` de l'annexe A.4 produites, pour les pistes, `Assembly.source` et `VehicleView.source`, au serveur comme au client qui prédit ; un contrôleur lit aussi le vecteur vitesse, l'altitude et la part immergée (audit 8, ADR-160 D8, amendement A87) | M5b |
| CAP-80 | Assiette vue : les vues du véhicule et le modèle des occupants suivent le roulis et le tangage de l'assembly, au choix déclaré par siège et par vue (horizon tenu ou solidaire) ; posture de pilote déclarable (deux-roues), en plus d'assis et debout (CAP-13) (audit 8, amendement A87) — vues tenues (R-1118, amendement A118) ; modèle des occupants tenu (R-1119, amendement A133) ; posture de pilote tenue (R-1123, amendement A135) ; occupant debout vu d'un autre client, aux pôles d'une boucle, tenu (R-1668, amendement A351) | M5b |
| CAP-81 | Le regard et la souris comme entrées : lacet et tangage du regard d'un occupant dans le repère de son siège, lisibles comme source et par l'API, prédits ; un axe analogique menable à la souris, regard libre à la demande — tourelle, projecteur, bras de grue, manche ; complète CAP-17, CAP-60 et CAP-77 (audit 8, amendement A87) | M5b |
| CAP-82 | Origine flottante appliquée : R-462 tenu dans la simulation — l'origine se rebase au-delà de 1 024 blocs, tuiles du monde, attaches, prédiction et réseau compris ; CAP-71 l'éprouve ensuite aux échelles spatiales (audit 8, amendement A87) | M5b |
| CAP-83 | Environnement d'une dimension : le vent de 10.6 (`physics.wind`) et la gravité par dimension, réglables, envoyés au natif, répliqués et prédits, le vent lisible comme source — voile, avion, ballon ; la densité de l'air selon l'altitude reste à CAP-63 et CAP-70, les champs de gravité à CAP-66 (audit 8, amendement A87) | M5b |
| CAP-84 | Système d'effets piloté par les données : un effet s'attache à une assembly (socket, part, zone) ou se pose dans le monde sans véhicule (commande, API, definition) ; couleur, vitesse, intensité, taille, durée de vie et débit réglables, menés par des sources (A.4, variables) et réglables à chaud ; le serveur décide des déclenchements, le client simule le visuel (ADR-205) | M9b |
| CAP-85 | Effets de surface sur les véhicules : gouttes d'eau et ruissellement (pluie, sortie de l'eau), saleté et boue qui s'accumulent et se lavent, liées aux canaux d'usure de C-47 ; réglables (ADR-205) | M9b |
| CAP-86 | Brouillard et volumes : nappes locales, dans le monde ou attachées à une assembly, réglables ; aucun post-traitement plein écran (36.3) (ADR-205) | M9b |
| CAP-87 | Créer ses propres effets, à trois niveaux, par l'API publique : les données ; du code Java qui décide de la naissance, du mouvement et de la mort des particules, par lots et non par un appel par particule ; ses propres shaders, chacun avec un repli obligatoire, employé sous shaderpack, à l'échec de compilation ou sur un matériel insuffisant — sans repli, l'effet est refusé et la cause dite ; le joueur choisit un niveau de qualité des effets, et au plus bas c'est le repli qui sert, avec ou sans shaderpack (ADR-205) | M9b |
| CAP-88 | Page « AXION Engine » des réglages graphiques en jeu : ouverte depuis les options vidéo, depuis le bouton « Config » de la liste des mods de Forge et par une touche ; un choix simple (auto, bas, moyen, élevé) puis le détail ; générée depuis la liste des réglages du mod, pour que tout réglage ajouté plus tard y apparaisse sans retoucher l'écran ; réglages sauvegardés, ceux qu'impose le serveur montrés comme tels (R-1830) ; avec Embeddium, Rubidium et les autres variantes présentes sur 1.20.1 qui remplacent l'écran vidéo, la page s'ajoute au leur par une intégration facultative et isolée, vérifiée variante par variante, sans qu'AXION en dépende ; sur une variante inconnue, le bouton des mods et la touche restent | M9 |
| CAP-89 | Rafales et turbulences : le vent de 10.6 varie dans le temps et selon le lieu, réglable par dimension, répliqué et prédit comme lui ; prolonge CAP-83 | M5b |
| CAP-90 | Aspiration : le sillage d'un véhicule réduit la traînée de celui qui le suit (et son appui quand le contenu le déclare), prédit comme le reste | M5b |
| CAP-91 | La poussée d'un moteur dépend de l'air : selon la densité (altitude, CAP-63) et, quand le contenu le déclare, selon la vitesse de l'air à l'entrée | M5b |
| CAP-92 | Aspiration par un réacteur : une zone déclarée devant un moteur attire les entités et les items selon sa poussée, et dit ce qu'elle avale, en événement et en source ; la flamme visible vient avec les effets (M9b) | M5b |
| CAP-93 | Température du moteur : elle monte en marche et redescend à l'arrêt, se lit comme source et par l'API, et permet le démarrage à froid (effets et comportement déclarés par le contenu) | M5b |
| CAP-94 | Dégâts d'ingestion : un réacteur qui avale un objet ou une créature (CAP-92) l'endommage et s'endommage, par le système de dommage | M7 |
| CAP-95 | Conditions d'environnement fournies par un mod, par l'API, selon le lieu et l'instant : vent, densité et température de l'air, pluie, mouillé et adhérence du sol ; lues par la physique de tous les véhicules sans les traiter un à un, combinées entre mods (CAP-39), répliquées et prédites (CAP-40) ; un contrôleur les lit, avec la position du véhicule ; précision (ADR-220 D1, A116) : la gravité aussi, selon le lieu et l'instant | M5b |
| CAP-96 | La portance des surfaces portantes se règle à chaud, par surface, comme les autres paramètres (givre, volets, dommage) ; prolonge CAP-03 et CAP-17 | M5b |
| CAP-97 | Un véhicule autonome charge sa trajectoire quand un mod le demande par l'API (missile, drone) : rayon et nombre bornés, réglables et refusables par le serveur, au budget du gouverneur ; prolonge CAP-35, qui ne sert que le véhicule piloté ; fait (ADR-212 Q3, A173) : `Assembly.requestTrajectoryLoading`, bail de 1 à 1 200 ticks, bornes de R-646, refusable par `world.trajectory.allow_api` ; il avance loin de tout joueur depuis A378 (T-1214 à T-1217), et pendant que des joueurs conduisent lentement ailleurs dans sa dimension depuis A389 (T-1278) ; il n'est plus perdu quand le mod redit sa vitesse à chaque tick depuis A391 (T-1291) ; reste : des engins conduits à plus de 100 m/s sur un terrain neuf peuvent encore l'arrêter quand le serveur tourne plus vite que 20 ticks par seconde | M5b |
| CAP-98 | Détacher ou lancer depuis un véhicule porteur : le véhicule libéré part avec la vitesse de son porteur, et un mod peut écarter la collision entre les deux jusqu'à ce qu'ils soient dégagés ; la trajectoire et les manœuvres restent au mod | M5b |
| CAP-99 | Cockpit dense : des zones cliquables légères, sans volume physique, par centaines, visées une à une depuis le siège, à travers la coque du véhicule qu'on occupe ; clic, molette et glissement pour les boutons, molettes et manettes, validés au serveur | M9 |
| CAP-100 | Roues escamotables : une roue se range et se sort à l'exécution (train d'atterrissage), sa suspension, son contact et son dessin suivant son état, prédits et sauvegardés. **Tenue** par ADR-228 (R-1077, A382) | M5b |
| CAP-101 | Plusieurs poses par siège : un siège déclare des poses selon son réglage, plusieurs par réglage, que le joueur choisit ; prolonge CAP-13 et CAP-80 — poses déclarées et choisies (R-1122, amendement A134) | M5b |
| CAP-102 | Réservoir largable : une assembly attachée peut alimenter son porteur en énergie et lui ajoute sa masse ; larguée, elle emporte ce qui lui reste ; prolonge CAP-76 — **tenue le 2026-12-26** (ADR-229, amendement A380, R-1079) : `energy.stores[].feed { socket, rate }`, versement au natif et dans le monde prédit, débit réglable par `energy.<réserve>.feed` ; masse et largage venaient de R-1093 et R-1009. Limites écrites : `max_fill_rate` borne séparément les attaches et l'API ; ni largage automatique à sec, ni redémarrage seul d'un moteur ; coût mesuré au natif, environ 1,8 µs par versement et par tick | M5b |
| CAP-103 | Écran caméra : une vue du monde prise d'un point du véhicule, orientable et zoomable (nacelle de ciblage, caméra de recul), affichée sur un écran (CAP-54) | M9 |
| CAP-104 | Viseur tête haute : une vitre transparente dont les symboles restent alignés sur le monde vu par l'occupant ; les mêmes symboles peuvent suivre sa tête (casque) | M9 |
| CAP-105 | Coût des détails : écrans, miroirs, caméras et petites pièces ne sont dessinés que s'ils sont vus ; résolution, distance de vue et fréquence de rafraîchissement réglables par le niveau de qualité, un miroir restant utilisable au plus bas (360p) ; coût mesuré avant d'être annoncé | M9 |
| CAP-106 | Objets posables sur une assembly : objets AXION (coffre, coffre double, four, machines, câblage entre eux) posés en jeu, accrochés à une grille ou librement, qui gardent leur contenu et fonctionnent pendant que le véhicule bouge, ouverts à d'autres mods par l'API ; Killian a choisi cette voie (2026-12-13) plutôt que de faire vivre les vrais blocs sur un véhicule | M10 |
| CAP-107 | La vitesse maximale d'un corps (R-180, 300 m/s par défaut) se règle par la definition et par l'API, sans s'arrêter à la vitesse du son : véhicules et missiles de Mach 1 à Mach 10 et au-delà (Mach 10 ≈ 3 400 blocs par seconde), puis les vitesses spatiales de M13 ; un plafond par dimension, réglé par le serveur, s'y ajoute : par défaut vers Mach 2 (680 m/s) là où il y a du terrain, et quasi aucun dans une dimension spatiale (des dizaines de milliers de km/h), borné par la seule précision mesurée (CAP-71) ; précision, contacts et chargement du terrain à ces vitesses mesurés ; **en cours** (ADR-211, amendement A125, 2026-12-17) : les quatre sources et leur ordre (definition, fichier par type et sous-type, API, plafond de dimension), `SET_SPEED_LIMIT` et le plafond interne de `rapier` relevé, les vitesses larges du snapshot et le monde prédit (véhicule et membres de son ensemble, A127) faits ; GameTest d'une cause qui force Mach 10, bornée à 680 m/s par la dimension puis relevée par l'API de la dimension (A127) ; contacts mesurés (une balle ne traverse pas une dalle d'un bloc jusqu'à 3 400 m/s, la traverse à 10 000 m/s) ; précisé le 2026-12-26 (amendement A381) : une caisse lancée sur un coin traverse la dalle dès 1 700 m/s, pas à 680 ; précision mesurée au natif (0,02 bloc au plus après dix secondes de vol, de 100 à 10 000 m/s) ; terrain mesuré jusqu'à 160 m/s (ADR-212) ; véhicule et remorque prédits à 1 000 m/s au natif (T-1224) ; **mesuré en jeu le 2026-12-27** (amendement A383, T-1233 et T-1234) : un engin conduit par un vrai client, à deux processus, tient 100 m/s avec une prédiction sans coupure, téléportation ni écart (verdict `VITESSE` réussi) mais **pas 160 à 350 m/s** (huit passes sur huit échouées à 350, dont une à 20 ms par sens) : le client n'a pas le chunk où se trouve l'engin et la prédiction se coupe (R-640), alors que le serveur tient la vitesse sans arrêt devant le terrain, tick p50 de 7 à 17 ms à 350 m/s ; **instruit le même jour** (amendement A384, ADR-212, T-1236 à T-1239) : le retard était au serveur, avant l'envoi ; trois causes établies tick par tick, corrigées en partie : la prédiction se coupe encore 7 à 45 ticks par vol de 160 à 350 m/s (plus de 1 100 avant à 250 et 350), et le verdict reste **échoué** neuf passes sur neuf ; coût de la composition des bornes : 73 ns par assembly et par tick sans réglage, 0,4 µs avec quatre causes ; **corrigé jusqu'à 250 m/s le même jour** (amendement A388, R-2412, R-2413, T-1270 à T-1276) : l'horloge du serveur ne prend plus de retard sur les chunks, la cadence des entrées ne saute plus d'un tick à grande vitesse ; `VITESSE` réussi trois passes sur trois à 160 et 250 m/s, **deux sur trois seulement à 350 m/s**, terrain généré d'avance ; **reste** : 160 m/s et plus sur un terrain jamais généré (échoué, un vol) ; 350 m/s à chaque passe (le fil du serveur est plein de la lecture des chunks et de l'écoulement de l'eau d'un terrain jamais visité), un champ de hauteurs et un véhicule à roues contre une dalle | M5b |
| CAP-108 | Cabine et lumière qui traverse : un intérieur déclaré reste sombre quand rien ne l'éclaire ; la lumière extérieure (ciel, blocs, lampe tenue) n'y entre que par les surfaces que la definition marque, avec son atténuation et sa teinte ; repli par niveau de qualité ; prolonge CAP-06 | M9 |
| CAP-109 | Son dedans et dehors : un intérieur étouffe et filtre le son, selon les ouvertures (porte, vitre) ; les blocs et les assemblies font obstacle ; chaque son déclare ses deux faces ; prolonge CAP-07 ; l'intérieur se déclare ici et CAP-108 le réutilise en M9 | M8 |
| CAP-110 | Propagation du son à grande distance : il porte au-delà de la distance de suivi des entités, arrive avec le retard de la vitesse du son, et une source supersonique n'est entendue qu'au passage de son onde de choc, bang compris, sa force selon l'altitude et la distance ; prolonge CAP-07 | M8 |
| CAP-111 | Objet et onglet créatif des véhicules : chaque véhicule chargé apparaît dans un onglet créatif AXION, rempli depuis les definitions, et se pose dans le monde avec son objet ; un seul objet du moteur porte l'identifiant de la definition, sans registre par definition (ADR-162 D2 inchangé). Promis « dès M5 » par CAP-27 et manqué à la clôture de M5 | M5b |
| CAP-112 | Vol sans terrain : très haut au-dessus du sol, ou dans une dimension sans terrain, le moteur continue de faire voler un véhicule, ses occupants et ses attaches sans charger ni générer ce qu'il y a dessous, et le sol ne se charge qu'à l'approche ; un terrain non chargé ne compte alors plus comme un mur pour un engin qui en est loin (R-640 amendée au chantier) ; hauteur et conditions décidées dans l'ADR ; prolonge CAP-35 ; fait (ADR-212 D6, R-647, A172) : vide hors de la hauteur de construction, dans une dimension déclarée sans terrain et au-dessus du sol estimé plus une marge ; un joueur à bord fait générer sa distance d'affichage par Minecraft (limite, Q5) | M5b |
| CAP-113 | Échelle des distances : par dimension, réglée par le serveur ou par le mod de la dimension, 1 par défaut ; vitesses, compteur, air et son restent en grandeurs réelles, et la distance parcourue en blocs est divisée par l'échelle ; dans l'espace, elle ne s'applique qu'au grand trajet, ce qui est proche (contacts, amarrage, marche à bord, engins voisins) restant à 1 bloc = 1 mètre ; R-102 amendée au chantier, la tenue des deux ensemble décidée dans l'ADR ; prolonge CAP-107 et CAP-82, éprouvée aux échelles spatiales avec CAP-71 | M5b |
| CAP-114 | Par l'API : retrouver une assembly par son UUID, énumérer celles d'un monde, imposer ses vitesses linéaire et angulaire, lire sa masse et son inertie (ADR-220 D2) ; faits : `byId`, `all` et les vitesses imposées (ADR-211 D10, A126), la masse, le centre de masse et le tenseur d'inertie (`Assembly.massProperties`, `axion_assembly_mass`, A127) | M5b |
| CAP-115 | Corps de collision statiques déclarés par un mod, sans assembly : une station, un astéroïde (ADR-220 D6) | M13 |
| CAP-116 | Courants : l'eau qui coule de Minecraft entraîne un corps qui y flotte, selon la vitesse du courant par boîte de fluide, à découper avec les tuiles et à prédire comme elles ; proposée par ADR-213 Q4, non tenue par CAP-18 ni CAP-62, où l'eau reste immobile ; affectée à M12 par Killian le 2026-12-26 (A374) | M12 |
| CAP-117 | Échelle des distances propre à une assembly : un mod la pose par l'API, avec les bornes, la bande et les axes de celle d'une dimension, et elle remplace pour l'assembly celle de sa dimension (1 l'en exempte) ; un ensemble attaché dont les membres diffèrent prend la plus petite ; sauvegardée, prédite par le client, suivie d'une grappe à l'autre (ADR-207, précision du 2026-12-17, A181) ; tenue | M5b |
| CAP-118 | Habitacle : un voyageur dans un véhicule fermé (train, avion, vaisseau) n'en sort que par une ouverture libre — debout, parois, toit, plancher et vitres l'arrêtent et la porte fermée fait corps avec la paroi, ouverte elle laisse passer, par une porte qui est un corps suivant une variable ; assis, la définition conditionne la descente voulue sur une variable de l'assembly (`seats[].exit_when`), sans jamais refuser une éjection ; tenue pour ce qui se déclare avec CAP-14 et CAP-13 (ADR-222, A182) ; reste hors de la capacité : le vantail qui emporte celui qui est dessus (CAP-78) et le joueur pris dans une porte qui se ferme | M5b |
| CAP-119 | Poussée vectorielle : la poussée d'un propulseur s'incline autour d'un axe selon une entrée du conducteur (direction, lacet, tangage, roulis), sans second corps — tuyère de jet, hors-bord, hydrojet, poussée vectorielle de fusée ou d'avion ; une tuyère qui est le node d'un corps mobile suit déjà ce corps par CAP-77 ; tenue pour ce qui se déclare (`propulsion.thrusters[].gimbal`, ADR-213 tranche 6, A247) ; reste hors de la capacité : un angle mené par une source ou une variable | M5b |
| CAP-120 | Commandes à portée de main : l'occupant d'un siège actionne sans se lever les boutons, leviers et portes de son véhicule que son siège déclare, et eux seuls, l'œil dans la cabine ou à l'air libre, à l'arrêt ou en marche ; prolonge CAP-118 — tenue pour le clic (`seats[].buttons`, R-794, A296, A297) | M5b |
| CAP-121 | Registre de périphériques d'axe : un mod déclare par l'API un périphérique (manette, volant, pédalier, joystick) et la manière dont il alimente un axe de siège, sans que la liste fermée des sources d'un axe s'étende dans le moteur ; prolonge CAP-11 (« chaque liste fermée s'étend par un registre ») et CAP-60 ; proposée par ADR-208 (clôture, point 3) et ADR-223 D2, inscrite et affectée à M12 par Killian le 2026-12-26 (A374), car elle est de l'API, non de la physique | M12 |
| CAP-122 | Piloter à la souris : libre, le joueur montre une direction du monde et le véhicule s'y tourne de lui-même ; dans un cercle au milieu de l'écran, l'écart du curseur au centre est la position du manche ; le créateur choisit siège par siège l'une, l'autre ou le clavier seul, règle les gains et les bornes, et peut laisser le joueur choisir ; vaut pour un avion, un véhicule à roues ou à chenilles, une tourelle, une pelleteuse ; complète CAP-60 et CAP-81 — **tenue le 2026-12-29** (ADR-230, amendement A393, R-1132) : `seats[].mouse`, au client, sans frontière changée. Restes écrits : un client réel et un film ; lire ou imposer le mode par l'API ; gains par assembly à chaud ; correction de tir, laissée au contenu | M5b |
| CAP-123 | La collision déformée partout où elle est lue : le solveur, les joueurs qui marchent dessus, les passagers debout, les rayons et le monde prédit du conducteur voient la forme refitée de **cette** assembly, au même tick, et non celle de sa definition ; une assembly intacte garde la forme partagée, sans coût ; prolonge CAP-14 (audit 9, ADR-231, amendement A394 ; jalon proposé) | M6 |
| CAP-124 | Ce qui est monté sur une tôle la suit : roue, propulseur, surface portante, siège, vue, feu et capteur se déplacent et se désalignent avec la zone qui les porte ; à l'image par défaut, l'effet sur la conduite étant déclaré par la definition ; prédit ; prolonge R-941, qui ne parle que des sockets (audit 9, ADR-231, amendement A394 ; jalon proposé) | M6 |
| CAP-125 | Les appuis sans collider frappent : une roue, une chenille, une patte ou un bogie, dont l'appui est un rayon, produit un impact des deux côtés (l'engin écrasé et la jante), sans qu'un engin arrêté sur un autre le ronge (audit 9, ADR-231, amendement A394 ; jalon proposé) ; **impacts produits au natif** (ADR-235 D5, amendement A398, T-1357 à T-1359) pour la roue, la chenille et la patte ; un bogie, tenu à sa voie, n'appuie sur aucun corps ; reste à voir en jeu, avec le champ | M6 |
| CAP-126 | L'écrasement lent : une charge tenue (presse, godet, poids posé) déforme par sa force, jusqu'à un équilibre qui s'atteint et s'arrête, sans vitesse d'impact (audit 9, ADR-231, amendement A394 ; jalon proposé) ; **impacts produits au natif** (ADR-235 D4, R-1180, amendement A398, T-1349, T-1350) ; reste à voir en jeu, avec le champ | M6 |
| CAP-127 | Les corps fixes et les corps menés (glissière, barrière, bâtiment, plateforme) se déforment, collision comprise (audit 9, ADR-231, amendement A394 ; jalon proposé) | M6 |
| CAP-128 | Les grandes pièces : une coque ou une aile longue se couvre de plusieurs régions sans fente à la couture, avec des creux à l'échelle du choc ; automatique, réglable par la definition (audit 9, ADR-231, amendement A394 ; jalon proposé) ; **tenue côté compilation** (ADR-234, amendement A397) : une pièce qui demande plus de 16 nœuds par axe est pavée, les nœuds des coutures se placent aux mêmes bits (table de coutures, validée), T-1339 ; le champ qui lit et écrit les nœuds de couture sous leur propriétaire est au chantier 4 | M6 |
| CAP-129 | L'état de départ : une assembly naît déjà endommagée (épave, décor), par la definition ou par l'API, bornée comme un impact, sauvegardée (audit 9, ADR-231, amendement A394 ; jalon proposé) | M6 |
| CAP-130 | Le terrain prêt devant un engin : l'API dit jusqu'où les chunks de sa course sont complets et leurs entités chargées (ce que R-649 teste), au serveur et en lecture, pour qu'un mod règle sa vitesse par `forceMaxSpeed` ; le client ne le connaît pas et ne répond rien ; prolonge CAP-97 et CAP-107 ; demandée par Killian le 2026-12-29 (audit 9, ADR-231, amendement A394 ; jalon proposé) ; **tenue** (ADR-233, amendement A396) : `Assembly.terrainAhead(horizon)`, une lecture du serveur qui suit la marche et le prédicat de R-649, sans freiner ; le client la refuse (R-1755) plutôt que de la deviner ; T-1310 en pur, T-1311 en jeu **écrit, non joué** avant la recette de M6 | M6 |
| CAP-131 | Le choc étalé : l'écrasement de la tôle freine l'engin sur sa course au lieu d'un arrêt en un sous-pas, l'énergie prise par la déformation étant ôtée au mouvement ; prédit (audit 9, ADR-231, amendement A394 ; jalon proposé) | M7 |

Hors périmètre, par décision de Killian du 2026-11-10 : construire en jeu des véhicules ou des objets à partir
de blocs de Minecraft. AXION importe des modèles 3D (ADR-160 D2).

---

# FINAL V1.0 IMPLEMENTATION CONTRACT

## 1. Confirmations formelles

```text
1.  Le présent cahier des charges (révision 2) est GELÉ en V1.0.
2.  Il constitue la SOURCE DE VÉRITÉ UNIQUE du projet AXION ENGINE.
3.  Le projet est INDÉPENDANT de RUSTFORGE-X : dépôt, code, architecture,
    build, tests et releases propres.
4.  Le projet FONCTIONNE SANS RUSTFORGE-X, sans dégradation d'aucune sorte.
5.  Le projet DOIT FONCTIONNER avec RUSTFORGE-X installé simultanément.
6.  RUSTFORGE-X N'EST PAS une dépendance, ni obligatoire, ni optionnelle,
    ni déclarée dans mods.toml.
7.  Une INTÉGRATION OPTIONNELLE (C-76) peut être utilisée ; elle est réflexive,
    isolée, désactivable, et aucune fonctionnalité d'AXION n'en dépend.
8.  AUCUNE DÉPENDANCE CIRCULAIRE n'est autorisée ni possible par construction.
9.  L'agent de développement PEUT COMMENCER DIRECTEMENT au jalon M0.
10. AUCUNE NOUVELLE FONCTIONNALITÉ FONDAMENTALE n'est requise avant le démarrage.
11. TOUTE EXTENSION FUTURE est explicitement hors du périmètre V1.0 (PARTIE 36).
12. LES CRITÈRES D'ACCEPTATION de la PARTIE 38 constituent la définition de
    « terminé ».
13. LA DÉFORMATION CONTINUE DE GÉOMÉTRIE EST UNE FONCTIONNALITÉ V1.0
    OBLIGATOIRE, générique, et son absence rend la V1.0 non conforme.
```

## 2. Boucle de travail obligatoire

```text
READ SPEC -> INSPECT REPOSITORY -> PLAN -> IMPLEMENT -> BUILD -> TEST -> FIX
          -> BENCHMARK -> DOCUMENT -> PACKAGE -> RELEASE
```

```text
2.1  Avant d'écrire du code : lire la fiche du composant (PARTIE 5) et la partie
     dédiée s'il en a une.
2.2  Après chaque implémentation : builder ET exécuter immédiatement les tests sans le jeu
     (formatage, lint, tests natifs et unitaires, build) ; le jeu ne se lance pas à chaque chantier (2.6).
2.3  Un travail n'est pas terminé tant que sa Definition of Done n'est pas cochée.
2.4  Ne jamais empiler plusieurs composants dont le build ou les tests sans jeu ne sont pas verts.
2.5  Chaque jalon se termine par un JAR installable et jouable.
2.6  Le jeu se lance une seule fois par jalon, à sa fin : recette unique (clients à deux processus, GameTests
     complets, films), images, valeurs et journaux critiqués, corrections en une vague, rejeu jusqu'à ce que ce
     soit propre. Pendant un chantier, le jeu ne se lance que pour reproduire un défaut ou prouver un correctif
     précis. Aucun test n'est désactivé ni aucun invariant affaibli : la Definition of Done d'un jalon exige
     toujours ses essais en jeu (amendement A369).
```

## 3. Interdictions absolues

```text
3.1  NE JAMAIS écrire TODO, FIXME, todo!(), unimplemented!(), "placeholder" ou
     une implémentation factice dans un module STABLE ou EXPERIMENTAL.
3.2  NE JAMAIS inventer un chiffre de performance.
3.3  NE JAMAIS écrire une branche conditionnelle sur un nom de mod, de véhicule
     ou de contenu dans le moteur.
3.4  NE JAMAIS SUPPRIMER OU RÉDUIRE UNE FONCTIONNALITÉ POUR RAISON DE COÛT.
     Ajouter un niveau de qualité, un budget, un LOD ou un fallback à la place.
3.5  NE JAMAIS muter l'état Minecraft hors du thread autoritatif.
3.6  NE JAMAIS émettre un appel OpenGL hors du render thread.
3.7  NE JAMAIS laisser une panic Rust traverser la frontière FFI.
3.8  NE JAMAIS faire un appel FFI par élément là où un lot est possible.
3.9  NE JAMAIS transformer un collider de body dynamique en trimesh.
3.10 NE JAMAIS transmettre de données de déformation par sommet ou par nœud
     en régime normal.
3.11 NE JAMAIS laisser le client produire de la déformation plastique autoritative.
3.12 NE JAMAIS utiliser une fonction transcendante ou un ordre d'itération
     instable dans le noyau déterministe.
3.13 NE JAMAIS faire confiance à une donnée venant du client, d'un asset, d'un
     datapack, d'un NBT ou du cache.
3.14 NE JAMAIS affaiblir un invariant INV-xx pour faire passer un test.
3.15 NE JAMAIS désactiver un test pour le faire passer.
3.16 NE JAMAIS déclarer une fonctionnalité STABLE ou EXPERIMENTAL sans ses tests,
     ses métriques, son budget, son fallback et sa documentation.
3.17 NE JAMAIS écrire de donnée AXION hors du NBT AXION et de <gameDir>/axion/.
3.18 NE JAMAIS ouvrir de connexion réseau sortante.
3.19 NE JAMAIS redistribuer Minecraft, Forge, un mod tiers ou un asset tiers.
3.20 NE JAMAIS ajouter une dépendance, un import ou un jar de RUSTFORGE-X.
3.21 NE JAMAIS supposer que RUSTFORGE-X est présent, absent, dans une version
     donnée, ou qu'il honore une indication d'AXION.
3.22 NE JAMAIS utiliser un pool de threads global partagé du processus.
3.23 NE JAMAIS générer de classe Java à l'exécution.
3.24 NE JAMAIS ajouter une cible Mixin hors du code Minecraft, ni rendre une
     injection obligatoire au démarrage.
3.25 NE JAMAIS bloquer le thread autoritatif sans deadline.
```

## 4. Obligations

```text
4.1  Tout composant expose ses métriques, son budget et son niveau de maturité.
4.2  Tout chemin optimisé a un fallback testé.
4.3  Toute fonctionnalité coûteuse a des niveaux de qualité tous implémentés.
4.4  Toute dégradation est journalisée, expliquée et réversible.
4.5  Toute donnée non prouvée est traitée comme le pire cas.
4.6  Tout commit cite ses identifiants : feat(C-42): ... [R-1220, T-810].
4.7  Toute option a défaut, plage, validation et documentation générée.
4.8  Tout nouveau code d'erreur est ajouté à l'ANNEXE A.1.
4.9  Toute structure persistée porte magic, version de schéma et CRC.
4.10 Toute allocation native est comptée dans un budget.
4.11 Toute divergence volontaire avec ce document exige un ADR daté.
4.12 Tout défaut corrigé donne lieu à un test de non-régression.
4.13 Toute release publie l'état réel de la vérification de coexistence.
4.14 Tout ajout au noyau déterministe est accompagné de vecteurs d'or.
```

## 5. Autonomie de décision

L'agent PEUT décider seul : structures internes non spécifiées, découpage en modules, noms internes, style, organisation des tests, micro-optimisations sans effet sémantique, ordre d'implémentation dans un jalon, bibliothèques Rust courantes sous réserve de licence, de SBOM et de non-contradiction avec un ADR.

L'agent NE DOIT PAS décider seul : modifier un contrat `IF-xx` ou l'ABI, modifier un `DM-xx` sans migration ni test de parité, modifier ou affaiblir un `INV-xx`, ajouter une dépendance structurante ou une bibliothèque native tierce, ajouter une cible Mixin, **réduire le périmètre V1.0**, modifier la licence, publier une release.

## 6. Gestion de l'incertitude

```text
6.1  Ambiguïté -> option la plus conservatrice pour la correction, + ADR.
6.2  Mesure manquante -> implémenter la mesure d'abord, jamais deviner.
6.3  Preuve de sûreté manquante -> ne pas activer, rester au comportement sûr.
6.4  Test instable -> défaut réel.
6.5  Gain non reproductible -> inexistant.
6.6  Hypothèse H-xx invalidée -> appliquer le repli prévu et documenter.
6.7  Fonctionnalité trop coûteuse -> ajouter un niveau de qualité, jamais la retirer.
6.8  Ne jamais demander « que dois-je coder maintenant ? » : la réponse se déduit
     du jalon courant (PARTIE 37) et de la Definition of Done.
```

## 7. Critère final

```text
Le travail est terminé lorsque, sur une machine vierge :

   git clone <repo>
   ./gradlew clean build

   produit axion-1.0.0-mc1.20.1-forge47.jar ;

   ce JAR se charge sur Minecraft 1.20.1 + Forge 47.x, client et serveur dédié ;
   un objet 3D physique, déformable et destructible est créé avec un seul GLB et
   un seul JSON, sans écrire de Java ;
   un véhicule est pilotable en multijoueur, se CABOSSE RÉELLEMENT à l'impact,
   perd des pièces qui deviennent des débris cabossés, révèle ses éléments
   internes, se raye, se salit, et se répare progressivement ;
   la déformation est visible chez tous les clients, identique au serveur,
   persiste après sauvegarde et rechargement, et se reflète dans la collision ;
   /axion status affiche budgets mesurés, niveaux de qualité et causes ;
   les benchmarks archivés existent pour B-01..B-30, dont la déformation à
   chacun de ses cinq niveaux ;
   le scénario de bout en bout T-970 et son variant T-971 sont verts ;
   la matrice de coexistence est verte, RUSTFORGE-X simulé et, s'il est
   disponible, RUSTFORGE-X réel ;
   la checklist de la PARTIE 38 est intégralement cochée ;
   et le retrait du JAR laisse le monde parfaitement chargeable et jouable.

Tant qu'un seul de ces points est faux, le projet n'est pas terminé.
```

---

**FIN DU CAHIER DES CHARGES AXION ENGINE V1.0 (RÉVISION 2.1) — FINAL / FROZEN**
