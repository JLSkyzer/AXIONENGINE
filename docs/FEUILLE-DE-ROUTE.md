# Feuille de route — tout ce qui est prévu, en court

Résumé de lecture, établi le 2026-12-05 et mis à jour le 2026-12-30 (jalon courant : M6). **En cas d'écart, le cahier des charges fait foi.**

## Où c'est écrit

Dans [`spec/AXIONENGINE_Cahier_des_Charges_v1.0.md`](spec/AXIONENGINE_Cahier_des_Charges_v1.0.md)
(plages de lignes de chaque section : [`spec/INDEX.md`](spec/INDEX.md)) :

| Section | Ce qu'on y lit |
|---|---|
| PARTIE 36 | le périmètre : version 1.0, extensions 1.x, hors périmètre |
| PARTIE 37 | les jalons M0 à M14 et ce que chacun livre |
| ANNEXE A.7 | les capacités `CAP-xx` ajoutées depuis le gel du texte, chacune avec son jalon |
| PARTIES 10 à 23 | le détail par sujet : physique (10), matériaux (11), véhicules (12), dommage (13), déformation (14), rupture (15), réparation (16), particules (17), animation (18), rendu (19, 20), réseau (21), sauvegarde (22), API (23) |

L'avancement se suit dans [`../tasks/todo.md`](../tasks/todo.md).

## Le principe

Un moteur 3D et physique générique pour Minecraft 1.20.1 / Forge, en Java et Rust. Les modèles viennent de
Blender (GLB, glTF, OBJ, STL), le contenu se déclare par données ou par l'API Java d'un addon. Le serveur fait
autorité, le client prédit le véhicule qu'on pilote.

## Les jalons

Le texte d'origine, gelé, allait de M0 à M12 (la release). Depuis : M5 scindé en M5 et M5b (2026-11-10, amendement
A5) ; M5b élargi, M12 Optimisation et M13 Espace ajoutés, la release devenue M14 (2026-11-18, amendement A22,
[ADR-172](decisions/ADR-172.md)) ; la release ramenée en M13 et l'espace passé en M14, après la 1.0 (2026-12-08,
amendement A50, [ADR-196](decisions/ADR-196.md)) ; l'espace remis en M13 et la release en M14, après tout le reste
(2026-12-17, amendement A117, [ADR-221](decisions/ADR-221.md)).

### Déjà prononcés : M0 à M5b

- Socle Java/Rust, démarrage sûr, commandes.
- Import et compilation des modèles 3D (niveaux de détail, colliders).
- Physique : corps rigides, joints avec grippage et rupture, matériaux, flottabilité.
- Premier rendu, avec et sans shaders ; multijoueur, animation, persistance.

### M5 — véhicules à roues (prononcé le 2026-12-12)

- Roues, suspension, pneus (usure, route mouillée, neige), direction, freins, aérodynamique.
- Moteur thermique, boîte, différentiels ; moteurs électriques, hybrides, réserves d'énergie ; démarreur.
- Conduite en multijoueur avec prédiction ; remorquage, treuil, corde.
- Sièges, pose et échelle des occupants, caméras, tableau de bord.
- Joueurs et entités qui tiennent debout sur un véhicule (plateau, pont, ascenseur).
- API d'addons : variables, touches, événements, rechargement à chaud, échelle par véhicule.
- Gouverneur de qualité et affichage de diagnostic.

### M5b — véhicules hors roues (prononcé le 2026-12-29)

| Type | Détail |
|---|---|
| Bateaux | points de flottaison, densité de l'eau |
| Sous-marins | ballasts, plongée, assiette, profondeur |
| Avions, hélicoptères | poussée, hélice, gouvernes, rotor ; tangage, roulis, lacet |
| Dirigeables, montgolfières | enveloppe, gaz porteur ou air chaud, altitude |
| Deux-roues | équilibre |
| Véhicules sur rails | |
| Chenilles | bande qui défile, barbotin, galets, pivot sur place |
| Marcheurs | pattes posées au sol par cinématique inverse |

Avec des commandes progressives (manette de gaz qui reste où on la laisse, retour au neutre, crans).

### M6 — impacts et déformation (jalon central, en cours)

Un objet frappé se déforme vraiment, à l'image et en collision, et le garde après rechargement. Cinq niveaux de
qualité. Dégâts aux entités percutées, réglables par pièce.

Où il en est : les chantiers de code sont écrits (compilateur de déformation, énergie des chocs, dommage par pièce,
champ plastique, collision de la forme déformée, rendu, réseau et prédiction, sauvegarde, ce que la tôle emporte, API
et outils). La recette du jalon, qui les joue en jeu, reste à faire ; la rupture des pièces est du jalon suivant.

### M7 — rupture et réparation

Pièces qui cassent et se détachent en débris, réparation progressive, casse de blocs par un véhicule, feu, fumée,
explosion, ramassage des débris.

### M8 — particules, son, effets

Tissu, drapeaux, capes, cordes, câbles, filets, corps mous. Son (moteur selon le régime, klaxon, sirène, roulement,
son 3D, Doppler). Échappement, poussière, éclaboussures, étincelles.

### M9 — rendu avancé

PBR, ombres, décalques, usure, traces de pneus, phares qui éclairent le décor, textures animées, vrais miroirs,
écrans interactifs dans le monde, anticrénelage, reflets (expérimental), addon Blender complet.

### M10 — blocs, items, créatures, boucle de jeu

- Blocs, multiblocs et items 3D déformables.
- Armures en GLB, outils, armes, remplacement en 3D d'objets existants.
- Créatures avec IA, ragdolls.
- Artisanat, coffre, propriété et clés, livrées, pièces modulaires, emporter un véhicule en item.
- Labour, forage, récolte ; items, fluides et énergie compatibles Forge ; pilotage automatique et trajets.

### M11 — compatibilité et solidité

Autres mods, shaders, RustForge-X, tests de robustesse ; chunks non chargés et changement de dimension.

### M12 — optimisation

TPS, FPS, RAM et réseau mesurés sous charge ; plafonds par véhicule relevés sur mesure (128, 256, 512 corps).

### M13 — espace

Vaisseaux et fusées : six degrés de liberté, gravité par zone, apesanteur, étages qui se séparent, amarrage,
grands vaisseaux où l'on marche, passage de l'atmosphère à l'espace, très grandes distances et vitesses.
L'univers lui-même (planètes, orbites, secteurs) n'est pas dans AXION : un mod à part pourra le bâtir sur son API.

### M14 — version 1.0.0

Tout ce qui précède, espace compris. Documentation complète, benchmarks, empaquetage, vérification finale.

## Après la 1.0 (extensions 1.x)

Machine à états d'animation, import Collada et PLY, pneus déformables, pathfinding des mobs qui contourne les
véhicules, éditeur en jeu, assets envoyés par le serveur, Fabric et NeoForge, autres versions de Minecraft,
scripts isolés, fracture précalculée, déformation sur plusieurs régions couplées, ombres sur grande étendue.

## Hors périmètre

Import FBX, simulation par éléments finis, fluides, ray tracing, post-traitement plein écran, physique sur GPU,
construire des véhicules avec des blocs, remplacer le rendu ou les collisions de Minecraft. Les motifs sont en
36.3 du cahier des charges.
