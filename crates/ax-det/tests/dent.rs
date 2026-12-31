//! Le noyau d'impact (14.4, ADR-237) : ses lois, ses bornes, et l'identité des blocs et du scalaire.

#[path = "support/cases.rs"]
mod cases;

use ax_det::dent::{cell_nodes, cell_state, indentation_depth, settle};
use ax_det::{
    dequantize_i8, Dent, DentLaw, DentMaterial, DetRng, KernelImpact, Lattice, QuantizedImpact,
    Step3,
};
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{ImpactDesc, NO_INDEX};

const STEEL: DentMaterial = DentMaterial {
    hardness_pressure: 7.5e8,
    deformation_resistance: 1.0,
    spread_factor: 1.0,
    thickness_spread: 1.0,
    yield_strength: 2.5e8,
    plasticity: 0.8,
};

fn lattice(res: [u8; 3], half: [f32; 3]) -> Lattice {
    Lattice::new(res, [0.0; 3], half, [0.0, 0.0, 0.0, 1.0]).expect("grille")
}

fn impact(energy: f32, area: f32, stress: f32) -> KernelImpact {
    let desc = ImpactDesc {
        assembly: Handle::new(1, 1),
        other: Handle::ABSENT,
        part: 0,
        zone: NO_INDEX,
        region: 0,
        _pad: 0,
        point_local: [0.0, 0.0, 0.5],
        normal_local: [0.0, 0.0, 1.0],
        tangent_local: [0.0; 3],
        energy,
        normal_energy: energy,
        shear_energy: 0.0,
        deform_energy: energy,
        stress,
        indenter_radius: 0.05,
        effective_mass: 1_000.0,
        contact_area: area,
        rel_speed: 10.0,
        material_self: 0,
        material_other: 0,
        source: 0,
        flags: 0,
        _pad2: 0,
        seq: 1,
        author: 0,
    };
    QuantizedImpact::from_desc(&desc).expect("impact").kernel()
}

#[test]
fn t1384_la_profondeur_est_celle_de_l_indentation_et_la_resistance_divise() {
    let grid = lattice([5, 5, 5], [1.0, 1.0, 1.0]);
    let law = |resistance| {
        let material = DentMaterial {
            deformation_resistance: resistance,
            ..STEEL
        };
        DentLaw::new(&material, 0.002, 0.9, &grid).expect("loi")
    };
    for energy in [500.0f32, 5_000.0, 50_000.0, 200_000.0] {
        // T-810b : C-41 calcule l'aire `2 √(π R V)` du même volume ; elle vaut 2 π R d à 2 % près.
        let volume = energy / STEEL.hardness_pressure;
        let area = 2.0 * (std::f32::consts::PI * 0.05 * volume).sqrt();
        let dent = Dent::new(&impact(energy, area, 1.0e9), &law(1.0));
        let expected = 2.0 * std::f32::consts::PI * 0.05 * dent.depth;
        assert!(
            (area / expected - 1.0).abs() < 0.02,
            "{area} contre {expected}"
        );
        // T-810c : un diviseur, pas un multiplicateur.
        let twice = Dent::new(&impact(energy, area, 1.0e9), &law(2.0));
        assert!((dent.depth / twice.depth - 2.0).abs() < 1.0e-5);
        assert_eq!(dent.radius, twice.radius);
    }
    // Quatre fois l'énergie, deux fois la profondeur ; quatre fois le rayon d'indenteur, moitié moins.
    let d = indentation_depth(1_000.0, 1.0e8, 0.1);
    assert!((indentation_depth(4_000.0, 1.0e8, 0.1) / d - 2.0).abs() < 1.0e-5);
    assert!((indentation_depth(1_000.0, 1.0e8, 0.4) / d - 0.5).abs() < 1.0e-5);
}

#[test]
fn t1382_le_rayon_et_la_direction_suivent_la_fiche() {
    let grid = lattice([5, 5, 5], [1.0, 1.0, 1.0]);
    let material = DentMaterial {
        spread_factor: 2.0,
        thickness_spread: 10.0,
        ..STEEL
    };
    let law = DentLaw::new(&material, 0.03, 0.9, &grid).expect("loi");
    // √(A/π) = 0,3 ; × 2 ; + 0,03 × 10 = 0,9, entre la cellule (0,5) et la boîte (2).
    let mut hit = impact(1.0e4, std::f32::consts::PI * 0.09, 1.0e9);
    assert!((Dent::new(&hit, &law).radius - 0.9).abs() < 1.0e-3);
    assert_eq!(Dent::new(&impact(1.0e4, 1.0e-6, 1.0e9), &law).radius, 0.5);
    assert_eq!(Dent::new(&impact(1.0e4, 1.0e4, 1.0e9), &law).radius, 2.0);
    // La cible recule selon −N, et glisse selon T.
    assert_eq!(Dent::new(&hit, &law).direction, [0.0, 0.0, -1.0]);
    hit.shear_ratio = 0.5;
    hit.tangent = [1.0, 0.0, 0.0];
    let d = Dent::new(&hit, &law).direction;
    assert!((d[0] - 0.5f32.sqrt()).abs() < 1.0e-6 && (d[2] + 0.5f32.sqrt()).abs() < 1.0e-6);
    // La profondeur s'arrête à max_disp.
    assert_eq!(Dent::new(&impact(1.0e9, 1.0, 1.0e9), &law).depth, 0.9);
}

#[test]
fn t1383_l_exces_de_contrainte_separe_le_plastique_de_l_elastique() {
    let grid = lattice([5, 5, 5], [1.0, 1.0, 1.0]);
    let law = DentLaw::new(&STEEL, 0.002, 0.9, &grid).expect("loi");
    let mut dent = Dent::new(&impact(5.0e4, 0.01, 5.0e8), &law);
    // σ = 2 × la limite : la moitié d'excès, × 0,8.
    let strike = dent.strike(&law, 1.0, [0; 3]);
    let kept = f32::from(strike.plastic[2]) * law.step();
    assert!((kept + dent.depth * 0.4).abs() <= law.step());
    assert!((strike.elastic[2] + dent.depth * 0.6).abs() < 1.0e-5);
    // À la limite exactement, et en dessous : rien ne reste.
    dent.stress = 2.5e8;
    let strike = dent.strike(&law, 1.0, [3, -4, 5]);
    assert_eq!(strike.plastic, [3, -4, 5]);
    assert_eq!(strike.elastic[2], -dent.depth);
    dent.stress = 1.0e8;
    assert_eq!(dent.strike(&law, 1.0, [3, -4, 5]), strike);
}

// T-809 : aucun déplacement ne dépasse `max_disp`.
#[test]
fn t1387_un_deplacement_ne_depasse_max_disp_dans_aucune_direction() {
    let mut rng = DetRng::from_state(7);
    let mut full = 0;
    for _ in 0..1000 {
        let (grid, law) = cases::region(&mut rng);
        let mut q = [0i8; 3];
        let dent = Dent::new(&cases::impact_in(&mut rng, &grid, 1).kernel(), &law);
        for _ in 0..200 {
            q = dent.strike(&law, 1.0, q).plastic;
            let squared: i32 = q.iter().map(|c| i32::from(*c).pow(2)).sum();
            assert!(squared <= 127 * 127, "{q:?}");
            full += i32::from(squared > 124 * 124);
        }
    }
    assert!(full > 1_000, "la borne est atteinte : {full}");
}

#[test]
fn t1387_au_dela_de_max_disp_la_direction_se_garde() {
    let grid = lattice([5, 5, 5], [1.0, 1.0, 1.0]);
    let law = DentLaw::new(&STEEL, 0.002, 0.9, &grid).expect("loi");
    let mut dent = Dent::new(&impact(1.0e9, 1.0, 1.0e9), &law);
    dent.direction = [1.0, 0.0, 0.0];
    // 127 pas vers −z, puis 0,6 × 127 vers +x : le vecteur (76,2 ; −127), ramené à 127.
    assert_eq!(dent.strike(&law, 1.0, [0, 0, -127]).plastic, [65, 0, -109]);
}

#[test]
fn t1386_au_bout_de_quatre_moities_un_noeud_revient_a_son_etat_d_avant() {
    // Une cellule d'un mètre déjà réduite à 4 cm. Une moitié de plus serait saine : la règle rend tout de même l'état d'avant.
    let grid = lattice([2, 2, 2], [0.5, 0.5, 0.5]);
    let before: [Step3; 8] = std::array::from_fn(|n| [if n & 1 == 1 { -36 } else { 60 }, 0, 0]);
    let mut after = before;
    for n in [1, 3, 5, 7] {
        after[n][0] = -127;
    }
    let settled = settle(&grid, 0.01, &before, &mut after);
    assert_eq!((settled.inverted, settled.reverted), (1, false));
    assert_eq!(after, before);
}

#[test]
fn t1387_une_boite_tournee_garde_son_centre() {
    let grid = Lattice::new(
        [3, 5, 7],
        [1.0, -2.0, 0.5],
        [1.0, 0.5, 0.25],
        [0.3, -0.2, 0.5, 1.0],
    )
    .expect("grille");
    for (at, wanted) in grid.node(1, 2, 3).iter().zip([1.0, -2.0, 0.5]) {
        assert!((at - wanted).abs() < 1.0e-6, "{at} contre {wanted}");
    }
}

#[test]
fn t1395_les_blocs_de_huit_rendent_les_bits_du_scalaire() {
    let mut rng = DetRng::from_state(11);
    let mut inside = 0;
    for _ in 0..400 {
        let (grid, law) = cases::region(&mut rng);
        let dent = Dent::new(&cases::impact_in(&mut rng, &grid, 1).kernel(), &law);
        let res = grid.res().map(usize::from);
        for z in 0..res[2] {
            for y in 0..res[1] {
                for first in [0usize, 8] {
                    let block = dent.weights(grid.row(y, z), grid.axes()[0], first);
                    for (lane, weight) in block.iter().enumerate() {
                        let one = dent.weight(grid.node(first + lane, y, z));
                        assert_eq!(weight.to_bits(), one.to_bits());
                        inside += i32::from(one > 0.0);
                    }
                }
            }
        }
    }
    assert!(inside > 10_000, "{inside}");
}

fn inverted(grid: &Lattice, step: f32, field: &[Step3]) -> usize {
    let res = grid.res().map(usize::from);
    let mut count = 0;
    for z in 0..res[2] - 1 {
        for y in 0..res[1] - 1 {
            for x in 0..res[0] - 1 {
                let corners = cell_nodes(grid.res(), x, y, z)
                    .map(|n| field[n].map(|c| dequantize_i8(c, step)));
                // Un jugement à part de celui du noyau, en f64 et sans son raccourci.
                let axes = grid.axes();
                let bad = (0..8usize).any(|corner| {
                    let edge = |axis: usize| -> [f64; 3] {
                        let bit = 1 << axis;
                        let (a, b) = (corners[corner & !bit], corners[corner | bit]);
                        std::array::from_fn(|c| {
                            f64::from(axes[axis][c]) + f64::from(b[c]) - f64::from(a[c])
                        })
                    };
                    let (a, b, c) = (edge(0), edge(1), edge(2));
                    let det = a[0] * (b[1] * c[2] - b[2] * c[1])
                        + a[1] * (b[2] * c[0] - b[0] * c[2])
                        + a[2] * (b[0] * c[1] - b[1] * c[0]);
                    let rest = grid.cell().iter().map(|c| f64::from(*c)).product::<f64>();
                    det < -1.0e-5 * rest
                });
                assert!(
                    !bad || cell_state(grid, &corners).inverted,
                    "raccourci trop large"
                );
                count += usize::from(bad);
            }
        }
    }
    count
}

// T-819 : une cellule retournée se corrige, aucune ne le reste.
#[test]
fn t1386_aucune_cellule_ne_reste_retournee() {
    let mut rng = DetRng::from_state(13);
    let mut corrected = 0;
    let mut reverted = 0;
    for _ in 0..1000 {
        let (grid, law) = cases::region(&mut rng);
        let mut field = vec![[0i8; 3]; grid.node_count()];
        for seq in 1..=30 {
            let dent = Dent::new(&cases::impact_in(&mut rng, &grid, seq).kernel(), &law);
            let before = field.clone();
            let mut raw = field.clone();
            for z in 0..usize::from(grid.res()[2]) {
                for y in 0..usize::from(grid.res()[1]) {
                    for x in 0..usize::from(grid.res()[0]) {
                        let n =
                            x + usize::from(grid.res()[0]) * (y + usize::from(grid.res()[1]) * z);
                        raw[n] = dent
                            .strike(&law, dent.weight(grid.node(x, y, z)), raw[n])
                            .plastic;
                    }
                }
            }
            let bad = inverted(&grid, law.step(), &raw);
            field.clone_from(&raw);
            let settled = settle(&grid, law.step(), &before, &mut field);
            assert_eq!(inverted(&grid, law.step(), &field), 0, "impact {seq}");
            if bad > 0 {
                corrected += 1;
                assert!(settled.inverted > 0);
            }
            if settled.inverted == 0 {
                assert_eq!(field, raw, "rien à corriger, rien de changé");
            }
            reverted += i32::from(settled.reverted);
        }
    }
    assert!(
        corrected > 100,
        "l'essai retourne des cellules : {corrected}"
    );
    assert!(
        reverted < corrected / 10,
        "{reverted} impacts rendus sur {corrected}"
    );
}

#[test]
fn t1386_la_correction_ramene_par_moities_avant_de_rendre() {
    // Une cellule d'un mètre dont une face traverse l'autre : 127 pas de 1 cm.
    let grid = lattice([2, 2, 2], [0.5, 0.5, 0.5]);
    let before = [[0i8; 3]; 8];
    let mut after = before;
    for n in cell_nodes([2, 2, 2], 0, 0, 0) {
        if n & 1 == 1 {
            after[n] = [-120, 0, 0];
        }
    }
    let settled = settle(&grid, 0.01, &before, &mut after);
    assert_eq!(settled.inverted, 1);
    assert!(!settled.reverted);
    // −1,20 m retourne, −0,60 m non : une seule moitié.
    assert_eq!(after[1], [-60, 0, 0]);
    assert!((settled.strain - 0.6).abs() < 1.0e-6);
}

#[test]
fn t1387_une_region_ou_un_materiau_malsain_est_refuse() {
    let ok = |res, half, rot| Lattice::new(res, [0.0; 3], half, rot).is_some();
    let unit = [0.0, 0.0, 0.0, 1.0];
    assert!(ok([2, 16, 7], [1.0; 3], unit));
    assert!(!ok([1, 4, 4], [1.0; 3], unit));
    assert!(!ok([4, 17, 4], [1.0; 3], unit));
    assert!(!ok([4; 3], [1.0, 0.0, 1.0], unit));
    assert!(!ok([4; 3], [1.0, f32::NAN, 1.0], unit));
    assert!(!ok([4; 3], [1.0; 3], [0.0; 4]));
    let grid = lattice([4; 3], [1.0; 3]);
    let law = |m: DentMaterial, t, d| DentLaw::new(&m, t, d, &grid).is_some();
    assert!(law(STEEL, 0.0, 0.5));
    for bad in [
        DentMaterial {
            hardness_pressure: 9.0e4,
            ..STEEL
        },
        DentMaterial {
            hardness_pressure: 1.1e11,
            ..STEEL
        },
        DentMaterial {
            deformation_resistance: 0.0,
            ..STEEL
        },
        DentMaterial {
            spread_factor: f32::NAN,
            ..STEEL
        },
        DentMaterial {
            thickness_spread: -1.0,
            ..STEEL
        },
        DentMaterial {
            yield_strength: 0.0,
            ..STEEL
        },
        DentMaterial {
            plasticity: 1.5,
            ..STEEL
        },
    ] {
        assert!(!law(bad, 0.01, 0.5), "{bad:?}");
    }
    assert!(!law(STEEL, 0.01, 0.0));
    assert!(!law(STEEL, 0.01, f32::INFINITY));
}
