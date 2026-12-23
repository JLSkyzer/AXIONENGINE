//! Les paires d'assemblies qui ne se touchent plus le temps de se dégager (ADR-214 D10, CAP-98).
//!
//! Une charge qu'on largue est encore dans la boîte de son porteur ; un engin qu'on lance sort de la sienne. Pour qu'ils
//! ne s'accrochent pas à ce moment-là, le mod écarte la collision de la paire (`SET_PAIR_EXCLUSION`) ; **le natif la lève
//! lui-même**, quand les boîtes englobantes des deux assemblies — la première élargie de `margin` blocs — sont disjointes
//! pendant `clear_ticks` ticks consécutifs, ou au plus `max_ticks` ticks après la commande. Un tick est un
//! [`PhysicsWorld::advance`] qui a fait au moins un sous-pas.
//!
//! La paire est dans l'état de chacune de ses assemblies ([`PairExclusion`] dans le bloc d'état) : un client qui rejoue
//! depuis un état la retrouve. Le crochet de contact de `rapier` la lit ; ses colliders portent `FILTER_CONTACT_PAIRS` dès
//! qu'ils y entrent. Aucun parcours de table de hachage ne fait un résultat (R-1020) : les paires sont dans l'ordre de leurs
//! clés.

use super::state::ExclusionSnapshot;
use super::{handle_key, PhysicsWorld};
use ax_math::Vec3;
use ax_model::dm::commands::SetPairExclusion;
use ax_model::dm::handle::Handle;
use rapier3d::prelude::{ActiveHooks, RigidBodyHandle};
use std::collections::{BTreeMap, HashMap};

/// Une paire d'assemblies dont la collision est écartée.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PairExclusion {
    /// La première assembly : celle dont la clé (`handle_key`) est la plus petite.
    pub a: Handle,
    /// La seconde.
    pub b: Handle,
    /// La marge de dégagement, en blocs.
    pub margin: f32,
    /// Les ticks consécutifs dégagés qui la lèvent.
    pub clear_ticks: u16,
    /// Le plus de ticks qu'elle dure.
    pub max_ticks: u16,
    /// Les ticks consécutifs dégagés déjà comptés.
    pub clear: u16,
    /// Les ticks écoulés depuis la commande.
    pub age: u16,
}

/// La clé d'une paire : les deux clés d'assembly, la plus petite d'abord.
pub(super) fn pair_key(a: Handle, b: Handle) -> (u64, u64) {
    let (ka, kb) = (handle_key(a), handle_key(b));
    (ka.min(kb), ka.max(kb))
}

impl PhysicsWorld {
    /// Écarte la collision entre deux assemblies (`SET_PAIR_EXCLUSION`, ADR-214 D10) ; voir le module. `margin` est ramenée
    /// dans [0 ; [`SetPairExclusion::MAX_MARGIN`]], `clear_ticks` et `max_ticks` à 1 au moins. Une paire déjà exclue est
    /// remplacée, ses compteurs remis à zéro. Rend faux, sans effet, si une assembly est inconnue ici, si elles sont la même
    /// ou si `margin` n'est pas finie.
    pub fn exclude_pair(
        &mut self,
        a: Handle,
        b: Handle,
        margin: f32,
        clear_ticks: u16,
        max_ticks: u16,
    ) -> bool {
        if !margin.is_finite() || handle_key(a) == handle_key(b) {
            return false;
        }
        if !self.members.contains_key(&handle_key(a)) || !self.members.contains_key(&handle_key(b))
        {
            return false;
        }
        if self.exclusions.len() >= MAX_PAIR_EXCLUSIONS && !self.pair_excluded(a, b) {
            return false;
        }
        let (first, second) = if handle_key(a) <= handle_key(b) {
            (a, b)
        } else {
            (b, a)
        };
        self.insert_exclusion(PairExclusion {
            a: first,
            b: second,
            margin: margin.clamp(0.0, SetPairExclusion::MAX_MARGIN),
            clear_ticks: clear_ticks.max(1),
            max_ticks: max_ticks.max(1),
            clear: 0,
            age: 0,
        });
        true
    }

    /// Pose une paire déjà écrite — ses compteurs compris — et marque les colliders des deux assemblies pour le filtre de
    /// paires. Sert à la commande et à la restauration d'un état.
    pub(super) fn insert_exclusion(&mut self, exclusion: PairExclusion) {
        for assembly in [exclusion.a, exclusion.b] {
            for id in self
                .members
                .get(&handle_key(assembly))
                .cloned()
                .unwrap_or_default()
            {
                let colliders = match self.inner.bodies.get(id.handle()) {
                    Some(body) => body.colliders().to_vec(),
                    None => continue,
                };
                for handle in colliders {
                    if let Some(collider) = self.inner.colliders.get_mut(handle) {
                        collider.set_active_hooks(
                            collider.active_hooks() | ActiveHooks::FILTER_CONTACT_PAIRS,
                        );
                    }
                }
            }
        }
        self.exclusions
            .insert(pair_key(exclusion.a, exclusion.b), exclusion);
        self.refresh_excluded_bodies();
    }

    /// Vrai si la collision de ces deux assemblies est écartée.
    #[must_use]
    pub fn pair_excluded(&self, a: Handle, b: Handle) -> bool {
        self.exclusions.contains_key(&pair_key(a, b))
    }

    /// Les paires écartées dont `assembly` est une extrémité, dans l'ordre de leurs clés.
    #[must_use]
    pub fn pair_exclusions_of(&self, assembly: Handle) -> Vec<PairExclusion> {
        let key = handle_key(assembly);
        self.exclusions
            .iter()
            .filter(|((a, b), _)| *a == key || *b == key)
            .map(|(_, exclusion)| *exclusion)
            .collect()
    }

    /// Les paires de `assembly` telles que son état les porte (ADR-214 D10), vues de son côté.
    #[must_use]
    pub fn exclusion_snapshots(&self, assembly: Handle) -> Vec<ExclusionSnapshot> {
        let key = handle_key(assembly);
        self.pair_exclusions_of(assembly)
            .into_iter()
            .map(|exclusion| ExclusionSnapshot {
                partner: if handle_key(exclusion.a) == key {
                    exclusion.b
                } else {
                    exclusion.a
                },
                margin: exclusion.margin,
                clear_ticks: exclusion.clear_ticks,
                max_ticks: exclusion.max_ticks,
                clear: exclusion.clear,
                age: exclusion.age,
            })
            .collect()
    }

    /// Rend à `assembly` les paires écartées qu'un état exporté porte : celles qu'elle avait et que l'état ne dit plus sont
    /// levées (le serveur les a levées), les autres reprennent leurs compteurs. Un partenaire inconnu ici est ignoré.
    pub fn restore_pair_exclusions(&mut self, assembly: Handle, snapshots: &[ExclusionSnapshot]) {
        self.remove_assembly_exclusions(assembly);
        for snapshot in snapshots {
            if handle_key(snapshot.partner) == handle_key(assembly)
                || !self.members.contains_key(&handle_key(snapshot.partner))
            {
                continue;
            }
            let (first, second) = if handle_key(assembly) <= handle_key(snapshot.partner) {
                (assembly, snapshot.partner)
            } else {
                (snapshot.partner, assembly)
            };
            self.insert_exclusion(PairExclusion {
                a: first,
                b: second,
                margin: snapshot.margin,
                clear_ticks: snapshot.clear_ticks,
                max_ticks: snapshot.max_ticks,
                clear: snapshot.clear,
                age: snapshot.age,
            });
        }
    }

    /// Les paires écartées, dans l'ordre de leurs clés.
    #[must_use]
    pub fn pair_exclusions(&self) -> Vec<PairExclusion> {
        self.exclusions.values().copied().collect()
    }

    /// Les corps des assemblies qui sont dans une paire écartée, avec la clé de leur assembly : ce que le crochet de
    /// contact consulte.
    fn refresh_excluded_bodies(&mut self) {
        self.excluded_bodies.clear();
        for (a, b) in self.exclusions.keys() {
            for key in [a, b] {
                for id in self.members.get(key).into_iter().flatten() {
                    self.excluded_bodies.insert(id.handle(), *key);
                }
            }
        }
    }

    /// Le plus petit parallélépipède aligné sur les axes qui contient les corps d'une assembly, au repère du monde ; `None`
    /// sans corps ou sans emprise finie.
    fn assembly_box(&self, key: u64) -> Option<(Vec3, Vec3)> {
        let mut union: Option<(Vec3, Vec3)> = None;
        for id in self.members.get(&key)? {
            let body = self.inner.bodies.get(id.handle())?;
            let bounds = self.body_bounds(body)?;
            let origin = body.position().translation;
            let (min, max) = (
                origin + Vec3::from_array(bounds.min),
                origin + Vec3::from_array(bounds.max),
            );
            union = Some(match union {
                None => (min, max),
                Some((low, high)) => (low.min(min), high.max(max)),
            });
        }
        union.filter(|(min, max)| min.is_finite() && max.is_finite())
    }

    /// Compte un tick de chaque paire écartée et lève celles qui se sont dégagées, ou qui ont duré `max_ticks` (appelée à la
    /// fin d'un [`PhysicsWorld::advance`] qui a fait un sous-pas). Une assembly dont l'emprise est incalculable n'est pas
    /// dégagée : seul `max_ticks` la lève. Ordre des clés : aucun résultat ne dépend d'une table de hachage.
    pub(super) fn step_exclusions(&mut self) {
        if self.exclusions.is_empty() {
            return;
        }
        let keys: Vec<(u64, u64)> = self.exclusions.keys().copied().collect();
        let mut lifted = Vec::new();
        for key in keys {
            let apart = match (self.assembly_box(key.0), self.assembly_box(key.1)) {
                (Some((min_a, max_a)), Some((min_b, max_b))) => {
                    let margin = self
                        .exclusions
                        .get(&key)
                        .map_or(0.0, |exclusion| exclusion.margin);
                    let (min_a, max_a) = (min_a - Vec3::splat(margin), max_a + Vec3::splat(margin));
                    max_a.x < min_b.x
                        || max_b.x < min_a.x
                        || max_a.y < min_b.y
                        || max_b.y < min_a.y
                        || max_a.z < min_b.z
                        || max_b.z < min_a.z
                }
                _ => false,
            };
            let Some(exclusion) = self.exclusions.get_mut(&key) else {
                continue;
            };
            exclusion.age = exclusion.age.saturating_add(1);
            exclusion.clear = if apart {
                exclusion.clear.saturating_add(1)
            } else {
                0
            };
            if exclusion.clear >= exclusion.clear_ticks || exclusion.age >= exclusion.max_ticks {
                lifted.push(key);
            }
        }
        if !lifted.is_empty() {
            for key in lifted {
                self.exclusions.remove(&key);
            }
            self.refresh_excluded_bodies();
        }
    }

    /// Oublie les paires dont `assembly` est une extrémité : elle part (appelée avec ses joints).
    pub(super) fn remove_assembly_exclusions(&mut self, assembly: Handle) {
        let key = handle_key(assembly);
        let before = self.exclusions.len();
        self.exclusions.retain(|(a, b), _| *a != key && *b != key);
        if self.exclusions.len() != before {
            self.refresh_excluded_bodies();
        }
    }
}

/// Vrai si le crochet de contact doit écarter le contact de deux corps : leurs assemblies sont dans une paire écartée
/// (ADR-214 D10).
pub(super) fn bodies_excluded(
    exclusions: &BTreeMap<(u64, u64), PairExclusion>,
    bodies: &HashMap<RigidBodyHandle, u64>,
    first: RigidBodyHandle,
    second: RigidBodyHandle,
) -> bool {
    match (bodies.get(&first), bodies.get(&second)) {
        (Some(&a), Some(&b)) if a != b => exclusions.contains_key(&(a.min(b), a.max(b))),
        _ => false,
    }
}

/// Le plus de paires qu'un monde garde écartées à la fois : au-delà, une paire nouvelle est refusée (une paire déjà écartée
/// se remplace toujours). Un plafond de protection contre un mod qui larguerait sans fin, qui n'est pas un réglage ; il se
/// lève de lui-même, chaque paire durant `max_ticks` au plus.
pub const MAX_PAIR_EXCLUSIONS: usize = 1024;
