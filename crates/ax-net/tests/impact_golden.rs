//! T-1730 — un bloc d'impacts épinglé, octet à octet : la référence du lecteur Java de l'overlay `impacts`
//! (`ImpactBlocksTest`, ADR-249), qui lit les mêmes octets.

use ax_det::{ImpactCodes, QuantizedImpact};
use ax_net::impact::write_block;

/// Les octets que `ImpactBlocksTest` recopie.
const GOLDEN: &[u8] = &[
    2, 1, 2, 1, 172, 2, 255, 15, 128, 8, 248, 10, 0, 0, 0, 0, 0, 160, 140, 71, 107, 110, 78, 204,
    76, 61, 204, 76, 61, 4, 2, 1, 172, 2, 128, 4, 255, 31, 0, 255, 127, 0, 0, 128, 255, 127, 0, 0,
    0, 192, 63, 107, 110, 78, 204, 76, 61, 204, 76, 61,
];

fn impact(
    seq: u32,
    region: u16,
    point: [i32; 3],
    normal: [i16; 2],
    shear: u8,
    energy: f32,
) -> QuantizedImpact {
    let compact = |v: f32| v.to_bits() >> 8;
    QuantizedImpact::from_codes(ImpactCodes {
        seq,
        region,
        flags: 1,
        author: 300,
        point,
        normal,
        shear,
        tangent: if shear == 0 { [0, 0] } else { [32_767, 0] },
        deform_energy: compact(energy),
        stress: compact(1.0e9),
        indenter_radius: compact(0.05),
        contact_area: compact(0.05),
    })
    .expect("impact admis")
}

#[test]
fn t1730_le_bloc_epingle_est_celui_du_format() {
    let impacts = [
        impact(1, 2, [-1024, 512, 700], [0, 0], 0, 72_000.0),
        impact(5, 2, [256, -2048, 0], [32_767, 0], 128, 1.5),
    ];
    let mut bytes = Vec::new();
    write_block(&impacts, &mut bytes).expect("bloc");
    assert_eq!(bytes, GOLDEN);
}
