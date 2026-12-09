//! Explicit DSP engine lifecycle state machine (`Idle`, `Configured`, `Active`, `Degraded`, `Failed`).

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EngineFaultReason {
    NonFiniteSamplesSanitized,
    LimiterHardClamped,
    ReentrancyDetected,
    InvalidConfiguration,
    ChannelMismatch,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EngineState {
    Idle,
    Configured,
    Active,
    Degraded { reason: EngineFaultReason },
    Failed { reason: EngineFaultReason },
}

impl Default for EngineState {
    fn default() -> Self {
        Self::Idle
    }
}

impl EngineState {
    pub fn is_healthy(&self) -> bool {
        matches!(
            self,
            EngineState::Idle | EngineState::Configured | EngineState::Active
        )
    }

    pub fn code(&self) -> u32 {
        match self {
            EngineState::Idle => 0,
            EngineState::Configured => 1,
            EngineState::Active => 2,
            EngineState::Degraded { .. } => 3,
            EngineState::Failed { .. } => 4,
        }
    }
}
