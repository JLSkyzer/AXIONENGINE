//! Les tâches du champ sur le pool de jobs (C-12).

use crate::task::{Runner, Task};
use ax_jobs::{JobKind, JobSystem};

/// Le pool de jobs d'une session, vu par le champ.
#[derive(Debug)]
pub struct Pool<'a>(pub &'a JobSystem);

impl Runner for Pool<'_> {
    fn width(&self) -> usize {
        self.0.workers() + 1
    }

    fn run(&self, tasks: &mut Vec<Task>) {
        // Une tâche qui a paniqué manque : le magasin le voit et s'arrête (R-310).
        self.0.share(JobKind::Deform, tasks, Task::execute);
    }
}
