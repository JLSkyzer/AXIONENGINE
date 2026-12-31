//! Les couches d'un champ dans les pages de 1 Kio de l'arène `DEFORM` (R-481).
//!
//! Une page n'existe que si un de ses nœuds a bougé : un choc sur une aile ne paie pas la région entière, et c'est
//! exact. Une page plastique est déjà celle que le GPU lit.

use ax_det::Step3;
use ax_mem::{MemoryError, PageArena, PageId, DEFORM_PAGE_BYTES};
use ax_model::dm::deform::ResidualEntry;

/// Nœuds d'une page plastique : quatre octets chacun.
pub const PLASTIC_PER_PAGE: usize = DEFORM_PAGE_BYTES / 4;

/// Éléments d'une page d'une couche à huit octets : élastique, vitesse, résidu.
pub const WIDE_PER_PAGE: usize = DEFORM_PAGE_BYTES / 8;

/// Une couche : des pages, ou leur absence.
#[derive(Debug, Clone)]
pub struct Layer<const N: usize>([Option<PageId>; N]);

impl<const N: usize> Default for Layer<N> {
    fn default() -> Self {
        Self([None; N])
    }
}

impl<const N: usize> Layer<N> {
    /// Pages tenues.
    pub fn held(&self) -> usize {
        self.0.iter().flatten().count()
    }

    /// Rend toutes les pages.
    pub fn release(&mut self, arena: &mut PageArena) {
        for slot in &mut self.0 {
            if let Some(id) = slot.take() {
                arena.release(id).expect("page tenue par ce champ");
            }
        }
    }

    /// Lit la couche dans `out` : `WIDTH` octets par élément, zéro là où la page manque.
    fn load<T: Copy, const WIDTH: usize>(
        &self,
        arena: &PageArena,
        zero: T,
        out: &mut [T],
        read: impl Fn([u8; WIDTH]) -> T,
    ) {
        for (chunk, slot) in out.chunks_mut(DEFORM_PAGE_BYTES / WIDTH).zip(&self.0) {
            match slot {
                None => chunk.fill(zero),
                Some(id) => {
                    let bytes = arena.page(*id).expect("page tenue par ce champ");
                    for (value, raw) in chunk.iter_mut().zip(bytes.chunks_exact(WIDTH)) {
                        *value = read(raw.try_into().expect("largeur"));
                    }
                }
            }
        }
    }

    /// Écrit la couche : une page toute à zéro se rend, une page qui manque se prend.
    fn store<T: Copy, const WIDTH: usize>(
        &mut self,
        arena: &mut PageArena,
        values: &[T],
        write: impl Fn(T) -> [u8; WIDTH],
    ) -> Result<(), MemoryError> {
        let mut chunks = values.chunks(DEFORM_PAGE_BYTES / WIDTH);
        for slot in &mut self.0 {
            let chunk = chunks.next().unwrap_or(&[]);
            if chunk.iter().all(|v| write(*v) == [0; WIDTH]) {
                if let Some(id) = slot.take() {
                    arena.release(id)?;
                }
                continue;
            }
            let id = match *slot {
                Some(id) => id,
                None => *slot.insert(arena.allocate()?),
            };
            let page = arena.page_mut(id)?;
            for (raw, value) in page.chunks_exact_mut(WIDTH).zip(chunk) {
                raw.copy_from_slice(&write(*value));
            }
        }
        Ok(())
    }
}

/// Le champ plastique : 16 pages au plus.
pub type PlasticLayer = Layer<16>;

/// Les cellules déchirées d'une région, un bit chacune : une page, qui tient les 3 375 cellules de la plus grande grille.
pub type TornLayer = Layer<1>;

/// Une couche à huit octets par élément : 32 pages au plus.
pub type WideLayer = Layer<32>;

impl PlasticLayer {
    /// Lit les nœuds.
    pub fn load_steps(&self, arena: &PageArena, out: &mut [Step3]) {
        self.load(arena, [0; 3], out, |b: [u8; 4]| {
            [b[0] as i8, b[1] as i8, b[2] as i8]
        });
    }

    /// Lit un seul nœud.
    pub fn step_at(&self, arena: &PageArena, node: usize) -> Step3 {
        self.0[node / PLASTIC_PER_PAGE].map_or([0; 3], |id| {
            let page = arena.page(id).expect("page tenue par ce champ");
            let raw = &page[node % PLASTIC_PER_PAGE * 4..];
            [raw[0] as i8, raw[1] as i8, raw[2] as i8]
        })
    }

    /// Écrit les nœuds.
    pub fn store_steps(
        &mut self,
        arena: &mut PageArena,
        nodes: &[Step3],
    ) -> Result<(), MemoryError> {
        self.store(arena, nodes, |q| [q[0] as u8, q[1] as u8, q[2] as u8, 0])
    }
}

impl TornLayer {
    /// Lit le masque.
    pub fn load_mask(&self, arena: &PageArena, out: &mut [u8]) {
        self.load(arena, 0, out, |[b]: [u8; 1]| b);
    }

    /// Écrit le masque.
    pub fn store_mask(&mut self, arena: &mut PageArena, mask: &[u8]) -> Result<(), MemoryError> {
        self.store(arena, mask, |b| [b])
    }
}

impl WideLayer {
    /// Lit des vecteurs en demi-précision.
    pub fn load_vectors(&self, arena: &PageArena, out: &mut [[f32; 3]]) {
        self.load(arena, [0.0; 3], out, |b: [u8; 8]| {
            core::array::from_fn(|c| half_to_f32(u16::from_le_bytes([b[2 * c], b[2 * c + 1]])))
        });
    }

    /// Écrit des vecteurs en demi-précision.
    pub fn store_vectors(
        &mut self,
        arena: &mut PageArena,
        values: &[[f32; 3]],
    ) -> Result<(), MemoryError> {
        self.store(arena, values, vector_bytes)
    }

    /// Lit `count` résidus.
    pub fn load_residuals(&self, arena: &PageArena, count: usize, out: &mut Vec<ResidualEntry>) {
        let zero = ResidualEntry {
            vertex_index: 0,
            disp: [0; 3],
            flags: 0,
        };
        out.clear();
        out.resize(count, zero);
        self.load(arena, zero, out, |b: [u8; 8]| ResidualEntry {
            vertex_index: u32::from_le_bytes([b[0], b[1], b[2], b[3]]),
            disp: [b[4] as i8, b[5] as i8, b[6] as i8],
            flags: b[7],
        });
    }

    /// Écrit des résidus, aucun nul.
    pub fn store_residuals(
        &mut self,
        arena: &mut PageArena,
        entries: &[ResidualEntry],
    ) -> Result<(), MemoryError> {
        self.store(arena, entries, residual_bytes)
    }
}

/// Un vecteur en `RGBA16F`, le quatrième demi-flottant nul.
pub fn vector_bytes(v: [f32; 3]) -> [u8; 8] {
    let mut raw = [0; 8];
    for (c, value) in v.into_iter().enumerate() {
        raw[2 * c..2 * c + 2].copy_from_slice(&f32_to_half(value).to_le_bytes());
    }
    raw
}

/// Un résidu, tel que le GPU le lit : le rang du sommet, le déplacement, puis les drapeaux (schéma 2 de `DEFORM_OUT`).
pub fn residual_bytes(entry: ResidualEntry) -> [u8; 8] {
    let v = entry.vertex_index.to_le_bytes();
    let d = entry.disp;
    [
        v[0],
        v[1],
        v[2],
        v[3],
        d[0] as u8,
        d[1] as u8,
        d[2] as u8,
        entry.flags,
    ]
}

/// Un `f32` en demi-précision, au plus proche. Sous le plus petit normal (6 × 10⁻⁵, un vingtième de millimètre ici) :
/// zéro ; au-delà du plus grand, le plus grand.
#[must_use]
pub fn f32_to_half(value: f32) -> u16 {
    let bits = value.to_bits();
    let sign = (bits >> 16 & 0x8000) as u16;
    let magnitude = bits & 0x7FFF_FFFF;
    if magnitude < 0x3880_0000 {
        return sign & if magnitude == 0 { 0x8000 } else { 0 };
    }
    // Exposant recentré, 13 bits de mantisse arrondis d'un coup : la retenue monte seule dans l'exposant.
    let half = (magnitude - 0x3800_0000 + 0x1000) >> 13;
    sign | half.min(0x7BFF) as u16
}

/// Un demi-flottant normal ou nul, relu exactement.
#[must_use]
pub fn half_to_f32(half: u16) -> f32 {
    let sign = u32::from(half & 0x8000) << 16;
    let magnitude = u32::from(half & 0x7FFF);
    if magnitude < 0x400 {
        return f32::from_bits(sign);
    }
    f32::from_bits(sign | ((magnitude << 13) + 0x3800_0000))
}

#[cfg(test)]
mod tests {
    use super::*;
    use ax_mem::ArenaClass;

    #[test]
    fn t1398_un_demi_flottant_se_relit_a_un_deux_millieme_pres() {
        for v in [0.0f32, 1.0, -1.0, 0.5, 0.1, -0.033, 7.0e-5, 1000.0] {
            let back = half_to_f32(f32_to_half(v));
            assert!((back - v).abs() <= v.abs() / 2048.0, "{v} -> {back}");
        }
        assert_eq!(f32_to_half(1.0), 0x3C00);
        assert_eq!(f32_to_half(-2.0), 0xC000);
        assert_eq!(f32_to_half(1.0e-6), 0);
        assert_eq!(half_to_f32(f32_to_half(1.0e9)), 65_504.0);
        for half in (0x400..0x7C00u16).chain(0x8400..0xFC00) {
            assert_eq!(f32_to_half(half_to_f32(half)), half);
        }
    }

    #[test]
    fn t1388_une_page_sans_mouvement_ne_se_prend_pas_et_se_rend() {
        let mut arena = PageArena::new(ArenaClass::Deform, DEFORM_PAGE_BYTES, 1 << 20);
        let mut layer = PlasticLayer::default();
        let mut nodes = vec![[0i8; 3]; 700];
        nodes[300] = [1, -2, 3];
        layer.store_steps(&mut arena, &nodes).expect("place");
        assert_eq!((layer.held(), arena.live_pages()), (1, 1));
        let mut back = vec![[9i8; 3]; 700];
        layer.load_steps(&arena, &mut back);
        assert_eq!(back, nodes);
        nodes[300] = [0; 3];
        nodes[699] = [0, 0, -127];
        layer.store_steps(&mut arena, &nodes).expect("place");
        layer.load_steps(&arena, &mut back);
        assert_eq!(back, nodes);
        assert_eq!((layer.held(), arena.live_pages()), (1, 1));
        layer.release(&mut arena);
        assert_eq!(arena.live_pages(), 0);
    }

    #[test]
    fn t1550_le_drapeau_d_un_residu_se_relit_comme_il_s_ecrit() {
        let mut arena = PageArena::new(ArenaClass::Deform, DEFORM_PAGE_BYTES, 1 << 20);
        let mut layer = WideLayer::default();
        let entries = [
            ResidualEntry {
                vertex_index: 3,
                disp: [1, 0, 0],
                flags: 0,
            },
            ResidualEntry {
                vertex_index: 9,
                disp: [0, 0, 0],
                flags: ax_model::dm::deform::residual_flags::TORN,
            },
            ResidualEntry {
                vertex_index: 12,
                disp: [-4, 2, 7],
                flags: ax_model::dm::deform::residual_flags::TORN,
            },
        ];
        layer.store_residuals(&mut arena, &entries).expect("place");
        let mut back = Vec::new();
        layer.load_residuals(&arena, entries.len(), &mut back);
        assert_eq!(back, entries);
        // Au GPU, l'octet 7 de l'entrée est le drapeau : bit 24 du second mot.
        assert_eq!(residual_bytes(entries[1])[7], 1);
        assert_eq!(residual_bytes(entries[0])[7], 0);
        layer.release(&mut arena);
    }
}
