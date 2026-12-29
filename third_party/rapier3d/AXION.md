# rapier3d 0.35.3, corrigé pour AXION ENGINE

Ce répertoire est le paquet `rapier3d` 0.35.3 tel que publié sur crates.io (dimforge, Apache-2.0 : voir
`LICENSE`), branché sur le workspace par `[patch.crates-io]` dans le `Cargo.toml` racine. La décision et
ses mesures sont dans [ADR-152](../../docs/decisions/ADR-152.md).

Chaque fichier modifié porte en tête une mention `Modified for AXION ENGINE (ADR-152, ...)`, et chaque
ajout dans le code est marqué `AXION`.

## Les correctifs

| Correctif | Fichier | Effet |
|---|---|---|
| P0 | `src/dynamics/joint/generic_joint.rs` | `supports_simd_constraints` rend faux : tous les joints impulsionnels prennent la voie scalaire. |
| P1 | `src/dynamics/solver/joint_constraint/joint_velocity_constraint.rs` | Dans `JointConstraint::<Real, 1>::update`, un seul groupe d'orthogonalisation : axes bloqués, moteurs, frictions, butées. |
| P2 | `generic_joint.rs`, `joint_velocity_constraint.rs`, `src/dynamics/solver/contact_constraint/contact_constraints_set.rs` | `GenericJoint::friction`, `friction_axes`, `set_friction`, `GenericJointBuilder::friction` ; une ligne de friction par axe libre non couplé, comptée par `joint_data_num_constraints`. |
| P3 | `src/dynamics/joint/impulse_joint/impulse_joint.rs`, `impulse_joint_set.rs`, `src/dynamics/solver/joint_constraint/joint_constraint_builder.rs`, `joint_constraints_set.rs` | `ImpulseJoint::applied_held` et `applied_driven` : l'impulsion appliquée au second corps sur le pas, sommée sur les sous-pas internes, linéaire puis angulaire autour de l'ancrage. |
| P4 | `src/pipeline/user_changes.rs` ; test `tests/axion_fixed_body_insert_keeps_partner_asleep.rs`, déclaré dans `Cargo.toml` | Un corps fixe tout juste inséré — tous ses drapeaux de changement posés — ne réveille pas ses partenaires de joint : l'insertion du joint en décide (`wake_up`). Un corps fixe déplacé les réveille comme avant. Sans lui, une assembly qui naît endormie sur une racine fixe se réveillait à son premier pas ([ADR-153](../../docs/decisions/ADR-153.md) D4). |
| P5 | `src/dynamics/solver/axion_coupling.rs` (nouveau) ; `src/dynamics/solver/mod.rs`, `src/dynamics/mod.rs`, `src/pipeline/physics_pipeline/mod.rs`, `solve.rs`, `src/dynamics/solver/staged_island_solver/mod.rs`, `init.rs`, `solve.rs`, `src/dynamics/solver/joint_constraint/mod.rs`, `joint_constraint_builder.rs` | `PhysicsPipeline::axion_couplings` : les couplages entre joints d'AXION (engrenage, crémaillère, [ADR-203](../../docs/decisions/ADR-203.md)), une ligne de vitesse sur jusqu'à quatre corps et les deux joints qu'elle lie. Le travailleur 0 les résout à chaque passe de chaque sous-pas, juste après les joints et avant les contacts, **en bloc** avec toutes les lignes de leurs deux joints : égalités (axes bloqués, couplage) exactes par LDLᵀ, lignes bornées (moteurs, butées, frictions) par Gauss-Seidel projeté dans leur sous-espace (complément de Schur), seize balayages. Sans couplage, rien ne change. |
| P6 | `src/pipeline/axion_translate.rs` (nouveau) ; `src/pipeline/mod.rs`, `src/pipeline/physics_pipeline/mod.rs` (`join_deferred_bvh_optimize` en `pub(crate)`), `src/geometry/narrow_phase/mod.rs` (`axion_forget_recycling`) | `PhysicsWorld::axion_translate` : translate tous les corps (pose, pose suivante, pose de sommeil du pas précédent, centre de masse au monde), oublie l'état de recyclage des paires de contact (ancrage gelé au monde), tous les colliders et toutes les feuilles de la phase large d'un même vecteur, sans drapeau de changement, donc sans réveil ni contact perdu : le rebasage de l'origine flottante ([ADR-207](../../docs/decisions/ADR-207.md) D2). `set_position` réveillerait tout corps qui touche un collider déplacé. Refuse un monde à multicorps. |

| P7 | `src/dynamics/joint/generic_joint.rs`, `src/dynamics/solver/joint_constraint/joint_constraint_builder.rs` | `GenericJoint::axion_frame_velocity` (et `set_axion_frame_velocity`) : le premier repère d'un joint glisse sur son corps pendant le pas, d'un mouvement de vis constant dans ses propres axes (origine en `v·t + ½(ω × v)·t²`, axes tournés de `ω·t`, au second ordre, sans `sin` ni `cos`) ; chaque ligne vise la vitesse de ce repère, dans `rhs` comme dans `rhs_wo_bias`. Le guidage sur rails ([ADR-218](../../docs/decisions/ADR-218.md) D4) : un repère replacé à chaque pas sur une courbe projetterait la vitesse et en ôterait `1 − cos θ` par pas. Vitesse nulle : rien ne change. |
| P8 | `src/pipeline/physics_hooks.rs`, `src/pipeline/mod.rs`, `src/dynamics/ccd/sweeps.rs` | `PhysicsHooks::axion_keep_sweep_hit` et `AxionSweepHit` : avant d'arrêter un corps rapide, le balayage de la collision continue soumet son impact (boîte touchée, point, normale, emprises du corps) au crochet, pour les colliders marqués `MODIFY_SOLVER_CONTACTS` — ce qui retire des contacts au solveur doit pouvoir retirer les impacts qui leur correspondent — et pour toute cible mobile, avec le rapprochement réel des deux pièces sur le pas (`closing`). Un impact refusé fait rejouer la paire pièce convexe par pièce convexe, sans la pièce refusée ; tant que le crochet garde tout, la fraction rendue est celle de Rapier, au bit près. Le crochet par défaut garde tout ([ADR-202](../../docs/decisions/ADR-202.md) D4, D5). |
| P9 | `src/geometry/collider.rs`, `collider_components.rs`, `narrow_phase/pair_management.rs`, `narrow_phase/contacts.rs` | `Collider::axion_set_shape` : change la forme sans réveiller le corps ni ce qu'il touche, le refit d'un collider déformé étant un changement de forme et non une impulsion (R-1270, [ADR-238](../../docs/decisions/ADR-238.md) D3). Phase large, contacts et masse suivent comme avec `set_shape`. Un contact neuf avec un corps éveillé réveille l'autre comme avant ; un autre changement du même collider dans le même pas aussi. `set_shape` réveille comme avant, même appelé dans le même pas. |

## Monter de version

1. Copier le nouveau paquet publié à la place de celui-ci (`~/.cargo/registry/src/*/rapier3d-<version>`).
2. Réappliquer P0 à P9 : la différence avec le paquet d'origine se lit en comparant ce répertoire à
   `rapier3d-0.35.3`. Les tests de P4 et de P9 se redéclarent dans le `Cargo.toml` du paquet (`autotests = false`).
3. Rejouer les tests de Rapier, depuis ce répertoire :
   `cargo test --release --features enhanced-determinism`.
4. Rejouer `cargo test -p ax-physics --test joints` (T-330 à T-334), S-05, `--test restauration`, `--test couplings` et
   `--test couplings_charge` (P5), `--test rebase` et `--test attaches` (P6), `--test rails_guidage` et `--test rails`
   (P7), `--test ccd_jointures`, `--test ccd`, `--test proxies` et `--test jointures` (P8), `--test refit` (P9).
5. Mettre à jour ce fichier et ADR-152.
