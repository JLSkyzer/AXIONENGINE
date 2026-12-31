//! Une manche de tâches semblables, partagée entre l'appelant et les workers.

use crate::kind::JobKind;
use crate::system::JobSystem;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex, PoisonError};

/// Une manche de tâches.
struct Round<T> {
    tasks: Vec<Mutex<Option<T>>>,
    work: fn(&mut T),
    next: AtomicUsize,
    finished: Mutex<usize>,
    changed: Condvar,
}

/// Compte une tâche finie, même si elle a paniqué : l'appelant n'attend pas pour rien.
struct Finish<'a, T>(&'a Round<T>);

impl<T> Drop for Finish<'_, T> {
    fn drop(&mut self) {
        *self
            .0
            .finished
            .lock()
            .unwrap_or_else(PoisonError::into_inner) += 1;
        self.0.changed.notify_all();
    }
}

impl<T> Round<T> {
    fn play(&self) {
        while let Some(slot) = self.tasks.get(self.next.fetch_add(1, Ordering::Relaxed)) {
            let _finish = Finish(self);
            let task = slot.lock().unwrap_or_else(PoisonError::into_inner).take();
            if let Some(mut task) = task {
                (self.work)(&mut task);
                *slot.lock().unwrap_or_else(PoisonError::into_inner) = Some(task);
            }
        }
    }
}

impl JobSystem {
    /// Fait `work` une fois sur chaque tâche, et les rend toutes dans leur ordre.
    ///
    /// Le thread appelant prend des tâches comme les workers : un pool occupé ailleurs — une compilation d'asset — ne le fait
    /// jamais attendre plus que la fin d'une tâche déjà commencée. Une tâche qui panique sur un worker **manque** au retour, à
    /// l'appelant de le voir (R-310) ; sur le thread appelant, la panique remonte.
    pub fn share<T: Send + 'static>(&self, kind: JobKind, tasks: &mut Vec<T>, work: fn(&mut T)) {
        if let [task] = tasks.as_mut_slice() {
            work(task);
            return;
        }
        let count = tasks.len();
        let round = Arc::new(Round {
            tasks: tasks.drain(..).map(|t| Mutex::new(Some(t))).collect(),
            work,
            next: AtomicUsize::new(0),
            finished: Mutex::new(0),
            changed: Condvar::new(),
        });
        for _ in 1..count.min(self.workers() + 1) {
            let round = Arc::clone(&round);
            // Le résultat est dans la manche ; le jeton du travail ne sert à rien.
            drop(self.submit(kind, move |_| round.play()));
        }
        round.play();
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
        tasks.extend(
            round
                .tasks
                .iter()
                .filter_map(|slot| slot.lock().unwrap_or_else(PoisonError::into_inner).take()),
        );
    }
}

#[cfg(test)]
mod tests {
    use crate::{CpuShare, JobBudgets, JobKind, JobSystem, Side, WorkerPolicy};

    fn pool(workers: u32) -> JobSystem {
        let policy = WorkerPolicy {
            cores: 8,
            side: Side::Server,
            max_workers: workers,
            cpu_share: CpuShare::Fixed(workers),
            third_party_present: false,
        };
        JobSystem::new(&policy, JobBudgets::default()).expect("pool")
    }

    /// T-1743 — chaque tâche passe une fois, et revient à son rang.
    #[test]
    fn t1743_chaque_tache_passe_une_fois_et_garde_son_rang() {
        let jobs = pool(3);
        for count in [0usize, 1, 2, 5, 300] {
            let mut tasks: Vec<(usize, u32)> = (0..count).map(|rank| (rank, 0)).collect();
            jobs.share(JobKind::Deform, &mut tasks, |task| task.1 += 1);
            let expected: Vec<_> = (0..count).map(|rank| (rank, 1)).collect();
            assert_eq!(tasks, expected);
        }
    }

    /// T-1743 — une tâche qui panique sur un worker manque au retour ; les autres sont là, et l'appelant n'attend pas sans fin.
    #[test]
    fn t1743_une_tache_qui_panique_manque_au_retour() {
        let jobs = pool(3);
        let caller = std::thread::current().id();
        let mut tasks: Vec<(u32, std::thread::ThreadId)> = (0..200).map(|n| (n, caller)).collect();
        jobs.share(JobKind::Deform, &mut tasks, |task| {
            std::thread::sleep(std::time::Duration::from_micros(200));
            assert!(
                std::thread::current().id() == task.1 || !task.0.is_multiple_of(5),
                "panique voulue"
            );
        });
        assert!((160..200).contains(&tasks.len()), "{}", tasks.len());
        assert!(tasks.is_sorted_by_key(|task| task.0));
        assert_eq!(tasks.iter().filter(|task| task.0 % 5 != 0).count(), 160);
    }
}
