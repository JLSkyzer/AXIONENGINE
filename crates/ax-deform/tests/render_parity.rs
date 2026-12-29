//! T-1425 (ADR-239) : ce que le shader calcule, relevé sur la référence du noyau pour que le rendu Java la rejoue.
//!
//! Ces essais n'affirment rien du rendu : ils écrivent, pour des cas fixes, les bits de `move_vertex`. Le rendu
//! (`DeformSurfaceParityTest`) les relit et vérifie que sa référence CPU du shader rend les mêmes nombres, à l'arrondi
//! près. Lancer avec `--nocapture` pour recopier les lignes `PARITY`.

use ax_deform::surface::move_vertex;
use ax_det::Lattice;

fn displacement(node: usize) -> [f32; 3] {
    let i = node as i64;
    [
        ((i * 37 % 23) - 11) as f32 * 0.004,
        ((i * 53 % 29) - 14) as f32 * 0.003,
        ((i * 17 % 19) - 9) as f32 * 0.005,
    ]
}

fn along(lattice: &Lattice, g: [f32; 3]) -> [f32; 3] {
    let origin = lattice.origin();
    let axes = lattice.axes();
    core::array::from_fn(|c| origin[c] + g[0] * axes[0][c] + g[1] * axes[1][c] + g[2] * axes[2][c])
}

fn bits(v: &[f32]) -> String {
    v.iter()
        .map(|x| format!("{:08x}", x.to_bits()))
        .collect::<Vec<_>>()
        .join(" ")
}

#[test]
fn print_reference() {
    let lattice = Lattice::new(
        [4, 3, 5],
        [0.3, -0.2, 0.5],
        [1.0, 0.6, 1.2],
        [0.1, 0.4, -0.2, 0.9],
    )
    .expect("grille");
    let cases: [([f32; 3], [f32; 3], f32); 8] = [
        ([0.3, 1.2, 2.7], [0.0, 1.0, 0.0], 1.0),
        ([1.5, 0.5, 3.5], [0.6, 0.0, 0.8], 1.0),
        ([2.9, 1.9, 0.1], [1.0, 0.0, 0.0], 0.6),
        ([0.0, 0.0, 0.0], [0.0, 0.0, 1.0], 1.0),
        ([3.0, 2.0, 4.0], [0.0, 0.0, -1.0], 0.25),
        ([-1.0, 0.5, 9.0], [0.0, 1.0, 0.0], 1.0),
        ([1.0, 1.0, 1.0], [0.0, 0.0, 1.0], 0.0),
        ([2.2, 0.4, 1.6], [0.0, 0.8, 0.6], 0.9),
    ];
    for (rank, (g, normal, weight)) in cases.into_iter().enumerate() {
        let position = along(&lattice, g);
        let moved = move_vertex(&lattice, displacement, position, normal, weight);
        println!(
            "PARITY {rank} in {} | {} | w {:08x} | out {} | {} | inv {}",
            bits(&position),
            bits(&normal),
            weight.to_bits(),
            bits(&moved.position),
            bits(&moved.normal),
            u8::from(moved.inverted)
        );
    }
    let nodes: Vec<f32> = (0..lattice.node_count()).flat_map(displacement).collect();
    println!(
        "PARITY nodes {} first {}",
        lattice.node_count(),
        bits(&nodes[..6])
    );
    println!(
        "PARITY grid origin {} axes {} cell {}",
        bits(&lattice.origin()),
        bits(&lattice.axes().concat()),
        bits(&lattice.cell())
    );
}
