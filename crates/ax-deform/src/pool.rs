//! Les tâches du champ sur le pool de jobs (C-12).

use crate::task::{Runner, Task};
use ax_jobs::{JobKind, JobSystem};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex, PoisonError};

/// Le pool de jobs d'une session, vu par le champ.
///
/// Le thread appelant prend des tâches comme les workers : un pool occupé ailleurs — une compilation d'asset — ne le fait
/// jamais attendre plus que la fin d'une tâche déjà commencée.
#[derive(Debug)]
pub struct Pool<'a>(pub &'a JobSystem);

/// Une manche de tâches partagée.
struct Round {
    tasks: Vec<Mutex<Option<Task>>>,
    next: AtomicUsize,
    finished: Mutex<usize>,
    changed: Condvar,
}

/// Compte une tâche finie, même si elle a paniqué : l'appelant n'attend pas pour rien.
struct Finish<'a>(&'a Round);

impl Drop for Finish<'_> {
    fn drop(&mut self) {
        *self
            .0
            .finished
            .lock()
            .unwrap_or_else(PoisonError::into_inner) += 1;
        self.0.changed.notify_all();
    }
}

impl Round {
    fn work(&self) {
        while let Some(slot) = self.tasks.get(self.next.fetch_add(1, Ordering::Relaxed)) {
            let _finish = Finish(self);
            let task = slot.lock().unwrap_or_else(PoisonError::into_inner).take();
            if let Some(mut task) = task {
                task.execute();
                *slot.lock().unwrap_or_else(PoisonError::into_inner) = Some(task);
            }
        }
    }
}

impl Runner for Pool<'_> {
    fn width(&self) -> usize {
        self.0.workers() + 1
    }

    fn run(&self, tasks: &mut Vec<Task>) {
        if let [task] = tasks.as_mut_slice() {
            task.execute();
            return;
        }
        let count = tasks.len();
        let round = Arc::new(Round {
            tasks: tasks.drain(..).map(|t| Mutex::new(Some(t))).collect(),
            next: AtomicUsize::new(0),
            finished: Mutex::new(0),
            changed: Condvar::new(),
        });
        for _ in 1..count.min(self.0.workers() + 1) {
            let round = Arc::clone(&round);
            // Le résultat est dans la manche ; le jeton du travail ne sert à rien.
            drop(self.0.submit(JobKind::Deform, move |_| round.work()));
        }
        round.work();
        let mut finished = round
            .finished
            .lock()
            .unwrap_or_else(PoisonError::into_inner);
        while *finished < count {
            finished = round
                .changed
                .wait(finished)
                .unwrap_or_else(PoisonError::into_inner);
        }
        drop(finished);
        // Une tâche qui a paniqué manque : le magasin le voit et s'arrête (R-310).
        tasks.extend(
            round
                .tasks
                .iter()
                .filter_map(|slot| slot.lock().unwrap_or_else(PoisonError::into_inner).take()),
        );
    }
}
