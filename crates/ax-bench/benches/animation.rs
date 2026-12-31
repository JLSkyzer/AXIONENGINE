//! B-05 — animation : échantillonnage par assembly et par bone (PARTIE 30.2).
//!
//! On mesure [`Animator::evaluate`] sur une instance qui joue, sur sa couche de base, un clip en boucle dont chaque
//! node porte trois pistes linéaires — translation, rotation, échelle. Le temps avance d'une image de 60 Hz à chaque
//! itération : les curseurs travaillent comme en jeu. La plus grande taille tient sous le plafond de 256 pistes
//! actives (R-200). La propagation du graphe, étape suivante, est B-02.

// La fonction d'entree du harnais est generee par `criterion_group!` : elle ne
// peut pas porter de documentation de notre part.
#![allow(missing_docs)]

use ax_anim::{Animator, ClipLibrary};
use ax_model::dm::animation::{animation_flags, channel, interp, AnimationDesc, TrackDesc};
use ax_model::dm::geometry::Transform;
use ax_model::dm::scene::name_hash;
use criterion::{black_box, criterion_group, criterion_main, BenchmarkId, Criterion, Throughput};

/// Bones d'une instance ; 85 × 3 = 255 pistes.
const BONES: [u32; 3] = [16, 64, 85];
/// Clés d'une piste, sur une seconde.
const KEYS: u32 = 30;

fn library(bones: u32) -> ClipLibrary {
    let mut tracks = Vec::new();
    let mut keys = Vec::new();
    for node in 0..bones {
        for canal in [channel::TRANSLATION, channel::ROTATION, channel::SCALE] {
            let key_offset = keys.len() as u32;
            for key in 0..KEYS {
                let time = key as f32 / (KEYS - 1) as f32;
                keys.push(time);
                match canal {
                    channel::ROTATION => {
                        // Un quaternion unitaire autour de z, sans fonction transcendante.
                        let z = time * 0.5;
                        let inverse = 1.0 / (1.0 + z * z).sqrt();
                        keys.extend([0.0, 0.0, z * inverse, inverse]);
                    }
                    channel::SCALE => keys.extend([1.0 + time, 1.0, 1.0]),
                    _ => keys.extend([time, 0.0, 0.0]),
                }
            }
            tracks.push(TrackDesc {
                target_node: node,
                channel: canal,
                interp: interp::LINEAR,
                _pad: [0; 2],
                key_offset,
                key_count: KEYS,
            });
        }
    }
    let animation = AnimationDesc {
        name_hash: name_hash("b05"),
        duration: 1.0,
        track_offset: 0,
        track_count: tracks.len() as u32,
        flags: animation_flags::LOOP,
    };
    ClipLibrary::new(
        vec![animation],
        vec!["b05".to_owned()],
        tracks,
        keys,
        bones as usize,
    )
    .expect("bibliotheque valide")
}

fn bench_animation(c: &mut Criterion) {
    ax_bench::full_speed::request();
    let mut group = c.benchmark_group("B-05/echantillonnage");
    for bones in BONES {
        let library = library(bones);
        let rest = vec![Transform::identity(); bones as usize];
        let mut pose = rest.clone();
        let mut animator = Animator::new(bones as usize);
        animator
            .play(&library, 0, 0, 1.0, 0.0, 0.0)
            .expect("clip joue");
        let mut now = 0.0_f64;
        group.throughput(Throughput::Elements(u64::from(bones)));
        group.bench_function(BenchmarkId::from_parameter(bones), |b| {
            b.iter(|| {
                now += 1.0 / 60.0;
                animator.evaluate(&library, &rest, black_box(now), &mut pose);
                black_box(&pose);
            });
        });
    }
    group.finish();
}

criterion_group!(benches, bench_animation);
criterion_main!(benches);
