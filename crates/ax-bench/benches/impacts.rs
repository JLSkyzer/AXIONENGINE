//! B-18 — solveur d'impacts : impacts par seconde, coût par impact, passage à l'échelle (PARTIE 30.2).
//!
//! `exterieurs` mesure l'étape 7 du pas seule, sur N impacts mis en attente et répartis sur une assembly par tranche de 16.
//! `contacts` mesure un tick entier de N caisses qui glissent, solveur éteint puis allumé : l'écart est ce que coûte le
//! relevé du travail des contacts à chaque sous-pas, avec leur résolution.

// La fonction d'entree du harnais est generee par `criterion_group!` : elle ne
// peut pas porter de documentation de notre part.
#![allow(missing_docs)]

use ax_bench::cases::impacts::{exterieurs, monde, monde_dommage, CAISSES, IMPACTS, TICK};
use ax_math::Vec3;
use ax_physics::Stage;
use criterion::{black_box, criterion_group, criterion_main, BenchmarkId, Criterion, Throughput};
use std::time::Duration;

fn bench_impacts(c: &mut Criterion) {
    let mut group = c.benchmark_group("B-18/exterieurs");
    for count in IMPACTS {
        let (mut world, _) = monde(count.div_ceil(16), 0.0, true);
        let impacts = exterieurs(count);
        group.throughput(Throughput::Elements(u64::from(count)));
        group.bench_function(BenchmarkId::from_parameter(count), |b| {
            b.iter_custom(|iterations| {
                let mut total = Duration::ZERO;
                for _ in 0..iterations {
                    for impact in &impacts {
                        world.queue_external_impact(*impact);
                    }
                    world.advance(TICK);
                    total += Duration::from_nanos(world.stage_duration(Stage::Impacts));
                    assert_eq!(black_box(world.take_impacts()).0.len(), count as usize);
                }
                total
            });
        });
    }
    group.finish();

    // L'étape 8 seule, sur les mêmes N impacts : ce que C-35 coûte à ce plafond, face à `budgets.damage_ns_per_tick`.
    let mut group = c.benchmark_group("B-18/dommage");
    for count in IMPACTS {
        let mut world = monde_dommage(count.div_ceil(16));
        let impacts = exterieurs(count);
        group.throughput(Throughput::Elements(u64::from(count)));
        group.bench_function(BenchmarkId::from_parameter(count), |b| {
            b.iter_custom(|iterations| {
                let mut total = Duration::ZERO;
                for _ in 0..iterations {
                    for impact in &impacts {
                        world.queue_external_impact(*impact);
                    }
                    world.advance(TICK);
                    total += Duration::from_nanos(world.stage_duration(Stage::Damage));
                    let (_, counters) = world.take_damage();
                    assert_eq!(black_box(counters.processed), count);
                    world.take_impacts();
                }
                total
            });
        });
    }
    group.finish();

    let mut group = c.benchmark_group("B-18/contacts");
    for count in CAISSES {
        for (nom, enabled) in [("eteint", false), ("allume", true)] {
            let (mut world, ids) = monde(count, -9.81, enabled);
            group.throughput(Throughput::Elements(u64::from(count)));
            group.bench_function(BenchmarkId::new(nom, count), |b| {
                let mut sens = 1.0f32;
                b.iter(|| {
                    // Un coup alterné garde chaque caisse éveillée et en glissement.
                    sens = -sens;
                    for id in &ids {
                        world.apply_impulse(
                            *id,
                            Vec3::new(sens * 2000.0, 0.0, 0.0),
                            Vec3::ZERO,
                            true,
                        );
                    }
                    world.advance(TICK);
                    black_box(world.take_impacts());
                });
            });
        }
    }
    group.finish();
}

criterion_group!(benches, bench_impacts);
criterion_main!(benches);
