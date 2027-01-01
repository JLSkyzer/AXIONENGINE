# Décisions d'architecture (ADR)

Un ADR fige une décision importante : son contexte, ce qui est choisi, ce qui est écarté et ce que ça change.
Une décision de contrat (ABI, protocole, sauvegarde, API publique) passe par un ADR que Killian accepte avant
le code. Les fichiers restent à plat, leurs chemins étant cités partout ; cet index les range par sujet,
le plus récent en tête.

Généré par `python tools/spec/adr_index.py` : ne pas éditer à la main.

## Capacités exigées et organisation

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-232](ADR-232.md) | Le contrat commun de M6 : l'impact, le champ, leurs formats et les numéros de version | 2026-12-29 | accepté |
| [ADR-231](ADR-231.md) | Audit 9 (2026-12-29) — l'ouverture de M6 | 2026-12-29 | accepté |
| [ADR-161](ADR-161.md) | L'organisation du dépôt | 2026-11-10 | accepté |
| [ADR-160](ADR-160.md) | Les capacités que le CDC ne prévoyait pas : inscrites, jamais oubliées | 2026-11-10 | accepté |

## Jalons et Definition of Done

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-227](ADR-227.md) | Clôture de M5b — dossier de décision | 2026-12-25 | accepté |
| [ADR-221](ADR-221.md) | L'espace avant la 1.0 : l'Espace passe en M13, la Release en M14 | 2026-12-17 | accepté |
| [ADR-196](ADR-196.md) | La 1.0 avant l'espace : la Release passe en M13, l'espace en M14 | 2026-12-08 | accepté |
| [ADR-146](ADR-146.md) | La Definition of Done de M3 se prononce sur un périmètre borné, composant par composant | 2026-10-17 | accepté |
| [ADR-144](ADR-144.md) | DoD de M3 : niveaux de qualité renvoyés, export cliente des métriques, tests hors liste attribués au jalon de leur composant | 2026-10-16 | accepté |
| [ADR-141](ADR-141.md) | Tests de M2 que le CDC ne décrit que par plages : T-240..T-244, T-280..T-284, T-400..T-404 | 2026-10-15 | accepté |
| [ADR-137](ADR-137.md) | La Definition of Done de M2 se prononce sur un périmètre borné, composant par composant | 2026-10-15 | accepté |
| [ADR-130](ADR-130.md) | T-310..T-312 attribués ; T-312 demande DM-08 sur la frontière (masse et centre de masse déclarés, R-622) et le marquage REFITTABLE (R-623) | 2026-10-12 | accepté |
| [ADR-128](ADR-128.md) | Tests de M3 qui ne peuvent pas se jouer en M3 : T-493, l'overlay de T-491d, T-308 et T-309 | 2026-10-10 | accepté |
| [ADR-125](ADR-125.md) | Attribution des tests T-370..T-375 (C-38) et T-380..T-384 (C-39) | 2026-10-06 | accepté |

## Sièges et véhicules

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-248](ADR-248.md) | Un appui par rayon ne lance pas ce qu'il écrase | 2026-12-31 | accepté |
| [ADR-243](ADR-243.md) | L'API du dommage, les outils et les attaches : écouteurs, tickets, multiplicateurs, journal, commandes, transfert, aucune touche dans le moteur (M6, chantier 10) | 2026-12-29 | accepté |
| [ADR-242](ADR-242.md) | Ce qui suit la tôle : sockets, sièges, roues, propulseurs, surfaces, traînée, et les joints qu'une animation mène | 2026-12-29 | accepté |
| [ADR-236](ADR-236.md) | Le dommage : répartition, zones, santé, étapes, actions, sources de Minecraft, entités et occupants (M6, chantier 3) | 2026-12-29 | accepté |
| [ADR-235](ADR-235.md) | Les impacts : énergie du tick, partage, indentation, charge lente, auteur (M6, chantier 2) | 2026-12-29 | accepté |
| [ADR-233](ADR-233.md) | Le terrain prêt devant l'engin (M6, chantier 11, CAP-130) | 2026-12-29 | accepté |
| [ADR-230](ADR-230.md) | Piloter à la souris : libre, ou dans un cercle (CAP-122) | 2026-12-29 | accepté |
| [ADR-229](ADR-229.md) | Le réservoir largable : une réserve se vide dans l'assembly attachée (CAP-102) | 2026-12-26 | accepté |
| [ADR-228](ADR-228.md) | Les roues escamotables | 2026-12-26 | accepté |
| [ADR-220](ADR-220.md) | Ce qu'un mod tiers demande à l'API : milieu, transfert, lecture et vitesses, corps statiques | 2026-12-17 | accepté le 2026-12-17 par l'auteur du projet (découpage proposé, puis « je valide ») |
| [ADR-219](ADR-219.md) | Les marcheurs : des pattes déclarées, posées au sol, pilotées et prédites (CAP-64) | 2026-12-17 | accepté (choix recommandés, sous l'autonomie donnée par Killian) |
| [ADR-218](ADR-218.md) | Les véhicules sur rails : blocs de Minecraft, courbes du modèle, inversions (CAP-19) | 2026-12-17 | accepté (choix recommandés, sous l'autonomie donnée par Killian) |
| [ADR-217](ADR-217.md) | Les chenilles et la charge portée (CAP-61, CAP-34) | 2026-12-17 | accepté (choix recommandés, sous l'autonomie donnée par Killian) |
| [ADR-216](ADR-216.md) | Les joints commandés et la surface mobile (CAP-77, CAP-78) | 2026-12-17 | accepté (choix recommandés, sous l'autonomie donnée par Killian) |
| [ADR-215](ADR-215.md) | Les deux-roues : un équilibre déclaré, prédit et remplaçable (CAP-19) | 2026-12-17 | accepté (choix recommandés, sous l'autonomie donnée par Killian) |
| [ADR-214](ADR-214.md) | L'air : surfaces portantes et gouvernes, hélices et rotors, plus léger que l'air, vent et environnement (CAP-17, CAP-63, CAP-83, CAP-89 à CAP-93, CAP-95, CAP-96, CAP-98) | 2026-12-17 | accepté (choix recommandés, sous l'autonomie donnée par Killian) |
| [ADR-213](ADR-213.md) | L'eau : flottaison continue, hélice, safran, ballasts (CAP-18, CAP-62) | 2026-12-17 | accepté (choix recommandés, sous l'autonomie donnée par Killian) |
| [ADR-212](ADR-212.md) | Charger la trajectoire d'un véhicule piloté, et voler sans terrain (CAP-35, CAP-112) | 2026-12-17 | accepté (choix recommandés, sous l'autonomie donnée par Killian) |
| [ADR-209](ADR-209.md) | L'assiette vue : vues et occupants penchés avec le véhicule, posture de pilote (CAP-80, CAP-101) | 2026-12-17 | accepté (choix recommandés, sous l'autonomie donnée par Killian) |
| [ADR-208](ADR-208.md) | Les entrées de pilotage : axes progressifs, tangage, roulis et lacet, regard (CAP-60, CAP-81, CAP-17) | 2026-12-17 | accepté (accord général) |
| [ADR-204](ADR-204.md) | Le véhicule sans roues : déclaré, propulsé, lisible, poussé sur un corps nommé (CAP-17, CAP-79, CAP-11) | 2026-12-12 | accepté |
| [ADR-189](ADR-189.md) | L'échelle d'une instance, par commande et par API (CAP-34) | 2026-12-02 | accepté |
| [ADR-185](ADR-185.md) | Le joueur porté dit lui-même sa place sur l'assembly (CAP-14) | 2026-11-26 | accepté |
| [ADR-184](ADR-184.md) | Ce que les autres joueurs voient d'une entité portée (CAP-14) | 2026-11-26 | accepté |
| [ADR-183](ADR-183.md) | Déplacer, figer et pousser une assembly (CAP-34, CAP-11) | 2026-11-26 | accepté |
| [ADR-182](ADR-182.md) | Les énergies : réserves typées, moteur électrique, hybride (CAP-12, nouvelle CAP-76) | 2026-11-26 | accepté |
| [ADR-179](ADR-179.md) | Une attache suit le crochet renommé de l'autre assembly (CAP-38) | 2026-11-25 | accepté |
| [ADR-178](ADR-178.md) | Un joueur debout sur une assembly : la collision, le support, le transport et la poussée (CAP-14) | 2026-11-25 | accepté |
| [ADR-177](ADR-177.md) | La pose et l'échelle des occupants, et le mannequin du joueur (CAP-13, CAP-56 ; la direction de CAP-14) | 2026-11-18 | accepté |
| [ADR-176](ADR-176.md) | Énergie, démarrage, usure des pneus et météo (CAP-12, CAP-20) | 2026-11-18 | accepté |
| [ADR-175](ADR-175.md) | Le contenu qui évolue sous les sauvegardes, et le rechargement à chaud (CAP-38, CAP-33) | 2026-11-18 | accepté |
| [ADR-174](ADR-174.md) | Événements, déclencheurs et actions de contenu (CAP-02, CAP-04, CAP-05, CAP-11, CAP-16) | 2026-11-18 | accepté |
| [ADR-173](ADR-173.md) | Les sources lues par le serveur, et la phase d'enregistrement du client (CAP-43, CAP-45) | 2026-11-18 | accepté |
| [ADR-172](ADR-172.md) | Les véhicules qu'on n'avait pas nommés, l'espace, et un jalon d'optimisation (CAP-60 à CAP-75) | 2026-11-18 | accepté |
| [ADR-171](ADR-171.md) | Les attaches entre assemblies et l'ensemble attaché (C-48, CAP-15, CAP-37) | 2026-11-15 | accepté |
| [ADR-170](ADR-170.md) | La caméra de véhicule et le tableau de bord (CAP-10) | 2026-11-15 | accepté |
| [ADR-168](ADR-168.md) | La prédiction du véhicule piloté : monde prédit, corrections, rejeu | 2026-11-12 | accepté |
| [ADR-167](ADR-167.md) | Les paramètres d'une instance : réglage à chaud, causes composées, contrôleurs de véhicule | 2026-11-12 | accepté |
| [ADR-163](ADR-163.md) | Ce qui s'allume et bouge : état du véhicule, variables, touches libres, canaux pilotés | 2026-11-11 | accepté |
| [ADR-159](ADR-159.md) | Les véhicules : roues par rayon, motopropulseur, réplication et prédiction | 2026-11-09 | accepté |
| [ADR-158](ADR-158.md) | Les sièges, la montée et le canal des entrées du client | 2026-11-05 | accepté |

## Definitions et contenu

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-156](ADR-156.md) | Étapes 4 et 5 de C-27 : `CompiledDefinition` compilée par le natif, registre de session, ABI 12 | 2026-10-30 | accepté |
| [ADR-145](ADR-145.md) | Matériaux physiques et mappage bloc → matériau : le format des données de pack | 2026-10-16 | accepté |
| [ADR-134](ADR-134.md) | T-630..T-634 en M2 : les cinq definitions de démonstration existent, se chargent et se valident ; leur fonctionnement reste T-970 | 2026-10-13 | accepté |
| [ADR-132](ADR-132.md) | Les groupes de collision d'une definition passent par les `ColliderDesc` de `PHYS` | 2026-10-13 | accepté |
| [ADR-109](ADR-109.md) | Lecture du schéma de definition 1 | 2026-09-13 | accepté
- |

## Physique

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-238](ADR-238.md) | La collision déformée : des convexes taillés dans le collider, une forme par instance | 2026-12-29 | accepté |
| [ADR-211](ADR-211.md) | La vitesse maximale réglable : quatre sources, un plafond par dimension (CAP-107) | 2026-12-17 | accepté |
| [ADR-210](ADR-210.md) | Un être vivant pèse son volume : poussé, il ne dévie une assembly qu'à proportion des masses (R-614, R-717) | 2026-12-17 | accepté |
| [ADR-201](ADR-201.md) | L'état des couplages : prédit, montré, et la cause d'une échelle | 2026-12-10 | accepté |
| [ADR-188](ADR-188.md) | Joints engrenage et crémaillère, échelle d'une definition (CAP-34) | 2026-12-02 | accepté |
| [ADR-181](ADR-181.md) | Le matériau sous la roue, à l'API et à l'écran (CAP-20, CAP-11) | 2026-11-25 | accepté |
| [ADR-180](ADR-180.md) | Le matériau du sol sous chaque roue (CAP-20) | 2026-11-25 | accepté |
| [ADR-152](ADR-152.md) | Rapier 0.35.3 vendorisé et corrigé : moteurs et friction résolus avec les axes bloqués, impulsion publiée par joint | 2026-10-22 | accepté |
| [ADR-151](ADR-151.md) | Les joints de M4 : une assembly porte plusieurs corps, reliés par les joints impulsionnels de Rapier ; schéma de definition 2, ABI 7 | 2026-10-22 | accepté |
| [ADR-149](ADR-149.md) | Le matériau physique passe la frontière : une table DM-07 par la file de commandes, un index par collider et par tuile | 2026-10-17 | accepté |
| [ADR-147](ADR-147.md) | `collision.resolution` est un nombre de voxels : 100 000 par défaut, de 10 000 à 1 000 000 | 2026-10-17 | accepté |
| [ADR-123](ADR-123.md) | Intégration du monde physique (C-31 tranche 5) : observateurs, proxies vanilla, dégradation et défaillances | 2026-10-04 | accepté |
| [ADR-120](ADR-120.md) | Emprise physique courante des corps, pour la hitbox vanilla (R-702) | 2026-10-02 | accepté |
| [ADR-117](ADR-117.md) | Opcodes de tuiles de collision du monde sur `SimIn` (IF-03) | 2026-09-30 | accepté |
| [ADR-114](ADR-114.md) | Protocole de commande de `SimIn` (IF-03) | 2026-09-20 | accepté |
| [ADR-113](ADR-113.md) | Événements physiques : foyer DM, handle de frontière, et valeurs de genre | 2026-09-19 | accepté
- |
| [ADR-112](ADR-112.md) | Rapier 0.35 : broad phase BVH, solveur TGS-soft, et la correspondance avec la PARTIE 10 | 2026-09-19 | accepté
- |

## Rendu

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-246](ADR-246.md) | La déchirure se voit, les cibles de morph se déclarent, le rendu lit le champ du natif | 2026-12-29 | accepté |
| [ADR-239](ADR-239.md) | Montrer le champ : une variante de shader, des pages sales, un niveau par assembly | 2026-12-29 | accepté |
| [ADR-164](ADR-164.md) | Le filtrage anisotrope des textures d'AXION | 2026-11-11 | accepté |
| [ADR-157](ADR-157.md) | L'emprise exacte des assemblies articulées et animées au culling | 2026-11-05 | accepté |
| [ADR-154](ADR-154.md) | Culling, LOD et instancing de M4 : IF-05, contexte de rendu séparé, ABI 9 | 2026-10-28 | accepté |
| [ADR-133](ADR-133.md) | Métriques de rendu, mémoire native et textures : ce qui reste à compter | 2026-10-13 | accepté |
| [ADR-129](ADR-129.md) | Le backend vanilla n'est imposé que par un shaderpack en usage, et le choix se refait quand le pack change | 2026-10-12 | accepté |
| [ADR-127](ADR-127.md) | Backend NATIVE_GL en M3 : données, ressources GPU, shaders et passes (C-60, C-62, C-63) | 2026-10-10 | accepté |
| [ADR-121](ADR-121.md) | Géométrie de debug native et premier overlay : `colliders` (C-67) | 2026-10-02 | accepté |
| [ADR-118](ADR-118.md) | Couture de rendu : abstraction de backend, passe `RenderLevelStageEvent`, acheminement du maillage (GEOM) au client | 2026-10-01 | accepté |

## Animation

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-155](ADR-155.md) | L'animation de M4 : format SKEL/ANIM, `ax-anim`, graphe vivant, skinning et palettes | 2026-10-29 | accepté |

## Réseau et persistance

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-241](ADR-241.md) | La sauvegarde du champ et de l'état de dommage : par nom, en nombres complets, sans rien perdre en silence | 2026-12-29 | accepté |
| [ADR-240](ADR-240.md) | Le champ de déformation par le réseau : impacts, instantanés, empreintes, et une seule forme chez le client | 2026-12-29 | accepté |
| [ADR-186](ADR-186.md) | Les messages du client au serveur se comptent par genre (R-1690) | 2026-11-27 | accepté |
| [ADR-169](ADR-169.md) | Le rattrapage de la course de connexion de Forge 47, chez le joueur | 2026-11-14 | accepté |
| [ADR-153](ADR-153.md) | La persistance de M4 : schéma NBT 3, état restauré à la création (ABI 8), journal latéral, `CustomData` | 2026-10-25 | accepté |
| [ADR-150](ADR-150.md) | Le réseau de M4 : l'entité de Minecraft porte la visibilité, le canal d'AXION porte l'état ; handshake à la connexion, modèles compilés chez chaque client | 2026-10-18 | accepté |

## Assets et compilation

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-234](ADR-234.md) | Le compilateur de déformation (C-28) : régions, poids, ancrages, enveloppes, réseau structurel et grandes pièces | 2026-12-29 | accepté |
| [ADR-140](ADR-140.md) | Un travail de compilation que Java cesse d'attendre s'abandonne au natif (IF-06) | 2026-10-15 | accepté |
| [ADR-139](ADR-139.md) | Le jeu fournit au compilateur les fichiers voisins qu'il demande (R-830, IF-06, ABI 4) | 2026-10-15 | accepté |
| [ADR-136](ADR-136.md) | Écart à la table 32.2 : `serde_json` lit les options de compilation dans le runtime | 2026-10-14 | accepté |
| [ADR-135](ADR-135.md) | Options de compilation (`.axion.json`, PARTIE 6.4) : un seul lecteur, pour le jeu et la CLI | 2026-10-13 | accepté |
| [ADR-122](ADR-122.md) | Matériaux et textures (C-26) : sections MATL et TEXR, transfert au client, rendu vanilla | 2026-10-02 | accepté |
| [ADR-119](ADR-119.md) | Chargement d'asset natif (IF-06) et transfert de géométrie au client | 2026-10-01 | accepté |
| [ADR-115](ADR-115.md) | Section `PHYS` et pont collider → corps runtime | 2026-09-25 | accepté
- |
| [ADR-110](ADR-110.md) | Section `NODE` : nodes sur 80 octets et table des noms | 2026-09-13 | accepté
- |
| [ADR-108](ADR-108.md) | Le budget de la décomposition convexe est un budget de travail, pas d'horloge | 2026-09-13 | accepté |
| [ADR-107](ADR-107.md) | LOD : sommets partagés, section `LODM`, et visibilité des nodes par niveau | 2026-09-13 | accepté |
| [ADR-106](ADR-106.md) | Tangentes et cache de sommets : les bibliothèques de la table 32.2, et ce que R-553 en exige | 2026-09-13 | accepté |

## API publique et enregistrement du contenu

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-226](ADR-226.md) | Un monde qui se ferme rend ses assemblies : plus rien d'AXION ne le retient | 2026-12-25 | accepté |
| [ADR-190](ADR-190.md) | Les derniers manques de l'API d'addon en M5 : sources, canaux, données envoyées aux clients, sections de pièce, nodes (CAP-11) | 2026-12-03 | accepté |
| [ADR-187](ADR-187.md) | Écouter la vie d'une assembly : apparition, retrait, chocs, commandes du conducteur (CAP-11) | 2026-11-27 | accepté |
| [ADR-166](ADR-166.md) | La version d'API qu'un addon exige, le kit de GameTest et le validateur hors jeu | 2026-11-12 | accepté |
| [ADR-165](ADR-165.md) | Les addons exigés à la connexion, et ce qu'un administrateur règle sans code | 2026-11-11 | accepté |
| [ADR-162](ADR-162.md) | L'API d'enregistrement du contenu : un mod Java déclare ce qu'AXION connaît | 2026-11-10 | accepté |
| [ADR-143](ADR-143.md) | Un type exigé par une signature du §23.2, sans membre ni fournisseur, n'est pas un bouchon (R-001) | 2026-10-16 | accepté |

## Noyau natif, mémoire et déterminisme

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-245](ADR-245.md) | La tôle se déchire, et le moteur lit les régions que le compilateur écrit | 2026-12-29 | accepté |
| [ADR-237](ADR-237.md) | Le champ de déformation : un seul champ plastique, cinq façons de le montrer | 2026-12-29 | accepté |
| [ADR-138](ADR-138.md) | Les bibliothèques C de la chaîne d'assets allouent par l'allocateur compteur (INV-08) | 2026-10-15 | accepté |
| [ADR-116](ADR-116.md) | `enhanced-determinism` de parry est activé pour tout le workspace | 2026-09-27 | accepté
- |
| [ADR-104](ADR-104.md) | Le noyau déterministe est scalaire et n'emploie pas glam | 2026-09-11 | accepté
- |

## Socle, build, CI et outillage

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-148](ADR-148.md) | Les messages d'une compilation remontent au journal du jeu par une fonction ajoutée à IF-06 | 2026-10-17 | accepté |
| [ADR-142](ADR-142.md) | `bench-quick` en CI : non bloquant le temps de mesurer le bruit, puis bloquant (R-2250, R-2251) | 2026-10-16 | accepté |
| [ADR-131](ADR-131.md) | Les benchmarks du périmètre de M3 sont exécutés et archivés en M12 | 2026-10-12 | accepté |
| [ADR-126](ADR-126.md) | Banc de rendu client : les tests de rendu de M3 vérifiés mécaniquement | 2026-10-10 | accepté |
| [ADR-124](ADR-124.md) | Scénarios de gameplay déclaratifs (§29.5) : format et exécution | 2026-10-06 | accepté |
| [ADR-111](ADR-111.md) | Version du harnais dans `config`, faute de champ au schéma 2 | 2026-09-14 | accepté
- |
| [ADR-105](ADR-105.md) | `xxhash-rust` est sous Boost 1.0, et non sous BSD-2-Clause | 2026-09-11 | accepté
- |
| [ADR-103](ADR-103.md) | IF-01 gagne le côté de démarrage et l'export des métriques | 2026-09-10 | accepté
- |
| [ADR-102](ADR-102.md) | Une configuration refusée est signalée par `E-2002` | 2026-09-10 | accepté
- |
| [ADR-101](ADR-101.md) | Documentation publiée comme site MkDocs Material | 2026-09-09 | accepté
- |
| [ADR-100](ADR-100.md) | Point d'entrée Forge séparé de la classe `AxionMod` | 2026-09-09 | accepté
- |

## À classer

| ADR | Décision | Date | Statut |
|---|---|---|---|
| [ADR-253](ADR-253.md) | Un choc fort plie vraiment la tôle | 2026-12-31 | accepté — recette de M6 |
| [ADR-252](ADR-252.md) | Une charge tenue plie la tôle, un raclage l'use | 2026-12-31 | accepté — recette de M6 |
| [ADR-251](ADR-251.md) | La simulation d'un serveur finit avec lui, sa dernière sauvegarde faite | 2026-12-31 | accepté — recette de M6 |
| [ADR-249](ADR-249.md) | Les sept overlays de debug du jalon M6 | 2026-12-31 | accepté — lot de la recette de M6 |
| [ADR-247](ADR-247.md) | Les cibles de forme d'un modèle : importées, compilées, dessinées | 2026-12-31 | accepté |
| [ADR-225](ADR-225.md) | Une rampe de chenille porte selon la surface qu'elle touche ; le seuil de téléportation suit la vitesse | 2026-12-25 | accepté |
| [ADR-224](ADR-224.md) | Le disque et le temps du build Rust : ménage quotidien des `target`, symboles réduits en `dev` | 2026-12-25 | accepté par Killian le 2026-12-26 |
| [ADR-223](ADR-223.md) | Piloter finement : la compensation, le périphérique analogique, les touches qui manquaient | 2026-12-24 | accepté |
| [ADR-222](ADR-222.md) | L'habitacle : debout dans un véhicule fermé, on n'en sort que par une porte ouverte (CAP-118) | 2026-12-18 | accepté par Killian le 2026-12-26 |
| [ADR-207](ADR-207.md) | L'origine flottante par grappe, et l'échelle des distances par dimension (CAP-82, CAP-113) | 2026-12-13 | accepté le 2026-12-13 sur l' |
| [ADR-206](ADR-206.md) | L'objet des véhicules et leur onglet créatif (CAP-111) | 2026-12-13 | accepté (choix recommandés, sous l'autonomie donnée par Killian) |
| [ADR-205](ADR-205.md) | Un jalon M9b pour les effets spéciaux, créables par d'autres avec un repli obligatoire | 2026-12-13 | accepté |
| [ADR-203](ADR-203.md) | Un couplage se résout dans le solveur, en bloc avec ses deux joints | 2026-12-11 | accepté |
| [ADR-202](ADR-202.md) | Le contact fantôme à la jointure des tuiles du sol : les faces cachées écartées | 2026-12-11 | accepté |
| [ADR-199](ADR-199.md) | L'API des sièges : l'occupant, asseoir, éjecter | 2026-12-08 | accepté |
| [ADR-198](ADR-198.md) | Un moteur qui tournait tourne encore quand son corps renaît | 2026-12-08 | accepté |
| [ADR-197](ADR-197.md) | Un corps naît sur un sol bâti : sa création attend ses tuiles | 2026-12-08 | accepté |
| [ADR-195](ADR-195.md) | Prendre le volant sans image longue : échauffer la prédiction, ne pas la paralléliser | 2026-12-05 | accepté |
| [ADR-194](ADR-194.md) | Distance de rendu et biais de LOD par assembly, à chaud | 2026-12-05 | accepté |
| [ADR-193](ADR-193.md) | Les restes de la grille D7 de l'API : registres en commande, rayon sur l'ensemble, rayon budgété | 2026-12-04 | accepté |
| [ADR-192](ADR-192.md) | Le gouverneur de qualité (C-77) et l'overlay (C-73) en M5 | 2026-12-03 | accepté |
| [ADR-191](ADR-191.md) | Les services de l'API que M0 à M5 doivent encore (CAP-11) | 2026-12-03 | accepté |
