# B-24 — ce que coûte la sauvegarde d'une tôle déformée (2026-12-31)

Le banc B-24 de la PARTIE 30, natif et sans jeu : les octets écrits, le temps d'écriture et le temps de relecture du champ de
déformation d'une assembly (R-1722, [ADR-241](../decisions/ADR-241.md)). Les résultats sont archivés sous
[`benchmarks/results/B-24/`](../../benchmarks/results/B-24/) ; ce fichier dit comment ils ont été pris et ce qu'ils permettent
de dire.

## En bref

- **Mini PC de développement, pas le matériel de référence** (R-2252) : ces chiffres ne se publient pas (R-2230).
- **Le pire engin que le moteur admette** — 32 régions de 16 nœuds par axe, chaque nœud marqué au hasard — s'écrit en
  **2,3 ms**, se relit en **6,8 ms** et pèse **199 ko**, sous le plafond de 512 kio (R-1701).
- **Tout est proportionnel au nombre de régions** : à peu près 0,07 ms à écrire, 0,21 ms à relire et 6,2 ko par région pleine.
- **Relire coûte trois fois plus qu'écrire.** Cela n'arrive qu'au chargement de l'engin, une seule fois.

| Régions | Octets | écrire p50 | p95 | p99 | relire p50 | p95 | p99 |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 6 230 | 65,9 µs | 71,7 | 105,1 | 212,2 µs | 217,8 | 245,6 |
| 8 | 49 790 | 573,7 | 586,7 | 649,9 | 1 692,9 | 1 727,4 | 1 802,8 |
| 32 | 199 135 | 2 318,6 | 2 424,2 | 2 575,4 | 6 753,7 | 7 047,4 | 7 481,7 |

## Ce que le banc mesure, et ce qu'il ne mesure pas

- Mesuré : l'écriture d'une sauvegarde entière (la file des chocs d'abord, le champ ensuite, compression comprise) et sa relecture
  par nom de région, celle d'un engin qui revient dans le monde. Le banc refuse une relecture qui n'est pas exacte.
- **Le champ est tiré au sort**, d'au plus six pas par axe et par nœud : il se compresse bien moins qu'un choc réel, qui est lisse.
  Il tombe pourtant à la moitié de ses 12 288 octets bruts par région. Une tôle peu marquée pèse et coûte beaucoup moins : 74 octets
  après un seul choc (T-1468).
- Une région **intacte** ne s'écrit pas : seul l'en-tête reste, 4 octets par assembly.
- **Non mesuré** : la mise en NBT et l'écriture sur disque par Minecraft, le ré-échantillonnage d'une région dont la grille a changé,
  et le poids d'un monde de mille épaves.

## Conditions

- AMD Ryzen 7 PRO 6850U, Windows 11, profil `release`, commit `b942fb918539`, `HARNESS_VERSION` 2 (le banc tourne à pleine
  vitesse, A436).
- 30 s de chauffe, puis cinq séries d'une minute par cas ; un échantillon par appel, les fichiers en gardent une partie
  (`kept_one_in`).
- Commande : `cargo run --release -p ax-bench --bin bench-persist`. Pris seul sous le verrou partagé, essai « sensible à la charge ».
- Les fichiers portent `reference_hardware: false`.

## Limites

- Une seule machine. Rien ne dit que les écarts gardent ces proportions sur une autre.
- Le format de sauvegarde n'a pas changé depuis ce commit ; s'il change, le banc se rejoue.
