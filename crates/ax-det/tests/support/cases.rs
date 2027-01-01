//! Vecteurs d'or (R-513) — encodage des cas et évaluation d'un cas.
//!
//! Ce module est partagé par le générateur (`examples/generate_golden.rs`) et
//! par le rejeu (`tests/golden.rs`). Les deux doivent lire le même fichier de la
//! même façon, et un fichier de vecteurs d'or dont le producteur et le
//! consommateur divergeraient ne vérifierait plus rien.
//!
//! # Pourquoi les bits et non les chiffres
//!
//! Un flottant s'écrit ici par son motif de bits. L'écrire en décimal ferait
//! dépendre le fichier du formateur : deux versions de la bibliothèque standard
//! peuvent choisir des représentations différentes d'une même valeur, et un
//! `NaN` ou un zéro négatif n'y survivrait pas du tout. Les bits sont la valeur.

#![allow(dead_code)]

use ax_det::dent::{indentation_depth, settle, Settled};
use ax_det::{
    clamp, dequantize_i8, digest64, digest_field, falloff, inv_sqrt, mix64, quantize_i8, smooth01,
    Dent, DentLaw, DentMaterial, DetRng, ImpactCodes, KernelImpact, Lattice, QuantizedImpact,
    Step3,
};

/// Les opérations couvertes et leur nombre d'arguments.
///
/// La table est le contrat de forme du fichier : le rejeu s'en sert pour
/// refuser une ligne mal formée plutôt que de l'interpréter de travers.
pub const OPERATIONS: &[(&str, usize)] = &[
    ("clamp", 3),
    ("falloff", 1),
    ("smooth01", 1),
    ("inv_sqrt", 1),
    ("quantize", 2),
    ("dequantize", 2),
    ("digest", 1),
    ("mix", 2),
    ("rng", 2),
    ("rngf", 2),
    ("rngb", 3),
    ("impact", 2),
    ("decode", 14),
    ("depth", 3),
    ("dent", 1),
    ("champ", 2),
];

/// Nombre d'arguments d'une opération, ou `None` si elle est inconnue.
#[must_use]
pub fn arity(op: &str) -> Option<usize> {
    OPERATIONS
        .iter()
        .find(|(name, _)| *name == op)
        .map(|(_, count)| *count)
}

/// Marque d'une suite d'octets vide.
///
/// Un champ vide entre deux tabulations se lirait, mais se relirait mal : une
/// tabulation en trop ou en moins deviendrait indétectable à l'œil.
pub const OCTETS_VIDES: &str = "-";

/// Encode un `f32` par ses bits.
#[must_use]
pub fn encode_f32(value: f32) -> String {
    format!("{:08X}", value.to_bits())
}

/// Encode un `u64` opaque.
#[must_use]
pub fn encode_u64(value: u64) -> String {
    format!("{value:016X}")
}

/// Encode une suite d'octets.
#[must_use]
pub fn encode_bytes(bytes: &[u8]) -> String {
    if bytes.is_empty() {
        return OCTETS_VIDES.to_string();
    }
    let mut text = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        text.push_str(&format!("{byte:02X}"));
    }
    text
}

/// Décode un `f32` écrit par ses bits.
fn decode_f32(text: &str) -> f32 {
    f32::from_bits(
        u32::from_str_radix(text, 16)
            .unwrap_or_else(|_| panic!("bits de flottant illisibles : {text:?}")),
    )
}

/// Décode un `u64` écrit en hexadécimal.
fn decode_u64(text: &str) -> u64 {
    u64::from_str_radix(text, 16).unwrap_or_else(|_| panic!("entier 64 illisible : {text:?}"))
}

/// Décode un entier de comptage écrit en décimal.
fn decode_u32(text: &str) -> u32 {
    text.parse()
        .unwrap_or_else(|_| panic!("entier de comptage illisible : {text:?}"))
}

/// Décode un pas quantifié écrit en décimal.
fn decode_i8(text: &str) -> i8 {
    text.parse()
        .unwrap_or_else(|_| panic!("pas quantifié illisible : {text:?}"))
}

/// Décode une suite d'octets écrite en hexadécimal.
fn decode_bytes(text: &str) -> Vec<u8> {
    if text == OCTETS_VIDES {
        return Vec::new();
    }
    assert!(
        text.len().is_multiple_of(2),
        "suite d'octets de longueur impaire : {text:?}"
    );
    (0..text.len() / 2)
        .map(|index| {
            u8::from_str_radix(&text[index * 2..index * 2 + 2], 16)
                .unwrap_or_else(|_| panic!("octet illisible dans {text:?}"))
        })
        .collect()
}

/// Évalue un cas et rend son résultat encodé.
///
/// C'est l'unique point où le noyau est appelé, pour le générateur comme pour
/// le rejeu : les deux passent forcément par le même chemin, et une différence
/// entre eux est impossible par construction.
///
/// # Panics
///
/// Si l'opération est inconnue, si le nombre d'arguments ne correspond pas, ou
/// si un argument est illisible. Ces trois cas sont des fichiers corrompus, et
/// un fichier corrompu doit arrêter le rejeu plutôt que de le laisser conclure.
#[must_use]
pub fn evaluate(op: &str, args: &[&str]) -> String {
    let attendu = arity(op).unwrap_or_else(|| panic!("opération inconnue : {op:?}"));
    assert_eq!(
        args.len(),
        attendu,
        "{op} prend {attendu} arguments, {} fournis",
        args.len()
    );

    match op {
        "clamp" => encode_f32(clamp(
            decode_f32(args[0]),
            decode_f32(args[1]),
            decode_f32(args[2]),
        )),
        "falloff" => encode_f32(falloff(decode_f32(args[0]))),
        "smooth01" => encode_f32(smooth01(decode_f32(args[0]))),
        "inv_sqrt" => encode_f32(inv_sqrt(decode_f32(args[0]))),
        "quantize" => format!("{}", quantize_i8(decode_f32(args[0]), decode_f32(args[1]))),
        "dequantize" => encode_f32(dequantize_i8(decode_i8(args[0]), decode_f32(args[1]))),
        "digest" => encode_u64(digest64(&decode_bytes(args[0]))),
        "mix" => encode_u64(mix64(decode_u64(args[0]), decode_u64(args[1]))),

        // Les suites tirées sont résumées par leur empreinte : mille tirages
        // tiennent en seize caractères, et une divergence sur l'un d'eux se
        // voit tout autant.
        "rng" => {
            let mut rng = DetRng::from_state(decode_u64(args[0]));
            let mut bytes = Vec::new();
            for _ in 0..decode_u32(args[1]) {
                bytes.extend_from_slice(&rng.next_u32().to_le_bytes());
            }
            encode_u64(digest64(&bytes))
        }
        "rngf" => {
            let mut rng = DetRng::from_state(decode_u64(args[0]));
            let mut bytes = Vec::new();
            for _ in 0..decode_u32(args[1]) {
                bytes.extend_from_slice(&rng.next_f32().to_bits().to_le_bytes());
            }
            encode_u64(digest64(&bytes))
        }
        "rngb" => {
            let mut rng = DetRng::from_state(decode_u64(args[0]));
            let bound = decode_u32(args[1]);
            let mut bytes = Vec::new();
            for _ in 0..decode_u32(args[2]) {
                bytes.extend_from_slice(&rng.next_bounded(bound).to_le_bytes());
            }
            encode_u64(digest64(&bytes))
        }

        // R-512 : la graine d'un impact dérive de `(assembly_uuid, seq)`. C'est
        // l'état obtenu qui est figé, et non la première sortie : un décalage
        // d'un cran dans la préparation ne se verrait pas autrement.
        "impact" => {
            encode_u64(DetRng::for_impact(decode_u64(args[0]), decode_u64(args[1])).state())
        }

        // ADR-232 : les entiers d'un impact, relus en entrées du noyau. Une seule composante fausse et l'empreinte change.
        "decode" => match QuantizedImpact::from_codes(decode_codes(args)) {
            Ok(impact) => encode_u64(digest64(&kernel_bytes(&impact.kernel()))),
            Err(_) => "refus".to_string(),
        },
        "depth" => encode_f32(indentation_depth(
            decode_f32(args[0]),
            decode_f32(args[1]),
            decode_f32(args[2]),
        )),
        // ADR-237 : étapes 1 à 4 de 14.4 sur un impact, une région et un nœud tirés d'une graine.
        "dent" => {
            let mut rng = DetRng::from_state(decode_u64(args[0]));
            let (lattice, law) = region(&mut rng);
            let dent = Dent::new(&impact_in(&mut rng, &lattice, 1).kernel(), &law);
            let [rx, ry, rz] = lattice.res().map(u32::from);
            let (x, y, z) = (
                rng.next_bounded(rx) as usize,
                rng.next_bounded(ry) as usize,
                rng.next_bounded(rz) as usize,
            );
            let at = lattice.node(x, y, z);
            let weight = dent.weight(at);
            let old: Step3 = core::array::from_fn(|_| (rng.next_bounded(147) as i32 - 73) as i8);
            let strike = dent.strike(&law, weight, dent.fold(&law, at), old);
            let mut bytes = Vec::new();
            for value in [dent.depth, dent.radius, weight]
                .iter()
                .chain(&dent.direction)
                .chain(&strike.elastic)
            {
                bytes.extend_from_slice(&value.to_bits().to_le_bytes());
            }
            bytes.extend(strike.plastic.map(|c| c as u8));
            encode_u64(digest64(&bytes))
        }
        // ADR-237 : une suite d'impacts sur un champ, non-inversion comprise ; c'est l'empreinte que le réseau compare.
        "champ" => {
            let mut rng = DetRng::from_state(decode_u64(args[0]));
            let (lattice, law) = region(&mut rng);
            let mut field = vec![[0i8; 3]; lattice.node_count()];
            for seq in 1..=decode_u32(args[1]) {
                let dent = Dent::new(&impact_in(&mut rng, &lattice, seq).kernel(), &law);
                strike_all(&lattice, &law, &dent, &mut field);
            }
            encode_u64(digest_field(field.as_flattened()))
        }

        _ => unreachable!("opération {op} déclarée mais non évaluée"),
    }
}

/// Les quatorze arguments de `decode`, tous en décimal, dans l'ordre d'[`ImpactCodes`] sans le rang ni l'auteur.
fn decode_codes(args: &[&str]) -> ImpactCodes {
    let n: Vec<i64> = args
        .iter()
        .map(|a| {
            a.parse()
                .unwrap_or_else(|_| panic!("entier illisible : {a:?}"))
        })
        .collect();
    ImpactCodes {
        seq: 1,
        region: n[0] as u16,
        flags: n[1] as u8,
        author: 0,
        point: [n[2] as i32, n[3] as i32, n[4] as i32],
        normal: [n[5] as i16, n[6] as i16],
        shear: n[7] as u8,
        tangent: [n[8] as i16, n[9] as i16],
        deform_energy: n[10] as u32,
        stress: n[11] as u32,
        indenter_radius: n[12] as u32,
        contact_area: n[13] as u32,
    }
}

fn kernel_bytes(k: &KernelImpact) -> Vec<u8> {
    let mut bytes = Vec::new();
    bytes.extend_from_slice(&k.region.to_le_bytes());
    bytes.push(k.flags);
    for value in k.point.iter().chain(&k.normal).chain(&k.tangent).chain(&[
        k.shear_ratio,
        k.deform_energy,
        k.stress,
        k.indenter_radius,
        k.contact_area,
    ]) {
        bytes.extend_from_slice(&value.to_bits().to_le_bytes());
    }
    bytes
}

/// Une région tirée : de 2 à 7 nœuds par axe, une boîte orientée d'un demi-mètre à trois mètres, un matériau plausible.
#[must_use]
pub fn region(rng: &mut DetRng) -> (Lattice, DentLaw) {
    let mut span = |low: f32, high: f32| low + (high - low) * rng.next_f32();
    let half: [f32; 3] = core::array::from_fn(|_| span(0.25, 1.5));
    let center = core::array::from_fn(|_| span(-2.0, 2.0));
    let rotation = [span(-1.0, 1.0), span(-1.0, 1.0), span(-1.0, 1.0), 1.0];
    let hardness = span(1.0e3, 2.8e4);
    let material = DentMaterial {
        // De 1 MPa à 780 MPa, les tendres plus souvent : ce sont elles qui se retournent.
        hardness_pressure: hardness * hardness,
        deformation_resistance: span(0.5, 2.0),
        spread_factor: span(0.5, 4.0),
        thickness_spread: span(0.0, 4.0),
        yield_strength: span(1.0e6, 3.0e8),
        plasticity: span(0.2, 1.0),
    };
    let smallest = half.iter().copied().fold(f32::INFINITY, f32::min);
    let max_disp = smallest * span(0.1, 1.0);
    let thickness = span(0.001, 0.05);
    let res = core::array::from_fn(|_| 2 + rng.next_bounded(6) as u8);
    let lattice = Lattice::new(res, center, half, rotation).expect("région tirée saine");
    let law = DentLaw::new(&material, thickness, max_disp, &lattice).expect("loi tirée saine");
    (lattice, law)
}

/// Un impact arrondi, tiré sur un nœud de la région ou près de lui.
#[must_use]
pub fn impact_in(rng: &mut DetRng, lattice: &Lattice, seq: u32) -> QuantizedImpact {
    let [rx, ry, rz] = lattice.res().map(u32::from);
    let near = lattice.node(
        rng.next_bounded(rx) as usize,
        rng.next_bounded(ry) as usize,
        rng.next_bounded(rz) as usize,
    );
    let compact = |value: f32| value.to_bits() >> 8;
    let direction = |rng: &mut DetRng| -> [i16; 2] {
        core::array::from_fn(|_| (rng.next_bounded(65_535) as i32 - 32_767) as i16)
    };
    let shear = rng.next_bounded(256) as u8;
    // Le carré donne surtout des chocs modérés, et assez de violents pour retourner des cellules.
    let force = rng.next_f32();
    QuantizedImpact::from_codes(ImpactCodes {
        seq,
        region: 0,
        flags: 0,
        author: 0,
        point: near.map(|c| ((c + rng.next_f32() * 0.2 - 0.1) * 1024.0) as i32),
        normal: direction(rng),
        shear,
        tangent: if shear == 0 { [0, 0] } else { direction(rng) },
        deform_energy: compact(force * force * 1.0e8),
        stress: compact(rng.next_f32() * 2.0e9),
        indenter_radius: compact(0.01 + rng.next_f32()),
        contact_area: compact(0.0001 + rng.next_f32()),
    })
    .expect("impact tiré admis")
}

/// Étapes 4 et 5 sur tout le champ, à la manière la plus simple : la référence scalaire (ADR-104).
pub fn strike_all(lattice: &Lattice, law: &DentLaw, dent: &Dent, field: &mut [Step3]) -> Settled {
    let before = field.to_vec();
    let res = lattice.res().map(usize::from);
    let mut n = 0;
    for z in 0..res[2] {
        for y in 0..res[1] {
            for x in 0..res[0] {
                let at = lattice.node(x, y, z);
                let weight = dent.weight(at);
                if weight > 0.0 {
                    field[n] = dent
                        .strike(law, weight, dent.fold(law, at), field[n])
                        .plastic;
                }
                n += 1;
            }
        }
    }
    settle(lattice, law.step(), &before, field, |_| false)
}

/// Empreinte d'un ensemble de lignes de cas.
///
/// Elle porte sur les lignes reconstruites et jointes par un saut de ligne seul,
/// jamais sur les octets du fichier : une copie de travail configurée en fins de
/// ligne Windows donnerait sinon une autre empreinte que la même copie sous
/// Linux, et le fichier cesserait d'être comparable d'une configuration de la
/// matrice à l'autre — ce qui est précisément ce qu'il existe pour permettre.
#[must_use]
pub fn digest_lines(lines: &[String]) -> u64 {
    let mut bytes = Vec::new();
    for line in lines {
        bytes.extend_from_slice(line.as_bytes());
        bytes.push(b'\n');
    }
    digest64(&bytes)
}
