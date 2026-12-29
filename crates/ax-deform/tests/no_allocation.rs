//! T-1390 — aucune allocation dans la boucle chaude une fois échauffée (R-1290, T-816). Un essai par processus : le
//! compteur voit tout ce que le processus alloue.
#![allow(unsafe_code)]

mod support;

use ax_deform::{Clock, DeformLevel, DeformStore, Serial};
use ax_det::QuantizedImpact;
use std::alloc::{GlobalAlloc, Layout, System};
use std::sync::atomic::{AtomicUsize, Ordering};
use support::*;

struct Counting;

static COUNT: AtomicUsize = AtomicUsize::new(0);

// SAFETY: délègue tout à `System`, et ne fait que compter.
unsafe impl GlobalAlloc for Counting {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        COUNT.fetch_add(1, Ordering::Relaxed);
        unsafe { System.alloc(layout) }
    }

    unsafe fn dealloc(&self, ptr: *mut u8, layout: Layout) {
        unsafe { System.dealloc(ptr, layout) }
    }

    unsafe fn realloc(&self, ptr: *mut u8, layout: Layout, size: usize) -> *mut u8 {
        COUNT.fetch_add(1, Ordering::Relaxed);
        unsafe { System.realloc(ptr, layout, size) }
    }
}

#[global_allocator]
static GLOBAL: Counting = Counting;

/// Joue les ticks de `from` à `to` : un choc par voiture, un pas, les pages.
fn play(
    store: &mut DeformStore,
    impacts: &[Vec<QuantizedImpact>; 2],
    pages: &mut Vec<u8>,
    from: usize,
    to: usize,
) {
    for (a, b) in impacts[0][from..to].iter().zip(&impacts[1][from..to]) {
        assert!(store.queue(handle(0), *a) && store.queue(handle(1), *b));
        store.step(Clock::Simulation, 0.05, None, &Serial);
        pages.clear();
        store.write_pages(256, pages);
    }
}

#[test]
fn t1390_la_boucle_chaude_n_alloue_plus_apres_echauffement() {
    let mut store = store_of(settings(true), 2);
    store.set_level(DeformLevel::Ultra);
    let impacts = [crash(40, 400), crash(41, 400)];
    let mut pages = Vec::with_capacity(4 << 20);
    // L'échauffement joue tout l'accident : l'arène et les tampons atteignent leur plus haut.
    play(&mut store, &impacts, &mut pages, 0, 400);
    for car in 0..2 {
        store.declare(handle(car), support::car(), Clock::Simulation);
    }
    // Les mêmes voitures neuves : leurs champs se créent aux premiers chocs, puis plus rien ne s'alloue.
    play(&mut store, &impacts, &mut pages, 0, 60);
    let before = COUNT.load(Ordering::Relaxed);
    play(&mut store, &impacts, &mut pages, 60, 400);
    assert_eq!(COUNT.load(Ordering::Relaxed) - before, 0);
}
