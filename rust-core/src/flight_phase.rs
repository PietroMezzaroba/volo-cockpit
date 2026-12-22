use std::sync::{Arc, Mutex};

use crate::geo_math::haversine_meters;

const MAX_VALID_SPEED_KMH: f32 = 1440.0;
const MAX_SEG_SPEED_MS: f64 = 400.0;
const MIN_ALT_M: f64 = -500.0;
const MAX_ALT_M: f64 = 15_500.0;

const TAKEOFF_SUSTAIN_MS: i64 = 5_000;
const BARO_TAKEOFF_SUSTAIN_MS: i64 = 60_000;
const DECOLLO_HOLD_MS: i64 = 60_000;

const LAND_GNSS_SUSTAIN_MS: i64 = 20_000;
const LAND_GNSS_MIN_AIRBORNE_S: i64 = 180;
const LAND_BARO_SUSTAIN_MS: i64 = 120_000;
const LAND_BARO_MIN_AIRBORNE_S: i64 = 300;

const MAX_EVENTS: usize = 40;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FlightPhase {
    Fermo,
    Rullaggio,
    Decollo,
    Salita,
    Crociera,
    Discesa,
    Atterrato,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PhaseEvent {
    pub phase: FlightPhase,
    pub utc_ms: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FlightPhaseSnapshot {
    pub phase: FlightPhase,
    pub airborne: bool,
    pub airborne_s: i64,
    pub distance_km: f64,
    pub max_alt_m: f64,
    pub max_speed_kmh: f32,
    pub takeoff_utc_ms: Option<i64>,
    pub landing_utc_ms: Option<i64>,
    pub events: Vec<PhaseEvent>,
}

#[uniffi::export]
pub fn pressure_alt_ft(hpa: f64) -> f64 {
    145366.45 * (1.0 - (hpa.max(1.0) / 1013.25).powf(0.190284))
}

#[uniffi::export]
pub fn isa_pressure_hpa(alt_m: f64) -> f64 {
    let h = alt_m.clamp(-1000.0, 20000.0);
    if h <= 11000.0 {
        1013.25 * (1.0 - 2.25577e-5 * h).powf(5.25588)
    } else {
        226.3206 * (-0.000157688 * (h - 11000.0)).exp()
    }
}

#[uniffi::export]
pub fn cabin_delta_psi(cabin_hpa: f64, alt_m: f64) -> f64 {
    (cabin_hpa - isa_pressure_hpa(alt_m)) * 0.0145038
}

struct PhaseInner {
    phase: FlightPhase,
    airborne: bool,
    takeoff_now_ms: Option<i64>,
    takeoff_utc_ms: Option<i64>,
    landing_utc_ms: Option<i64>,
    final_airborne_s: i64,
    distance_km: f64,
    max_alt_m: f64,
    max_speed_kmh: f32,
    last_airborne_fix: Option<(f64, f64, i64)>,
    takeoff_cond_since_ms: Option<i64>,
    baro_takeoff_since_ms: Option<i64>,
    land_gnss_since_ms: Option<i64>,
    land_baro_since_ms: Option<i64>,
    saw_descent: bool,
    events: Vec<PhaseEvent>,
}

impl PhaseInner {
    fn new() -> Self {
        Self {
            phase: FlightPhase::Fermo,
            airborne: false,
            takeoff_now_ms: None,
            takeoff_utc_ms: None,
            landing_utc_ms: None,
            final_airborne_s: 0,
            distance_km: 0.0,
            max_alt_m: 0.0,
            max_speed_kmh: 0.0,
            last_airborne_fix: None,
            takeoff_cond_since_ms: None,
            baro_takeoff_since_ms: None,
            land_gnss_since_ms: None,
            land_baro_since_ms: None,
            saw_descent: false,
            events: Vec::new(),
        }
    }

    fn set_phase(&mut self, next: FlightPhase, utc_ms: i64) {
        if self.phase != next {
            self.phase = next;
            if self.events.len() >= MAX_EVENTS {
                self.events.remove(0);
            }
            self.events.push(PhaseEvent {
                phase: next,
                utc_ms,
            });
        }
    }

    fn trigger_takeoff(
        &mut self,
        now_ms: i64,
        utc_ms: i64,
        has_fix: bool,
        lat: Option<f64>,
        lon: Option<f64>,
    ) {
        // The totals belong to this flight, not to the one before it
        self.distance_km = 0.0;
        self.max_alt_m = 0.0;
        self.max_speed_kmh = 0.0;
        if let Some(i) = self.events.iter().rposition(|e| e.phase == FlightPhase::Atterrato) {
            self.events.drain(..=i);
        }
        self.airborne = true;
        self.takeoff_now_ms = Some(now_ms);
        self.takeoff_utc_ms = Some(utc_ms);
        self.landing_utc_ms = None;
        self.final_airborne_s = 0;
        self.saw_descent = false;
        self.takeoff_cond_since_ms = None;
        self.baro_takeoff_since_ms = None;
        self.land_gnss_since_ms = None;
        self.land_baro_since_ms = None;
        self.last_airborne_fix = if has_fix {
            lat.zip(lon).map(|(la, lo)| (la, lo, now_ms))
        } else {
            None
        };
        self.set_phase(FlightPhase::Decollo, utc_ms);
    }

    fn trigger_landing(&mut self, utc_ms: i64, airborne_s: i64) {
        self.airborne = false;
        self.landing_utc_ms = Some(utc_ms);
        self.final_airborne_s = airborne_s;
        self.last_airborne_fix = None;
        self.land_gnss_since_ms = None;
        self.land_baro_since_ms = None;
        self.takeoff_cond_since_ms = None;
        self.baro_takeoff_since_ms = None;
        self.set_phase(FlightPhase::Atterrato, utc_ms);
    }
}

#[derive(uniffi::Object)]
pub struct FlightPhaseEngine {
    inner: Mutex<PhaseInner>,
}

#[uniffi::export]
impl FlightPhaseEngine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(PhaseInner::new()),
        })
    }

    pub fn reset(&self) {
        let mut inner = self.inner.lock().unwrap();
        *inner = PhaseInner::new();
    }

    #[allow(clippy::too_many_arguments)]
    pub fn update(
        &self,
        now_ms: i64,
        utc_ms: i64,
        has_fix: bool,
        lat: Option<f64>,
        lon: Option<f64>,
        alt_m: Option<f64>,
        speed_kmh: Option<f32>,
        gnss_vs_fpm: Option<f32>,
        cabin_vs_fpm: Option<f32>,
        cabin_alt_ft: Option<f32>,
    ) -> FlightPhaseSnapshot {
        let mut inner = self.inner.lock().unwrap();

        let valid_speed = if has_fix {
            speed_kmh.filter(|&s| s.is_finite() && (0.0..=MAX_VALID_SPEED_KMH).contains(&s))
        } else {
            None
        };

        if let Some(s) = valid_speed {
            if s > inner.max_speed_kmh {
                inner.max_speed_kmh = s;
            }
        }

        if has_fix {
            if let Some(a) = alt_m {
                if a.is_finite() && (MIN_ALT_M..=MAX_ALT_M).contains(&a) && a > inner.max_alt_m {
                    inner.max_alt_m = a;
                }
            }
        }

        if !inner.airborne {
            let gnss_vs = gnss_vs_fpm.filter(|v| v.is_finite()).unwrap_or(0.0);
            let cabin_vs = cabin_vs_fpm.filter(|v| v.is_finite()).unwrap_or(0.0);

            let primary_takeoff = match valid_speed {
                // High-speed trains reach 250-300 km/h on flat ground: require either >330 km/h
                // or >160 km/h paired with real climb (>800 fpm GNSS or >250 fpm cabin).
                Some(s) => s > 330.0 || (s > 160.0 && (gnss_vs > 800.0 || cabin_vs > 250.0)),
                None => false,
            };

            let mut took_off = false;
            if primary_takeoff {
                let since = *inner.takeoff_cond_since_ms.get_or_insert(now_ms);
                if now_ms.saturating_sub(since) >= TAKEOFF_SUSTAIN_MS {
                    inner.trigger_takeoff(now_ms, utc_ms, has_fix, lat, lon);
                    took_off = true;
                }
            } else {
                inner.takeoff_cond_since_ms = None;
            }

            if !took_off {
                let baro_takeoff = !has_fix && cabin_vs_fpm.is_some_and(|v| v.is_finite() && v > 200.0);
                if baro_takeoff {
                    let since = *inner.baro_takeoff_since_ms.get_or_insert(now_ms);
                    if now_ms.saturating_sub(since) > BARO_TAKEOFF_SUSTAIN_MS {
                        inner.trigger_takeoff(now_ms, utc_ms, has_fix, lat, lon);
                        took_off = true;
                    }
                } else {
                    inner.baro_takeoff_since_ms = None;
                }
            }

            if !took_off && inner.phase != FlightPhase::Atterrato {
                if let Some(s) = valid_speed {
                    if s >= 5.0 {
                        inner.set_phase(FlightPhase::Rullaggio, utc_ms);
                    } else if s < 3.0 {
                        inner.set_phase(FlightPhase::Fermo, utc_ms);
                    }
                }
            }
        } else {
            // Accumulate airborne distance
            if has_fix {
                if let (Some(la), Some(lo)) = (lat, lon) {
                    if la.is_finite() && lo.is_finite() {
                        if let Some((prev_la, prev_lo, prev_ms)) = inner.last_airborne_fix {
                            let dt_ms = now_ms.saturating_sub(prev_ms);
                            if dt_ms > 0 {
                                let dt_s = (dt_ms as f64) / 1000.0;
                                let seg_m = haversine_meters(prev_la, prev_lo, la, lo);
                                if (seg_m / dt_s) <= MAX_SEG_SPEED_MS {
                                    inner.distance_km += seg_m / 1000.0;
                                }
                            }
                        }
                        inner.last_airborne_fix = Some((la, lo, now_ms));
                    }
                }
            }

            let elapsed_ms = now_ms
                .saturating_sub(inner.takeoff_now_ms.unwrap_or(now_ms))
                .max(0);
            let airborne_s = elapsed_ms / 1000;

            // Landing detection: GNSS
            let mut landed = false;
            if valid_speed.is_some_and(|s| s < 80.0) {
                let since = *inner.land_gnss_since_ms.get_or_insert(now_ms);
                if now_ms.saturating_sub(since) > LAND_GNSS_SUSTAIN_MS
                    && airborne_s > LAND_GNSS_MIN_AIRBORNE_S
                {
                    inner.trigger_landing(utc_ms, airborne_s);
                    landed = true;
                }
            } else {
                inner.land_gnss_since_ms = None;
            }

            // Landing detection: baro fallback
            if !landed {
                let baro_land_cond = !has_fix
                    && inner.saw_descent
                    && cabin_vs_fpm.is_some_and(|v| v.is_finite() && v.abs() < 60.0)
                    && cabin_alt_ft.is_some_and(|a| a.is_finite() && a < 2500.0);
                if baro_land_cond {
                    let since = *inner.land_baro_since_ms.get_or_insert(now_ms);
                    if now_ms.saturating_sub(since) > LAND_BARO_SUSTAIN_MS
                        && airborne_s > LAND_BARO_MIN_AIRBORNE_S
                    {
                        inner.trigger_landing(utc_ms, airborne_s);
                        landed = true;
                    }
                } else {
                    inner.land_baro_since_ms = None;
                }
            }

            // Vertical phase transitions while airborne
            if !landed {
                if elapsed_ms < DECOLLO_HOLD_MS {
                    inner.set_phase(FlightPhase::Decollo, utc_ms);
                } else {
                    let next_phase = if has_fix {
                        if let Some(vs) = gnss_vs_fpm.filter(|v| v.is_finite()) {
                            // Leaving a climb or a descent takes less than entering it,
                            // so a short levelling off does not change the phase
                            let climb = if inner.phase == FlightPhase::Salita { 200.0 } else { 400.0 };
                            let descent = if inner.phase == FlightPhase::Discesa { -200.0 } else { -400.0 };
                            if vs > climb {
                                FlightPhase::Salita
                            } else if vs < descent {
                                FlightPhase::Discesa
                            } else {
                                FlightPhase::Crociera
                            }
                        } else {
                            baro_vertical_phase(inner.phase, cabin_vs_fpm, cabin_alt_ft)
                        }
                    } else {
                        baro_vertical_phase(inner.phase, cabin_vs_fpm, cabin_alt_ft)
                    };

                    if next_phase == FlightPhase::Discesa {
                        inner.saw_descent = true;
                    }
                    inner.set_phase(next_phase, utc_ms);
                }
            }
        }

        let airborne_s = if inner.airborne {
            now_ms
                .saturating_sub(inner.takeoff_now_ms.unwrap_or(now_ms))
                .max(0)
                / 1000
        } else {
            inner.final_airborne_s
        };

        FlightPhaseSnapshot {
            phase: inner.phase,
            airborne: inner.airborne,
            airborne_s,
            distance_km: inner.distance_km,
            max_alt_m: inner.max_alt_m,
            max_speed_kmh: inner.max_speed_kmh,
            takeoff_utc_ms: inner.takeoff_utc_ms,
            landing_utc_ms: inner.landing_utc_ms,
            events: inner.events.clone(),
        }
    }
}

fn baro_vertical_phase(
    current: FlightPhase,
    cabin_vs_fpm: Option<f32>,
    cabin_alt_ft: Option<f32>,
) -> FlightPhase {
    // Near the ground the cabin pressure settles: it is the end of the descent, not a cruise
    if current == FlightPhase::Discesa && cabin_alt_ft.is_some_and(|a| a.is_finite() && a < 4000.0) {
        return FlightPhase::Discesa;
    }
    match cabin_vs_fpm.filter(|v| v.is_finite()) {
        Some(cvs) => match current {
            FlightPhase::Salita => {
                if cvs > 100.0 {
                    FlightPhase::Salita
                } else if cvs < -180.0 {
                    FlightPhase::Discesa
                } else {
                    FlightPhase::Crociera
                }
            }
            FlightPhase::Discesa => {
                if cvs < -100.0 {
                    FlightPhase::Discesa
                } else if cvs > 180.0 {
                    FlightPhase::Salita
                } else {
                    FlightPhase::Crociera
                }
            }
            _ => {
                if cvs > 180.0 {
                    FlightPhase::Salita
                } else if cvs < -180.0 {
                    FlightPhase::Discesa
                } else {
                    FlightPhase::Crociera
                }
            }
        },
        None => {
            if current == FlightPhase::Decollo {
                FlightPhase::Crociera
            } else {
                current
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn isa_and_pressure_math() {
        assert!((pressure_alt_ft(1013.25)).abs() < 0.01);
        assert!((isa_pressure_hpa(0.0) - 1013.25).abs() < 0.01);
        assert!((isa_pressure_hpa(11000.0) - 226.32).abs() < 0.1);
        assert!(isa_pressure_hpa(12000.0) < 226.3206);
        let delta = cabin_delta_psi(780.0, 11000.0);
        // (780 - 226.32) * 0.0145038 ~= 8.03 psi
        assert!((delta - 8.03).abs() < 0.05, "delta={delta}");
    }

    #[test]
    fn full_flight_lifecycle_gnss() {
        let engine = FlightPhaseEngine::new();
        let mut t = 0_i64;
        let base_utc = 1_700_000_000_000_i64;

        // Ground stationary
        let s = engine.update(t, base_utc + t, true, Some(45.0), Some(9.0), Some(100.0), Some(0.0), Some(0.0), None, None);
        assert_eq!(s.phase, FlightPhase::Fermo);
        assert!(!s.airborne);

        // Taxiing
        t += 10_000;
        let s = engine.update(t, base_utc + t, true, Some(45.0), Some(9.0), Some(100.0), Some(25.0), Some(0.0), None, None);
        assert_eq!(s.phase, FlightPhase::Rullaggio);

        // Takeoff roll > 200 km/h sustained >= 5s
        t += 5_000;
        let s = engine.update(t, base_utc + t, true, Some(45.0), Some(9.0), Some(120.0), Some(230.0), Some(1200.0), None, None);
        assert!(!s.airborne);
        t += 5_000;
        let s = engine.update(t, base_utc + t, true, Some(45.01), Some(9.0), Some(200.0), Some(260.0), Some(1800.0), None, None);
        assert!(s.airborne);
        assert_eq!(s.phase, FlightPhase::Decollo);
        assert!(s.takeoff_utc_ms.is_some());

        // Still in Decollo hold (< 60s)
        t += 30_000;
        let s = engine.update(t, base_utc + t, true, Some(45.05), Some(9.0), Some(1500.0), Some(450.0), Some(2000.0), None, None);
        assert_eq!(s.phase, FlightPhase::Decollo);

        // After 60s -> Salita
        t += 35_000;
        let s = engine.update(t, base_utc + t, true, Some(45.10), Some(9.0), Some(3500.0), Some(600.0), Some(1500.0), None, None);
        assert_eq!(s.phase, FlightPhase::Salita);

        // Cruise
        t += 60_000;
        let s = engine.update(t, base_utc + t, true, Some(45.20), Some(9.0), Some(10500.0), Some(850.0), Some(50.0), None, None);
        assert_eq!(s.phase, FlightPhase::Crociera);
        assert!((s.max_alt_m - 10500.0).abs() < 1e-3);
        assert!((s.max_speed_kmh - 850.0).abs() < 1e-3);
        assert!(s.distance_km > 10.0);

        // Descent
        t += 60_000;
        let s = engine.update(t, base_utc + t, true, Some(45.30), Some(9.0), Some(6000.0), Some(700.0), Some(-1200.0), None, None);
        assert_eq!(s.phase, FlightPhase::Discesa);

        // Landing: speed < 80 km/h sustained > 20s and airborne > 180s
        t += 30_000;
        let s = engine.update(t, base_utc + t, true, Some(45.32), Some(9.0), Some(120.0), Some(60.0), Some(-50.0), None, None);
        assert!(s.airborne);
        t += 21_000;
        let s = engine.update(t, base_utc + t, true, Some(45.32), Some(9.0), Some(120.0), Some(40.0), Some(0.0), None, None);
        assert!(!s.airborne);
        assert_eq!(s.phase, FlightPhase::Atterrato);
        assert!(s.landing_utc_ms.is_some());
        assert!(s.events.len() >= 6);
    }

    /// One leg from standstill to landing; returns the last snapshot in the air and the one on the ground.
    fn fly(engine: &FlightPhaseEngine, t: &mut i64, lat0: f64, alt: f64, kmh: f32) -> (FlightPhaseSnapshot, FlightPhaseSnapshot) {
        let utc = 1_700_000_000_000_i64;
        let mut step = |dt: i64, lat: f64, alt: f64, kmh: f32, vs: f32| {
            *t += dt;
            engine.update(*t, utc + *t, true, Some(lat), Some(9.0), Some(alt), Some(kmh), Some(vs), None, None)
        };
        step(1_000, lat0, 100.0, 0.0, 0.0);
        step(1_000, lat0, 100.0, 330.0, 900.0);
        step(16_000, lat0, 300.0, 340.0, 1500.0);
        step(65_000, lat0 + 0.1, 3000.0, kmh, 1500.0);
        step(60_000, lat0 + 0.2, alt, kmh, 0.0);
        let air = step(60_000, lat0 + 0.3, 2000.0, 400.0, -1200.0);
        step(30_000, lat0 + 0.3, 100.0, 40.0, 0.0);
        (air, step(25_000, lat0 + 0.3, 100.0, 20.0, 0.0))
    }

    #[test]
    fn second_flight_starts_from_zero() {
        let engine = FlightPhaseEngine::new();
        let mut t = 0;
        let (first, down) = fly(&engine, &mut t, 45.0, 11000.0, 800.0);
        assert!(first.airborne && !down.airborne);
        t += 3_600_000;
        let (second, _) = fly(&engine, &mut t, 38.0, 6000.0, 500.0);
        assert!(second.airborne);
        assert!((second.max_alt_m - 6000.0).abs() < 1.0, "max alt {}", second.max_alt_m);
        assert!((second.max_speed_kmh - 500.0).abs() < 1.0);
        assert!((second.distance_km - first.distance_km).abs() < 1.0);
        assert_eq!(second.events.iter().filter(|e| e.phase == FlightPhase::Decollo).count(), 1);
        assert!(second.events.iter().all(|e| e.phase != FlightPhase::Atterrato));
    }

    #[test]
    fn short_level_off_does_not_leave_the_descent() {
        assert_eq!(baro_vertical_phase(FlightPhase::Discesa, Some(-20.0), Some(1500.0)), FlightPhase::Discesa);
        assert_eq!(baro_vertical_phase(FlightPhase::Discesa, Some(250.0), Some(1500.0)), FlightPhase::Discesa);
        assert_eq!(baro_vertical_phase(FlightPhase::Discesa, Some(-20.0), Some(6500.0)), FlightPhase::Crociera);
    }

    #[test]
    fn high_speed_train_does_not_trigger_takeoff() {
        let engine = FlightPhaseEngine::new();
        let base_utc = 1_700_000_000_000_i64;
        for sec in 0..30_i64 {
            let t = sec * 1000;
            // 250 km/h high-speed train with minor GNSS vertical jitter (+550 fpm)
            let s = engine.update(
                t,
                base_utc + t,
                true,
                Some(45.4 + sec as f64 * 0.0005),
                Some(10.8),
                Some(180.0),
                Some(250.0),
                Some(550.0),
                Some(10.0),
                Some(600.0),
            );
            assert!(!s.airborne, "train at sec {sec} must not trigger airborne");
            assert_eq!(s.phase, FlightPhase::Rullaggio);
        }
    }
}
