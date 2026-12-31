//! Le processeur à pleine vitesse pendant une mesure (PARTIE 30.3, point 4 ; R-2285).
//!
//! Windows 11 baisse de lui-même la fréquence d'un processus sans fenêtre au bout de quelques secondes : un banc lancé par un
//! service ou à distance mesure alors l'économie d'énergie, pas le code. Un processus peut s'y soustraire, et le harnais le fait
//! avant toute mesure. Ailleurs, rien n'est demandé : le gouverneur de fréquence appartient à la machine.

use std::sync::OnceLock;

/// Clé sous laquelle `config` dit ce qu'il en était.
pub const CPU_THROTTLING_KEY: &str = "cpu_throttling";

/// Ce que le système fait de la fréquence de ce processus.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CpuThrottling {
    /// Le système a accepté de ne pas brider le processus.
    Off,
    /// Le système a refusé : la mesure peut valoir le double de ce que le code coûte.
    Refused,
    /// Rien n'est demandé sur cette plateforme.
    Unmanaged,
}

impl CpuThrottling {
    /// Le mot archivé sous [`CPU_THROTTLING_KEY`].
    #[must_use]
    pub const fn name(self) -> &'static str {
        match self {
            CpuThrottling::Off => "off",
            CpuThrottling::Refused => "refused",
            CpuThrottling::Unmanaged => "unmanaged",
        }
    }
}

/// Demande la pleine vitesse pour tout le processus, une fois ; les appels suivants rendent la même réponse.
///
/// Effet : un attribut du processus, sous Windows. Thread : quelconque. Coût : un appel système la première fois.
pub fn request() -> CpuThrottling {
    static ANSWER: OnceLock<CpuThrottling> = OnceLock::new();
    *ANSWER.get_or_init(system::request)
}

#[cfg(windows)]
#[allow(unsafe_code)]
mod system {
    use super::CpuThrottling;
    use windows_sys::Win32::System::Threading::{
        GetCurrentProcess, ProcessPowerThrottling, SetProcessInformation,
        PROCESS_POWER_THROTTLING_CURRENT_VERSION, PROCESS_POWER_THROTTLING_EXECUTION_SPEED,
        PROCESS_POWER_THROTTLING_STATE,
    };

    pub(super) fn request() -> CpuThrottling {
        let state = PROCESS_POWER_THROTTLING_STATE {
            Version: PROCESS_POWER_THROTTLING_CURRENT_VERSION,
            // Le processus prend la main sur sa vitesse d'exécution, et n'y demande aucune économie.
            ControlMask: PROCESS_POWER_THROTTLING_EXECUTION_SPEED,
            StateMask: 0,
        };
        // SAFETY: le pseudo-descripteur du processus courant est toujours valide ; `state` est une structure locale de la taille
        // annoncée, que l'appel lit sans la garder.
        let accepted = unsafe {
            SetProcessInformation(
                GetCurrentProcess(),
                ProcessPowerThrottling,
                (&raw const state).cast(),
                size_of::<PROCESS_POWER_THROTTLING_STATE>() as u32,
            )
        };
        if accepted == 0 {
            CpuThrottling::Refused
        } else {
            CpuThrottling::Off
        }
    }

    /// Le masque de contrôle et l'état que le système garde pour ce processus.
    #[cfg(test)]
    pub(super) fn current() -> (u32, u32) {
        use windows_sys::Win32::System::Threading::GetProcessInformation;
        let mut state = PROCESS_POWER_THROTTLING_STATE {
            Version: PROCESS_POWER_THROTTLING_CURRENT_VERSION,
            ControlMask: 0,
            StateMask: 0,
        };
        // SAFETY: comme plus haut ; l'appel écrit au plus la taille annoncée dans la structure locale.
        let read = unsafe {
            GetProcessInformation(
                GetCurrentProcess(),
                ProcessPowerThrottling,
                (&raw mut state).cast(),
                size_of::<PROCESS_POWER_THROTTLING_STATE>() as u32,
            )
        };
        assert_ne!(read, 0, "état illisible");
        (state.ControlMask, state.StateMask)
    }
}

#[cfg(not(windows))]
mod system {
    use super::CpuThrottling;

    pub(super) fn request() -> CpuThrottling {
        CpuThrottling::Unmanaged
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// T-1752 — le harnais demande la pleine vitesse, le système la garde, et la réponse a son mot.
    #[test]
    fn t1752_une_mesure_se_prend_a_pleine_vitesse() {
        let answer = request();
        assert_eq!(answer, request());
        #[cfg(windows)]
        {
            use windows_sys::Win32::System::Threading::PROCESS_POWER_THROTTLING_EXECUTION_SPEED;
            assert_eq!(answer.name(), "off");
            assert_eq!(
                system::current(),
                (PROCESS_POWER_THROTTLING_EXECUTION_SPEED, 0)
            );
        }
        #[cfg(not(windows))]
        assert_eq!(answer.name(), "unmanaged");
        assert_eq!(CpuThrottling::Refused.name(), "refused");
    }
}
