# CAP-53 — l'échantillonnage de l'animation (2026-12-04)

Rejouer :

```powershell
cargo bench -p ax-bench --bench animation
```

## Conditions

- Machine : AMD Ryzen 7 5800X, Windows 11 ; banc natif `criterion` en `release`, un seul thread, sans Minecraft
  (verrou des lancements tenu). Une passe.
- B-05 (PARTIE 30.2) : `Animator::evaluate` sur **une** instance qui joue, sur sa couche de base, un clip en boucle
  dont chaque bone porte trois pistes linéaires (translation, rotation, échelle) de 30 clés sur une seconde. Le temps
  avance d'une image de 60 Hz à chaque itération, les curseurs travaillent comme en jeu.
- 85 bones font 255 pistes, le plus que le plafond de 256 pistes actives (R-200) laisse mesurer avec trois pistes par
  bone.

## Résultats

| bones | pistes | une évaluation (µs), médiane [intervalle] | bones par seconde |
|---|---|---|---|
| 16 | 48 | 1,63 [1,628 – 1,634] | 9,8 millions |
| 64 | 192 | 8,20 [8,03 – 8,37] | 7,8 millions |
| 85 | 255 | 10,22 [10,13 – 10,31] | 8,3 millions |

5 % de valeurs hautes aberrantes à 64 bones, 8 % à 85.

## Ce que la mesure montre

- Le coût suit à peu près le nombre de pistes : de 34 à 43 ns par piste active.
- **Estimation**, calculée depuis la ligne de 64 bones et non mesurée : 128 instances de cette forme coûteraient
  environ 1 ms par évaluation d'ensemble, sur un seul thread. Elles sont indépendantes les unes des autres :
  l'échantillonnage est un candidat au pool natif, à proposer avec le reste de CAP-53.

## Ce que la mesure ne dit pas

- Ni la propagation du graphe (B-02), ni la préparation du rendu, ni rien du côté Java.
- Ni mélange de couches, ni pistes cubiques ou en palier, ni sources pilotées.
- Ni le coût en jeu avec beaucoup d'instances, où la mémoire cache se partage.
- Reste à mesurer pour CAP-53 : la prédiction du client.
