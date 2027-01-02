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

/// La tôle creuse d'une carrosserie : tendre, elle cède vite et garde presque tout.
const SHEET: DentMaterial = DentMaterial {
    hardness_pressure: 3.0e5,
    yield_strength: 1.0e6,
    ..STEEL
};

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
    assert_eq!(Dent::new(&impact(1.0e9, 1.0e4, 1.0e9), &law).depth, 0.9);
}

#[test]
fn t1383_l_exces_de_contrainte_separe_le_plastique_de_l_elastique() {
    let grid = lattice([5, 5, 5], [1.0, 1.0, 1.0]);
    let law = DentLaw::new(&STEEL, 0.002, 0.9, &grid).expect("loi");
    let mut dent = Dent::new(&impact(5.0e4, 0.01, 5.0e8), &law);
    // σ = 2 × la limite : la moitié d'excès, × 0,8.
    let strike = dent.strike(&law, 1.0, [0.0; 3], [0; 3]);
    let kept = f32::from(strike.plastic[2]) * law.step();
    assert!((kept + dent.depth * 0.4).abs() <= law.step());
    assert!((strike.elastic[2] + dent.depth * 0.6).abs() < 1.0e-5);
    // À la limite exactement, et en dessous : rien ne reste.
    dent.stress = 2.5e8;
    let strike = dent.strike(&law, 1.0, [0.0; 3], [3, -4, 5]);
    assert_eq!(strike.plastic, [3, -4, 5]);
    assert_eq!(strike.elastic[2], -dent.depth);
    dent.stress = 1.0e8;
    assert_eq!(dent.strike(&law, 1.0, [0.0; 3], [3, -4, 5]), strike);
}

/// L'avant d'une voiture de deux tonnes : un demi-pare-chocs, sa face frappée à `z = 0,619`.
fn front() -> (Lattice, DentLaw) {
    let grid = lattice([16, 10, 12], [0.747, 0.511, 0.619]);
    let law = DentLaw::new(&SHEET, 0.002, 0.511, &grid).expect("loi");
    (grid, law)
}

/// Un choc contre un mur au milieu de cette face : un indenteur de 10 cm, son aire arrêtée à la sienne (13.3bis).
fn wall(energy: f32) -> KernelImpact {
    let area = std::f32::consts::PI * 0.01;
    let mut hit = impact(energy, area, energy / (area * 0.002));
    hit.point = [0.0, 0.0, 0.619];
    hit.indenter_radius = 0.1;
    hit
}

/// Le plus grand déplacement d'un champ, et le volume qu'il écrase, en mètres et mètres cubes.
fn crushed(grid: &Lattice, law: &DentLaw, field: &[Step3]) -> (f32, f32) {
    let moved =
        |q: &Step3| q.iter().map(|c| f32::from(*c).powi(2)).sum::<f32>().sqrt() * law.step();
    let deepest = field.iter().map(moved).fold(0.0, f32::max);
    let face = grid.node_count() - 16 * 10;
    let cell = grid.cell()[0] * grid.cell()[1];
    (deepest, field[face..].iter().map(moved).sum::<f32>() * cell)
}

// T-1770 : plus le choc est fort, plus il creuse. Un creux trop raide pour sa maille s'annulait, et un choc à 60 km/h ne laissait rien.
#[test]
fn t1770_un_choc_plus_fort_creuse_toujours_plus() {
    let (grid, law) = front();
    let energies = [
        1_000.0f32, 2_000.0, 5_000.0, 10_000.0, 25_000.0, 60_000.0, 150_000.0,
    ];
    let dents = energies.map(|energy| {
        let mut field = vec![[0i8; 3]; grid.node_count()];
        cases::strike_all(&grid, &law, &Dent::new(&wall(energy), &law), &mut field);
        let now = crushed(&grid, &law, &field);
        println!(
            "{energy:>8} J : {:.3} m, {:.4} m³, énergie sur dureté {:.4} m³",
            now.0,
            now.1,
            energy / 3.0e5
        );
        now
    });
    let mut before = (0.0, 0.0);
    for (energy, now) in energies.into_iter().zip(dents) {
        assert!(
            now.0 >= before.0 && now.1 > before.1,
            "{energy} J : {now:?} après {before:?}"
        );
        // Le volume écrasé est celui de l'énergie, au facteur de la forme et à la part élastique près.
        let volume = energy / SHEET.hardness_pressure;
        assert!(
            now.1 > 0.25 * volume,
            "{energy} J : {} m³ sur {volume}",
            now.1
        );
        before = now;
    }
    assert!(before.0 > 0.25, "un choc de 150 kJ enfonce {} m", before.0);
}

// T-1786 : un toit de voiture tient quelques dizaines de kilopascals. Une tôle si tendre se déclare, et cède plus qu'une plus dure.
#[test]
fn t1786_une_tole_de_toit_se_declare_et_cede_plus() {
    let (grid, _) = front();
    let mut before = 0.0;
    for hardness in [1.5e5f32, 1.0e5, 4.5e4, 1.0e4] {
        let material = DentMaterial {
            hardness_pressure: hardness,
            ..SHEET
        };
        let law =
            DentLaw::new(&material, 0.002, 0.511, &grid).expect("une tôle de toit est admise");
        let mut field = vec![[0i8; 3]; grid.node_count()];
        cases::strike_all(&grid, &law, &Dent::new(&wall(5_000.0), &law), &mut field);
        let (_, volume) = crushed(&grid, &law, &field);
        assert!(
            volume > before,
            "{hardness} Pa : {volume} m³ après {before}"
        );
        assert_eq!(inverted(&grid, law.step(), &field), 0, "{hardness} Pa");
        before = volume;
    }
}

// T-1771, une empreinte plus large que celle de la sphère : le creux grandit toujours avec l'énergie, sans palier.
#[test]
fn t1771_une_empreinte_plus_large_ne_fait_pas_de_palier() {
    let (_, law) = front();
    let mut before = 0.0;
    for rank in 0..60 {
        let mut hit = wall(500.0 * 1.1f32.powi(rank));
        (hit.contact_area, hit.indenter_radius) = (0.4, 0.15);
        let dent = Dent::new(&hit, &law);
        let bulk = dent.radius * dent.radius * dent.depth;
        assert!(
            bulk > before * 1.01 || dent.radius >= law.max_disp() * 2.9,
            "{} J : {bulk} après {before}",
            hit.deform_energy
        );
        before = bulk;
    }
}

// T-1772, la suite des chocs : ce qu'une cellule passe à ses voisines les pousse, et ne ramène aucun nœud. Un choc ne redresse pas les
// précédents, y compris là où il n'a fait que serrer la tôle.
#[test]
fn t1772_un_choc_ne_ramene_aucun_noeud_des_precedents() {
    let (grid, law) = front();
    let mut field = vec![[0i8; 3]; grid.node_count()];
    let mut spread = 0;
    for rank in 0..24 {
        let before = field.clone();
        let mut hit = wall(30_000.0);
        hit.point[0] = [-0.5, 0.1, 0.45, -0.2][rank % 4];
        hit.point[1] = [0.0, 0.2, -0.3][rank % 3];
        spread += cases::strike_all(&grid, &law, &Dent::new(&hit, &law), &mut field).inverted;
        for (n, (old, now)) in before.iter().zip(&field).enumerate() {
            assert!(
                now[2] <= old[2],
                "choc {rank}, nœud {n} : {old:?} puis {now:?}"
            );
        }
    }
    assert!(spread > 100, "la tôle se serre : {spread} cellules");
}

/// Ce que `after` a de plus que `before` sur un axe, au moins et au plus, zéro compris.
fn brought(before: &[Step3], after: &[Step3], axis: usize) -> (i32, i32) {
    before
        .iter()
        .zip(after)
        .fold((0, 0), |(low, high), (old, now)| {
            let moved = i32::from(now[axis]) - i32::from(old[axis]);
            (low.min(moved), high.max(moved))
        })
}

// T-1780 : répartir ne déplace aucun nœud de plus que ce que le choc a déplacé. Une cellule rapprochait ses nœuds sans regarder ce que
// le choc y apportait : un choc de côté, qui ne pousse presque rien vers l'arrière, rendait 21 cm d'un creux de face.
#[test]
fn t1780_repartir_ne_deplace_rien_de_plus_que_le_choc() {
    let (grid, law) = front();
    let mut field = vec![[0i8; 3]; grid.node_count()];
    for _ in 0..3 {
        cases::strike_all(&grid, &law, &Dent::new(&wall(150_000.0), &law), &mut field);
    }
    let deep = |field: &[Step3]| field.iter().map(|n| -i32::from(n[2])).max();
    let face = deep(&field);
    let mut side = wall(150_000.0);
    (side.point, side.normal) = ([0.747, 0.0, 0.3], [1.0, 0.0, 0.0]);
    let dent = Dent::new(&side, &law);
    let before = field.clone();
    let mut struck = field.clone();
    for (n, node) in struck.iter_mut().enumerate() {
        let at = grid.node(n % 16, n / 16 % 10, n / 160);
        *node = dent
            .strike(&law, dent.weight(at), dent.fold(&law, at), *node)
            .plastic;
    }
    let spread = cases::strike_all(&grid, &law, &dent, &mut field);
    println!(
        "de face {face:?} pas, puis {:?} ; le choc de côté apporte {:?}, il en reste {:?} ; {spread:?}",
        deep(&field),
        [0, 1, 2].map(|c| brought(&before, &struck, c)),
        [0, 1, 2].map(|c| brought(&before, &field, c)),
    );
    assert!(spread.inverted > 0, "le choc de côté serre la tôle");

    let mut rng = DetRng::from_state(17);
    let mut corrected = 0;
    for case in 0..1000 {
        let (grid, law) = cases::region(&mut rng);
        let res = grid.res().map(usize::from);
        let mut field = vec![[0i8; 3]; grid.node_count()];
        for seq in 1..=20 {
            let mut dent = Dent::new(&cases::impact_in(&mut rng, &grid, seq).kernel(), &law);
            if seq % 3 == 0 {
                // Une aiguille, comme à T-1386 : ce que la loi du creux n'écrit plus, et qui retourne à coup sûr.
                (dent.depth, dent.radius) = (law.max_disp(), grid.cell_size());
            }
            let before = field.clone();
            let mut struck = field.clone();
            for (n, node) in struck.iter_mut().enumerate() {
                let at = grid.node(n % res[0], n / res[0] % res[1], n / (res[0] * res[1]));
                *node = dent
                    .strike(&law, dent.weight(at), dent.fold(&law, at), *node)
                    .plastic;
            }
            let spread = cases::strike_all(&grid, &law, &dent, &mut field);
            corrected += u32::from(spread.inverted > 0);
            for axis in 0..3 {
                let (low, high) = brought(&before, &struck, axis);
                let (least, most) = brought(&before, &field, axis);
                assert!(
                    least >= low && most <= high,
                    "cas {case}, choc {seq}, axe {axis} : le choc apporte de {low} à {high} pas, la tôle en prend de {least} à {most}"
                );
            }
        }
    }
    assert!(
        corrected > 100,
        "l'essai retourne des cellules : {corrected}"
    );
}

// T-1770, la suite d'un même contact : le mur touche le pare-chocs en six points, chacun dans le creux des autres.
#[test]
fn t1770_les_points_d_un_meme_choc_s_ajoutent() {
    let (grid, law) = front();
    let mut field = vec![[0i8; 3]; grid.node_count()];
    let mut before = 0.0;
    for rank in 0..6 {
        let mut hit = wall(20_000.0);
        hit.point[0] = -0.4 + 0.15 * rank as f32;
        cases::strike_all(&grid, &law, &Dent::new(&hit, &law), &mut field);
        let (_, volume) = crushed(&grid, &law, &field);
        println!("point {rank} : {volume:.4} m³");
        assert!(
            volume > before,
            "le point {rank} efface ce que les autres ont creusé : {volume} après {before}"
        );
        before = volume;
    }
}

// T-1771 : au-delà d'une calotte peu profonde, le creux garde son volume et sa pente, et rien ne saute au passage.
#[test]
fn t1771_un_creux_profond_s_elargit_a_volume_egal() {
    let grid = lattice([16, 16, 16], [1.5, 1.5, 1.5]);
    let law = DentLaw::new(&SHEET, 0.0, 0.6, &grid).expect("loi");
    let mut before = Dent {
        depth: 0.0,
        radius: 0.2,
        ..Dent::new(&wall(1.0), &law)
    };
    for rank in 1..500 {
        let energy = 1.03f32.powi(rank);
        let mut hit = wall(energy);
        hit.indenter_radius = 0.3;
        hit.contact_area = (2.0 * (std::f32::consts::PI * 0.3 * energy / 3.0e5).sqrt())
            .min(std::f32::consts::PI * 0.09);
        let dent = Dent::new(&hit, &law);
        assert!(
            dent.depth <= dent.radius * 0.5 * 1.0001,
            "{energy} J : {dent:?}"
        );
        assert!(
            dent.depth >= before.depth * 0.999 && dent.radius >= before.radius * 0.999,
            "{energy} J"
        );
        assert!(
            dent.radius < before.radius * 1.05,
            "{energy} J : le rayon saute de {} à {}",
            before.radius,
            dent.radius
        );
        // La contrainte est celle de l'indenteur, et s'arrête à son empreinte : un creux qui s'élargit entraîne, il ne déchire pas.
        assert_eq!(
            (dent.stress, dent.pressed(dent.point)),
            (hit.stress, hit.stress)
        );
        assert!(dent.print <= dent.radius);
        assert_eq!(
            dent.pressed([
                dent.point[0] + dent.print * 1.001,
                dent.point[1],
                dent.point[2]
            ]),
            0.0
        );
        // a² · d = 2 V / π, tant que la boîte ne l'arrête pas.
        if dent.radius > 0.31 && dent.radius < 2.9 {
            let bulk = dent.radius * dent.radius * dent.depth;
            let expected = 2.0 * energy / 3.0e5 / std::f32::consts::PI;
            assert!(
                (bulk / expected - 1.0).abs() < 1.0e-3,
                "{energy} J : {bulk} pour {expected}"
            );
        }
        before = dent;
    }
    assert_eq!(before.depth, 0.6);
    assert!(before.radius > 1.2);
}

// T-1777, R-2297 : la tôle qu'un choc raide serre se plie en travers, d'un côté puis de l'autre, là où elle est serrée.
#[test]
fn t1777_un_choc_raide_plisse_la_tole_en_travers() {
    let grid = lattice([16, 16, 16], [1.0, 1.0, 1.0]);
    let law = DentLaw::new(&STEEL, 0.002, 0.9, &grid).expect("loi");
    let mut dent = Dent::new(&impact(5.0e4, 0.01, 5.0e8), &law);
    (dent.radius, dent.depth, dent.point) = (0.9, 0.45, [0.0; 3]);
    dent.direction = [0.0, 0.0, -1.0];
    // Une onde de cinq cellules : dehors au contact, dedans une demi-onde plus loin, dehors à une onde, et plus rien au bord.
    let onde = 5.0 * grid.cell_size();
    let ecart = |z: f32| dent.fold(&law, [0.3, 0.0, -z])[0];
    let [pres, milieu, loin] = [0.0, 0.5 * onde, onde].map(ecart);
    assert!(
        pres > 0.08 && milieu < -0.1 && loin > 0.07,
        "{pres} {milieu} {loin}"
    );
    assert!(ecart(0.25 * onde).abs() < 1.0e-5 && ecart(0.75 * onde).abs() < 1.0e-5);
    assert_eq!(ecart(0.9), 0.0);
    let mut most = 0.0f32;
    for n in 0..4096 {
        let at = [(n % 16) as f32, (n / 16 % 16) as f32, (n / 256) as f32].map(|c| c * 0.12 - 0.9);
        let fold = dent.fold(&law, at);
        // En travers du choc, et le long du rayon qui part de l'axe : opposé de part et d'autre.
        assert!(fold[2].abs() < 1.0e-6 && (fold[0] * at[1] - fold[1] * at[0]).abs() < 1.0e-6);
        let miroir = dent.fold(&law, [-at[0], -at[1], at[2]]);
        assert!((fold[0] + miroir[0]).abs() < 1.0e-6 && (fold[1] + miroir[1]).abs() < 1.0e-6);
        most = most.max((fold[0] * fold[0] + fold[1] * fold[1]).sqrt());
    }
    // Un quart d'onde au plus, celui que le creux contient, et la tôle n'a pas de côté où aller sur l'axe.
    assert!((0.1..=0.15).contains(&most), "{most}");
    assert_eq!(dent.fold(&law, [0.0, 0.0, -0.3]), [0.0; 3]);
    // Derrière le recul, le pli l'emporte : à 85 % du rayon, la tôle s'écarte plus qu'elle ne recule.
    let loin = [0.45, 0.0, -0.61];
    let recul = dent.depth * dent.weight(loin);
    assert!(
        dent.fold(&law, loin)[0] > recul,
        "{} et {recul}",
        dent.fold(&law, loin)[0]
    );
    // Un choc deux fois plus large ne fait pas des plis plus longs, il en fait plus.
    let mut large = dent;
    (large.radius, large.depth) = (1.8, 0.9);
    let pli = large.fold(&law, [0.3, 0.0, -onde])[0];
    assert!(pli > 0.0 && large.fold(&law, [0.3, 0.0, -1.5 * onde])[0] < 0.0);
    // Dix fois moins profond, trente fois moins de pli : une bosse reste une bosse.
    let fort = dent.fold(&law, [0.3, 0.0, 0.0])[0];
    dent.depth = 0.045;
    assert!((dent.fold(&law, [0.3, 0.0, 0.0])[0] - 0.028 * fort).abs() < 1.0e-6);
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
            q = dent.strike(&law, 1.0, [0.0; 3], q).plastic;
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
    (dent.depth, dent.stress) = (0.9, 1.0e9);
    dent.direction = [1.0, 0.0, 0.0];
    // 127 pas vers −z, puis 0,6 × 127 vers +x : le vecteur (76,2 ; −127), ramené à 127.
    assert_eq!(
        dent.strike(&law, 1.0, [0.0; 3], [0, 0, -127]).plastic,
        [65, 0, -109]
    );
}

#[test]
fn t1386_contre_un_bord_ancre_un_noeud_ne_revient_pas_en_deca_de_son_etat_d_avant() {
    // Une cellule d'un mètre déjà réduite à 4 cm contre une face ancrée. Un choc de plus n'a plus rien à écraser : il ne redresse pas
    // non plus ce que les autres ont fait, quoique la moyenne de la cellule soit plus près de zéro.
    let grid = lattice([2, 2, 2], [0.5, 0.5, 0.5]);
    let before: [Step3; 8] = std::array::from_fn(|n| [if n & 1 == 1 { -96 } else { 0 }, 0, 0]);
    let mut after = before;
    for n in [1, 3, 5, 7] {
        after[n][0] = -127;
    }
    let settled = settle(&grid, 0.01, &before, &mut after, |n| n & 1 == 0);
    assert_eq!((settled.inverted, settled.reverted), (1, false));
    assert_eq!(after, before);
}

#[test]
fn t1386_quand_tout_est_ecrase_le_choc_se_reduit_de_moitie() {
    // Une colonne de seize nœuds, longue de soixante centimètres, dont le premier part à 1,27 m vers le bout ancré : deux fois sa
    // longueur, et les passes qui répartissent n'y suffisent pas. Ce qui reste est sain, et n'est pas rien.
    let grid = lattice([16, 2, 2], [0.3, 0.5, 0.5]);
    let before = [[0i8; 3]; 64];
    let mut after = before;
    for n in (0..64).step_by(16) {
        after[n] = [127, 0, 0];
    }
    let settled = settle(&grid, 0.01, &before, &mut after, |n| n % 16 == 15);
    assert!(settled.inverted > 0 && !settled.reverted);
    assert_eq!(inverted(&grid, 0.01, &after), 0);
    let deepest = after[..16].iter().map(|n| n[0]).max();
    assert!(deepest > Some(10), "{:?}", &after[..16]);
    assert_eq!(after[15], [0, 0, 0], "le bout ancré ne bouge pas");
}

// T-1772 : une colonne de 1,20 m poussée de 1,27 m vers son bout ancré se serre derrière sa face, qui ne revient pas.
#[test]
fn t1772_contre_un_bout_ancre_la_face_reste_devant() {
    let grid = lattice([16, 2, 2], [0.6, 0.5, 0.5]);
    let before = [[0i8; 3]; 64];
    let mut after = before;
    for n in (0..64).step_by(16) {
        after[n] = [127, 0, 0];
    }
    let settled = settle(&grid, 0.01, &before, &mut after, |n| n % 16 == 15);
    assert!(settled.inverted > 0 && !settled.reverted);
    assert_eq!(inverted(&grid, 0.01, &after), 0);
    assert!(after[0][0] > 60, "{:?}", &after[..16]);
    assert!(
        after[..16].windows(2).all(|pair| pair[0][0] >= pair[1][0]),
        "rien ne dépasse la face : {:?}",
        &after[..16]
    );
    assert_eq!(after[15], [0, 0, 0], "le bout ancré ne bouge pas");
}

// T-1772 : tant qu'il y a de la place derrière, la face frappée reste où le choc l'a mise. Ramenée par sa propre cellule, elle
// s'enfonçait moins sous un choc plus fort.
#[test]
fn t1772_la_face_frappee_reste_ou_le_choc_l_a_mise() {
    let grid = lattice([16, 16, 16], [0.75, 0.75, 0.75]);
    let law = DentLaw::new(&SHEET, 0.0, 0.6, &grid).expect("loi");
    let mut last = 0.0;
    for energy in [20_000.0f32, 40_000.0, 80_000.0, 160_000.0] {
        let mut hit = wall(energy);
        (hit.point, hit.normal) = ([0.0, 0.0, 0.75], [0.0, 0.0, 1.0]);
        let dent = Dent::new(&hit, &law);
        let mut field = vec![[0i8; 3]; grid.node_count()];
        let mut struck = field.clone();
        for (n, node) in struck.iter_mut().enumerate() {
            let at = grid.node(n % 16, n / 16 % 16, n / 256);
            *node = dent
                .strike(&law, dent.weight(at), dent.fold(&law, at), [0; 3])
                .plastic;
        }
        let spread = cases::strike_all(&grid, &law, &dent, &mut field);
        let front = |field: &[Step3]| field.iter().map(|n| -i32::from(n[2])).max();
        assert_eq!(front(&field), front(&struck), "{energy} J : {spread:?}");
        let (deep, _) = crushed(&grid, &law, &field);
        assert!(deep > last, "{energy} J : {deep} m après {last}");
        last = deep;
    }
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
            let mut dent = Dent::new(&cases::impact_in(&mut rng, &grid, seq).kernel(), &law);
            if seq % 3 == 0 {
                // Une aiguille, ce que la loi du creux n'écrit plus : la correction tient quel que soit le choc.
                (dent.depth, dent.radius) = (law.max_disp(), grid.cell_size());
            }
            let before = field.clone();
            let mut raw = field.clone();
            for z in 0..usize::from(grid.res()[2]) {
                for y in 0..usize::from(grid.res()[1]) {
                    for x in 0..usize::from(grid.res()[0]) {
                        let n =
                            x + usize::from(grid.res()[0]) * (y + usize::from(grid.res()[1]) * z);
                        raw[n] = dent
                            .strike(
                                &law,
                                dent.weight(grid.node(x, y, z)),
                                dent.fold(&law, grid.node(x, y, z)),
                                raw[n],
                            )
                            .plastic;
                    }
                }
            }
            let bad = inverted(&grid, law.step(), &raw);
            field.clone_from(&raw);
            let settled = settle(&grid, law.step(), &before, &mut field, |_| false);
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
fn t1772_ce_qu_une_cellule_ne_peut_prendre_passe_a_ses_voisines() {
    // Une cellule d'un mètre dont une face traverse l'autre : 120 pas de 1 cm.
    let grid = lattice([2, 2, 2], [0.5, 0.5, 0.5]);
    let before = [[0i8; 3]; 8];
    let mut after = before;
    for n in cell_nodes([2, 2, 2], 0, 0, 0) {
        if n & 1 == 1 {
            after[n] = [-120, 0, 0];
        }
    }
    let settled = settle(&grid, 0.01, &before, &mut after, |_| false);
    assert_eq!(settled.inverted, 1);
    assert!(!settled.reverted);
    // −1,20 m retourne ; −1,20 m et −0,30 m en face, non : une seule passe, et la face reste où le choc l'a mise.
    assert_eq!((after[1], after[0]), ([-120, 0, 0], [-30, 0, 0]));
    assert!((settled.strain - 0.9).abs() < 1.0e-6);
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
            hardness_pressure: 9.0e3,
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
