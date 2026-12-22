use std::collections::VecDeque;
use std::sync::{Arc, Mutex};

use crate::geo_math::haversine_meters;

const MAX_FIXES: usize = 60;
const JUMP_WINDOW_MS: i64 = 10 * 60 * 1000;
const LATCH_WINDOW_MS: i64 = 2 * 60 * 1000;
const MAX_JUMP_EVENTS: usize = 128;

#[derive(Debug, Clone, uniffi::Record)]
pub struct SpoofCheck {
    pub id: String,
    pub label: String,
    pub ok: Option<bool>,
    pub detail: String,
    pub weight: i32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SpoofAssessment {
    pub score: i32,
    pub level: u32,
    pub summary: String,
    pub checks: Vec<SpoofCheck>,
}

#[derive(Debug, Clone)]
struct FixSample {
    elapsed_ms: i64,
    lat: f64,
    lon: f64,
    alt_m: Option<f64>,
    speed_ms: Option<f32>,
}

#[derive(Debug, Default)]
struct SpoofState {
    fixes: VecDeque<FixSample>,
    jump_events_ms: VecDeque<i64>,
    last_jump_detail: Option<String>,
    last_speed_mismatch_ms: Option<i64>,
    last_speed_detail: Option<String>,
    last_alt_jump_ms: Option<i64>,
    last_alt_jump_detail: Option<String>,
}

#[derive(uniffi::Object)]
pub struct FlightSpoofEngine {
    inner: Mutex<SpoofState>,
}

#[uniffi::export]
impl FlightSpoofEngine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(SpoofState::default()),
        })
    }

    pub fn reset(&self) {
        let mut state = self.inner.lock().unwrap();
        *state = SpoofState::default();
    }

    pub fn on_fix(
        &self,
        elapsed_ms: i64,
        lat: f64,
        lon: f64,
        alt_m: Option<f64>,
        speed_ms: Option<f32>,
    ) {
        let mut state = self.inner.lock().unwrap();

        if let Some(prev) = state.fixes.back().cloned() {
            let dt_s = (elapsed_ms - prev.elapsed_ms) as f64 / 1000.0;
            if (0.2..=15.0).contains(&dt_s) {
                // 1. Position jump detection
                let dist_m = haversine_meters(prev.lat, prev.lon, lat, lon);
                let implied_speed = dist_m / dt_s;
                let v_curr = speed_ms
                    .filter(|v| v.is_finite())
                    .map(|v| v.max(0.0) as f64)
                    .unwrap_or(0.0);
                let v_prev = prev
                    .speed_ms
                    .filter(|v| v.is_finite())
                    .map(|v| v.max(0.0) as f64)
                    .unwrap_or(0.0);
                let max_allowed_speed = 350.0_f64.max(v_curr.max(v_prev) * 1.5 + 60.0);

                if dist_m > 1000.0 && implied_speed > max_allowed_speed {
                    state.jump_events_ms.push_back(elapsed_ms);
                    while state.jump_events_ms.len() > MAX_JUMP_EVENTS {
                        state.jump_events_ms.pop_front();
                    }
                    state.last_jump_detail = Some(format!(
                        "Salto {:.0} m in {:.1} s ({:.0} m/s)",
                        dist_m, dt_s, implied_speed
                    ));
                }

                // 3a. Vertical altitude jump detection
                if let (Some(a_curr), Some(a_prev)) = (alt_m, prev.alt_m) {
                    if a_curr.is_finite() && a_prev.is_finite() {
                        let d_alt = (a_curr - a_prev).abs();
                        let v_rate = d_alt / dt_s;
                        if v_rate > 75.0 && d_alt > 300.0 {
                            state.last_alt_jump_ms = Some(elapsed_ms);
                            state.last_alt_jump_detail = Some(format!(
                                "Salto quota {:.0} m in {:.1} s ({:.0} m/s)",
                                d_alt, dt_s, v_rate
                            ));
                        }
                    }
                }
            }
        }

        state.fixes.push_back(FixSample {
            elapsed_ms,
            lat,
            lon,
            alt_m,
            speed_ms,
        });
        while state.fixes.len() > MAX_FIXES {
            state.fixes.pop_front();
        }

        // 2. Speed mismatch detection over window dt in [8, 15] s
        if state.fixes.len() >= 10 {
            let last_idx = state.fixes.len() - 1;
            let curr = &state.fixes[last_idx];
            // Find an earlier fix with dt in [8.0, 15.0] s
            let mut match_idx = None;
            for idx in (0..last_idx).rev() {
                let dt_s = (curr.elapsed_ms - state.fixes[idx].elapsed_ms) as f64 / 1000.0;
                if dt_s > 15.0 {
                    break;
                }
                if dt_s >= 8.0 {
                    match_idx = Some((idx, dt_s));
                    break;
                }
            }

            if let Some((start_idx, dt_s)) = match_idx {
                let older = &state.fixes[start_idx];
                let mut sum_speed = 0.0_f64;
                let mut count_speed = 0_u32;
                for i in start_idx..=last_idx {
                    if let Some(v) = state.fixes[i].speed_ms {
                        if v.is_finite() {
                            sum_speed += v.max(0.0) as f64;
                            count_speed += 1;
                        }
                    }
                }

                if count_speed > 0 {
                    let avg_rep = sum_speed / count_speed as f64;
                    let dist_m = haversine_meters(older.lat, older.lon, curr.lat, curr.lon);
                    let track = dist_m / dt_s;
                    let hi = track.max(avg_rep);
                    let diff = (track - avg_rep).abs();
                    if hi > 30.0 && diff > 40.0_f64.max(0.3 * hi) {
                        state.last_speed_mismatch_ms = Some(elapsed_ms);
                        state.last_speed_detail = Some(format!(
                            "Traccia {:.0} m/s vs GNSS {:.0} m/s",
                            track, avg_rep
                        ));
                    }
                }
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn evaluate(
        &self,
        now_ms: i64,
        has_fix: bool,
        alt_m: Option<f64>,
        speed_kmh: Option<f32>,
        gnss_time_offset_s: Option<f64>,
        used_l1_cn0: Vec<f32>,
        pressure_alt_m: Option<f64>,
        osnma_status: Option<String>,
        osnma_failed_sats: u32,
    ) -> SpoofAssessment {
        let mut state = self.inner.lock().unwrap();

        // Prune jump events older than 10 min
        while let Some(&ts) = state.jump_events_ms.front() {
            if now_ms.saturating_sub(ts) > JUMP_WINDOW_MS {
                state.jump_events_ms.pop_front();
            } else {
                break;
            }
        }

        let mut score: i32 = 0;
        let mut checks = Vec::with_capacity(7);

        // 1. Position jumps (+3, 10 min window, ok = None if < 5 fixes)
        let recent_jumps = state
            .jump_events_ms
            .iter()
            .filter(|&&ts| ts <= now_ms && now_ms - ts <= JUMP_WINDOW_MS)
            .count();
        let jump_check = if state.fixes.len() < 5 {
            SpoofCheck {
                id: "pos_jump".to_string(),
                label: "Salto posizione".to_string(),
                ok: None,
                detail: format!("Raccolta fix ({}/5)", state.fixes.len()),
                weight: 0,
            }
        } else if recent_jumps > 0 {
            score += 3;
            let detail = state
                .last_jump_detail
                .clone()
                .unwrap_or_else(|| format!("{} salti negli ultimi 10 min", recent_jumps));
            SpoofCheck {
                id: "pos_jump".to_string(),
                label: "Salto posizione".to_string(),
                ok: Some(false),
                detail,
                weight: 3,
            }
        } else {
            SpoofCheck {
                id: "pos_jump".to_string(),
                label: "Salto posizione".to_string(),
                ok: Some(true),
                detail: "Nessun salto anomalo (10 min)".to_string(),
                weight: 0,
            }
        };
        checks.push(jump_check);

        // 2. Speed mismatch (+2, 2 min latch, ok = None if < 10 fixes)
        let speed_latched = state
            .last_speed_mismatch_ms
            .is_some_and(|ts| ts <= now_ms && now_ms - ts <= LATCH_WINDOW_MS);
        let speed_check = if state.fixes.len() < 10 {
            SpoofCheck {
                id: "speed_mismatch".to_string(),
                label: "Coerenza velocità".to_string(),
                ok: None,
                detail: format!("Raccolta fix ({}/10)", state.fixes.len()),
                weight: 0,
            }
        } else if speed_latched {
            score += 2;
            let detail = state
                .last_speed_detail
                .clone()
                .unwrap_or_else(|| "Velocità GNSS incoerente con la traccia".to_string());
            SpoofCheck {
                id: "speed_mismatch".to_string(),
                label: "Coerenza velocità".to_string(),
                ok: Some(false),
                detail,
                weight: 2,
            }
        } else {
            SpoofCheck {
                id: "speed_mismatch".to_string(),
                label: "Coerenza velocità".to_string(),
                ok: Some(true),
                detail: "Velocità coerente con la traccia".to_string(),
                weight: 0,
            }
        };
        checks.push(speed_check);

        // 3. Altitude (+2): vertical jump (2 min latch) OR has_fix && (alt > 15500 || alt < -500)
        let alt_jump_latched = state
            .last_alt_jump_ms
            .is_some_and(|ts| ts <= now_ms && now_ms - ts <= LATCH_WINDOW_MS);
        let alt_valid = alt_m.filter(|a| a.is_finite());
        let alt_out_of_range = has_fix && alt_valid.is_some_and(|a| a > 15500.0 || a < -500.0);
        let alt_check = if alt_jump_latched || alt_out_of_range {
            score += 2;
            let detail = if alt_out_of_range {
                format!("Quota GNSS fuori scala ({:.0} m)", alt_valid.unwrap())
            } else {
                state
                    .last_alt_jump_detail
                    .clone()
                    .unwrap_or_else(|| "Salto verticale anomalo".to_string())
            };
            SpoofCheck {
                id: "altitude".to_string(),
                label: "Coerenza quota".to_string(),
                ok: Some(false),
                detail,
                weight: 2,
            }
        } else if !has_fix || alt_valid.is_none() {
            SpoofCheck {
                id: "altitude".to_string(),
                label: "Coerenza quota".to_string(),
                ok: None,
                detail: "Quota GNSS non disponibile".to_string(),
                weight: 0,
            }
        } else {
            SpoofCheck {
                id: "altitude".to_string(),
                label: "Coerenza quota".to_string(),
                ok: Some(true),
                detail: format!("Quota plausibile ({:.0} m)", alt_valid.unwrap()),
                weight: 0,
            }
        };
        checks.push(alt_check);

        // 4. Clock offset: |offset| > 60 s (+3), > 3 s (+2)
        let clock_check = match gnss_time_offset_s.filter(|o| o.is_finite()) {
            None => SpoofCheck {
                id: "clock_offset".to_string(),
                label: "Scostamento orologio".to_string(),
                ok: None,
                detail: "Offset temporale non disponibile".to_string(),
                weight: 0,
            },
            Some(off) => {
                let abs_off = off.abs();
                if abs_off > 60.0 {
                    score += 3;
                    SpoofCheck {
                        id: "clock_offset".to_string(),
                        label: "Scostamento orologio".to_string(),
                        ok: Some(false),
                        detail: format!("Offset GNSS {:+.1} s (> 60 s)", off),
                        weight: 3,
                    }
                } else if abs_off > 3.0 {
                    score += 2;
                    SpoofCheck {
                        id: "clock_offset".to_string(),
                        label: "Scostamento orologio".to_string(),
                        ok: Some(false),
                        detail: format!("Offset GNSS {:+.1} s (> 3 s)", off),
                        weight: 2,
                    }
                } else {
                    SpoofCheck {
                        id: "clock_offset".to_string(),
                        label: "Scostamento orologio".to_string(),
                        ok: Some(true),
                        detail: format!("Offset GNSS {:+.2} s", off),
                        weight: 0,
                    }
                }
            }
        };
        checks.push(clock_check);

        // 5. C/N0 uniformity (+2, needs >= 6 used L1 sats): population sd < 1.5 && mean > 35.0
        let cn0_vals: Vec<f64> = used_l1_cn0
            .into_iter()
            .filter(|v| v.is_finite())
            .map(|v| v as f64)
            .collect();
        let cn0_check = if cn0_vals.len() < 6 {
            SpoofCheck {
                id: "cn0_uniformity".to_string(),
                label: "Variabilità C/N0".to_string(),
                ok: None,
                detail: format!("Satelliti L1 insufficienti ({}/6)", cn0_vals.len()),
                weight: 0,
            }
        } else {
            let n = cn0_vals.len() as f64;
            let mean = cn0_vals.iter().sum::<f64>() / n;
            let variance = cn0_vals.iter().map(|v| (v - mean).powi(2)).sum::<f64>() / n;
            let sd = variance.sqrt();
            if sd < 1.5 && mean > 35.0 {
                score += 2;
                SpoofCheck {
                    id: "cn0_uniformity".to_string(),
                    label: "Variabilità C/N0".to_string(),
                    ok: Some(false),
                    detail: format!("C/N0 troppo uniforme (σ={:.2} dB-Hz, μ={:.1})", sd, mean),
                    weight: 2,
                }
            } else {
                SpoofCheck {
                    id: "cn0_uniformity".to_string(),
                    label: "Variabilità C/N0".to_string(),
                    ok: Some(true),
                    detail: format!("Distribuzione C/N0 normale (σ={:.2} dB-Hz, μ={:.1})", sd, mean),
                    weight: 0,
                }
            }
        };
        checks.push(cn0_check);

        // 6. Ground baro check (+1, only if has_fix && speed_kmh < 50): |alt_m - pressure_alt_m| > 800 m
        let speed_valid = speed_kmh.filter(|s| s.is_finite());
        let baro_valid = pressure_alt_m.filter(|p| p.is_finite());
        let baro_check = if has_fix
            && speed_valid.is_some_and(|s| s < 50.0)
            && alt_valid.is_some()
            && baro_valid.is_some()
        {
            let diff = (alt_valid.unwrap() - baro_valid.unwrap()).abs();
            if diff > 800.0 {
                score += 1;
                SpoofCheck {
                    id: "baro_alt".to_string(),
                    label: "Quota barometrica".to_string(),
                    ok: Some(false),
                    detail: format!("Scarto GNSS/baro {:.0} m (> 800 m)", diff),
                    weight: 1,
                }
            } else {
                SpoofCheck {
                    id: "baro_alt".to_string(),
                    label: "Quota barometrica".to_string(),
                    ok: Some(true),
                    detail: format!("Scarto GNSS/baro {:.0} m", diff),
                    weight: 0,
                }
            }
        } else {
            let detail = if has_fix && speed_valid.is_some_and(|s| s >= 50.0) {
                "Disattivo in volo (cabina pressurizzata)"
            } else {
                "Dati barometrici/GNSS non disponibili"
            };
            SpoofCheck {
                id: "baro_alt".to_string(),
                label: "Quota barometrica".to_string(),
                ok: None,
                detail: detail.to_string(),
                weight: 0,
            }
        };
        checks.push(baro_check);

        // 7. Galileo OSNMA
        let osnma_check = if osnma_failed_sats > 0 {
            score += 3;
            SpoofCheck {
                id: "osnma".to_string(),
                label: "Galileo OSNMA".to_string(),
                ok: Some(false),
                detail: format!("{} satelliti Galileo falliti OSNMA", osnma_failed_sats),
                weight: 3,
            }
        } else if osnma_status.as_deref() == Some("AUTHENTICATED") {
            let w = if score != 2 { -1 } else { 0 };
            score += w;
            SpoofCheck {
                id: "osnma".to_string(),
                label: "Galileo OSNMA".to_string(),
                ok: Some(true),
                detail: "Segnale Galileo autenticato OSNMA".to_string(),
                weight: w,
            }
        } else if matches!(
            osnma_status.as_deref(),
            Some("ALERT") | Some("TIME_NOT_VERIFIED")
        ) {
            score += 1;
            SpoofCheck {
                id: "osnma".to_string(),
                label: "Galileo OSNMA".to_string(),
                ok: Some(false),
                detail: format!("Stato OSNMA: {}", osnma_status.as_deref().unwrap()),
                weight: 1,
            }
        } else {
            let detail = match osnma_status.as_deref() {
                Some(s) if !s.is_empty() => format!("OSNMA: {}", s),
                _ => "OSNMA non disponibile".to_string(),
            };
            SpoofCheck {
                id: "osnma".to_string(),
                label: "Galileo OSNMA".to_string(),
                ok: None,
                detail,
                weight: 0,
            }
        };
        checks.push(osnma_check);

        let final_score = score.max(0);
        let (level, summary) = if final_score >= 4 {
            (2, "Probabile spoofing GNSS")
        } else if final_score >= 2 {
            (1, "Anomalia GNSS sospetta")
        } else {
            (0, "Segnale GNSS coerente")
        };

        SpoofAssessment {
            score: final_score,
            level,
            summary: summary.to_string(),
            checks,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clean_signal_scores_zero() {
        let engine = FlightSpoofEngine::new();
        // 12 steady fixes at ~250 m/s (~900 km/h) moving north (~0.00225 deg/s)
        for i in 0..12 {
            let t = i * 1000;
            let lat = 45.0 + (i as f64) * 0.00225;
            engine.on_fix(t, lat, 9.0, Some(10_500.0), Some(250.0));
        }

        let res = engine.evaluate(
            12_000,
            true,
            Some(10_500.0),
            Some(900.0),
            Some(0.25),
            vec![28.0, 33.5, 39.0, 42.0, 31.0, 36.5],
            Some(2_200.0), // cabin pressure alt ignored at 900 km/h
            Some("AUTHENTICATED".to_string()),
            0,
        );

        assert_eq!(res.score, 0);
        assert_eq!(res.level, 0);
        assert_eq!(res.summary, "Segnale GNSS coerente");
        assert_eq!(res.checks.len(), 7);
        assert_eq!(res.checks[0].ok, Some(true)); // pos_jump
        assert_eq!(res.checks[1].ok, Some(true)); // speed_mismatch
        assert_eq!(res.checks[2].ok, Some(true)); // altitude
        assert_eq!(res.checks[3].ok, Some(true)); // clock_offset
        assert_eq!(res.checks[4].ok, Some(true)); // cn0_uniformity
        assert_eq!(res.checks[5].ok, None); // baro_alt disabled in flight
        assert_eq!(res.checks[6].ok, Some(true)); // osnma
    }

    #[test]
    fn position_jump_adds_three_and_expires_after_10_min() {
        let engine = FlightSpoofEngine::new();
        for i in 0..5 {
            engine.on_fix(i * 1000, 45.0 + i as f64 * 0.001, 9.0, Some(1000.0), Some(100.0));
        }
        // Sudden 50 km jump in 1 second
        engine.on_fix(5_000, 45.45, 9.0, Some(1000.0), Some(100.0));

        let res = engine.evaluate(
            6_000,
            true,
            Some(1000.0),
            Some(360.0),
            Some(0.1),
            vec![],
            None,
            None,
            0,
        );
        assert_eq!(res.score, 3);
        assert_eq!(res.level, 1);
        assert_eq!(res.checks[0].ok, Some(false));
        assert_eq!(res.checks[0].weight, 3);

        // After 10 minutes + 1 ms, jump window expires
        let expired = engine.evaluate(
            5_000 + JUMP_WINDOW_MS + 1,
            true,
            Some(1000.0),
            Some(360.0),
            Some(0.1),
            vec![],
            None,
            None,
            0,
        );
        assert_eq!(expired.score, 0);
        assert_eq!(expired.level, 0);
        assert_eq!(expired.checks[0].ok, Some(true));
    }

    #[test]
    fn uniform_high_cn0_triggers_anomaly() {
        let engine = FlightSpoofEngine::new();
        let res = engine.evaluate(
            1_000,
            true,
            Some(500.0),
            Some(10.0),
            Some(0.0),
            vec![44.0, 44.2, 43.9, 44.1, 44.0, 44.3],
            Some(510.0),
            None,
            0,
        );
        assert_eq!(res.score, 2);
        assert_eq!(res.level, 1);
        assert_eq!(res.checks[4].ok, Some(false));
        assert_eq!(res.checks[4].weight, 2);
    }

    #[test]
    fn clock_offset_thresholds() {
        let engine = FlightSpoofEngine::new();

        let med = engine.evaluate(1_000, true, Some(100.0), None, Some(12.5), vec![], None, None, 0);
        assert_eq!(med.score, 2);
        assert_eq!(med.level, 1);
        assert_eq!(med.checks[3].weight, 2);

        let high = engine.evaluate(1_000, true, Some(100.0), None, Some(-75.0), vec![], None, None, 0);
        assert_eq!(high.score, 3);
        assert_eq!(high.level, 1);
        assert_eq!(high.checks[3].weight, 3);
    }

    #[test]
    fn osnma_rules_and_score_2_guard() {
        let engine = FlightSpoofEngine::new();

        // Score == 2 (from clock offset > 3s) + AUTHENTICATED => stays 2 (not reduced to 1)
        let kept = engine.evaluate(
            1_000,
            true,
            Some(100.0),
            None,
            Some(5.0),
            vec![],
            None,
            Some("AUTHENTICATED".to_string()),
            0,
        );
        assert_eq!(kept.score, 2);
        assert_eq!(kept.level, 1);
        assert_eq!(kept.checks[6].weight, 0);

        // Score == 3 (from clock offset > 60s) + AUTHENTICATED => reduced by -1 to 2
        let reduced = engine.evaluate(
            1_000,
            true,
            Some(100.0),
            None,
            Some(90.0),
            vec![],
            None,
            Some("AUTHENTICATED".to_string()),
            0,
        );
        assert_eq!(reduced.score, 2);
        assert_eq!(reduced.level, 1);
        assert_eq!(reduced.checks[6].weight, -1);

        // Failed OSNMA sats (+3) + ALERT? Failed sats takes precedence (+3) + clock (+2) => 5 (level 2)
        let failed = engine.evaluate(
            1_000,
            true,
            Some(100.0),
            None,
            Some(5.0),
            vec![],
            None,
            Some("ALERT".to_string()),
            2,
        );
        assert_eq!(failed.score, 5);
        assert_eq!(failed.level, 2);
        assert_eq!(failed.summary, "Probabile spoofing GNSS");
        assert_eq!(failed.checks[6].weight, 3);

        // TIME_NOT_VERIFIED => +1
        let tnv = engine.evaluate(
            1_000,
            true,
            Some(100.0),
            None,
            Some(0.0),
            vec![],
            None,
            Some("TIME_NOT_VERIFIED".to_string()),
            0,
        );
        assert_eq!(tnv.score, 1);
        assert_eq!(tnv.checks[6].weight, 1);
    }

    #[test]
    fn speed_mismatch_altitude_and_ground_baro() {
        let engine = FlightSpoofEngine::new();
        // Stationary coordinates but reported speed = 120 m/s for 12 seconds
        for i in 0..12 {
            engine.on_fix(i * 1000, 41.9, 12.5, Some(100.0), Some(120.0));
        }

        // Also test ground baro check (+1) and out-of-range altitude (+2)
        let res = engine.evaluate(
            12_000,
            true,
            Some(16_000.0),
            Some(10.0),
            Some(0.0),
            vec![],
            Some(100.0),
            None,
            0,
        );
        // speed_mismatch (+2) + altitude (+2) + ground baro (+1) = 5 -> level 2
        assert_eq!(res.score, 5);
        assert_eq!(res.level, 2);
        assert_eq!(res.checks[1].ok, Some(false));
        assert_eq!(res.checks[2].ok, Some(false));
        assert_eq!(res.checks[5].ok, Some(false));

        engine.reset();
        let after_reset = engine.evaluate(
            13_000,
            false,
            None,
            None,
            None,
            vec![],
            None,
            None,
            0,
        );
        assert_eq!(after_reset.score, 0);
        assert_eq!(after_reset.checks[0].ok, None);
        assert_eq!(after_reset.checks[1].ok, None);
    }
}
