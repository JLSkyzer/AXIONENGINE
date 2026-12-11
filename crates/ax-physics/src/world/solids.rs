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
}
