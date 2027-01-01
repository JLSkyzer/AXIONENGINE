//! L'étalement d'un choc fort sur ce que l'autre corps rencontre (R-2296, ADR-253 D5).
//!
//! ```text
//! solveur : deux points         relevé : ce que le mur touche à mesure que la tôle s'enfonce
//!     .       .                 écart g(x, y) entre les deux corps, le long de la normale
//!     |_______|          ->     V = somme(max(0, d - g)) · maille   donne d, et le poids de chaque maille
//! ```
//!
//! Le solveur ne rend d'un contact que ses points porteurs : d'une face contre un mur, une arête ou un coin, qui change d'un tick à
//! l'autre. Y mettre tout le choc plie un pare-chocs comme le ferait un poteau.

use super::{ImpactTarget, PhysicsWorld, Side, Touch, MAX_SAMPLES, NO_INDEX};
use ax_det::{cube_root, MAX_SLOPE};
use ax_math::Vec3;
use core::f32::consts::PI;
use rapier3d::prelude::{Collider, ColliderHandle, Ray};

/// Mailles du relevé, par axe.
const GRID: usize = 12;
/// Ce que le relevé couvre autour du contact, en rayons du creux que tout le choc ferait : plus loin, l'enfoncement d'une face plate
/// n'est plus que le cinquantième de ce rayon.
const WINDOW: f32 = 3.0;
/// Ce qu'un découpage plus large peut laisser d'écart de plus que le meilleur.
const CLOSE: f32 = 0.05;
/// Points de la silhouette, par axe.
const OUTLINE: usize = 12;
/// La part de ce que la tôle doit céder devant l'autre corps qui suffit à l'y dire plaquée : des creux ronds n'en atteignent pas les coins.
const FLUSH: f32 = 0.9;
/// Le plus grand agrandissement d'un creux, et les moitiés qui le cherchent : à un centième près.
const MAX_SWELL: f32 = 4.0;
const HALVINGS: usize = 8;
/// La marge d'un rayon du relevé au-delà de ce qui peut s'enfoncer, en mètres.
const MARGIN: f32 = 0.05;

/// Un échantillon d'un choc : le collider qui le prend, le point dans le repère de son corps, sa part de l'énergie.
#[derive(Debug, Clone, Copy)]
pub(super) struct Landing {
    pub collider: ColliderHandle,
    pub point: Vec3,
    pub weight: f32,
    /// Ce que son énergie de déformation vaut dans une matière sans bord, où le noyau creuse : 1, ou plus si son creux déborde de la pièce.
    pub gain: f32,
    /// Vrai s'il tient dans une maille de la tôle : il part alors du creux déjà là (R-2298).
    pub slight: bool,
}

/// Une maille du relevé, dans le repère du contact.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Spot {
    x: f32,
    y: f32,
    /// La surface frappée, comptée depuis le contact, vers l'autre corps.
    height: f32,
    /// Ce qui la sépare de l'autre corps.
    gap: f32,
    /// Le rang du collider frappé.
    who: usize,
}

/// Le morceau du choc que prend un pavé de mailles.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Tile {
    x: f32,
    y: f32,
    /// Celle de sa maille la plus proche de l'autre corps.
    height: f32,
    weight: f32,
    /// L'écart de sa maille la plus proche, et son collider : il y touche, et non entre deux pièces.
    nearest: f32,
    who: usize,
}

/// Le contact vu d'un de ses corps : deux axes dans son plan, puis la normale vers l'autre.
struct Frame {
    origin: Vec3,
    axes: [Vec3; 3],
}

type Span = [(f32, f32); 3];

/// Vrai si l'étendue d'une boîte couvre un point du plan du contact.
fn covers(span: &Span, x: f32, y: f32) -> bool {
    x >= span[0].0 && x <= span[0].1 && y >= span[1].0 && y <= span[1].1
}

/// Le relevé d'un contact.
struct Survey {
    spots: Vec<Spot>,
    /// Les colliders que les mailles désignent par leur rang.
    struck: Vec<ColliderHandle>,
    /// Les côtés d'une maille.
    pitch: [f32; 2],
    outline: Outline,
}

impl Frame {
    /// L'étendue de la boîte d'un collider le long de chaque axe.
    fn span(&self, collider: &Collider) -> Span {
        let bounds = collider.shape().compute_local_aabb();
        let pose = collider.position();
        let center = pose.transform_point(bounds.center());
        let half = bounds.half_extents();
        self.axes.map(|axis| {
            let along = (pose.rotation.conjugate() * axis).abs().dot(half);
            let middle = (center - self.origin).dot(axis);
            (middle - along, middle + along)
        })
    }

    fn at(&self, x: f32, y: f32, height: f32) -> Vec3 {
        self.origin + self.axes[0] * x + self.axes[1] * y + self.axes[2] * height
    }
}

/// Le rayon que le noyau donne au creux d'un volume quand il le creuse à sa plus forte pente (R-2294).
fn steep_radius(volume: f32) -> f32 {
    cube_root(2.0 * volume / (PI * MAX_SLOPE))
}

/// La profondeur où les mailles d'aire `area`, à ces écarts de l'autre corps, ont cédé `volume`, `deepest` au plus.
fn sink(spots: &[Spot], area: f32, volume: f32, deepest: f32) -> f32 {
    let mut gaps: Vec<f32> = spots.iter().map(|spot| spot.gap).collect();
    gaps.sort_by(f32::total_cmp);
    let mut sum = 0.0;
    let mut depth = deepest;
    for (rank, gap) in gaps.iter().enumerate() {
        if rank > 0 && depth <= *gap {
            break;
        }
        sum += gap;
        depth = (volume / area + sum) / (rank + 1) as f32;
    }
    depth.min(deepest)
}

/// Les mailles enfoncées, en `across × along` pavés au plus ; un pavé vide n'en est pas un.
fn tiles(spots: &[Spot], depth: f32, across: usize, along: usize) -> Vec<Tile> {
    let range = |of: fn(&Spot) -> f32| {
        spots
            .iter()
            .map(of)
            .fold((f32::INFINITY, f32::NEG_INFINITY), |(low, high), value| {
                (low.min(value), high.max(value))
            })
    };
    let (xs, ys) = (range(|spot| spot.x), range(|spot| spot.y));
    let rank = |value: f32, (low, high): (f32, f32), count: usize| {
        let place = (value - low) / (high - low).max(f32::MIN_POSITIVE) * count as f32;
        (place as usize).min(count - 1)
    };
    let empty = Tile {
        x: 0.0,
        y: 0.0,
        height: 0.0,
        weight: 0.0,
        nearest: f32::INFINITY,
        who: 0,
    };
    let mut found = vec![empty; across * along];
    for spot in spots {
        let tile = &mut found[rank(spot.x, xs, across) + across * rank(spot.y, ys, along)];
        let weight = depth - spot.gap;
        tile.x += spot.x * weight;
        tile.y += spot.y * weight;
        tile.weight += weight;
        if spot.gap < tile.nearest {
            (tile.nearest, tile.height, tile.who) = (spot.gap, spot.height, spot.who);
        }
    }
    found.retain(|tile| tile.weight > 0.0);
    let total: f32 = found.iter().map(|tile| tile.weight).sum();
    for tile in &mut found {
        tile.x /= tile.weight;
        tile.y /= tile.weight;
        tile.weight /= total;
    }
    found
}

/// Ce qu'un choc demande à la tôle.
#[derive(Debug, Clone, Copy)]
struct Demand {
    /// Où la face de l'autre corps s'arrête, depuis le contact.
    depth: f32,
    /// Ce que l'énergie écrase, en mètres cubes de tôle.
    volume: f32,
    /// Le côté d'une cellule de la tôle.
    cell: f32,
    max_disp: f32,
}

/// La silhouette du corps frappé autour du contact : des points, et l'aire de chacun. Un creux n'écrase rien là où il n'y a pas de tôle.
struct Outline {
    points: Vec<[f32; 2]>,
    area: f32,
}

/// Le creux que le noyau fera d'un pavé, vu de face.
struct Crater {
    x: f32,
    y: f32,
    depth: f32,
    squared: f32,
}

/// Les creux de ces pavés quand ils se partagent `volume` mètres cubes.
fn craters(tiles: &[Tile], volume: f32, max_disp: f32) -> Vec<Crater> {
    tiles
        .iter()
        .map(|tile| {
            let part = volume * tile.weight;
            let radius = steep_radius(part);
            // Le noyau élargit encore un creux que la borne de la tôle arrête (R-2294).
            let (depth, squared) = if radius * MAX_SLOPE > max_disp {
                (max_disp, 2.0 * part / (PI * max_disp))
            } else {
                (radius * MAX_SLOPE, radius * radius)
            };
            Crater {
                x: tile.x,
                y: tile.y,
                depth,
                squared,
            }
        })
        .collect()
}

/// Ce que ces creux enfoncent ensemble en un point : le profil de 14.4, `d·(1 - r²/a²)²`, `max_disp` au plus.
fn pressed(craters: &[Crater], max_disp: f32, [x, y]: [f32; 2]) -> f32 {
    let sum: f32 = craters
        .iter()
        .map(|crater| {
            let (dx, dy) = (x - crater.x, y - crater.y);
            let inside = (1.0 - (dx * dx + dy * dy) / crater.squared).max(0.0);
            crater.depth * inside * inside
        })
        .sum();
    sum.min(max_disp)
}

/// De combien agrandir ces creux pour que la tôle qu'ils enfoncent **vraiment** vaille le volume du choc, sans passer la face de l'autre
/// corps. Un creux rond déborde d'un pare-chocs, et ce qui tombe dans le vide n'a rien écrasé. Un creux arrivé à la borne de la tôle ne
/// s'agrandit plus : il ne ferait que s'étaler derrière elle.
fn swell(tiles: &[Tile], spots: &[Spot], outline: &Outline, demand: &Demand) -> f32 {
    let due: f32 = spots.iter().map(|spot| demand.depth - spot.gap).sum();
    let enough = |gain: f32| {
        let made = craters(tiles, demand.volume * gain, demand.max_disp);
        let over = |at: [f32; 2]| pressed(&made, demand.max_disp, at);
        let faced: f32 = spots.iter().map(|spot| over([spot.x, spot.y])).sum();
        if faced >= FLUSH * due {
            return true;
        }
        let bent: f32 = outline.points.iter().map(|at| over(*at)).sum();
        bent * outline.area >= demand.volume
    };
    let heaviest = tiles.iter().map(|tile| tile.weight).fold(0.0, f32::max);
    let widest = demand.max_disp / MAX_SLOPE;
    let full = 0.5 * PI * widest * widest * demand.max_disp / (demand.volume * heaviest);
    let (mut low, mut high) = (1.0, full.clamp(1.0, MAX_SWELL));
    if high <= low || enough(low) {
        return low;
    }
    for _ in 0..HALVINGS {
        let middle = 0.5 * (low + high);
        if enough(middle) {
            high = middle;
        } else {
            low = middle;
        }
    }
    high
}

/// L'écart quadratique entre la tôle que ces creux enfoncent et la face de l'autre corps, en part de ce qu'elle devait céder : 0 si elle
/// s'y plaque partout.
fn misfit(craters: &[Crater], spots: &[Spot], demand: &Demand) -> f32 {
    let (mut off, mut wanted) = (0.0, 0.0);
    for spot in spots {
        let due = demand.depth - spot.gap;
        let left = due - pressed(craters, demand.max_disp, [spot.x, spot.y]);
        off += left * left;
        wanted += due * due;
    }
    (off / wanted.max(f32::MIN_POSITIVE)).sqrt()
}

/// Un découpage du choc, et de combien ses creux s'agrandissent.
struct Cut {
    tiles: Vec<Tile>,
    gain: f32,
    misfit: f32,
}

/// Le découpage qui plaque la tôle contre l'autre corps avec le moins de creux : à [`CLOSE`] près, le plus large l'emporte, parce qu'un
/// creux large porte aussi plus loin derrière la face. Un pavé n'est jamais plus étroit qu'une cellule.
fn cut(spots: &[Spot], pitch: [f32; 2], outline: &Outline, demand: &Demand) -> Option<Cut> {
    let most = |of: fn(&Spot) -> f32, pitch: f32| {
        let (low, high) = spots
            .iter()
            .map(of)
            .fold((f32::INFINITY, f32::NEG_INFINITY), |(low, high), value| {
                (low.min(value), high.max(value))
            });
        (((high - low + pitch) / demand.cell) as usize).clamp(1, MAX_SAMPLES)
    };
    let (wide, tall) = (most(|spot| spot.x, pitch[0]), most(|spot| spot.y, pitch[1]));
    let mut all = Vec::new();
    for across in 1..=wide {
        for along in 1..=tall.min(MAX_SAMPLES / across) {
            let tiles = tiles(spots, demand.depth, across, along);
            let gain = swell(&tiles, spots, outline, demand);
            let made = craters(&tiles, demand.volume * gain, demand.max_disp);
            let misfit = misfit(&made, spots, demand);
            all.push(Cut {
                tiles,
                gain,
                misfit,
            });
        }
    }
    let best = all
        .iter()
        .map(|cut| cut.misfit)
        .fold(f32::INFINITY, f32::min);
    all.into_iter()
        .filter(|cut| cut.misfit <= best + CLOSE)
        .min_by(|a, b| {
            a.tiles
                .len()
                .cmp(&b.tiles.len())
                .then(a.misfit.total_cmp(&b.misfit))
        })
}

impl PhysicsWorld {
    /// L'énergie que la loi de dommage laisse à la tôle d'un choc de `energy` joules appuyé sur `area` mètres carrés (13.3).
    fn bending(&self, own: &Side, target: &ImpactTarget, energy: f32, area: f32) -> f32 {
        self.deform_share(
            own.assembly,
            target.zone,
            own.material,
            energy,
            area * target.thickness(),
        )
    }

    /// Où un choc de `energy` joules, qui appuie, tombe sur le côté `rank` d'un contact ; `None` s'il tient dans une cellule de la tôle,
    /// ou si rien n'y plie : l'empreinte du solveur suffit alors.
    pub(super) fn spread(
        &self,
        touch: &Touch,
        rank: usize,
        [own, other]: [&Side; 2],
        target: &ImpactTarget,
        energy: f32,
    ) -> Option<Vec<Landing>> {
        let cells = target.cells.as_ref()?;
        // Ce qui plie vraiment : le reste du choc use la structure et la surface, et ne creuse rien.
        let print = PI * own.law.indenter_radius * own.law.indenter_radius;
        let bent = self.bending(own, target, energy, print);
        let volume = bent / super::indentation::bounded_hardness(own.law.hardness);
        let radius = steep_radius(volume);
        let cell = target.cell_size();
        if !radius.is_finite() || radius <= cell {
            return None;
        }
        let deepest = (radius * MAX_SLOPE).min(cells.max_disp.max(0.0));
        let center = touch.center(rank);
        let alone = || {
            vec![Landing {
                collider: own.collider,
                point: center,
                weight: 1.0,
                gain: 1.0,
                slight: false,
            }]
        };
        let Some(Survey {
            spots,
            struck,
            pitch,
            outline,
        }) = self.survey(touch, rank, [own, other], radius * WINDOW, deepest)
        else {
            return Some(alone());
        };
        let depth = sink(&spots, pitch[0] * pitch[1], volume, deepest);
        let sunk: Vec<Spot> = spots.into_iter().filter(|spot| spot.gap < depth).collect();
        if sunk.is_empty() {
            return Some(alone());
        }
        let frame = self.frames(touch, rank, own, other)?.0;
        let pose = *self.inner.bodies.get(own.body)?.position();
        let demand = Demand {
            depth,
            volume,
            cell,
            max_disp: cells.max_disp,
        };
        let cut = cut(&sunk, pitch, &outline, &demand)?;
        let landings = cut
            .tiles
            .iter()
            .map(|tile| Landing {
                collider: struck[tile.who],
                point: pose.inverse_transform_point(frame.at(tile.x, tile.y, tile.height)),
                weight: tile.weight,
                gain: cut.gain,
                slight: false,
            })
            .collect();
        Some(landings)
    }

    /// Le contact vu du côté `rank`, puis de l'autre : mêmes axes, chacun depuis ses propres points. Le rebond a déjà écarté les corps.
    fn frames(
        &self,
        touch: &Touch,
        rank: usize,
        own: &Side,
        other: &Side,
    ) -> Option<(Frame, Frame)> {
        let origin = self.to_world_frame(own.collider, touch.center(rank))?;
        let facing = self.to_world_frame(other.collider, touch.center(1 - rank))?;
        let turn = self.rotation(own.body);
        let sign = if rank == 0 { 1.0 } else { -1.0 };
        let local = (touch.normal[rank] * sign).try_normalize()?;
        // L'axe du corps le moins aligné avec la normale : le relevé suit la pièce, pas le monde.
        let flat = local.abs();
        let across = if flat.x <= flat.y && flat.x <= flat.z {
            Vec3::X
        } else if flat.y <= flat.z {
            Vec3::Y
        } else {
            Vec3::Z
        };
        let u = (across - local * across.dot(local)).try_normalize()?;
        let axes = [u, local.cross(u), local].map(|axis| turn * axis);
        Some((
            Frame { origin, axes },
            Frame {
                origin: facing,
                axes,
            },
        ))
    }

    /// Les mailles où les deux corps se font face, à moins de `deepest` l'un de l'autre, dans une fenêtre de `window` mètres autour du
    /// contact.
    fn survey(
        &self,
        touch: &Touch,
        rank: usize,
        [own, other]: [&Side; 2],
        window: f32,
        deepest: f32,
    ) -> Option<Survey> {
        let (near, far) = self.frames(touch, rank, own, other)?;
        let reach = deepest + MARGIN;
        let mine = self.facing_colliders(own.body, &near, reach, |handle| {
            self.target(handle).region != NO_INDEX
        });
        let whole = self
            .inner
            .bodies
            .get(other.body)
            .is_some_and(|body| !body.is_fixed());
        let theirs = self.facing_colliders(other.body, &far, reach, |handle| {
            whole || handle == other.collider
        });
        let side = |spans: &[(ColliderHandle, Span)], axis: usize| {
            let (low, high) = spans.iter().fold(
                (f32::INFINITY, f32::NEG_INFINITY),
                |(low, high), (_, span)| (low.min(span[axis].0), high.max(span[axis].1)),
            );
            (low.max(-window), high.min(window))
        };
        let [xs, ys] = [0, 1].map(|axis| {
            let (a, b) = (side(&mine, axis), side(&theirs, axis));
            (a.0.max(b.0), a.1.min(b.1))
        });
        let pitch = [xs, ys].map(|(low, high)| (high - low) / GRID as f32);
        // Un contact sans étendue, ou des boîtes qui ne se font pas face.
        if !(pitch[0] > 0.0 && pitch[1] > 0.0) {
            return None;
        }
        let mut spots = Vec::with_capacity(GRID * GRID);
        for index in 0..GRID * GRID {
            let x = xs.0 + pitch[0] * ((index % GRID) as f32 + 0.5);
            let y = ys.0 + pitch[1] * ((index / GRID) as f32 + 0.5);
            let Some((down, who)) = self.first_hit(&near, &mine, [x, y], reach, -1.0) else {
                continue;
            };
            let Some((up, _)) = self.first_hit(&far, &theirs, [x, y], reach, 1.0) else {
                continue;
            };
            let (height, facing) = (reach - down, up - reach);
            let gap = facing - height;
            if gap > -MARGIN && gap < deepest {
                spots.push(Spot {
                    x,
                    y,
                    height,
                    gap: gap.max(0.0),
                    who,
                });
            }
        }
        let [wide, tall] = [0, 1].map(|axis| side(&mine, axis));
        let step = [wide, tall].map(|(low, high)| (high - low) / OUTLINE as f32);
        let points = (0..OUTLINE * OUTLINE)
            .map(|index| {
                [
                    wide.0 + step[0] * ((index % OUTLINE) as f32 + 0.5),
                    tall.0 + step[1] * ((index / OUTLINE) as f32 + 0.5),
                ]
            })
            .filter(|[x, y]| mine.iter().any(|(_, span)| covers(span, *x, *y)))
            .collect();
        Some(Survey {
            spots,
            struck: mine.into_iter().map(|(handle, _)| handle).collect(),
            pitch,
            outline: Outline {
                points,
                area: step[0] * step[1],
            },
        })
    }

    /// Les colliders solides d'un corps dont la boîte passe à moins de `reach` du plan du contact.
    fn facing_colliders(
        &self,
        body: rapier3d::prelude::RigidBodyHandle,
        frame: &Frame,
        reach: f32,
        wanted: impl Fn(ColliderHandle) -> bool,
    ) -> Vec<(ColliderHandle, Span)> {
        let Some(body) = self.inner.bodies.get(body) else {
            return Vec::new();
        };
        body.colliders()
            .iter()
            .filter(|handle| wanted(**handle))
            .filter_map(|handle| {
                let collider = self.inner.colliders.get(*handle)?;
                let span = (!collider.is_sensor()).then(|| frame.span(collider))?;
                (span[2].0 <= reach && span[2].1 >= -reach).then_some((*handle, span))
            })
            .collect()
    }

    /// Le chemin d'un rayon jusqu'au premier de ces colliders, et son rang. `toward` : -1 part du côté de l'autre corps et revient, 1
    /// en sort. Un rayon qui part de dedans ne dit rien de la surface.
    fn first_hit(
        &self,
        frame: &Frame,
        seen: &[(ColliderHandle, Span)],
        [x, y]: [f32; 2],
        reach: f32,
        toward: f32,
    ) -> Option<(f32, usize)> {
        let ray = Ray::new(frame.at(x, y, -toward * reach), frame.axes[2] * toward);
        let mut best: Option<(f32, usize)> = None;
        for (rank, (handle, span)) in seen.iter().enumerate() {
            if !covers(span, x, y) {
                continue;
            }
            let Some(collider) = self.inner.colliders.get(*handle) else {
                continue;
            };
            let limit = best.map_or(2.0 * reach, |(path, _)| path);
            if let Some(path) = collider
                .shape()
                .cast_ray(collider.position(), &ray, limit, true)
            {
                if best.is_none_or(|(least, _)| path < least) {
                    best = Some((path, rank));
                }
            }
        }
        best.filter(|(path, _)| *path > 0.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Un relevé de `n × n` mailles d'un décimètre, l'écart de chacune donné par sa place.
    fn releve(n: usize, ecart: impl Fn(f32, f32) -> f32) -> Vec<Spot> {
        (0..n * n)
            .map(|index| {
                let (x, y) = ((index % n) as f32 * 0.1, (index / n) as f32 * 0.1);
                let gap = ecart(x, y);
                Spot {
                    x,
                    y,
                    height: -gap,
                    gap,
                    who: 0,
                }
            })
            .collect()
    }

    // T-1775 : la profondeur commune rend exactement le volume, quelle que soit la forme, et s'arrête à sa borne.
    #[test]
    fn t1775_la_profondeur_commune_rend_le_volume() {
        for ecart in [
            (|_, _| 0.0) as fn(f32, f32) -> f32,
            |x, _| x,
            |x, y| if x + y > 0.6 { 0.3 } else { 0.0 },
        ] {
            let spots = releve(10, ecart);
            for volume in [0.001, 0.02, 0.1, 0.4] {
                let depth = sink(&spots, 0.01, volume, 10.0);
                let rendu: f32 = spots.iter().map(|s| (depth - s.gap).max(0.0) * 0.01).sum();
                assert!(
                    (rendu - volume).abs() < 1.0e-4 * volume.max(0.1),
                    "{rendu} pour {volume}"
                );
            }
            assert_eq!(sink(&spots, 0.01, 50.0, 0.3), 0.3);
        }
    }

    /// Une tôle de deux mètres sur deux, le contact en son centre.
    fn tole() -> Outline {
        Outline {
            points: (0..400)
                .map(|i| [(i % 20) as f32 * 0.1, (i / 20) as f32 * 0.1])
                .collect(),
            area: 0.01,
        }
    }

    /// Le découpage d'un choc de `volume` mètres cubes sur ces mailles, ses creux, et l'écart qu'un seul laisserait.
    fn decouper(spots: &[Spot], volume: f32) -> (Cut, Vec<Crater>, f32) {
        let deepest = (steep_radius(volume) * MAX_SLOPE).min(0.5);
        let demand = Demand {
            depth: sink(spots, 0.01, volume, deepest),
            volume,
            cell: 0.15,
            max_disp: 0.5,
        };
        let sunk: Vec<Spot> = spots
            .iter()
            .copied()
            .filter(|s| s.gap < demand.depth)
            .collect();
        let tole = tole();
        let cut = cut(&sunk, [0.1, 0.1], &tole, &demand).expect("un découpage");
        assert!(!cut.tiles.is_empty() && cut.tiles.len() <= MAX_SAMPLES);
        let total: f32 = cut.tiles.iter().map(|tile| tile.weight).sum();
        assert!((total - 1.0).abs() < 1.0e-5);
        let centre: f32 = cut.tiles.iter().map(|tile| tile.x * tile.weight).sum();
        let masse: f32 = sunk.iter().map(|s| demand.depth - s.gap).sum();
        let voulu: f32 = sunk
            .iter()
            .map(|s| s.x * (demand.depth - s.gap))
            .sum::<f32>()
            / masse;
        assert!((centre - voulu).abs() < 1.0e-3, "{centre} pour {voulu}");
        let un = tiles(&sunk, demand.depth, 1, 1);
        let gain = swell(&un, &sunk, &tole, &demand);
        let seul = misfit(&craters(&un, volume * gain, 0.5), &sunk, &demand);
        assert!(
            cut.misfit <= seul + CLOSE,
            "{volume} m³ : {}, {seul} en un creux",
            cut.misfit
        );
        // Agrandi, le choc n'écrase jamais plus de tôle que son énergie n'en paie, à la précision de la recherche près.
        let creux = craters(&cut.tiles, volume * cut.gain, 0.5);
        let plie: f32 = tole
            .points
            .iter()
            .map(|at| pressed(&creux, 0.5, *at))
            .sum::<f32>()
            * 0.01;
        assert!(
            cut.gain == 1.0 || plie < 1.02 * volume,
            "{volume} m³ : {plie} pliés"
        );
        println!(
            "{volume} m³ : {} creux, écart {:.2}, {seul:.2} en un creux, agrandis {:.2}, {plie:.3} m³ pliés",
            cut.tiles.len(),
            cut.misfit,
            cut.gain
        );
        (cut, creux, seul)
    }

    // T-1775, R-2296 : contre un mur, plusieurs creux plaquent la face là où un seul la plierait en deux, et plus fort enfonce plus.
    #[test]
    fn t1775_un_mur_plaque_la_face() {
        let spots = releve(20, |x, _| 0.02 * x);
        let mut avant = 0.0;
        for volume in [0.02, 0.1, 0.4, 1.0, 2.0] {
            let (cut, creux, seul) = decouper(&spots, volume);
            assert!(
                cut.tiles.len() > 1 && cut.misfit < seul,
                "{volume} m³ : {} pour {seul}",
                cut.misfit
            );
            let enfonce: f32 = spots.iter().map(|s| pressed(&creux, 0.5, [s.x, s.y])).sum();
            assert!(enfonce > avant, "{volume} m³ : {enfonce} après {avant}");
            avant = enfonce;
        }
    }

    // T-1775, R-2296 : ce qui tombe à côté d'une pièce étroite n'écrase rien, et l'énergie creuse plus avant dans la pièce.
    #[test]
    fn t1775_un_creux_qui_deborde_de_la_piece_s_agrandit() {
        let bande: Vec<Spot> = releve(20, |_, _| 0.0)
            .into_iter()
            .filter(|s| (s.y - 1.0).abs() < 0.21)
            .collect();
        let etroite = Outline {
            points: bande.iter().map(|s| [s.x, s.y]).collect(),
            area: 0.01,
        };
        let demand = Demand {
            depth: 0.3,
            volume: 0.3 * 0.01 * bande.len() as f32,
            cell: 0.15,
            max_disp: 0.5,
        };
        let plie = |cut: &Cut, gain: f32| {
            let creux = craters(&cut.tiles, demand.volume * gain, 0.5);
            let sum: f32 = etroite
                .points
                .iter()
                .map(|at| pressed(&creux, 0.5, *at))
                .sum();
            sum * etroite.area / demand.volume
        };
        let cut = cut(&bande, [0.1, 0.1], &etroite, &demand).expect("un découpage");
        assert!(cut.gain > 1.2 && cut.gain < MAX_SWELL, "{}", cut.gain);
        assert!(plie(&cut, 1.0) < 0.8, "{}", plie(&cut, 1.0));
        assert!(
            (0.89..1.02).contains(&plie(&cut, cut.gain)),
            "{}",
            plie(&cut, cut.gain)
        );
    }

    // T-1776, R-2296 : contre un poteau, un choc fort creuse sous lui et entraîne la tôle autour.
    #[test]
    fn t1776_un_poteau_entraine_la_tole_autour() {
        let poteau: Vec<Spot> = releve(20, |_, _| 0.0)
            .into_iter()
            .filter(|s| (s.x - 1.0).abs() < 0.11 && (s.y - 1.0).abs() < 0.41)
            .collect();
        for volume in [0.01, 0.1, 0.6] {
            let (_, creux, _) = decouper(&poteau, volume);
            let dessous = pressed(&creux, 0.5, [1.0, 1.0]);
            let cote = pressed(&creux, 0.5, [1.5, 1.0]);
            assert!(
                cote < 0.5 * dessous,
                "{volume} m³ : {cote} à côté, {dessous} dessous"
            );
            assert!(
                volume < 0.5 || (cote > 0.02 && dessous > 0.45),
                "{cote}, {dessous}"
            );
        }
    }
}
