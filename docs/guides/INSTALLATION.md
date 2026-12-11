# Installer AXION ENGINE

!!! warning "Version de développement"
    Aucune version n'est encore publiée pour les joueurs. Ce qui suit installe un **build de développement**, publié à
    chaque évolution du code : il peut changer, et ses mondes ne sont pas garantis d'une version à l'autre.

## Ce qu'il faut

| | |
|---|---|
| Minecraft | **1.20.1** |
| Forge | **47.x** (développé et testé avec 47.4.23) |
| Java | **17**, celui que Forge 1.20.1 demande |
| Côtés | **client et serveur**, avec le même fichier |

AXION embarque son moteur natif (Rust) : il n'y a ni autre mod à ajouter, ni bibliothèque à installer à part. Sur
Windows, la bibliothèque utilise `VCRUNTIME140.dll`, que Java pour Windows apporte avec lui.

## Les plateformes

| Plateforme | Dans le JAR publié | Remarque |
|---|---|---|
| Windows x86-64 | oui | |
| Linux x86-64 | oui | construit sur Ubuntu 22.04 (glibc 2.35) : une distribution plus ancienne peut le refuser |
| macOS Apple Silicon (aarch64) | oui | |
| macOS Intel (x86-64) | oui | |
| Linux ARM64 | **non** | prévu au mieux, pas encore publié |
| Autre | non | AXION reste inactif, le jeu fonctionne |

Sur une plateforme non prise en charge, ou si la bibliothèque ne se charge pas, AXION se désactive et le dit dans le
journal et dans `/axion status` ; le jeu reste jouable.

## Obtenir le JAR

Le dernier build de développement, sans compte :

```text
https://maven.eriniumlab.com/api/maven/latest/file/snapshots/dev/axion/axion?extension=jar
```

Pour développer un addon, il n'y a rien à télécharger à la main : le [modèle d'addon](addons/premier-addon.md) fait venir
AXION par Gradle.

## Installer

1. Installe Minecraft 1.20.1 avec Forge 47.
2. Dépose le JAR d'AXION dans le dossier `mods/` du client — et du serveur, pour jouer à plusieurs.
3. Ajoute de même les addons : un mod qui apporte du contenu à AXION se met **des deux côtés**.
4. Lance le jeu et, dans un monde, tape `/axion status` (demande le niveau opérateur 2 : un monde créatif avec les
   commandes, ou un serveur où tu es opérateur). La première ligne doit dire `AXION ENGINE — actif`, puis
   `runtime natif : prêt`.

## Les fichiers qu'AXION écrit

| Chemin (dans le dossier du jeu) | Contenu |
|---|---|
| `config/axion-common.toml`, `config/axion-client.toml` ou `config/axion-server.toml` | les options, écrites commentées au premier lancement ([Configuration](CONFIGURATION.md)) |
| `config/axion-server-overrides.toml` | les surcharges de l'administrateur du serveur |
| `axion/native/<empreinte>/` | la bibliothèque native, extraite du JAR (sinon dans le dossier temporaire du système) |
| `axion/cache/` | les modèles compilés ; on peut le supprimer, il se reconstruit |

## Mettre à jour

Remplace le JAR **des deux côtés** par le même fichier, avec les addons compatibles. Un addon qui demande une version de
l'API qu'AXION n'a pas ne charge pas son contenu, et le dit ([Versions](addons/versions.md)).

## Quand ça ne marche pas

- `/axion status` donne la cause quand AXION est inactif, et le nombre de modèles prêts ou refusés.
- `logs/latest.log` contient chaque refus, avec le mod et le fichier.
- `/axion diag dump` écrit une archive de diagnostic locale, sans données de monde ni de joueur : rien n'est envoyé.
