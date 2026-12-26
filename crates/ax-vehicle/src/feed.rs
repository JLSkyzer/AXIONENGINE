//! L'alimentation d'une assembly par une autre, à travers leur attache (CAP-102, ADR-229) : un réservoir largable vide sa
//! réserve dans celle de son porteur, à son débit.
//!
//! Fonction pure de ce que les réserves contiennent au début du sous-pas : deux réservoirs qui versent dans la même
//! réserve s'y partagent la place selon leur débit et se vident ensemble, quel que soit l'ordre des attaches. Tout est en
//! `f64`, additions simples (INV-14) : ce qui sort d'une réserve entre dans l'autre.

use ax_model::dm::vehicle::MAX_STORES;

/// Les réserves d'une assembly que des attaches alimentent ou vident.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Tank {
    /// Le contenu de chaque réserve.
    pub stores: [f64; MAX_STORES],
    /// La capacité de chaque réserve ; 0 : aucune à ce rang.
    pub capacities: [f64; MAX_STORES],
    /// Ce que chaque réserve accepte par seconde, au plus ; 0 : sans limite.
    pub limits: [f64; MAX_STORES],
}

/// Un versement : la réserve `store` de `from` se vide dans celles de `to`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Flow {
    /// Le rang de l'assembly qui donne, parmi les réservoirs du pas.
    pub from: usize,
    /// Le rang de sa réserve.
    pub store: usize,
    /// Le rang de l'assembly qui reçoit.
    pub to: usize,
    /// Les réserves qui acceptent, un bit par rang : la première où il y a de la place reçoit d'abord.
    pub targets: u8,
    /// Le débit, en unités par seconde.
    pub rate: f64,
}

/// La part d'une capacité sous laquelle un versement n'est qu'un arrondi : il se fait, mais ne tient rien éveillé.
const NOTICEABLE: f64 = 1.0e-9;

/// Fait couler chaque versement pendant `dt` secondes, et dit pour chaque réservoir s'il a changé.
///
/// Un versement donne au plus `rate × dt`, au plus ce que sa réserve contient ; une réserve reçoit au plus sa place et ce
/// que sa limite permet. Quand la place manque, chacun donne à proportion de ce qu'il offrait. Un versement dont un rang
/// n'existe pas, ou qui se vise lui-même, est ignoré.
pub fn step(tanks: &mut [Tank], flows: &[Flow], dt: f32) -> Vec<bool> {
    let dt = f64::from(dt);
    let before: Vec<Tank> = tanks.to_vec();
    // Ce que chaque réserve peut encore donner, et ce que chaque versement offre.
    let mut available: Vec<[f64; MAX_STORES]> = before.iter().map(|tank| tank.stores).collect();
    let mut offers: Vec<f64> = flows
        .iter()
        .map(|flow| {
            let sound = flow.from != flow.to
                && flow.from < before.len()
                && flow.to < before.len()
                && flow.store < MAX_STORES
                && flow.rate > 0.0;
            if !sound {
                return 0.0;
            }
            let left = &mut available[flow.from][flow.store];
            let offer = (flow.rate * dt).min(*left).max(0.0);
            *left -= offer;
            offer
        })
        .collect();
    for slot in 0..MAX_STORES {
        for (rank, tank) in before.iter().enumerate() {
            let reaches =
                |flow: &Flow| flow.to == rank && u32::from(flow.targets) & (1 << slot) != 0;
            let offered: f64 = flows
                .iter()
                .zip(&offers)
                .filter(|(flow, _)| reaches(flow))
                .map(|(_, offer)| *offer)
                .sum();
            let mut room = tank.capacities[slot] - tank.stores[slot];
            if tank.limits[slot] > 0.0 {
                room = room.min(tank.limits[slot] * dt);
            }
            if offered <= 0.0 || room <= 0.0 {
                continue;
            }
            let share = (room / offered).min(1.0);
            for (flow, offer) in flows.iter().zip(&mut offers) {
                if !reaches(flow) || *offer <= 0.0 {
                    continue;
                }
                let given = *offer * share;
                tanks[flow.from].stores[flow.store] -= given;
                tanks[rank].stores[slot] += given;
                *offer -= given;
            }
        }
    }
    tanks
        .iter_mut()
        .zip(&before)
        .map(|(tank, old)| {
            let mut changed = false;
            for slot in 0..MAX_STORES {
                let capacity = tank.capacities[slot];
                // Un arrondi ne fait ni déborder une réserve, ni descendre une autre sous zéro.
                tank.stores[slot] = tank.stores[slot].clamp(0.0, capacity.max(0.0));
                changed |= (tank.stores[slot] - old.stores[slot]).abs() > capacity * NOTICEABLE;
            }
            changed
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cuve(contenu: f64, capacite: f64) -> Tank {
        Tank {
            stores: [contenu, 0.0, 0.0, 0.0],
            capacities: [capacite, 0.0, 0.0, 0.0],
            limits: [0.0; MAX_STORES],
        }
    }

    fn verse(from: usize, to: usize, rate: f64) -> Flow {
        Flow {
            from,
            store: 0,
            to,
            targets: 0b0001,
            rate,
        }
    }

    #[test]
    fn cap102_le_reservoir_verse_a_son_debit_et_rien_ne_se_perd() {
        let mut t = [cuve(10.0, 100.0), cuve(80.0, 80.0)];
        let change = step(&mut t, &[verse(1, 0, 2.0)], 0.5);
        assert_eq!(
            t[0].stores[0], 11.0,
            "2 unités par seconde, une demi-seconde"
        );
        assert_eq!(t[1].stores[0], 79.0, "ce qui entre est sorti");
        assert_eq!(change, vec![true, true]);
    }

    #[test]
    fn cap102_il_ne_donne_que_la_place_et_que_ce_qu_il_a() {
        let mut t = [cuve(99.5, 100.0), cuve(80.0, 80.0)];
        step(&mut t, &[verse(1, 0, 10.0)], 1.0);
        assert_eq!((t[0].stores[0], t[1].stores[0]), (100.0, 79.5));
        // Plein : plus rien ne coule, et rien ne reste éveillé.
        assert_eq!(step(&mut t, &[verse(1, 0, 10.0)], 1.0), vec![false, false]);
        assert_eq!((t[0].stores[0], t[1].stores[0]), (100.0, 79.5));
        // Presque vide : il donne ce qui lui reste.
        let mut t = [cuve(0.0, 100.0), cuve(0.25, 80.0)];
        step(&mut t, &[verse(1, 0, 10.0)], 1.0);
        assert_eq!((t[0].stores[0], t[1].stores[0]), (0.25, 0.0));
        assert_eq!(step(&mut t, &[verse(1, 0, 10.0)], 1.0), vec![false, false]);
    }

    #[test]
    fn cap102_deux_reservoirs_se_vident_ensemble_dans_un_ordre_quelconque() {
        for flows in [
            [verse(1, 0, 3.0), verse(2, 0, 1.0)],
            [verse(2, 0, 1.0), verse(1, 0, 3.0)],
        ] {
            let mut t = [cuve(99.0, 100.0), cuve(50.0, 80.0), cuve(50.0, 80.0)];
            step(&mut t, &flows, 1.0);
            assert_eq!(t[0].stores[0], 100.0);
            assert_eq!(t[1].stores[0], 49.25, "trois quarts de la place");
            assert_eq!(t[2].stores[0], 49.75, "un quart");
        }
    }

    #[test]
    fn cap102_la_limite_de_la_reserve_qui_recoit_vaut_pour_tous() {
        let mut t = [cuve(0.0, 100.0), cuve(50.0, 80.0), cuve(50.0, 80.0)];
        t[0].limits[0] = 2.0;
        step(&mut t, &[verse(1, 0, 4.0), verse(2, 0, 4.0)], 0.5);
        assert_eq!(t[0].stores[0], 1.0, "2 par seconde, une demi-seconde");
        assert_eq!((t[1].stores[0], t[2].stores[0]), (49.5, 49.5));
    }

    #[test]
    fn cap102_la_premiere_reserve_qui_a_de_la_place_puis_la_suivante() {
        let mut porteur = cuve(9.0, 10.0);
        porteur.capacities = [10.0, 20.0, 20.0, 0.0];
        let mut t = [porteur, cuve(50.0, 80.0)];
        let flow = Flow {
            targets: 0b0101,
            ..verse(1, 0, 4.0)
        };
        step(&mut t, &[flow], 1.0);
        assert_eq!(
            t[0].stores,
            [10.0, 0.0, 3.0, 0.0],
            "le rang 1 n'accepte pas ce type"
        );
        assert_eq!(t[1].stores[0], 46.0);
    }

    #[test]
    fn cap102_deux_versements_d_une_meme_reserve_ne_donnent_pas_deux_fois() {
        let mut t = [cuve(0.0, 100.0), cuve(3.0, 80.0), cuve(0.0, 100.0)];
        step(&mut t, &[verse(1, 0, 2.0), verse(1, 2, 2.0)], 1.0);
        assert_eq!(
            [t[0].stores[0], t[1].stores[0], t[2].stores[0]],
            [2.0, 0.0, 1.0]
        );
    }

    #[test]
    fn cap102_deux_reserves_qui_se_versent_l_une_l_autre_ne_restent_pas_eveillees() {
        let mut t = [cuve(5.0, 10.0), cuve(5.0, 10.0)];
        let change = step(&mut t, &[verse(0, 1, 1.0), verse(1, 0, 1.0)], 1.0);
        assert_eq!((t[0].stores[0], t[1].stores[0]), (5.0, 5.0));
        assert_eq!(change, vec![false, false]);
    }

    #[test]
    fn cap102_un_versement_mal_forme_ne_fait_rien() {
        let depart = [cuve(5.0, 10.0), cuve(5.0, 10.0)];
        for flow in [
            verse(0, 0, 1.0),
            verse(7, 0, 1.0),
            verse(1, 7, 1.0),
            verse(1, 0, 0.0),
            verse(1, 0, f64::NAN),
            Flow {
                store: 9,
                ..verse(1, 0, 1.0)
            },
            Flow {
                targets: 0,
                ..verse(1, 0, 1.0)
            },
            // La réserve visée n'existe pas : capacité nulle.
            Flow {
                targets: 0b0010,
                ..verse(1, 0, 1.0)
            },
        ] {
            let mut t = depart;
            assert_eq!(step(&mut t, &[flow], 1.0), vec![false, false], "{flow:?}");
            assert_eq!(t, depart);
        }
    }

    #[test]
    fn cap102_un_reservoir_ne_se_verse_pas_dans_une_autre_de_ses_reserves() {
        let mut seul = cuve(5.0, 10.0);
        seul.capacities[1] = 10.0;
        let depart = [seul];
        let mut t = depart;
        let flow = Flow {
            targets: 0b0010,
            ..verse(0, 0, 1.0)
        };
        assert_eq!(step(&mut t, &[flow], 1.0), vec![false]);
        assert_eq!(t, depart);
    }

    #[test]
    fn cap102_la_masse_totale_tient_sur_un_long_versement() {
        let mut t = [cuve(0.0, 60.0), cuve(80.0, 80.0), cuve(33.3, 80.0)];
        let flows = [verse(1, 0, 0.37), verse(2, 0, 0.11)];
        for _ in 0..240 * 300 {
            step(&mut t, &flows, 1.0 / 240.0);
        }
        let total: f64 = t.iter().map(|tank| tank.stores[0]).sum();
        assert!((total - 113.3).abs() < 1e-9, "{total}");
        assert_eq!(t[0].stores[0], 60.0, "plein, exactement");
    }
}
