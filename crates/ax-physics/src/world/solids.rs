//! Les solides du monde et leurs faces enfouies (C-38, ADR-202).
//!
//! Une tuile du monde est un corps statique par section 16³, ses boîtes groupées en colliders par matériau et par
//! paquets de 64. Deux boîtes voisines — de deux tuiles, ou de deux colliders d'une même tuile — se touchent par une face
//! que le sol cache : la face commune n'est pas une surface du monde. Rapier ne le sait pas : il teste chaque collider seul,
//! et un corps qui s'enfonce d'un rien près de la jointure reçoit de la face cachée un contact de côté (normale
//! horizontale sur un sol plat). Qu'il porte une impulsion ou non dépend de l'ordre de résolution des paires, donc de
//! l'ordre de pose des colliders : le même monde donnait deux issues.
//!
//! Ce module garde, par section, les boîtes des tuiles posées, et dit d'un point de contact s'il est sur une face
//! enfouie : le crochet de contact du monde (`ContactHooks::modify_solver_contacts`) y retire les points concernés. La
//! réponse ne dépend que de la géométrie des tuiles posées, jamais de l'ordre de leur arrivée ni de leur groupement en
//! colliders. Consulté par clé, jamais itéré (R-1020) ; aucune opération fusionnée (FMA).

use std::collections::HashMap;

use ax_math::Vec3;
use rapier3d::prelude::{ColliderHandle, RigidBodyHandle};

/// Distance, en blocs, à laquelle on sonde le côté libre d'une face : bien en deçà de la plus fine boîte de Minecraft
/// (1/16 de bloc), pour ne jamais sauter une boîte voisine.
pub(crate) const PROBE: f32 = 1.0 / 64.0;
/// Tolérance, en blocs, sur la position d'un point de contact et sur l'intérieur strict d'une boîte : bien en deçà de
/// [`PROBE`], bien au-delà de l'erreur d'arrondi d'un `f32` à l'échelle d'une section.
pub(crate) const TOLERANCE: f32 = 1.0e-3;
/// Penchant au-delà duquel une normale pousse à travers une face cachée : le sinus d'environ 0,6°. En deçà, c'est la
/// face d'un corps à peine incliné posé à plat, que le sol porte.
pub(crate) const LEAN: f32 = 1.0e-2;
/// Une section fait 16 blocs de côté, et 16 × 16 colonnes.
const SECTION: f32 = 16.0;
const COLUMNS: usize = 16 * 16;

/// Les boîtes d'une section, en blocs relatifs à son origine, rangées par colonne `(x, z)` pour qu'une sonde n'en lise
/// que quelques-unes (une section découpée en porte jusqu'à 4 096).
#[derive(Debug, Clone)]
pub(crate) struct SectionSolids {
    /// Le corps de la tuile : sa position est l'origine locale de la section.
    body: RigidBodyHandle,
    /// Ses colliders, à oublier avec elle.
    colliders: Vec<ColliderHandle>,
    boxes: Vec<[f32; 6]>,
    /// Début, dans `members`, de la liste de chaque colonne ; `COLUMNS + 1` entrées.
    starts: Vec<u32>,
    /// Les rangs des boîtes de chaque colonne, à la suite.
    members: Vec<u32>,
}

impl SectionSolids {
    fn new(body: RigidBodyHandle, colliders: Vec<ColliderHandle>, boxes: Vec<[f32; 6]>) -> Self {
        let span = |min: f32, max: f32| {
            let first = (min.floor().max(0.0) as usize).min(15);
            let last = ((max.ceil() as usize).max(1) - 1).clamp(first, 15);
            first..=last
        };
        let mut lists = vec![Vec::new(); COLUMNS];
        for (rank, b) in boxes.iter().enumerate() {
            for x in span(b[0], b[3]) {
                for z in span(b[2], b[5]) {
                    lists[x * 16 + z].push(rank as u32);
                }
            }
        }
        let mut starts = Vec::with_capacity(COLUMNS + 1);
        let mut members = Vec::new();
        for list in lists {
            starts.push(members.len() as u32);
            members.extend(list);
        }
        starts.push(members.len() as u32);
        Self {
            body,
            colliders,
            boxes,
            starts,
            members,
        }
    }

    /// Les boîtes dont la colonne contient `(x, z)`, à `margin` près. Une boîte de plusieurs de ces colonnes y figure
    /// une fois par colonne : les appelants n'en tirent qu'un « l'une d'elles vérifie », que ni l'ordre ni les doublons
    /// ne changent — et le crochet de contact l'appelle à chaque point, sans rien allouer.
    fn near(&self, point: Vec3, margin: f32) -> impl Iterator<Item = &[f32; 6]> + '_ {
        let column = |v: f32| (v.floor() as i32).clamp(0, 15) as usize;
        let (x0, x1) = (column(point.x - margin), column(point.x + margin));
        let (z0, z1) = (column(point.z - margin), column(point.z + margin));
        (x0..=x1)
            .flat_map(move |x| (z0..=z1).map(move |z| x * 16 + z))
            .flat_map(move |c| {
                self.members[self.starts[c] as usize..self.starts[c + 1] as usize].iter()
            })
            .map(move |rank| &self.boxes[*rank as usize])
    }
}

/// Vrai si `point` est à l'intérieur strict de la boîte, à plus de [`TOLERANCE`] de chaque face.
fn strictly_inside(b: &[f32; 6], point: Vec3) -> bool {
    let p = point.to_array();
    (0..3).all(|k| p[k] > b[k] + TOLERANCE && p[k] < b[k + 3] - TOLERANCE)
}

/// Les solides des tuiles en boîtes d'un monde, par section.
#[derive(Debug, Default)]
pub(crate) struct WorldSolids {
    sections: HashMap<[i32; 3], SectionSolids>,
    /// La section de chaque collider de tuile.
    colliders: HashMap<ColliderHandle, [i32; 3]>,
}

impl WorldSolids {
    /// Pose les boîtes d'une section (relatives à son origine, en blocs), celles du corps `body` et de ses `colliders`.
    /// Remplace ce que la section portait.
    pub(crate) fn insert(
        &mut self,
        section: [i32; 3],
        body: RigidBodyHandle,
        colliders: &[ColliderHandle],
        boxes: Vec<[f32; 6]>,
    ) {
        self.remove_section(section);
        for collider in colliders {
            self.colliders.insert(*collider, section);
        }
        self.sections
            .insert(section, SectionSolids::new(body, colliders.to_vec(), boxes));
    }

    /// Oublie la section d'un collider retiré, et la section entière avec son corps.
    pub(crate) fn remove_collider(&mut self, collider: ColliderHandle) {
        if let Some(section) = self.colliders.remove(&collider) {
            self.remove_section(section);
        }
    }

    fn remove_section(&mut self, section: [i32; 3]) {
        if let Some(solids) = self.sections.remove(&section) {
            for collider in solids.colliders {
                self.colliders.remove(&collider);
            }
        }
    }

    /// La section d'un collider de tuile, et le corps qui en porte l'origine.
    pub(crate) fn section_of(
        &self,
        collider: ColliderHandle,
    ) -> Option<([i32; 3], RigidBodyHandle)> {
        let section = *self.colliders.get(&collider)?;
        Some((section, self.sections.get(&section)?.body))
    }

    /// Les boîtes posées d'une section, à passer à [`Self::buried_in`] : une seule lecture de la table par paire de
    /// contact, quel que soit son nombre de points.
    pub(crate) fn section(&self, section: [i32; 3]) -> Option<&SectionSolids> {
        self.sections.get(&section)
    }

    /// Vrai si `point` — relatif à l'origine de `section`, dont `home` porte les boîtes — est à l'intérieur strict d'une
    /// boîte d'une tuile posée, de cette section ou d'une voisine.
    fn solid_at(&self, section: [i32; 3], home: &SectionSolids, point: Vec3) -> bool {
        let offset = [point.x, point.y, point.z].map(|v| (v / SECTION).floor() as i32);
        // Presque toujours la section du point : sans relire la table.
        let solids = if offset == [0, 0, 0] {
            home
        } else {
            let key = [
                section[0] + offset[0],
                section[1] + offset[1],
                section[2] + offset[2],
            ];
            let Some(solids) = self.sections.get(&key) else {
                return false;
            };
            solids
        };
        let local = point
            - Vec3::new(
                offset[0] as f32 * SECTION,
                offset[1] as f32 * SECTION,
                offset[2] as f32 * SECTION,
            );
        solids.near(local, 0.0).any(|b| strictly_inside(b, local))
    }

    /// Vrai si le contact touché en `point` (relatif à l'origine de `section`, sur une boîte de cette section), de
    /// normale sortante `normal`, n'est pas un contact avec la surface du monde, mais avec une face enfouie.
    ///
    /// Chaque boîte de la section dont le bord passe par le point le juge, par les faces qui y passent (une au milieu
    /// d'une face, deux sur une arête, trois à un coin). Une face est enfouie au point si, sondée à [`PROBE`] devant
    /// elle depuis l'intérieur de la face à [`PROBE`] de ses bords, on est dans une autre boîte du monde : le bord d'une
    /// face cachée est caché, celui d'une face libre ne l'est pas. La boîte rejette le point si la normale penche vers
    /// une face cachée de plus de [`LEAN`] : un contact sur la face cachée elle-même, ou sur une arête dont une face est
    /// cachée — la surface du monde y est plate, et un contact d'arête qui pousse de côté (une bille, un coin de caisse)
    /// n'y a pas lieu d'être. Une normale qui ne penche vers aucune face cachée garde le point, même enfoui : elle pousse
    /// le corps hors du sol, comme la surface voisine. Le point est retiré dès qu'une boîte le rejette, quel que soit l'ordre des boîtes ; un point
    /// qu'aucune boîte ne porte reste : dans le doute, le contact demeure.
    #[cfg(test)]
    pub(crate) fn buried(&self, section: [i32; 3], point: Vec3, normal: Vec3) -> bool {
        self.section(section)
            .is_some_and(|solids| self.buried_in(section, solids, point, normal))
    }

    /// [`Self::buried`], les boîtes de `section` déjà lues ([`Self::section`]).
    pub(crate) fn buried_in(
        &self,
        section: [i32; 3],
        solids: &SectionSolids,
        point: Vec3,
        normal: Vec3,
    ) -> bool {
        let p = point.to_array();
        let n = normal.to_array();
        solids.near(point, TOLERANCE).any(|carrier| {
            let on_box = (0..3)
                .all(|k| p[k] >= carrier[k] - TOLERANCE && p[k] <= carrier[k + 3] + TOLERANCE);
            if !on_box {
                return false;
            }
            let mut leans = false;
            for axis in 0..3 {
                for outward in [false, true] {
                    let plane = if outward {
                        carrier[axis + 3]
                    } else {
                        carrier[axis]
                    };
                    if (p[axis] - plane).abs() > TOLERANCE {
                        continue;
                    }
                    // La sonde, la plus chère, seulement pour une normale qui penche vers la face.
                    let along = if outward { n[axis] } else { -n[axis] };
                    if along > LEAN && self.face_hidden(section, solids, carrier, p, axis, outward)
                    {
                        leans = true;
                    }
                }
            }
            leans
        })
    }

    /// Vrai si la face de `carrier` d'axe `axis` et de ce sens est cachée près de `p` : sondée à [`PROBE`] devant
    /// elle, depuis le point ramené à [`PROBE`] des bords de la face, on est dans une boîte du monde.
    fn face_hidden(
        &self,
        section: [i32; 3],
        home: &SectionSolids,
        carrier: &[f32; 6],
        p: [f32; 3],
        axis: usize,
        outward: bool,
    ) -> bool {
        let mut probe = p;
        for k in (0..3).filter(|&k| k != axis) {
            let (low, high) = (carrier[k] + PROBE, carrier[k + 3] - PROBE);
            probe[k] = if low <= high {
                p[k].clamp(low, high)
            } else {
                (carrier[k] + carrier[k + 3]) * 0.5
            };
        }
        probe[axis] = if outward {
            carrier[axis + 3] + PROBE
        } else {
            carrier[axis] - PROBE
        };
        self.solid_at(section, home, Vec3::from(probe))
    }
}

/// Un impact du balayage continu avec une boîte d'une tuile, en blocs relatifs à l'origine de sa section. Les emprises
/// s'écrivent comme les boîtes : `[x0, y0, z0, x1, y1, z1]`.
#[derive(Debug, Clone, Copy)]
pub(crate) struct SweepImpact {
    /// La boîte touchée.
    pub(crate) carrier: [f32; 6],
    /// Son point le plus proche du corps, à l'impact.
    pub(crate) point: Vec3,
    /// La direction unitaire de la boîte vers le corps, à l'impact.
    pub(crate) normal: Vec3,
    /// L'emprise du corps au début du pas.
    pub(crate) start: [f32; 6],
    /// Son emprise de l'impact à la fin du pas.
    pub(crate) ahead: [f32; 6],
    /// La distance à une surface en deçà de laquelle le balayage tient un corps pour déjà posé sur elle.
    pub(crate) reach: f32,
}

/// Une face d'une boîte : son axe, et si elle est du côté des coordonnées croissantes.
type Face = (usize, bool);

/// La coordonnée du plan d'une face, et celle de la sonde à [`PROBE`] devant elle.
fn plane_and_probe(carrier: &[f32; 6], (axis, outward): Face) -> (f32, f32) {
    if outward {
        (carrier[axis + 3], carrier[axis + 3] + PROBE)
    } else {
        (carrier[axis], carrier[axis] - PROBE)
    }
}

impl WorldSolids {
    /// Vrai si l'impact est avec une face enfouie, pas avec la surface du monde : la boîte n'arrête pas le corps.
    ///
    /// Le balayage teste chaque boîte seule et n'a qu'un point par impact, là où une variété de contact en a plusieurs :
    /// [`Self::buried_in`] ne suffit donc pas. Un impact n'est écarté que si le point est sur une face cachée et que, pour
    /// **chaque** face cachée qui y passe :
    ///
    /// 1. toute la part de cette face que le corps peut atteindre d'ici la fin du pas est cachée. Le mur dont le bas est
    ///    enfoui par le sol arrête le corps par le haut de la même face ;
    /// 2. la surface libre se prolonge à plat au-delà d'elle : si la boîte voisine dépasse, l'arête est un creux, et la face
    ///    libre au pied d'un mur porte le corps ;
    ///
    /// et que le corps n'arrive pas par une face libre (la boîte voisine rend alors l'impact) : la normale penche vers une
    /// face cachée, de plus de [`LEAN`], ou le corps était déjà posé, au début du pas, sur chaque face libre vers laquelle
    /// elle penche — la même surface, que le balayage laisse au solveur de contacts quand elle est d'un seul tenant.
    ///
    /// La voisine qui cache la face contient le point elle aussi : elle est à la même distance du corps, et son propre
    /// balayage l'arrête, ou le tient pour déjà en contact. Deux boîtes ne se renvoient jamais l'impact : la normale ne
    /// penche pas vers les deux à la fois.
    pub(crate) fn sweep_buried(&self, section: [i32; 3], impact: &SweepImpact) -> bool {
        let Some(home) = self.section(section) else {
            return false;
        };
        let (mut p, n) = (impact.point.to_array(), impact.normal.to_array());
        let carrier = &impact.carrier;
        // Le point d'une boîte le plus proche d'un corps est sur chaque face vers laquelle penche la direction de ce corps :
        // l'y ramener corrige l'à-peu-près du balayage des cylindres et des cônes, et ne change rien à un point exact.
        for k in 0..3 {
            if n[k].abs() > LEAN {
                p[k] = if n[k] > 0.0 {
                    carrier[k + 3]
                } else {
                    carrier[k]
                };
            }
        }
        let lean = |(axis, outward): Face| if outward { n[axis] } else { -n[axis] };
        let faces = (0..3)
            .flat_map(|axis| [(axis, false), (axis, true)])
            .filter(|&face| (p[face.0] - plane_and_probe(carrier, face).0).abs() <= TOLERANCE);
        let mut hidden = [None; 6];
        let mut free = [None; 6];
        for (rank, face) in faces.enumerate() {
            if self.face_hidden(section, home, carrier, p, face.0, face.1) {
                hidden[rank] = Some(face);
            } else {
                free[rank] = Some(face);
            }
        }
        let hidden = || hidden.iter().flatten().copied();
        let free = || free.iter().flatten().copied();
        if hidden().next().is_none() {
            return false;
        }
        let through = hidden().any(|face| lean(face) > LEAN);
        let already_on = || {
            let mut facing = free().filter(|&face| lean(face) > -LEAN).peekable();
            facing.peek().is_some()
                && facing.all(|face| {
                    let plane = plane_and_probe(carrier, face).0;
                    if face.1 {
                        impact.start[face.0] <= plane + impact.reach
                    } else {
                        impact.start[face.0 + 3] >= plane - impact.reach
                    }
                })
        };
        (through || already_on())
            && !self.sinks(section, home, impact, p)
            && hidden().all(|face| {
                free().all(|side| !self.hollow(section, home, carrier, p, face, side))
                    && self.covered(section, carrier, face, &impact.ahead)
            })
    }

    /// Vrai si le corps s'enfonce de plus de [`PROBE`] d'ici la fin du pas, dans une face libre proche du point : il ne
    /// glisse pas, il tombe.
    fn sinks(
        &self,
        section: [i32; 3],
        home: &SectionSolids,
        impact: &SweepImpact,
        p: [f32; 3],
    ) -> bool {
        let carrier = &impact.carrier;
        (0..3)
            .flat_map(|axis| [(axis, false), (axis, true)])
            .any(|face| {
                let (axis, outward) = face;
                let plane = plane_and_probe(carrier, face).0;
                // Le point peut être sur la face cachée un peu sous le bord : à la profondeur du corps, pas au plan.
                if (p[axis] - plane).abs() > PROBE {
                    return false;
                }
                let depth = |b: &[f32; 6]| {
                    if outward {
                        plane - b[axis]
                    } else {
                        b[axis + 3] - plane
                    }
                };
                depth(&impact.ahead) > depth(&impact.start).max(0.0) + PROBE
                    && !self.face_hidden(section, home, carrier, p, axis, outward)
            })
    }

    /// Vrai si, au-delà de la face cachée `face` et devant la face libre `side`, le monde est plein : la voisine dépasse.
    fn hollow(
        &self,
        section: [i32; 3],
        home: &SectionSolids,
        carrier: &[f32; 6],
        p: [f32; 3],
        face: Face,
        side: Face,
    ) -> bool {
        let mut probe = p;
        for k in 0..3 {
            let (low, high) = (carrier[k] + PROBE, carrier[k + 3] - PROBE);
            probe[k] = if low <= high {
                p[k].clamp(low, high)
            } else {
                (carrier[k] + carrier[k + 3]) * 0.5
            };
        }
        probe[face.0] = plane_and_probe(carrier, face).1;
        probe[side.0] = plane_and_probe(carrier, side).1;
        self.solid_at(section, home, Vec3::from(probe))
    }

    /// Vrai si toute la part de la face que couvre l'emprise `within` est cachée par des boîtes du monde. Une emprise qui
    /// ne fait que frôler la face se ramène à son bord.
    fn covered(
        &self,
        section: [i32; 3],
        carrier: &[f32; 6],
        face: Face,
        within: &[f32; 6],
    ) -> bool {
        let axis = face.0;
        let (u, v) = ((axis + 1) % 3, (axis + 2) % 3);
        let clip = |k: usize| {
            [
                within[k].clamp(carrier[k], carrier[k + 3]),
                within[k + 3].clamp(carrier[k], carrier[k + 3]),
            ]
        };
        let depth = plane_and_probe(carrier, face).1;
        let mut left = vec![[clip(u), clip(v)]];
        let cell = |c: f32| (c / SECTION).floor() as i32;
        // Les sections que la part touche, bords compris.
        let span = |k: usize| {
            let [low, high] = clip(k);
            cell(low - TOLERANCE)..=cell(high + TOLERANCE)
        };
        for su in span(u) {
            for sv in span(v) {
                let mut offset = [0; 3];
                (offset[axis], offset[u], offset[v]) = (cell(depth), su, sv);
                let key = [0, 1, 2].map(|k| section[k] + offset[k]);
                let Some(solids) = self.sections.get(&key) else {
                    continue;
                };
                for b in &solids.boxes {
                    let at = |k: usize| {
                        let shift = offset[k % 3] as f32 * SECTION;
                        b[k] + shift
                    };
                    if depth <= at(axis) + TOLERANCE || depth >= at(axis + 3) - TOLERANCE {
                        continue;
                    }
                    let cover = [
                        [at(u) - TOLERANCE, at(u + 3) + TOLERANCE],
                        [at(v) - TOLERANCE, at(v + 3) + TOLERANCE],
                    ];
                    left = left.iter().flat_map(|r| subtract(*r, cover)).collect();
                    if left.is_empty() {
                        return true;
                    }
                }
            }
        }
        false
    }
}

/// Un rectangle sur une face : son étendue sur chacun de ses deux axes, bords compris.
type Rect = [[f32; 2]; 2];

/// Ce qui reste d'un rectangle dont `cover` est retiré : quatre au plus.
fn subtract(rect: Rect, cover: Rect) -> impl Iterator<Item = Rect> {
    let [[u0, u1], [v0, v1]] = rect;
    let [[cu0, cu1], [cv0, cv1]] = cover;
    let apart = cu1 < u0 || cu0 > u1 || cv1 < v0 || cv0 > v1;
    let (mid0, mid1) = (u0.max(cu0), u1.min(cu1));
    [
        (apart, rect),
        (!apart && u0 < cu0, [[u0, cu0], [v0, v1]]),
        (!apart && u1 > cu1, [[cu1, u1], [v0, v1]]),
        (!apart && v0 < cv0, [[mid0, mid1], [v0, cv0]]),
        (!apart && v1 > cv1, [[mid0, mid1], [cv1, v1]]),
    ]
    .into_iter()
    .filter_map(|(kept, piece)| kept.then_some(piece))
}

#[cfg(test)]
mod tests {
    use super::*;
    use rapier3d::prelude::{ColliderSet, RigidBodySet};

    fn handles() -> (RigidBodyHandle, ColliderHandle) {
        // Des handles quelconques : le module ne fait que les garder.
        let mut bodies = RigidBodySet::new();
        let body = bodies.insert(rapier3d::prelude::RigidBodyBuilder::fixed());
        let mut colliders = ColliderSet::new();
        let collider = colliders.insert(rapier3d::prelude::ColliderBuilder::ball(1.0));
        (body, collider)
    }

    fn sol() -> Vec<[f32; 6]> {
        vec![[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]]
    }

    #[test]
    fn la_face_commune_de_deux_tuiles_est_enfouie_des_deux_cotes() {
        let (body, collider) = handles();
        let mut solids = WorldSolids::default();
        solids.insert([0, 0, 0], body, &[collider], sol());
        solids.insert([1, 0, 0], body, &[], sol());
        // Face x = 16 de la tuile de gauche, au milieu et au bord haut.
        assert!(solids.buried([0, 0, 0], Vec3::new(16.0, 0.5, 8.0), Vec3::X));
        assert!(solids.buried([0, 0, 0], Vec3::new(16.0, 1.0, 8.0), Vec3::X));
        // Face x = 0 de la tuile de droite.
        assert!(solids.buried([1, 0, 0], Vec3::new(0.0, 0.9975, 8.5), Vec3::NEG_X));
        // Le dessus, partout, y compris sur la jointure.
        assert!(!solids.buried([0, 0, 0], Vec3::new(16.0, 1.0, 8.0), Vec3::Y));
        assert!(!solids.buried([1, 0, 0], Vec3::new(0.0, 1.0, 8.0), Vec3::Y));
        // La face d'en face, libre.
        assert!(!solids.buried([0, 0, 0], Vec3::new(0.0, 0.5, 8.0), Vec3::NEG_X));
    }

    #[test]
    fn le_bord_d_une_face_libre_au_dessus_d_un_sol_reste_libre() {
        let (body, collider) = handles();
        let mut solids = WorldSolids::default();
        // Un sol à gauche ; à droite, un mur de deux blocs de haut, d'une seule boîte.
        solids.insert([0, 0, 0], body, &[collider], sol());
        solids.insert([1, 0, 0], body, &[], vec![[0.0, 0.0, 0.0, 1.0, 2.0, 16.0]]);
        // Sa face x = 0 : enfouie sous le dessus du sol, libre au-dessus, y compris à hauteur du sol.
        assert!(solids.buried([1, 0, 0], Vec3::new(0.0, 0.5, 8.0), Vec3::NEG_X));
        assert!(!solids.buried([1, 0, 0], Vec3::new(0.0, 1.0, 8.0), Vec3::NEG_X));
        assert!(!solids.buried([1, 0, 0], Vec3::new(0.0, 1.5, 8.0), Vec3::NEG_X));
    }

    #[test]
    fn une_section_sans_tuile_ou_un_point_sans_boite_ne_cachent_rien() {
        let (body, collider) = handles();
        let mut solids = WorldSolids::default();
        solids.insert([0, 0, 0], body, &[collider], sol());
        assert!(!solids.buried([0, 0, 0], Vec3::new(16.0, 0.5, 8.0), Vec3::X));
        assert!(!solids.buried([0, 0, 0], Vec3::new(8.0, 5.0, 8.0), Vec3::Y));
        assert!(!solids.buried([3, 0, 0], Vec3::new(16.0, 0.5, 8.0), Vec3::X));
        solids.remove_collider(collider);
        assert!(solids.section_of(collider).is_none());
    }

    #[test]
    fn une_tuile_retiree_ne_cache_plus_rien_et_une_tuile_remplacee_cache_selon_ses_nouvelles_boites(
    ) {
        let mut bodies = RigidBodySet::new();
        let mut colliders = ColliderSet::new();
        let body = bodies.insert(rapier3d::prelude::RigidBodyBuilder::fixed());
        let gauche = colliders.insert(rapier3d::prelude::ColliderBuilder::ball(1.0));
        let droite = colliders.insert(rapier3d::prelude::ColliderBuilder::ball(1.0));
        let mut solids = WorldSolids::default();
        solids.insert([0, 0, 0], body, &[gauche], sol());
        solids.insert([1, 0, 0], body, &[droite], sol());
        assert!(solids.buried([0, 0, 0], Vec3::new(16.0, 0.5, 8.0), Vec3::X));
        solids.remove_collider(droite);
        assert!(!solids.buried([0, 0, 0], Vec3::new(16.0, 0.5, 8.0), Vec3::X));
        assert!(solids.section_of(droite).is_none());
        assert!(solids.section_of(gauche).is_some());
        // Remplacée par une dalle plus mince, la voisine ne cache plus que le bas de la face.
        solids.insert(
            [1, 0, 0],
            body,
            &[droite],
            vec![[0.0, 0.0, 0.0, 16.0, 0.5, 16.0]],
        );
        assert!(solids.buried([0, 0, 0], Vec3::new(16.0, 0.25, 8.0), Vec3::X));
        assert!(!solids.buried([0, 0, 0], Vec3::new(16.0, 0.75, 8.0), Vec3::X));
    }

    #[test]
    fn une_boite_dont_un_plan_passe_par_le_point_sans_le_porter_ne_le_juge_pas() {
        let (body, collider) = handles();
        let mut solids = WorldSolids::default();
        // Un sol, et au-dessus deux barres jointives : la face x = 4 de la seconde est cachée par la première, et son
        // plan passe par un point du sol qu'elle ne porte pas.
        solids.insert(
            [0, 0, 0],
            body,
            &[collider],
            vec![
                [0.0, 0.0, 0.0, 16.0, 1.0, 16.0],
                [3.0, 2.0, 0.0, 4.0, 3.0, 16.0],
                [4.0, 2.0, 0.0, 5.0, 3.0, 16.0],
            ],
        );
        // Une caisse inclinée posée au milieu du sol : sa face donne la normale, qui penche vers −x.
        let inclinee = Vec3::new(-0.3, 1.0, 0.0).normalize();
        assert!(!solids.buried([0, 0, 0], Vec3::new(4.0, 1.0, 4.0), inclinee));
    }

    #[test]
    fn les_boites_d_une_meme_tuile_se_cachent_entre_elles() {
        let (body, collider) = handles();
        let mut solids = WorldSolids::default();
        solids.insert(
            [0, 0, 0],
            body,
            &[collider],
            vec![
                [0.0, 0.0, 0.0, 8.0, 1.0, 16.0],
                [8.0, 0.0, 0.0, 16.0, 1.0, 16.0],
            ],
        );
        assert!(solids.buried([0, 0, 0], Vec3::new(8.0, 0.9, 4.0), Vec3::X));
        assert!(solids.buried([0, 0, 0], Vec3::new(8.0, 0.9, 4.0), Vec3::NEG_X));
        assert!(!solids.buried([0, 0, 0], Vec3::new(8.0, 1.0, 4.0), Vec3::Y));
    }

    #[test]
    fn une_normale_d_arete_qui_penche_vers_une_face_cachee_est_rejetee() {
        let (body, collider) = handles();
        let mut solids = WorldSolids::default();
        solids.insert([0, 0, 0], body, &[collider], sol());
        let penche = |x: f32| Vec3::new(x, 1.0, 0.0).normalize();
        // Seule, l'arête haute de la dalle est vraie : une bille y roule, la normale penchée vers le dehors.
        assert!(!solids.buried([0, 0, 0], Vec3::new(16.0, 1.0, 8.0), penche(0.25)));
        solids.insert([1, 0, 0], body, &[], sol());
        // Avec sa voisine, l'arête est sur un sol plat : penchée vers la face cachée, rejetée ; à peine, ou vers
        // l'intérieur, gardée.
        assert!(solids.buried([0, 0, 0], Vec3::new(16.0, 1.0, 8.0), penche(0.25)));
        assert!(solids.buried([1, 0, 0], Vec3::new(0.0, 1.0, 8.0), penche(-0.25)));
        assert!(!solids.buried([0, 0, 0], Vec3::new(16.0, 1.0, 8.0), penche(-0.25)));
        assert!(!solids.buried([0, 0, 0], Vec3::new(16.0, 1.0, 8.0), penche(0.005)));
        // Le coin de quatre tuiles : une normale en diagonale vers les deux faces cachées.
        solids.insert([0, 0, 1], body, &[], sol());
        solids.insert([1, 0, 1], body, &[], sol());
        let diagonale = Vec3::new(-1.0, 0.0, -1.0).normalize();
        assert!(solids.buried([1, 0, 1], Vec3::new(0.0, 1.0, 0.0), diagonale));
        assert!(solids.buried([1, 0, 1], Vec3::new(0.0, 0.5, 0.0), diagonale));
    }

    /// Un impact avec la dalle de la section, à `x`, d'une caisse d'un bloc qui file vers +x, `bas` au-dessus du sol au début
    /// du pas et `fin` à la fin.
    fn impact(carrier: [f32; 6], point: Vec3, normal: Vec3, bas: f32, fin: f32) -> SweepImpact {
        SweepImpact {
            carrier,
            point,
            normal,
            start: [-2.0, 1.0 + bas, 7.5, -1.0, 2.0 + bas, 8.5],
            ahead: [-1.005, 1.0 + fin, 7.5, 1.0, 2.0 + fin, 8.5],
            reach: 0.00625,
        }
    }

    /// Les dalles des sections `sections`, chacune de ses boîtes.
    fn poses(sections: &[([i32; 3], Vec<[f32; 6]>)]) -> WorldSolids {
        let (body, _) = handles();
        let mut solids = WorldSolids::default();
        for (section, boxes) in sections {
            solids.insert(*section, body, &[], boxes.clone());
        }
        solids
    }

    const DALLE: [f32; 6] = [0.0, 0.0, 0.0, 16.0, 1.0, 16.0];
    const ARETE: Vec3 = Vec3::new(0.0, 1.0, 8.0);

    #[test]
    fn un_impact_sur_le_bout_enfoui_de_la_dalle_suivante_est_ecarte() {
        let plat = poses(&[([0, 0, 0], sol()), ([1, 0, 0], sol())]);
        // De face, un rien enfoncé ; par l'arête, un rien au-dessus ; presque à la verticale, déjà posé.
        for (point, normal, bas) in [
            (Vec3::new(0.0, 0.9999, 8.0), Vec3::NEG_X, -1.0e-4),
            (ARETE, Vec3::new(-0.8, 0.6, 0.0), 2.0e-3),
            (ARETE, Vec3::new(-0.003, 1.0, 0.0).normalize(), 0.0),
            (ARETE, Vec3::new(0.003, 1.0, 0.0).normalize(), 0.0),
        ] {
            let i = impact(DALLE, point, normal, bas, bas);
            assert!(plat.sweep_buried([1, 0, 0], &i), "{i:?}");
        }
        // Sans voisine, le même bout est le flanc d'une marche.
        let seule = poses(&[([1, 0, 0], sol())]);
        let i = impact(
            DALLE,
            Vec3::new(0.0, 0.9999, 8.0),
            Vec3::NEG_X,
            -1.0e-4,
            -1.0e-4,
        );
        assert!(!seule.sweep_buried([1, 0, 0], &i));
    }

    #[test]
    fn un_corps_qui_arrive_sur_la_jointure_par_le_dessus_y_est_arrete() {
        let plat = poses(&[([0, 0, 0], sol()), ([1, 0, 0], sol())]);
        // Il part de plus haut que la portée du balayage : aucune des deux dalles ne renvoie l'impact.
        let droit = Vec3::new(-0.003, 1.0, 0.0).normalize();
        assert!(!plat.sweep_buried([1, 0, 0], &impact(DALLE, ARETE, droit, 0.5, 0.0)));
        let bout = Vec3::new(16.0, 1.0, 8.0);
        assert!(!plat.sweep_buried([0, 0, 0], &impact(DALLE, bout, droit, 0.5, 0.0)));
        // Penchée, une seule des deux l'écarte.
        let penche = Vec3::new(-0.6, 0.8, 0.0);
        assert!(plat.sweep_buried([1, 0, 0], &impact(DALLE, ARETE, penche, 0.5, 0.0)));
        assert!(!plat.sweep_buried([0, 0, 0], &impact(DALLE, bout, penche, 0.5, 0.0)));
        // Il s'enfonce dans le sol d'ici la fin du pas.
        assert!(!plat.sweep_buried([1, 0, 0], &impact(DALLE, ARETE, penche, 0.0, -0.1)));
        assert!(!plat.sweep_buried([1, 0, 0], &impact(DALLE, ARETE, Vec3::NEG_X, -0.05, -0.1)));
    }

    #[test]
    fn un_mur_dont_le_sol_enfouit_le_bas_arrete_le_corps() {
        let mur = [0.0, 0.0, 0.0, 1.0, 3.0, 16.0];
        let solids = poses(&[([0, 0, 0], sol()), ([1, 0, 0], vec![mur])]);
        // Le point rendu est sur la part enfouie de la face ; le corps en atteint la part libre.
        let i = impact(mur, Vec3::new(0.0, 0.9, 8.0), Vec3::NEG_X, -1.0e-4, -1.0e-4);
        assert!(!solids.sweep_buried([1, 0, 0], &i));
        // Un sol aussi haut que le corps enfouit tout ce qu'il peut atteindre, en une boîte ou en plusieurs.
        for haut in [
            vec![[0.0, 0.0, 0.0, 16.0, 3.0, 16.0]],
            vec![
                DALLE,
                [0.0, 1.0, 0.0, 16.0, 3.0, 8.0],
                [0.0, 1.0, 8.0, 16.0, 3.0, 16.0],
            ],
        ] {
            let solids = poses(&[([0, 0, 0], haut), ([1, 0, 0], vec![mur])]);
            assert!(solids.sweep_buried([1, 0, 0], &i));
        }
        // Une fente au milieu, et la face se voit par elle.
        let fendu = vec![
            DALLE,
            [0.0, 1.0, 0.0, 16.0, 3.0, 7.9],
            [0.0, 1.0, 8.1, 16.0, 3.0, 16.0],
        ];
        let solids = poses(&[([0, 0, 0], fendu), ([1, 0, 0], vec![mur])]);
        assert!(!solids.sweep_buried([1, 0, 0], &i));
    }

    #[test]
    fn le_pied_d_un_mur_porte_un_corps_qui_y_glisse() {
        // Le mur de gauche enfouit le bout de la dalle de droite, et la dépasse : l'arête est un creux.
        let mur = vec![[0.0, 0.0, 0.0, 16.0, 16.0, 16.0]];
        let solids = poses(&[([0, 0, 0], mur), ([1, 0, 0], sol())]);
        let penche = Vec3::new(-0.05, 1.0, 0.0).normalize();
        assert!(!solids.sweep_buried([1, 0, 0], &impact(DALLE, ARETE, penche, 0.0, 0.0)));
    }
}
