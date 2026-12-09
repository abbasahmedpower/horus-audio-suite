//! Clean-room GT911 I2C Touch Diagnostics (`horus-core`).
//!
//! Safety & Diagnostic Guarantees:
//! - Strictly read-only by default via `TouchSafetyGate`.
//! - Normal idle periods (0 touch points) are NEVER misclassified as `is_hung`.
//! - `gesture_stuck` requires sustained continuous contact on the same `track_id` and
//!   nearly identical `(x, y)` coordinates across `stuck_threshold`.
//! - `recover()` (soft reset write to `0x8040`) is blocked unless `SafetyGate` explicitly
//!   approves hardware reset AND `identify()` verifies the controller.
//! - Note: Standard Bluetooth earbuds do NOT expose an I2C GT911 bus over BLE/A2DP;
//!   this module applies strictly to direct I2C diagnostic bench hardware.

use std::time::{Duration, Instant};

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TouchError {
    I2C(String),
    Hung,
    InvalidChip(u8),
    BlockedBySafetyGate(&'static str),
}

#[repr(u16)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Gt911Reg {
    Command = 0x8040,
    Config = 0x8047,
    ProductId = 0x8140,
    Status = 0x814E,
    Touch1X = 0x8150,
    Touch1Y = 0x8152,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TouchSafetyGate {
    pub allow_status_clear: bool,
    pub allow_hardware_reset: bool,
}

impl Default for TouchSafetyGate {
    fn default() -> Self {
        Self {
            allow_status_clear: false,
            allow_hardware_reset: false,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TouchPoint {
    pub x: u16,
    pub y: u16,
    pub pressure: u8,
    pub track_id: u8,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DiagnosticReport {
    pub chip_id: String,
    pub points: Vec<TouchPoint>,
    pub latency_us: u64,
    pub is_hung: bool,
    pub gesture_stuck: bool,
}

pub trait I2CBus {
    fn read_reg(&mut self, addr: u8, reg: u16, buf: &mut [u8]) -> Result<(), TouchError>;
    fn write_reg(&mut self, addr: u8, reg: u16, data: &[u8]) -> Result<(), TouchError>;
}

struct ActiveContactTracker {
    track_id: u8,
    x: u16,
    y: u16,
    first_seen: Instant,
}

pub struct TouchDiagnostics<B: I2CBus> {
    bus: B,
    addr: u8,
    safety_gate: TouchSafetyGate,
    hang_threshold: Duration,
    stuck_threshold: Duration,
    stuck_jitter_px: u16,
    latched_ready_since: Option<Instant>,
    consecutive_errors: u32,
    active_contact: Option<ActiveContactTracker>,
}

impl<B: I2CBus> TouchDiagnostics<B> {
    pub fn new(bus: B, addr: u8) -> Self {
        Self::with_safety_gate(bus, addr, TouchSafetyGate::default())
    }

    pub fn with_safety_gate(bus: B, addr: u8, safety_gate: TouchSafetyGate) -> Self {
        Self {
            bus,
            addr,
            safety_gate,
            hang_threshold: Duration::from_millis(500),
            stuck_threshold: Duration::from_secs(2),
            stuck_jitter_px: 2,
            latched_ready_since: None,
            consecutive_errors: 0,
            active_contact: None,
        }
    }

    pub fn set_thresholds(&mut self, hang_threshold: Duration, stuck_threshold: Duration) {
        self.hang_threshold = hang_threshold;
        self.stuck_threshold = stuck_threshold;
    }

    pub fn identify(&mut self) -> Result<String, TouchError> {
        let mut id_buf = [0u8; 4];
        self.bus
            .read_reg(self.addr, Gt911Reg::ProductId as u16, &mut id_buf)?;
        let id_str = String::from_utf8_lossy(&id_buf)
            .trim_end_matches('\0')
            .trim()
            .to_string();
        if id_str.is_empty() || !id_str.chars().all(|c| c.is_ascii_alphanumeric()) {
            return Err(TouchError::InvalidChip(id_buf[0]));
        }
        Ok(id_str)
    }

    /// Performs a diagnostic poll at timestamp `now`.
    /// Normal idle state (`buffer_ready == false` and `touch_count == 0`) is NEVER flagged as `is_hung`.
    pub fn scan_at(&mut self, now: Instant) -> Result<DiagnosticReport, TouchError> {
        let start = Instant::now();
        let mut status = [0u8; 1];
        if let Err(err) = self
            .bus
            .read_reg(self.addr, Gt911Reg::Status as u16, &mut status)
        {
            self.consecutive_errors = self.consecutive_errors.saturating_add(1);
            return Err(err);
        }
        self.consecutive_errors = 0;

        let buffer_ready = (status[0] & 0x80) != 0;
        let touch_count = (status[0] & 0x0F) as usize;

        // Track genuine latched-ready controller hang (status bit 7 stuck high with 0 valid points)
        let is_hung = if buffer_ready && touch_count == 0 {
            let since = *self.latched_ready_since.get_or_insert(now);
            now.saturating_duration_since(since) >= self.hang_threshold
        } else {
            self.latched_ready_since = None;
            false
        };

        let mut points = Vec::with_capacity(touch_count.min(5));
        if buffer_ready {
            for i in 0..touch_count.min(5) {
                let base_reg = Gt911Reg::Touch1X as u16 + (i as u16 * 8);
                let mut buf = [0u8; 7];
                self.bus.read_reg(self.addr, base_reg, &mut buf)?;
                points.push(TouchPoint {
                    x: ((buf[1] as u16) << 8) | buf[0] as u16,
                    y: ((buf[3] as u16) << 8) | buf[2] as u16,
                    pressure: buf[4],
                    track_id: buf[5],
                });
            }
        }

        // Only clear status register if explicitly approved by SafetyGate.
        if buffer_ready && self.safety_gate.allow_status_clear {
            self.bus
                .write_reg(self.addr, Gt911Reg::Status as u16, &[0x00])?;
        }

        // Genuine stuck-gesture check: same track_id + stationary (x, y) held past stuck_threshold.
        let gesture_stuck = if points.len() == 1 {
            let pt = points[0];
            match &mut self.active_contact {
                Some(prev)
                    if prev.track_id == pt.track_id
                        && prev.x.abs_diff(pt.x) <= self.stuck_jitter_px
                        && prev.y.abs_diff(pt.y) <= self.stuck_jitter_px =>
                {
                    now.saturating_duration_since(prev.first_seen) >= self.stuck_threshold
                }
                _ => {
                    self.active_contact = Some(ActiveContactTracker {
                        track_id: pt.track_id,
                        x: pt.x,
                        y: pt.y,
                        first_seen: now,
                    });
                    false
                }
            }
        } else {
            self.active_contact = None;
            false
        };

        let chip_id = self.identify().unwrap_or_else(|_| "unknown".to_string());
        Ok(DiagnosticReport {
            chip_id,
            points,
            latency_us: start.elapsed().as_micros() as u64,
            is_hung,
            gesture_stuck,
        })
    }

    pub fn scan(&mut self) -> Result<DiagnosticReport, TouchError> {
        self.scan_at(Instant::now())
    }

    /// Soft-resets GT911 (`0x8040 <- 0x02`) ONLY when explicitly approved by `TouchSafetyGate`
    /// and after verifying the chip identity via `identify()`.
    pub fn recover(&mut self) -> Result<(), TouchError> {
        if !self.safety_gate.allow_hardware_reset {
            return Err(TouchError::BlockedBySafetyGate(
                "GT911 hardware reset (0x8040) is blocked by SafetyGate read-only default.",
            ));
        }
        let _verified_id = self.identify()?;
        self.bus
            .write_reg(self.addr, Gt911Reg::Command as u16, &[0x02])?;
        self.latched_ready_since = None;
        self.active_contact = None;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;

    struct MockI2cBus {
        regs: HashMap<u16, Vec<u8>>,
        writes: Vec<(u16, Vec<u8>)>,
    }

    impl MockI2cBus {
        fn new() -> Self {
            let mut regs = HashMap::new();
            regs.insert(Gt911Reg::ProductId as u16, b"911\0".to_vec());
            regs.insert(Gt911Reg::Status as u16, vec![0x00]); // Idle (buffer_ready = 0, count = 0)
            Self {
                regs,
                writes: Vec::new(),
            }
        }

        fn set_reg(&mut self, reg: u16, data: Vec<u8>) {
            self.regs.insert(reg, data);
        }
    }

    impl I2CBus for MockI2cBus {
        fn read_reg(&mut self, _addr: u8, reg: u16, buf: &mut [u8]) -> Result<(), TouchError> {
            let data = self
                .regs
                .get(&reg)
                .ok_or_else(|| TouchError::I2C(format!("unmapped reg 0x{reg:04X}")))?;
            if data.len() < buf.len() {
                return Err(TouchError::I2C("short read".into()));
            }
            buf.copy_from_slice(&data[..buf.len()]);
            Ok(())
        }

        fn write_reg(&mut self, _addr: u8, reg: u16, data: &[u8]) -> Result<(), TouchError> {
            self.writes.push((reg, data.to_vec()));
            self.regs.insert(reg, data.to_vec());
            Ok(())
        }
    }

    #[test]
    fn normal_idle_periods_are_never_flagged_as_hung_or_stuck() {
        let bus = MockI2cBus::new();
        let mut diag = TouchDiagnostics::new(bus, 0x5D);
        let t0 = Instant::now();

        let r1 = diag.scan_at(t0).unwrap();
        let r2 = diag.scan_at(t0 + Duration::from_secs(10)).unwrap();

        assert_eq!(r1.chip_id, "911");
        assert!(!r1.is_hung);
        assert!(!r2.is_hung);
        assert!(!r2.gesture_stuck);
        assert!(
            diag.bus.writes.is_empty(),
            "read-only default must perform zero I2C writes"
        );
    }

    #[test]
    fn sustained_stationary_contact_flags_gesture_stuck_while_motion_clears_it() {
        let mut bus = MockI2cBus::new();
        bus.set_reg(Gt911Reg::Status as u16, vec![0x81]); // buffer_ready=1, count=1
                                                          // x=300 (0x012C), y=400 (0x0190), pressure=50, track_id=3
        bus.set_reg(
            Gt911Reg::Touch1X as u16,
            vec![0x2C, 0x01, 0x90, 0x01, 50, 3, 0],
        );

        let mut diag = TouchDiagnostics::new(bus, 0x5D);
        let t0 = Instant::now();

        assert!(!diag.scan_at(t0).unwrap().gesture_stuck);
        assert!(
            !diag
                .scan_at(t0 + Duration::from_secs(1))
                .unwrap()
                .gesture_stuck
        );
        assert!(
            diag.scan_at(t0 + Duration::from_secs(3))
                .unwrap()
                .gesture_stuck
        );

        // Moving the finger significantly resets the stuck contact timer
        diag.bus.set_reg(
            Gt911Reg::Touch1X as u16,
            vec![0x90, 0x01, 0xF4, 0x01, 50, 3, 0],
        );
        assert!(
            !diag
                .scan_at(t0 + Duration::from_secs(4))
                .unwrap()
                .gesture_stuck
        );
    }

    #[test]
    fn recover_is_blocked_by_default_safety_gate_and_succeeds_only_when_explicitly_approved() {
        let mut readonly_diag = TouchDiagnostics::new(MockI2cBus::new(), 0x5D);
        assert!(matches!(
            readonly_diag.recover(),
            Err(TouchError::BlockedBySafetyGate(_))
        ));
        assert!(readonly_diag.bus.writes.is_empty());

        let approved_gate = TouchSafetyGate {
            allow_status_clear: false,
            allow_hardware_reset: true,
        };
        let mut approved_diag =
            TouchDiagnostics::with_safety_gate(MockI2cBus::new(), 0x5D, approved_gate);
        assert!(approved_diag.recover().is_ok());
        assert_eq!(
            approved_diag.bus.writes,
            vec![(Gt911Reg::Command as u16, vec![0x02])]
        );
    }
}
