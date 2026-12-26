//! Le groupe motopropulseur et la rotation des roues au sous-pas (12.5, ADR-159 D4, D6, ADR-182 D3).
//!
//! Moteur, embrayage, boîte, différentiel, freins et pneus s'intègrent ensemble, en micro-pas d'au
//! plus [`MICRO_STEP`] : la roue est légère et prise entre deux masses lourdes, le moteur ramené par
//! la boîte et le véhicule par le pneu ; à 60 Hz, une intégration explicite ferait patiner le pneu
//! d'un glissement fictif. Le véhicule, lui, ne bouge qu'au sous-pas : chaque roue tient la vitesse
//! de son point de contact, que les pneus de son corps font évoluer ensemble, roue après roue, par la
//! translation et la rotation de ce corps (`n_i·n_j / M + (p_i × n_i)·I⁻¹·(p_j × n_j)`), en
//! Gauss-Seidel ; elle rend la force moyenne du sous-pas. Deux roues freinées retiennent
//! ainsi tout le véhicule, pas leur seule part de sa masse. La force latérale se résout en fin de
//! sous-pas, ensemble pour les contacts d'un même corps, indépendamment de leur ordre (R-1075) : celle
//! d'un contact placé sous le centre de masse compte le roulis qu'elle provoque, et ce que ce roulis fait
//! aux autres contacts.
//!
//! Aucune force n'inverse ce qu'elle combat : le frein et la récupération ramènent la roue à l'arrêt sans la
//! faire repartir, le pneu ne fait pas passer la roue ni le véhicule au-delà de la vitesse de l'autre,
//! l'embrayage n'inverse pas l'écart de vitesses entre moteur et boîte. Les moteurs électriques ([`crate::motor`])
//! s'ajoutent à la sortie de la boîte ou à leurs roues.

use crate::box_qp::BoxQp;
use crate::motor::Motors;
use crate::thruster::{self, Shaft};
use crate::{brakes, differential, engine, sign, tire};
use ax_math::{Mat3, Vec3};
use ax_model::dm::scene::NONE_U16;
use ax_model::dm::vehicle::{
    thruster_drive, transmission_kind, vehicle_flags, VehicleDesc, WheelDesc, MAX_WHEELS,
};

/// Durée visée d'un micro-pas, en secondes. Choix d'ADR-159 (tranche 3).
pub const MICRO_STEP: f32 = 1.0 / 720.0;

/// Couple que l'embrayage transmet au plus, en multiple du couple maximal de la courbe. Choix
/// d'ADR-159 (tranche 3) : de quoi ne jamais patiner engagé, sans tenir de valeur au CDC.
pub const CLUTCH_CAPACITY: f32 = 2.0;

/// Part de la plage de régime, au-dessus du ralenti, sur laquelle l'embrayage automatique s'engage
/// au démarrage. Choix d'ADR-159 (tranche 3).
pub const LAUNCH_BAND: f32 = 0.3;

/// Ralentissement d'une roue en l'air, en 1/s : la « traînée de rotation » de 12.2. Choix d'ADR-159.
pub const AIR_SPIN_DRAG: f32 = 0.5;

/// Le nombre de micro-pas d'un sous-pas de `dt` secondes.
#[must_use]
pub fn micro_steps(dt: f32) -> u32 {
    let steps = (dt / MICRO_STEP).ceil();
    if steps.is_finite() && steps >= 1.0 {
        steps as u32
    } else {
        1
    }
}

/// Une roue pour un sous-pas : ce que le rayon a trouvé, ce qui la freine, et ce qu'elle rend.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct WheelDrive {
    /// Le rayon touche le sol.
    pub grounded: bool,
    /// Charge, en newtons.
    pub load: f32,
    /// Coefficient d'adhérence du matériau touché (R-1070).
    pub surface: f32,
    /// Vitesse du point de contact par rapport au sol au début du sous-pas, le long de la roue, en
    /// m/s ; la gravité du sous-pas comprise.
    pub ground_speed: f32,
    /// Vitesse du point de contact au début du sous-pas, vers la droite de la roue, en m/s ; la
    /// gravité du sous-pas comprise.
    pub lateral_speed: f32,
    /// Glissement latéral, en radians, tenu sur le sous-pas.
    pub slip_lat: f32,
    /// Force latérale que le contact demande au sous-pas pour s'arrêter de côté, en N : rendue par le pas (R-1076).
    pub needed_lat: f32,
    /// L'avant de la roue dans le plan de contact, unitaire.
    pub tangent: Vec3,
    /// Sa droite dans le plan de contact, unitaire.
    pub right: Vec3,
    /// Le point de contact, relatif au centre de masse du corps qui porte la roue.
    pub offset: Vec3,
    /// La masse de ce corps, en kg.
    pub carrier_mass: f32,
    /// L'inverse de son tenseur d'inertie, dans le repère des vecteurs ci-dessus.
    pub carrier_inv_inertia: Mat3,
    /// Le rang de la première roue de son corps : les roues d'un même corps partagent son mouvement.
    pub carrier: u16,
    /// Couple de la pédale et des correcteurs, en N·m : l'ABS peut le relâcher.
    pub brake: f32,
    /// Couple du frein à main et de la résistance au roulement, en N·m : jamais relâché.
    pub hold: f32,
    /// Part du couple de l'arbre, voir [`differential::shares`].
    pub share: f32,
    /// Couple moteur posé sur la roue elle-même, en N·m, positif vers l'avant (R-1082, ADR-167 D9) : celui d'un
    /// contrôleur de véhicule. Il s'ajoute à la part de l'arbre ; sans `powertrain`, c'est tout le couple de la roue.
    pub torque: f32,
    /// Groupe de couplage du différentiel, voir [`differential::groups`].
    pub group: u16,
    /// Vitesse de rotation, en rad/s, positive en marche avant : l'état de la roue.
    pub spin: f32,
    /// Force longitudinale moyenne du sous-pas sur le véhicule, en N, positive vers l'avant de la roue.
    pub force_long: f32,
    /// Force latérale moyenne du sous-pas sur le véhicule, en N, positive vers la droite de la roue.
    pub force_lat: f32,
    /// Glissement longitudinal au dernier micro-pas.
    pub slip_long: f32,
}

/// Ce que la boîte et le conducteur commandent pour un sous-pas.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DriveCommand {
    /// Rapport total, pont compris, signé ; 0 : rien ne passe.
    pub ratio: f32,
    /// Accélérateur, dans [0, 1], correcteurs compris.
    pub throttle: f32,
    /// Pédale de frein, dans [0, 1] : la récupération des moteurs électriques la suit (ADR-182 D3).
    pub brake: f32,
    /// Embrayage demandé, dans [0, 1] : 1 débraye.
    pub clutch: f32,
    /// Seuil de l'ABS, s'il est actif.
    pub abs: Option<f32>,
    /// Le moteur tourne (ADR-176 D1). Arrêté, il ne donne aucun couple, le plancher de son régime est 0, et il ne
    /// garde que son frein moteur, que les roues lui rendent par l'embrayage.
    pub running: bool,
    /// Le facteur de couple que la température du moteur donne (ADR-214 D6), dans [0, 4] ; 1 sans température.
    pub power: f32,
}

/// Avance moteur et roues d'un sous-pas de `dt`. `engine_speed` est la vitesse du moteur, en rad/s ;
/// `wheels` suit l'ordre de `desc.wheels` ; `motors` porte les réserves que les moteurs électriques tirent et
/// remplissent. Rend `force_long` et `force_lat` moyennés sur le sous-pas, et la puissance de chaque moteur. Un
/// véhicule sans propulseur mené par l'arbre ; voir [`step_with_shaft`].
pub fn step(
    desc: &VehicleDesc,
    command: &DriveCommand,
    engine_speed: &mut f32,
    wheels: &mut [WheelDrive],
    motors: &mut Motors,
    dt: f32,
) {
    step_with_shaft(
        desc,
        command,
        engine_speed,
        wheels,
        motors,
        &mut Shaft::default(),
        dt,
    );
}

/// [`step`], et les propulseurs menés par l'arbre de sortie (ADR-204 D2, D3) : chacun est une charge sur l'arbre, après la
/// boîte et le pont, en parallèle des roues motrices. Sans roue motrice, l'arbre a sa propre vitesse, `shaft.speed`, et
/// l'inertie `shaft.inertia` ([`crate::thruster::SHAFT_INERTIA`] sans hélice qui en déclare, ADR-213 D4) ; avec, il tourne avec elles. Rend aussi la poussée moyenne de chacun dans `shaft.thrust`.
/// Sans propulseur mené par l'arbre, le pas est celui d'avant, au bit près.
pub fn step_with_shaft(
    desc: &VehicleDesc,
    command: &DriveCommand,
    engine_speed: &mut f32,
    wheels: &mut [WheelDrive],
    motors: &mut Motors,
    shaft: &mut Shaft,
    dt: f32,
) {
    let steps = micro_steps(dt);
    let h = dt / steps as f32;
    let e = &desc.engine;
    let direct = desc.transmission.kind == transmission_kind::DIRECT;
    let idle = e.idle_rpm / engine::RPM_PER_RAD_S;
    let max = e.max_rpm / engine::RPM_PER_RAD_S;
    // Une boîte directe n'a pas de ralenti à tenir : le moteur suit les roues jusqu'à l'arrêt. Un moteur arrêté non plus.
    let floor = if direct || !command.running {
        0.0
    } else {
        idle
    };
    let band = (LAUNCH_BAND * (max - idle)).max(f32::EPSILON);
    // Sans moteur à combustion, rien ne tourne ; un moteur arrêté d'un hybride ne se laisse pas entraîner, pour que
    // le véhicule roule à l'électricité seule (ADR-182 D3) ; celui d'un prolongateur n'entraîne jamais les roues, et son
    // régime appartient au prolongateur (D4). Un véhicule sans moteur électrique simule comme avant.
    let no_engine = desc.flags & vehicle_flags::NO_ENGINE != 0;
    let generating = desc.generator.is_some();
    let connected = !no_engine && !generating && (command.running || desc.motors.is_empty());
    let electric = !desc.motors.is_empty();
    let capacity = CLUTCH_CAPACITY * engine::peak_torque(&desc.torque_curve).max(e.braking_torque);
    let ratio = command.ratio;
    let efficiency = desc.transmission.efficiency;
    let engine_inertia = e.inertia.max(f32::EPSILON);
    // ADR-204 D3 : sans roue motrice, l'arbre des propulseurs a sa propre vitesse et sa propre inertie.
    let shafted = thruster::has_shaft(desc);
    let free_shaft = shafted && wheels.iter().all(|w| w.share <= 0.0);
    // L'inverse de l'inertie des roues ramenée au moteur : 1 / I_t = r² η Σ part² / I_roue.
    let mut wheel_inverse = wheels
        .iter()
        .zip(&desc.wheels)
        .map(|(w, spec)| w.share * w.share / inertia(spec))
        .sum::<f32>();
    if free_shaft {
        wheel_inverse += 1.0 / shaft.inertia.max(f32::EPSILON);
    }
    let reflected = ratio * ratio * efficiency * wheel_inverse;
    shaft.thrust = [0.0; ax_model::dm::vehicle::MAX_THRUSTERS];
    let rate = differential::coupling(&desc.differential, steps);
    for wheel in wheels.iter_mut() {
        wheel.force_long = 0.0;
        wheel.force_lat = 0.0;
    }
    // Ce dont la vitesse et la vitesse angulaire de chaque corps ont changé depuis le début du
    // sous-pas, au rang de sa première roue.
    let mut carried = [Motion::default(); MAX_WHEELS];
    count_lateral_need(desc, wheels, &carried, dt);
    for _ in 0..steps {
        let carrier: f32 = if free_shaft {
            shaft.speed
        } else {
            wheels.iter().map(|w| w.share * w.spin).sum()
        };
        let transmitted = ratio * carrier;
        let delta = *engine_speed - transmitted;
        let clutch_torque = if !connected || ratio == 0.0 || reflected <= 0.0 {
            0.0
        } else {
            let engaged = if direct {
                1.0
            } else {
                // Au clavier, l'embrayage reste automatique (D6) : engagé dès que la boîte tourne au
                // moins au ralenti, il patine en dessous selon le régime, et le moteur ne cale pas.
                let automatic = if transmitted.abs() >= idle {
                    1.0
                } else {
                    ((*engine_speed - idle) / band).clamp(0.0, 1.0)
                };
                automatic.min(1.0 - command.clutch.clamp(0.0, 1.0))
            };
            // Pas plus que ce qui annulerait l'écart en un micro-pas, roues libres.
            let bound = delta.abs() / (h * (1.0 / engine_inertia + reflected));
            sign(delta) * (engaged * capacity).min(bound)
        };
        let throttle = if command.running {
            command.throttle
        } else {
            0.0
        };
        if no_engine {
            *engine_speed = 0.0;
        } else if !generating {
            let torque = engine::torque_at_power(
                e,
                &desc.torque_curve,
                *engine_speed,
                throttle,
                command.power,
            );
            *engine_speed =
                (*engine_speed + (torque - clutch_torque) * h / engine_inertia).clamp(floor, max);
        }
        let mut output = clutch_torque * ratio * efficiency;
        let micro =
            electric.then(|| motors.micro_step(desc, command, wheels, carrier, free_shaft, h));
        if let Some(micro) = &micro {
            output += micro.shaft;
        }
        // ADR-204 D3 : l'arbre, après les roues dans l'ordre du pas — ses propulseurs prennent leur couple à la sortie.
        if shafted {
            let mut load = 0.0;
            for (rank, spec) in desc.thrusters.iter().enumerate() {
                if spec.drive != thruster_drive::SHAFT {
                    continue;
                }
                let (torque, thrust) = thruster::shaft_load(spec, shaft.pitch[rank], carrier);
                // ADR-214 D5 : l'air qui traverse un rotor en descente lui rend du couple, dans son sens de rotation.
                load += torque - shaft.drive[rank] * if carrier < 0.0 { -1.0 } else { 1.0 };
                shaft.thrust[rank] += thrust * h;
            }
            if free_shaft {
                shaft.speed += (output - load) * h / shaft.inertia.max(f32::EPSILON);
            } else {
                output -= load;
            }
        }
        // Gauss-Seidel : chaque roue voit ce que les précédentes ont déjà fait à son corps.
        for (index, (wheel, spec)) in wheels.iter_mut().zip(&desc.wheels).enumerate() {
            let body = usize::from(wheel.carrier).min(MAX_WHEELS - 1);
            let mut drive = output * wheel.share + wheel.torque;
            let mut regen = 0.0;
            if let Some(micro) = &micro {
                drive += micro.drive[index];
                regen = micro.regen[index];
            }
            let work = integrate(
                wheel,
                spec,
                drive,
                regen,
                command.abs,
                h,
                &mut carried[body],
            );
            if let Some(micro) = &micro {
                motors.recover(desc, micro, index, work);
            }
        }
        if rate > 0.0 {
            couple(wheels, rate);
        }
    }
    motors.finish(dt);
    if shafted && dt > 0.0 {
        for thrust in &mut shaft.thrust {
            *thrust /= dt;
        }
    }
    for wheel in wheels.iter_mut() {
        wheel.force_long /= dt;
    }
    resolve_lateral(wheels, &mut carried, dt);
}

/// Souplesse relative du pneu dans la résolution latérale : la diagonale de la matrice des contacts d'un corps, majorée
/// d'un millième (R-1075). Deux contacts jumeaux, même essieu et même droite, y ont des lignes égales : sans elle, la
/// matrice serait singulière, et la part de chacun indéterminée. Un contact retenu garde un millième de sa vitesse.
pub const LATERAL_COMPLIANCE: f32 = 1.0e-3;

/// La force latérale du sous-pas (R-1075) : les impulsions des contacts d'un même corps se résolvent **ensemble**, et la
/// solution ne dépend pas de l'ordre des roues. Chaque impulsion reste entre 0 et celle que le pneu donne sur le sous-pas
/// (`force_lat` accumulée) ; elle minimise `½·Pᵀ·K·P + vᵀ·P`, `K` la matrice dont `K_ij = r_i·r_j / M + (p_i × r_i)·I⁻¹·
/// (p_j × r_j)` dit de combien l'impulsion d'un contact change la vitesse latérale d'un autre, `v` leur vitesse latérale,
/// mouvement déjà reçu au sous-pas compris. À l'optimum, un contact dont le pneu n'est pas à sa borne s'arrête de côté,
/// aucun ne franchit la vitesse latérale nulle, aucun pneu ne pousse dans le sens où son contact glisse, et l'énergie ne
/// peut que baisser. Résolus l'un après l'autre, deux contacts que le roulis couple fortement (un deux-roues) se
/// partageaient l'impulsion selon leur rang : le premier servi la prenait presque toute (ADR-215, précisions).
fn resolve_lateral(wheels: &mut [WheelDrive], carried: &mut [Motion; MAX_WHEELS], dt: f32) {
    let mut wanted = [0.0f32; MAX_WHEELS];
    for (want, wheel) in wanted.iter_mut().zip(wheels.iter()) {
        *want = wheel.force_lat;
    }
    let impulses = solve_lateral(wheels, carried, &wanted);
    for (wheel, impulse) in wheels.iter_mut().zip(impulses) {
        wheel.force_lat = 0.0;
        if wheel.grounded {
            let slot = usize::from(wheel.carrier).min(MAX_WHEELS - 1);
            carried[slot].push(wheel, wheel.right, impulse);
            wheel.force_lat = impulse / dt;
        }
    }
}

/// Remplit `needed_lat`, la force latérale que chaque contact demande au sous-pas : celle qui l'arrêterait de côté, tous les
/// contacts d'un corps ensemble, bornée par ce que son pneu donnerait sans freiner ni pousser (R-1076). C'est la résolution
/// de R-1075 avant toute force longitudinale. Le cercle de friction la compte au lieu de la force du glissement d'essai :
/// celle-ci borne l'impulsion latérale, elle n'est pas exercée, et penché, un deux-roues en promettait trois fois plus
/// qu'il n'en exerçait (ADR-215, précision du 2026-12-26).
fn count_lateral_need(
    desc: &VehicleDesc,
    wheels: &mut [WheelDrive],
    carried: &[Motion; MAX_WHEELS],
    dt: f32,
) {
    let mut wanted = [0.0f32; MAX_WHEELS];
    for ((want, wheel), spec) in wanted.iter_mut().zip(wheels.iter()).zip(&desc.wheels) {
        if wheel.grounded {
            *want = tire::lateral_grip(spec, wheel.surface, wheel.load, wheel.slip_lat) * dt;
        }
    }
    let needed = solve_lateral(wheels, carried, &wanted);
    for (wheel, impulse) in wheels.iter_mut().zip(needed) {
        wheel.needed_lat = impulse / dt;
    }
}

/// Les impulsions latérales, au rang des roues, qui arrêtent ensemble de côté les contacts de chaque corps, chacune entre 0
/// et `wanted` ; 0 pour une roue en l'air.
fn solve_lateral(
    wheels: &[WheelDrive],
    carried: &[Motion; MAX_WHEELS],
    wanted: &[f32; MAX_WHEELS],
) -> [f32; MAX_WHEELS] {
    let count = wheels.len().min(MAX_WHEELS);
    let mut out = [0.0f32; MAX_WHEELS];
    for first in 0..count {
        let body = wheels[first].carrier;
        if wheels[..first].iter().any(|w| w.carrier == body) {
            continue;
        }
        let slot = usize::from(body).min(MAX_WHEELS - 1);
        let mut rank = [0usize; MAX_WHEELS];
        let mut n = 0;
        for (index, wheel) in wheels.iter().enumerate().take(count).skip(first) {
            if wheel.carrier == body && wheel.grounded {
                rank[n] = index;
                n += 1;
            }
        }
        if n == 0 {
            continue;
        }
        let mut system = BoxQp::new(n);
        for i in 0..n {
            let a = &wheels[rank[i]];
            let spread = a.carrier_inv_inertia * a.offset.cross(a.right);
            let mass = a.carrier_mass.max(f32::EPSILON);
            for j in i..n {
                let b = &wheels[rank[j]];
                let k = a.right.dot(b.right) / mass + b.offset.cross(b.right).dot(spread);
                system.a[i][j] = k;
                system.a[j][i] = k;
            }
            system.a[i][i] += LATERAL_COMPLIANCE * system.a[i][i];
            system.b[i] = a.lateral_speed + carried[slot].along(a, a.right);
            system.lo[i] = wanted[rank[i]].min(0.0);
            system.hi[i] = wanted[rank[i]].max(0.0);
        }
        let impulses = system.solve();
        for (&index, &impulse) in rank.iter().zip(&impulses).take(n) {
            out[index] = impulse;
        }
    }
    out
}

/// Ce dont le mouvement d'un corps a changé depuis le début du sous-pas.
#[derive(Debug, Clone, Copy, Default)]
struct Motion {
    /// Vitesse, en m/s.
    linear: Vec3,
    /// Vitesse angulaire, en rad/s.
    angular: Vec3,
}

impl Motion {
    /// Ce dont la vitesse du point de contact d'une roue a changé, le long de `direction`.
    fn along(&self, wheel: &WheelDrive, direction: Vec3) -> f32 {
        direction.dot(self.linear) + wheel.offset.cross(direction).dot(self.angular)
    }

    /// Une impulsion `impulse`, en N·s, le long de `direction` au point de contact d'une roue.
    fn push(&mut self, wheel: &WheelDrive, direction: Vec3, impulse: f32) {
        self.linear += direction * (impulse / wheel.carrier_mass.max(f32::EPSILON));
        self.angular += wheel.carrier_inv_inertia * wheel.offset.cross(direction) * impulse;
    }
}

/// L'inverse de la masse qu'un corps oppose à une impulsion le long de `direction` au point de contact
/// d'une roue : sa translation et sa rotation.
fn inverse_mass(wheel: &WheelDrive, direction: Vec3) -> f32 {
    let arm = wheel.offset.cross(direction);
    direction.length_squared() / wheel.carrier_mass.max(f32::EPSILON)
        + arm.dot(wheel.carrier_inv_inertia * arm)
}

/// L'inertie d'une roue, en kg·m² : un disque plein.
fn inertia(spec: &WheelDesc) -> f32 {
    0.5 * spec.mass * spec.radius * spec.radius
}

/// Un micro-pas d'une roue : couple d'entraînement, pneu, puis frein et récupération, dans la même intégration.
/// `carried` est ce dont le mouvement de son corps a déjà changé dans ce sous-pas ; sa force s'y
/// ajoute. Rend le travail, en joules, que le couple de récupération `regen` a pris à la rotation de la roue.
fn integrate(
    wheel: &mut WheelDrive,
    spec: &WheelDesc,
    drive: f32,
    regen: f32,
    abs: Option<f32>,
    h: f32,
    carried: &mut Motion,
) -> f32 {
    let inertia = inertia(spec);
    let surface_speed = wheel.spin * spec.radius;
    let mut brake = wheel.brake;
    let mut regen = regen;
    // La masse que le corps oppose à une force sur cette roue : sa translation et sa rotation.
    let body_mass = 1.0 / inverse_mass(wheel, wheel.tangent).max(f32::EPSILON);
    let (f_long, f_lat) = if wheel.grounded {
        let ground_speed = wheel.ground_speed + carried.along(wheel, wheel.tangent);
        let slip_speed = surface_speed - ground_speed;
        let slip = tire::slip_long(surface_speed, ground_speed);
        wheel.slip_long = slip;
        if abs.is_some_and(|threshold| brakes::abs_releases(threshold, surface_speed, ground_speed))
        {
            brake = 0.0;
            // Une roue qui bloque ne récupère pas non plus : la récupération la bloquerait.
            regen = 0.0;
        }
        let grip = tire::grip(spec, wheel.surface, wheel.load, slip, wheel.slip_lat);
        // ADR-159 D4 : la force ne fait franchir à aucun des deux la vitesse de l'autre. Une roue
        // libre ne transmet que ce que sa propre inertie retient ; tenue par son frein, elle transmet
        // en plus le couple du frein, moins ce que le corps recule pendant ce temps, jusqu'à arrêter
        // sur elle le corps qui la porte.
        let wheel_mass = 0.5 * spec.mass;
        let reduced = wheel_mass * body_mass / (wheel_mass + body_mass);
        let held = brake + wheel.hold + regen;
        let bound = (reduced * slip_speed.abs() / h + held / spec.radius * reduced / wheel_mass)
            .min(body_mass * slip_speed.abs() / h);
        // R-1076 : le cercle de friction porte sur ce que le pneu exerce, pas sur ce que ses glissements promettent.
        let force = grip.combine(grip.long.clamp(-bound, bound), wheel.needed_lat);
        (force.long, force.lat)
    } else {
        wheel.slip_long = 0.0;
        wheel.spin *= (1.0 - AIR_SPIN_DRAG * h).max(0.0);
        (0.0, 0.0)
    };
    let free = wheel.spin + (drive - f_long * spec.radius) * h / inertia;
    // Le frein ramène la roue vers l'arrêt, sans la faire repartir dans l'autre sens ; la récupération avec lui.
    let held = brake + wheel.hold + regen;
    let stop = held * h / inertia;
    wheel.spin = if free.abs() <= stop {
        0.0
    } else {
        free - stop * sign(free)
    };
    if wheel.grounded {
        carried.push(wheel, wheel.tangent, f_long * h);
    }
    wheel.force_long += f_long * h;
    wheel.force_lat += f_lat * h;
    if regen > 0.0 {
        // L'énergie de rotation que le freinage a prise, à la part de la récupération dans ce freinage.
        let before = free.abs();
        let after = wheel.spin.abs();
        0.5 * inertia * (before - after) * (before + after) * (regen / held)
    } else {
        0.0
    }
}

/// Rapproche la vitesse de chaque roue motrice de la moyenne de son groupe, de la part `rate` de
/// l'écart : leur somme est conservée.
fn couple(wheels: &mut [WheelDrive], rate: f32) {
    for first in 0..wheels.len() {
        let group = wheels[first].group;
        if group == NONE_U16 || wheels[..first].iter().any(|w| w.group == group) {
            continue;
        }
        let (sum, count) = wheels[first..]
            .iter()
            .filter(|w| w.group == group)
            .fold((0.0, 0.0), |(s, n), w| (s + w.spin, n + 1.0));
        let mean = sum / count;
        for wheel in wheels[first..].iter_mut().filter(|w| w.group == group) {
            wheel.spin += (mean - wheel.spin) * rate;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests_support::vehicule;
    use ax_model::dm::vehicle::{differential_kind, vehicle_flags};

    const DT: f32 = 1.0 / 60.0;
    const GRAVITE: f32 = 9.81;
    /// Masse du véhicule d'essai, en kg.
    const MASSE: f32 = 1600.0;

    /// Une roue au sol, chargée de son quart du véhicule.
    fn au_sol() -> WheelDrive {
        WheelDrive {
            grounded: true,
            load: MASSE / 4.0 * GRAVITE,
            surface: 1.0,
            tangent: Vec3::NEG_Z,
            right: Vec3::X,
            carrier_mass: MASSE,
            carrier_inv_inertia: Mat3::ZERO,
            carrier: 0,
            group: NONE_U16,
            ..WheelDrive::default()
        }
    }

    /// Le véhicule d'essai, roues arrière motrices.
    fn quatre_roues() -> [WheelDrive; 4] {
        let mut roues = [au_sol(); 4];
        roues[2].share = 0.5;
        roues[3].share = 0.5;
        roues
    }

    fn commande(ratio: f32, throttle: f32) -> DriveCommand {
        DriveCommand {
            brake: 0.0,
            ratio,
            throttle,
            clutch: 0.0,
            abs: None,
            running: true,
            power: 1.0,
        }
    }

    /// Un sous-pas où le véhicule avance : chaque roue repart de la vitesse moyenne de son point de
    /// contact, que les quatre forces font évoluer ensemble.
    fn rouler(
        v: &VehicleDesc,
        c: &DriveCommand,
        moteur: &mut f32,
        roues: &mut [WheelDrive; 4],
        vitesse: &mut f32,
    ) {
        for roue in roues.iter_mut() {
            roue.ground_speed = *vitesse;
        }
        step(v, c, moteur, roues, &mut Motors::default(), DT);
        *vitesse += roues.iter().map(|r| r.force_long).sum::<f32>() * DT / MASSE;
    }

    #[test]
    fn le_micro_pas_divise_le_sous_pas() {
        assert_eq!(micro_steps(DT), 12);
        assert_eq!(micro_steps(1.0 / 20.0), 36);
        assert_eq!(micro_steps(0.0), 1);
        assert_eq!(micro_steps(f32::NAN), 1);
    }

    #[test]
    fn adr159_d6_le_moteur_ne_cale_pas_et_ne_passe_pas_son_regime_maximal() {
        let v = vehicule();
        let mut moteur = 0.0;
        let mut roues = quatre_roues();
        step(
            &v,
            &commande(0.0, 0.0),
            &mut moteur,
            &mut roues,
            &mut Motors::default(),
            DT,
        );
        assert!(
            (moteur * engine::RPM_PER_RAD_S - 800.0).abs() < 1.0,
            "au ralenti"
        );
        for _ in 0..600 {
            step(
                &v,
                &commande(0.0, 1.0),
                &mut moteur,
                &mut roues,
                &mut Motors::default(),
                DT,
            );
        }
        assert!(
            (moteur * engine::RPM_PER_RAD_S - 7000.0).abs() < 1.0,
            "coupé au régime maximal"
        );
        // Première engagée, roues tenues à l'arrêt par le frein : il ne cale pas.
        for roue in roues.iter_mut() {
            roue.hold = 1.0e5;
        }
        for _ in 0..120 {
            step(
                &v,
                &commande(13.0, 0.0),
                &mut moteur,
                &mut roues,
                &mut Motors::default(),
                DT,
            );
        }
        assert!(moteur * engine::RPM_PER_RAD_S >= 799.0);
        assert!(roues.iter().all(|r| r.spin == 0.0));
    }

    #[test]
    fn le_couple_passe_par_l_embrayage_et_fait_avancer() {
        let v = vehicule();
        let mut moteur = 800.0 / engine::RPM_PER_RAD_S;
        let mut roues = quatre_roues();
        let mut vitesse = 0.0;
        let premiere = 3.5 * 3.7;
        // À mi-accélérateur : en première, le plein couple dépasserait l'adhérence de l'arrière.
        for _ in 0..120 {
            rouler(
                &v,
                &commande(premiere, 0.5),
                &mut moteur,
                &mut roues,
                &mut vitesse,
            );
        }
        assert!(vitesse > 2.0, "il démarre : {vitesse}");
        // L'embrayage est engagé : le moteur tourne à la vitesse que la boîte lui impose, à l'écart près
        // qui fait passer son couple sous la borne de non-inversion, `T · h · (1/I_moteur + 1/I_roues)` :
        // environ 7 rad/s ici, 6 % (calcul).
        let impose = premiere * 0.5 * (roues[2].spin + roues[3].spin);
        assert!(
            (moteur - impose).abs() < 0.1 * impose,
            "moteur {moteur}, boîte {impose}"
        );
        assert!(roues[0].spin > 0.0, "les roues libres suivent le sol");
        // Glissement de la roue motrice : celui d'un pneu qui tire, sous son pic.
        assert!(
            roues[2].slip_long > 0.0 && roues[2].slip_long < 0.12,
            "{}",
            roues[2].slip_long
        );
    }

    #[test]
    fn adr159_d4_le_frein_ramene_la_roue_a_l_arret_sans_l_inverser() {
        let v = vehicule();
        let mut moteur = 0.0;
        let mut roue = [au_sol()];
        roue[0].spin = 2.0;
        roue[0].ground_speed = 0.0;
        roue[0].grounded = false;
        roue[0].brake = 3000.0;
        let mut v1 = v.clone();
        v1.wheels.truncate(1);
        step(
            &v1,
            &commande(0.0, 0.0),
            &mut moteur,
            &mut roue,
            &mut Motors::default(),
            DT,
        );
        assert_eq!(roue[0].spin, 0.0);
        step(
            &v1,
            &commande(0.0, 0.0),
            &mut moteur,
            &mut roue,
            &mut Motors::default(),
            DT,
        );
        assert_eq!(roue[0].spin, 0.0, "il ne repart pas");
    }

    #[test]
    fn adr159_d4_les_roues_freinees_tiennent_tout_le_vehicule_contre_la_gravite() {
        // Sur une pente, la gravité du sous-pas amène 0,03 m/s ; les deux roues arrière, freinées,
        // doivent la reprendre pour tout le véhicule, les roues avant restant libres.
        let v = vehicule();
        let mut moteur = 0.0;
        let mut roues = [au_sol(); 4];
        for roue in roues.iter_mut() {
            roue.ground_speed = 0.03;
        }
        roues[2].hold = 4000.0;
        roues[3].hold = 4000.0;
        step(
            &v,
            &commande(0.0, 0.0),
            &mut moteur,
            &mut roues,
            &mut Motors::default(),
            DT,
        );
        assert_eq!((roues[2].spin, roues[3].spin), (0.0, 0.0));
        let tenu: f32 = roues.iter().map(|r| r.force_long).sum();
        let attendu = -0.03 * MASSE / DT;
        assert!(
            (tenu - attendu).abs() < 0.01 * attendu.abs(),
            "{tenu} au lieu de {attendu}"
        );
    }

    #[test]
    fn adr159_d4_une_roue_freinee_tient_son_corps_contre_la_gravite() {
        // Une roue seule, freinée, qui porte tout son corps sur une pente : le pneu reprend toute la
        // vitesse que la gravité du sous-pas lui amène, la roue restant à l'arrêt.
        let mut v = vehicule();
        v.wheels.truncate(1);
        let mut moteur = 0.0;
        let mut roue = [au_sol()];
        roue[0].load = MASSE * GRAVITE;
        roue[0].hold = 4000.0;
        roue[0].ground_speed = 0.03;
        step(
            &v,
            &commande(0.0, 0.0),
            &mut moteur,
            &mut roue,
            &mut Motors::default(),
            DT,
        );
        assert_eq!(roue[0].spin, 0.0);
        let attendu = -0.03 * MASSE / DT;
        assert!(
            (roue[0].force_long - attendu).abs() < 0.01 * attendu.abs(),
            "{} au lieu de {attendu}",
            roue[0].force_long
        );
        // Sans frein, la roue libre ne retient presque rien : elle se met à rouler.
        let mut libre = [au_sol()];
        libre[0].ground_speed = 0.03;
        step(
            &v,
            &commande(0.0, 0.0),
            &mut moteur,
            &mut libre,
            &mut Motors::default(),
            DT,
        );
        assert!(libre[0].force_long.abs() < 0.1 * attendu.abs());
        assert!(libre[0].spin > 0.0);
    }

    #[test]
    fn r1090_l_abs_garde_la_roue_sous_son_seuil() {
        let v = vehicule();
        let freiner = |abs: Option<f32>| {
            let mut moteur = 800.0 / engine::RPM_PER_RAD_S;
            let mut roues = [au_sol(); 4];
            let mut vitesse = 20.0;
            for roue in roues.iter_mut() {
                roue.spin = 20.0 / 0.35;
                roue.brake = 5000.0;
            }
            let c = DriveCommand {
                brake: 0.0,
                abs,
                ..commande(0.0, 0.0)
            };
            let mut pire: f32 = 0.0;
            for _ in 0..60 {
                rouler(&v, &c, &mut moteur, &mut roues, &mut vitesse);
                pire = pire.min(roues[0].slip_long);
            }
            (vitesse, pire)
        };
        let (bloque, glissement_bloque) = freiner(None);
        let (abs, glissement_abs) = freiner(Some(0.15));
        assert!(
            glissement_bloque < -0.9,
            "roue bloquée : {glissement_bloque}"
        );
        assert!(glissement_abs > -0.3, "ABS : {glissement_abs}");
        assert!(abs < bloque, "l'ABS freine mieux : {abs} contre {bloque}");
    }

    #[test]
    fn deux_roues_symetriques_tirent_autant_l_une_que_l_autre() {
        // Deux roues motrices de part et d'autre d'un corps qui tourne : l'ordre où le pas les prend ne
        // laisse entre elles que l'écart d'un micro-pas de Gauss-Seidel, `f·h·K`, sous 0,1 %.
        let v = vehicule();
        let mut moteur = 2000.0 / engine::RPM_PER_RAD_S;
        let mut roues = quatre_roues();
        let inertie = Mat3::from_diagonal(Vec3::new(1.0 / 900.0, 1.0 / 1400.0, 1.0 / 500.0));
        for (roue, (x, z)) in
            roues
                .iter_mut()
                .zip([(-0.8, -1.4), (0.8, -1.4), (-0.8, 1.4), (0.8, 1.4)])
        {
            roue.offset = Vec3::new(x, -0.5, z);
            roue.carrier_inv_inertia = inertie;
            roue.ground_speed = 5.0;
            roue.spin = 5.0 / 0.35;
        }
        step(
            &v,
            &commande(13.0, 1.0),
            &mut moteur,
            &mut roues,
            &mut Motors::default(),
            DT,
        );
        let (gauche, droite) = (roues[2].force_long, roues[3].force_long);
        assert!(gauche > 100.0, "elles tirent : {gauche}");
        assert!(
            (gauche - droite).abs() < 1e-3 * gauche,
            "gauche {gauche}, droite {droite}"
        );
    }

    /// Les deux contacts d'un deux-roues d'essai (250 kg, cadre de 0,4 × 0,6 × 2 m), à 0,95 m sous le centre de masse,
    /// l'avant à 0,7 m devant : le roulis couple leurs vitesses latérales à 88 %. `avant` et `arriere` disent leur
    /// vitesse latérale et la force que leur pneu donne.
    fn contacts_d_un_deux_roues(avant: (f32, f32), arriere: (f32, f32)) -> [WheelDrive; 2] {
        let inertie = Mat3::from_diagonal(Vec3::new(
            12.0 / (250.0 * (0.36 + 4.0)),
            12.0 / (250.0 * (0.16 + 4.0)),
            12.0 / (250.0 * (0.16 + 0.36)),
        ));
        [(-0.7, avant), (0.7, arriere)].map(|(z, (vitesse, force))| WheelDrive {
            offset: Vec3::new(0.0, -0.95, z),
            carrier_mass: 250.0,
            carrier_inv_inertia: inertie,
            lateral_speed: vitesse,
            force_lat: force * DT,
            ..au_sol()
        })
    }

    /// La résolution latérale seule, les roues dans l'ordre donné ; rend la force et la vitesse latérale finale de chacune.
    fn resoudre(mut roues: [WheelDrive; 2]) -> [(f32, f32); 2] {
        let mut porte = [Motion::default(); MAX_WHEELS];
        resolve_lateral(&mut roues, &mut porte, DT);
        roues.map(|r| (r.force_lat, r.lateral_speed + porte[0].along(&r, r.right)))
    }

    #[test]
    fn r1075_la_force_laterale_ne_depend_pas_de_l_ordre_des_roues() {
        // Les deux contacts glissent vers la droite, à la même vitesse ; chaque pneu, raide, voudrait bien plus que ce qui
        // les arrête. L'un après l'autre, l'avant prenait 88 % de l'impulsion.
        let avant = (0.3, -3000.0);
        let arriere = (0.3, -2500.0);
        let direct = resoudre(contacts_d_un_deux_roues(avant, arriere));
        let [b, a] = contacts_d_un_deux_roues(avant, arriere);
        let inverse = resoudre([a, b]);
        let (inverse_avant, inverse_arriere) = (inverse[1], inverse[0]);
        for ((f, _), (g, _)) in [(direct[0], inverse_avant), (direct[1], inverse_arriere)] {
            assert!(
                (f - g).abs() < 1e-3 * f.abs().max(1.0),
                "{direct:?} contre {inverse:?}"
            );
        }
        // Les deux contacts s'arrêtent de côté (au millième de souplesse près), sans franchir zéro, et l'impulsion se
        // partage : le premier servi ne la prend plus toute.
        for (force, vitesse) in direct {
            assert!(force < 0.0, "le pneu retient : {force}");
            assert!(
                (0.0..1e-2 * 0.3).contains(&vitesse),
                "vitesse finale {vitesse}"
            );
        }
        let part = direct[0].0 / (direct[0].0 + direct[1].0);
        assert!((0.3..0.7).contains(&part), "part de l'avant : {part}");
    }

    #[test]
    fn r1075_aucun_pneu_ne_pousse_dans_le_sens_ou_son_contact_glisse_et_l_energie_baisse() {
        // L'arrière glisse à gauche et son pneu pousse à droite ; l'avant glisse à droite et son pneu ne peut donner que
        // 200 N. Résolus ensemble, aucun contact ne franchit zéro, et l'énergie latérale ne monte pas.
        let roues = contacts_d_un_deux_roues((0.2, -200.0), (-0.1, 4000.0));
        let fin = resoudre(roues);
        assert!((-200.0 - 1e-3..=0.0).contains(&fin[0].0), "{fin:?}");
        assert!(fin[1].0 >= 0.0, "{fin:?}");
        assert!(
            fin[0].1 >= -1e-6 && fin[1].1 <= 1e-6,
            "aucun contact ne franchit zéro : {fin:?}"
        );
        // ΔE = vᵀ·P + ½·Pᵀ·K·P = ½·(v + v')ᵀ·P, en impulsions.
        let travail: f32 = roues
            .iter()
            .zip(fin)
            .map(|(r, (force, apres))| 0.5 * (r.lateral_speed + apres) * force * DT)
            .sum();
        assert!(
            travail <= 1e-6,
            "l'énergie ne peut que baisser : {travail} J"
        );
    }

    #[test]
    fn t328_bloque_la_roue_en_l_air_ne_prend_pas_tout_le_couple() {
        let pousser = |kind: u8| {
            let mut v = vehicule();
            v.differential.kind = kind;
            let mut moteur = 800.0 / engine::RPM_PER_RAD_S;
            let mut roues = quatre_roues();
            roues[3].grounded = false;
            for (roue, groupe) in roues.iter_mut().zip([NONE_U16, NONE_U16, 0, 0]) {
                roue.group = groupe;
            }
            let mut vitesse = 0.0;
            for _ in 0..60 {
                rouler(
                    &v,
                    &commande(13.0, 1.0),
                    &mut moteur,
                    &mut roues,
                    &mut vitesse,
                );
            }
            (vitesse, roues[3].spin)
        };
        let (libre, en_l_air_libre) = pousser(differential_kind::OPEN);
        let (bloque, en_l_air_bloque) = pousser(differential_kind::LOCKED);
        assert!(bloque > 2.0 * libre, "bloqué {bloque}, libre {libre}");
        assert!(en_l_air_bloque < en_l_air_libre);
    }

    #[test]
    fn la_boite_directe_suit_les_roues_jusqu_a_l_arret() {
        let mut v = vehicule();
        v.transmission.kind = transmission_kind::DIRECT;
        v.flags = vehicle_flags::POWERTRAIN;
        // Un moteur électrique : son couple ne s'annule pas à l'arrêt.
        v.torque_curve = vec![[0.0, 200.0], [6000.0, 120.0]];
        let mut moteur = 0.0;
        let mut roues = quatre_roues();
        let mut vitesse = 0.0;
        for _ in 0..30 {
            rouler(
                &v,
                &commande(3.7, 0.0),
                &mut moteur,
                &mut roues,
                &mut vitesse,
            );
        }
        assert!(
            moteur.abs() < 1e-3 && vitesse.abs() < 1e-3,
            "rien ne bouge sans accélérateur"
        );
        for _ in 0..60 {
            rouler(
                &v,
                &commande(3.7, 1.0),
                &mut moteur,
                &mut roues,
                &mut vitesse,
            );
        }
        assert!(vitesse > 1.0);
    }

    #[test]
    fn adr204_d2_un_propulseur_d_arbre_prend_son_couple_aux_roues_motrices_d_un_amphibie() {
        use ax_model::dm::vehicle::{ThrusterDesc, NO_STORE};
        // Roues en l'air, première engagée, pied au plancher : avec un ventilateur sur l'arbre, les roues motrices
        // reçoivent moins de couple, et le ventilateur pousse.
        let mut v = vehicule();
        let sans = {
            let mut moteur = 0.0;
            let mut roues = quatre_roues();
            for roue in roues.iter_mut() {
                roue.grounded = false;
            }
            for _ in 0..120 {
                step(
                    &v,
                    &commande(10.0, 1.0),
                    &mut moteur,
                    &mut roues,
                    &mut Motors::default(),
                    DT,
                );
            }
            roues[2].spin
        };
        v.thrusters = vec![ThrusterDesc {
            node: 0,
            drive: thruster_drive::SHAFT,
            store: NO_STORE,
            flags: 0,
            axis: [0.0, 0.0, -1.0],
            max_thrust: 3000.0,
            reverse: 0.5,
            response: 0.0,
            max_torque: 400.0,
            shaft_rpm: 300.0,
            consumption: Vec::new(),
        }];
        let mut moteur = 0.0;
        let mut roues = quatre_roues();
        for roue in roues.iter_mut() {
            roue.grounded = false;
        }
        let mut arbre = Shaft::default();
        arbre.pitch[0] = 1.0;
        for _ in 0..120 {
            step_with_shaft(
                &v,
                &commande(10.0, 1.0),
                &mut moteur,
                &mut roues,
                &mut Motors::default(),
                &mut arbre,
                DT,
            );
        }
        assert!(
            roues[2].spin < 0.9 * sans,
            "la charge du ventilateur retient les roues motrices : {} contre {sans}",
            roues[2].spin
        );
        assert!(arbre.thrust[0] > 0.0, "il pousse : {}", arbre.thrust[0]);
        assert_eq!(
            arbre.speed, 0.0,
            "avec des roues motrices, l'arbre tourne avec elles"
        );
    }
}
