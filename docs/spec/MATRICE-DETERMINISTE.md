# Matrice de validation déterministe — registre des exécutions

R-516 : *« l'ajout d'une configuration à la matrice exige : compilation,
exécution complète des vecteurs d'or, et **archivage du résultat**. Une
configuration non validée n'est jamais déclarée déterministe, même si elle passe
en pratique. »*

Ce fichier **est** cet archivage. Il ne redit pas ce que le cahier des charges
décide — la matrice de la V1.0 est figée en 5.12bis — il consigne ce qu'une
exécution a **constaté**, avec de quoi la retrouver.

Le drapeau `validated` de `VALIDATION_MATRIX`
([`crates/ax-det/src/profile.rs`](../../crates/ax-det/src/profile.rs)) suit ce
tableau, et `is_in_validation_matrix()` ne rend `true` que pour une ligne
validée. Une configuration visée mais non rejouée bascule donc en `SNAPSHOT`,
ce qui ne retire aucune fonctionnalité (R-514) et ne refuse rien (R-515).

## Ce qui a été rejoué

### Noyau 3, le courant

**Vecteurs d'or** : `crates/ax-det/tests/golden/kernel-v3.txt`, 11 500 cas, empreinte `0x354EDEE46AFAC712`, engendrés sur
`x86_64-windows-msvc` : les 10 000 du noyau 1, inchangés, et 1 500 du noyau d'impact, neufs (ADR-253).
**Noyau** : `DET_KERNEL_VERSION = 3`. **Chaîne** : celle du noyau 1, ci-dessous.

| Configuration | Empreinte `det_profile` | Vecteurs d'or | Validée |
|---|---|---|---|
| `axion-det/3 x86_64-windows-msvc [sse2]` | `0xBA8A3FB36E6AF6CA` | 11 500 / 11 500 | oui |
| les trois cibles Linux et macOS de la CI | — | rejoués par `det-vectors` à chaque poussée | **non levée** |
| `aarch64-unknown-linux-gnu` | — | **jamais rejoués** | **non** |

**Exécutions.** La première ligne vient de la suite jouée le 2027-01-01. La décision sur les drapeaux, ci-dessous, vaut pour ce noyau aussi.

### Noyau 2, archivé

**Vecteurs d'or** : `crates/ax-det/tests/golden/kernel-v2.txt` (retiré avec le noyau 3, dans l'historique git), 11 500 cas, empreinte `0xB3ECF78E140F988C`, engendrés sur
`x86_64-windows-msvc` : les 10 000 du noyau 1, inchangés, et 1 500 du noyau d'impact (ADR-237).
**Noyau** : `DET_KERNEL_VERSION = 2`. **Chaîne** : celle du noyau 1, ci-dessous.

| Configuration | Empreinte `det_profile` | Vecteurs d'or | Validée |
|---|---|---|---|
| `axion-det/2 x86_64-windows-msvc [sse2]` | `0xF537DA73BE55C4C2` | 11 500 / 11 500 | oui |
| `axion-det/2 x86_64-linux-gnu [sse2]` | `0xFCFC9C4C3FE6927B` | 11 500 / 11 500 | rejouée, drapeau **non levé** |
| `axion-det/2 aarch64-macos-none [neon]` | `0x4976093D0505B9A7` | 11 500 / 11 500 | rejouée, drapeau **non levé** |
| `axion-det/2 x86_64-macos-none [sse2]` | `0x3274C6ACE1ACFE18` | 11 500 / 11 500 | rejouée, drapeau **non levé** |
| `aarch64-unknown-linux-gnu` | — | **jamais rejoués** | **non** |

**Exécutions.** La première ligne vient de la suite jouée en local le 2026-12-29, puis rejouée par la CI. Les trois suivantes viennent du
[run 52931744869](https://github.com/JLSkyzer/AXIONENGINE/actions/runs/52931744869) sur `0aa8f6ce` (2026-12-31), étape `det-vectors` des quatre jobs
`platform`.

**Pourquoi les drapeaux restent à `false`.** Killian a décidé le 2026-12-29 que M6 ne dépend d'aucune preuve d'une plateforme à l'autre et que les
drapeaux du noyau 2 restent tels quels. La preuve est archivée ici ; les lever lui revient. Jusque-là, un serveur et un client Linux, ou macOS, s'échangent
des instantanés du champ au lieu de le reconstruire (R-514) : rien ne leur est retiré.

### Noyau 1, archivé

**Vecteurs d'or** : `crates/ax-det/tests/golden/kernel-v1.txt`, 10 000 cas,
empreinte `0xF9B9055B2A735248`, engendrés sur `x86_64-windows-msvc`.
**Noyau** : `DET_KERNEL_VERSION = 1`.
**Chaîne** : `rustc 1.94.0 (4a4ef493e 2026-03-02)`, épinglée par
`rust-toolchain.toml`, avec `-Cllvm-args=-fp-contract=off` et, sur x86-64,
`-Ctarget-feature=-fma` (`.cargo/config.toml`, R-510).

| Configuration | Empreinte `det_profile` | Vecteurs d'or | Validée |
|---|---|---|---|
| `axion-det/1 x86_64-windows-msvc [sse2]` | `0x65E1A6E0CBA5EDC0` | 10 000 / 10 000 | oui |
| `axion-det/1 x86_64-linux-gnu [sse2]` | `0x95D705D1B36391B3` | 10 000 / 10 000 | oui |
| `axion-det/1 aarch64-macos-none [neon]` | `0x21DCB8C01457AD72` | 10 000 / 10 000 | oui |
| `axion-det/1 x86_64-macos-none [sse2]` | `0xB3229A1740C32752` | 10 000 / 10 000 | oui |
| `aarch64-unknown-linux-gnu` | — | **jamais rejoués** | **non** |

**Exécutions.** Les trois premières lignes viennent du
[run 34619831725](https://github.com/JLSkyzer/AXIONENGINE/actions/runs/34619831725)
sur `7d1eac0`, la quatrième du
[run 34625238522](https://github.com/JLSkyzer/AXIONENGINE/actions/runs/34625238522)
sur `4bc1a36` (2026-09-11).

`x86_64-apple-darwin` a demandé deux passages, pour deux raisons qui n'avaient
rien à voir avec le déterminisme. Le job demandait d'abord l'étiquette
`macos-13`, que GitHub a retirée de ses runners standard : une étiquette retirée
ne produit **aucune erreur**, et le job est resté en file quarante-six minutes
sans runner attribué, là où les trois autres plateformes finissaient en moins de
huit. Puis, l'étiquette corrigée en `macos-15-intel`, la suite s'est arrêtée sur
un test qui exigeait que la configuration soit **déjà** validée — voir plus bas,
« Tenir ce fichier à jour ».

### Bibliothèques produites au même passage

| Configuration | Fichier | SHA-256 |
|---|---|---|
| `windows-x86_64` | `axion_native.dll` | `995296b70df57e62ff0409a8e88136e7aac34cc7553437b5a70dc7ee99683d36` |
| `linux-x86_64` | `libaxion_native.so` | `2f12837683997b542c83558c1794f297d9d18caed4178094dd0e5ad3e569e254` |
| `macos-aarch64` | `libaxion_native.dylib` | `c37c8f56feebe7a33b1166d866769c966d95ee980370591637a3cba2f5619c4c` |
| `macos-x86_64` | `libaxion_native.dylib` | `588eebd6654d73c5ed0b15ace2051f3adf57326a8f9c5abf207c7ce8cb8cbb5e` |

## Ce que ce tableau établit

Que les mêmes dix mille cas produisent les **mêmes bits** sur des systèmes, des
bibliothèques C et des **architectures** différentes. Le résultat le plus net est
`aarch64-macos-none [neon]` : un binaire ARM calcule au bit près ce que calcule
un binaire x86-64/SSE2 sous MSVC, subnormaux compris — le corpus en contient
délibérément, et ARM sait les rabattre à zéro quand son registre de contrôle le
demande. Il ne le fait pas ici.

C'est ce que le noyau scalaire promettait : `+ - * / sqrt` sont les cinq
opérations dont IEEE-754 impose l'arrondi correct, les conversions
entier-flottant ont une sémantique fixée par Rust, et tout le reste du noyau —
`digest64`, `DetRng` — est de l'arithmétique entière.

## Ce qu'il n'établit pas

**Aucune garantie universelle** (R-517). Le tableau vaut pour ces
configurations, cette version de `rustc`, ces drapeaux, et cette version du
noyau. Un binaire bâti avec `-C target-cpu=native` n'y figure pas, et
`det_profile` le distingue précisément parce que le jeu d'instructions y entre.

**Rien sur `aarch64-unknown-linux-gnu`.** Elle est dans la matrice du cahier des
charges, elle est « best effort, non bloquant » en 34.2, et GitHub ne fournit pas
de runner ARM sur le plan de ce dépôt. Ses deux axes sont validés séparément —
même architecture que `aarch64-macos`, même système et même libc que
`x86_64-linux-gnu` — et c'est exactement le raisonnement que R-516 refuse.
Tant qu'elle n'est pas rejouée, un joueur sur un Linux ARM jouera en `SNAPSHOT`,
ce qui ne lui retire rien (R-514).

**Une conséquence à trancher en M4.** `det_profile` intègre le triplet cible, et
la règle 1 de 5.12bis n'accorde `RECONSTRUCT` qu'à deux empreintes **égales** :
deux plateformes différentes ne s'accordent donc jamais, et un client Windows sur
un serveur Linux serait toujours en `SNAPSHOT`. Le tableau ci-dessus montre
pourtant que ces deux configurations calculent la même chose. La question est
notée dans [`tasks/todo.md`](../../tasks/todo.md) ; elle demande un ADR, pas une
initiative.

## Tenir ce fichier à jour

Il n'est pas engendré : il se met à jour à la main, et c'est voulu — R-516 fait
de l'archivage un acte, pas un effet de bord.

**Ajouter une configuration.** La compiler, rejouer les vecteurs d'or dessus,
reporter ici l'empreinte et le résultat, puis seulement passer son `validated` à
`true` dans `VALIDATION_MATRIX`. Dans cet ordre : le drapeau reflète le tableau,
jamais l'inverse.

Ce qui suppose que la suite **tourne** sur une cible non encore validée — c'est
en la jouant qu'on produit la preuve. D'où la distinction entre
[`is_matrix_target`](../../crates/ax-det/src/profile.rs), propriété de la
machine, et `is_in_validation_matrix`, fait du dépôt. Les confondre rend toute
première validation impossible : la configuration ne pourrait être validée que
si elle l'était déjà. C'est ce qui a fait échouer `x86_64-apple-darwin` au
passage du 2026-09-11, sans qu'aucun bit n'ait divergé.

**Incrémenter `DET_KERNEL_VERSION`.** Les vecteurs d'or changent de fichier
(`kernel-v<N>.txt`), donc toutes les lignes de ce tableau perdent leur valeur :
elles attestaient d'un fichier qui n'est plus celui que le noyau produit. Repasser
chaque `validated` à `false`, rejouer, puis réarchiver.

**Changer de version majeure de `rustc`.** Même conséquence : 5.12bis attache la
matrice à la version exacte de la chaîne.
