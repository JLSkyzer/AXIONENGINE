# Les chocs

Ce que le moteur calcule quand quelque chose heurte, écrase ou presse une assembly (C-41, [ADR-235](../decisions/ADR-235.md)).
Aujourd'hui, il calcule les impacts ; ce qu'ils abîment et déforment arrive avec les autres chantiers de M6.

## Ce qu'un choc transmet

L'énergie d'un choc est celle que le contact a réellement dissipée pendant le tick, frottement compris. Un objet posé, même
lourd, ne dissipe rien.

Elle se partage entre les deux côtés selon leur dureté (`hardness_pressure`) : le plus tendre en prend plus. Contre un mur de
pierre, une carrosserie prend presque tout ; contre une autre carrosserie, la moitié. Chacun en garde ensuite
`energy_absorption`. La somme des deux ne dépasse jamais l'énergie du choc.

Chaque impact dit la part touchée, le point, la normale, la vitesse, l'énergie, l'enfoncement, son **origine** (contact, chute,
écrasement, explosion, projectile, feu, API) et sa **nature** :

| Nature | Quand | Effet |
|---|---|---|
| pointe (`SHARP`) | la zone touchée fait moins de 2 cm de côté | plus profond, sur moins d'aire (`damage.default_sharp_factor`) |
| contondant (`BLUNT`) | une grande zone, ou une chute sur le terrain | moins profond, sur plus d'aire (`damage.default_blunt_factor`) |
| continu (`CONTINUOUS`) | une charge tenue | voir plus bas |

## Les matériaux règlent l'enfoncement

| Clé du [matériau](MATERIALS.md) | Effet |
|---|---|
| `hardness_pressure` | la pression que la matière tient : deux fois moins, et une charge tenue s'enfonce deux fois plus |
| `energy_absorption` | la part de l'énergie gardée en déformation et dommage |
| `indenter_radius_ref` | le rayon de l'empreinte quand la géométrie n'en donne pas de plus grand |

**Une tôle n'est pas de l'acier plein.** `hardness_pressure` est celle de la matière **massive** : avec l'acier (750 MPa), une roue
de voiture ne marque rien. Une carrosserie est creuse : déclare une dureté apparente bien plus basse, de l'ordre de 0,3 MPa
(valeur de conception, à régler à l'œil).

## Les charges lentes

Une presse, un godet, un poids posé, une roue ou une chenille n'ont pas besoin de vitesse : leur **force** enfonce la matière jusqu'à la
profondeur où elle la tient, puis plus rien. Un engin garé sur une épave ne la ronge pas. La vitesse d'enfoncement est
`damage.crush_speed`.

Sous une roue, une chenille ou une patte, ce qui est écrasé prend toute la force. L'engin, lui, ne se marque qu'au-delà de trois fois sa
charge de repos : rouler ne l'abîme pas, retomber d'un saut, si.

## L'auteur d'un choc

Chaque impact porte l'entité responsable : le conducteur de l'engin qui frappe, sinon celui qui l'a poussé. Une voiture poussée contre une
autre désigne donc le pousseur. Le moteur s'en souvient `damage.author_memory_s` secondes.

## Hypothèses et limites

Le modèle est une approximation temps réel (R-1155), ni un contact de Hertz, ni un calcul par éléments finis : la matière s'écoule à
pression constante sous une sphère, l'empreinte est une calotte peu profonde (au plus la moitié du rayon), et la vitesse de déformation
ne compte pas. Le détail est dans [ADR-235](../decisions/ADR-235.md).

Les clés `damage.*` sont dans la [configuration](CONFIGURATION.md). `/axion metrics` donne les compteurs `axion.impact.*` : impacts,
énergie en joules, fusionnés, rejetés, énergies coupées à `damage.max_impact_energy`, enfoncements bornés.
