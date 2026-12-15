//! Le palier `SAFE` de SM-02 (§25.6, ADR-192 D5) : seuls les ensembles attachés dont une assembly porte
//! un joueur aux commandes sont simulés ; les autres sont figés — cinématiques, à l'arrêt, sans que rien
//! les pousse — et signalés, puis rendus au moteur avec les vitesses et le sommeil qu'ils avaient. Rien
//! n'est supprimé ni téléporté (R-1890).

use std::collections::BTreeSet;

use ax_math::Vec3;
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{event_data, event_kind};
use rapier3d::prelude::RigidBodyType;

use super::{ForcedSleep, PhysicsWorld};
use crate::body::BodyId;
use crate::sim::handle_key;

/// Un corps que `SAFE` tient figé, et ce qu'il faisait avant.
#[derive(Debug, Clone, Copy)]
pub(super) struct SafeHeld {
    body: BodyId,
    /// Il dormait.
    asleep: bool,
    /// La gestion d'activité l'avait endormi : il le reste à la sortie.
    forced: bool,
}

impl SafeHeld {
    /// Le même corps dans un autre monde (ADR-207 D1, migration).
    pub(super) fn remap(&mut self, map: &dyn Fn(BodyId) -> Option<BodyId>) {
        if let Some(mapped) = map(self.body) {
            self.body = mapped;
        }
    }
}

impl PhysicsWorld {
    /// Dit si un joueur est aux commandes d'une assembly (`SET_PILOTED`, ADR-192 D5). Faux pour une
    /// assembly inconnue de ce monde.
    pub fn set_piloted(&mut self, assembly: Handle, piloted: bool) -> bool {
        let key = handle_key(assembly);
        if !self.members.contains_key(&key) {
            return false;
        }
        if piloted {
            self.piloted.insert(key);
        } else {
            self.piloted.remove(&key);
        }
        true
    }

    /// Applique le palier `SAFE` pour le tick, ou rend au moteur ce qu'il tenait quand `safe` est faux.
    /// Rend le nombre d'assemblies figées.
    ///
    /// Les ensembles sont parcourus dans l'ordre de `rapier` de leur première racine (R-1020) ; un
    /// ensemble se fige ou se simule entier (ADR-171 D7). Une assembly figée par l'API (ADR-183 D3)
    /// reste à l'API.
    pub(crate) fn apply_safe(&mut self, safe: bool) -> usize {
        if !safe {
            let held: Vec<u64> = self.safe_held.keys().copied().collect();
            for key in held {
                self.release_safe(key);
            }
            return 0;
        }
        let mut seen = BTreeSet::new();
        let assemblies: Vec<Handle> = self
            .inner
            .bodies
            .iter()
            .filter_map(|(handle, _)| self.identity.get(&BodyId::from_handle(handle)))
            .map(|identity| identity.assembly)
            .filter(|assembly| !assembly.is_absent() && seen.insert(handle_key(*assembly)))
            .collect();
        let mut covered = BTreeSet::new();
        for assembly in assemblies {
            if covered.contains(&handle_key(assembly)) {
                continue;
            }
            let mut ensemble = self.ensemble_assemblies(assembly);
            if ensemble.is_empty() {
                ensemble.push(assembly);
            }
            covered.extend(ensemble.iter().map(|member| handle_key(*member)));
            let piloted = ensemble
                .iter()
                .any(|member| self.piloted.contains(&handle_key(*member)));
            for member in ensemble {
                if piloted {
                    self.release_safe(handle_key(member));
                } else {
                    self.hold_safe(member);
                }
            }
        }
        self.safe_held.len()
    }

    /// Fige les corps dynamiques d'une assembly que rien ne tient encore, et le signale : `SLEEP` pour
    /// ceux qui étaient éveillés, un `CLAMPED` de code 2 pour l'assembly (ADR-123 §11).
    fn hold_safe(&mut self, assembly: Handle) {
        let key = handle_key(assembly);
        if self.frozen.contains_key(&key) {
            return;
        }
        let members = self.assembly_bodies(assembly).to_vec();
        let mut held = Vec::new();
        for id in members {
            let Some(body) = self.inner.bodies.get_mut(id.handle()) else {
                continue;
            };
            if !body.is_dynamic() {
                continue;
            }
            let asleep = body.is_sleeping();
            let forced = self.forced_sleep.contains_key(&id);
            if !forced {
                self.forced_sleep.insert(
                    id,
                    ForcedSleep {
                        linvel: body.linvel(),
                        angvel: body.angvel(),
                        degraded: false,
                    },
                );
            }
            body.set_linvel(Vec3::ZERO, false);
            body.set_angvel(Vec3::ZERO, false);
            body.set_body_type(RigidBodyType::KinematicPositionBased, false);
            let place = *body.position();
            body.set_next_kinematic_position(place);
            held.push(SafeHeld {
                body: id,
                asleep,
                forced,
            });
        }
        if held.is_empty() {
            return;
        }
        let woken: Vec<BodyId> = held
            .iter()
            .filter(|state| !state.asleep)
            .map(|state| state.body)
            .collect();
        self.safe_held.entry(key).or_default().extend(held);
        for id in &woken {
            self.sleep_state.insert(*id, true);
            self.push_single_body_event(*id, event_kind::SLEEP, 0);
        }
        if let Some(first) = woken.first() {
            self.push_single_body_event(*first, event_kind::CLAMPED, event_data::CLAMPED_BUDGET);
        }
    }

    /// Rend au moteur les corps que `SAFE` tient pour l'assembly de clé `key` : éveillés avec la vitesse
    /// qu'ils avaient, ou endormis comme ils l'étaient.
    pub(super) fn release_safe(&mut self, key: u64) {
        for state in self.safe_held.remove(&key).unwrap_or_default() {
            let Some(body) = self.inner.bodies.get_mut(state.body.handle()) else {
                continue;
            };
            body.set_body_type(RigidBodyType::Dynamic, false);
            if state.forced || state.asleep {
                body.sleep();
                // Une vitesse gardée pour `SAFE` seule ne vaut plus ; celle de la gestion d'activité attend.
                if !state.forced {
                    self.forced_sleep.remove(&state.body);
                }
            } else {
                self.wake_forced(state.body);
            }
        }
    }

    /// Vrai pour un corps que `SAFE` tient figé.
    pub(super) fn is_safe_held(&self, id: BodyId) -> bool {
        self.identity.get(&id).is_some_and(|identity| {
            self.safe_held
                .get(&handle_key(identity.assembly))
                .is_some_and(|held| held.iter().any(|state| state.body == id))
        })
    }

    /// Vrai pour une assembly arrêtée : figée par l'API (ADR-183 D3) ou par `SAFE`. Ses roues et ses
    /// moteurs ne tournent pas.
    pub(super) fn is_stilled(&self, assembly: Handle) -> bool {
        let key = handle_key(assembly);
        self.frozen.contains_key(&key) || self.safe_held.contains_key(&key)
    }

    /// Oublie un corps retiré.
    pub(super) fn forget_safe(&mut self, id: BodyId) {
        for held in self.safe_held.values_mut() {
            held.retain(|state| state.body != id);
        }
        self.safe_held.retain(|_, held| !held.is_empty());
        let members = &self.members;
        self.piloted.retain(|key| members.contains_key(key));
    }
}
