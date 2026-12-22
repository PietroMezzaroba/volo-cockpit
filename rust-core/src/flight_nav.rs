use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex};

use crate::geo_math::destination_point;

const DR_MIN_AGE_MS: i64 = 2_000;
const DR_MAX_AGE_S: i64 = 1_800;

const CN0_WINDOW_FAR: usize = 45;
const CN0_WINDOW_NEAR: usize = 15;
const CN0_MIN_BASELINE_SAMPLES: usize = 20;
const CN0_MAX_HISTORY: usize = 46;

#[derive(Debug, Clone, uniffi::Record)]
pub struct DeadReckoningEstimate {
    pub lat: f64,
    pub lon: f64,
    pub accuracy_m: f32,
    pub age_s: i64,
    pub is_moving: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SatSample {
    pub gnss_type: u32,
    pub svid: u32,
    pub cn0_dbhz: f32,
    pub elev_deg: f32,
    pub azim_deg: f32,
    pub used: bool,
    pub carrier_freq_mhz: Option<f32>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SkyAnalysis {
    pub sats_in_view: u32,
    pub sats_used: u32,
    pub window_side: String,
    pub cn0_top4_l1: Option<f32>,
    pub cn0_top4_l5: Option<f32>,
    pub l1_count: u32,
    pub l5_count: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Cn0DropState {
    pub active: bool,
    pub drop_count: u32,
    pub baseline_dbhz: Option<f32>,
    pub delta_dbhz: Option<f32>,
}

#[uniffi::export]
pub fn compute_dead_reckoning(
    last_lat: f64,
    last_lon: f64,
    last_speed_ms: f32,
    last_bearing_deg: Option<f32>,
    last_acc_m: Option<f32>,
    fix_age_ms: i64,
) -> Option<DeadReckoningEstimate> {
    if fix_age_ms < DR_MIN_AGE_MS {
        return None;
    }
    let age_s = fix_age_ms / 1000;
    if age_s > DR_MAX_AGE_S {
        return None;
    }

    let age_f = (fix_age_ms as f64) / 1000.0;
    let base_acc = last_acc_m
        .filter(|a| a.is_finite() && *a >= 0.0)
        .unwrap_or(50.0);

    if last_speed_ms.is_finite() && last_speed_ms >= 2.0 {
        if let Some(brng) = last_bearing_deg.filter(|b| b.is_finite()) {
            let dist_m = (last_speed_ms as f64) * age_f;
            let dest = destination_point(last_lat, last_lon, brng as f64, dist_m);
            let growth = (last_speed_ms * 0.04).clamp(1.5, 10.0);
            let accuracy_m = base_acc + growth * (age_f as f32);
            return Some(DeadReckoningEstimate {
                lat: dest.lat,
                lon: dest.lon,
                accuracy_m,
                age_s,
                is_moving: true,
            });
        }
    }

    let accuracy_m = base_acc + 1.5_f32 * (age_f as f32);
    Some(DeadReckoningEstimate {
        lat: last_lat,
        lon: last_lon,
        accuracy_m,
        age_s,
        is_moving: false,
    })
}

fn top_k_mean(values: &mut [f32], k: usize) -> Option<f32> {
    if values.is_empty() || k == 0 {
        return None;
    }
    values.sort_by(|a, b| b.total_cmp(a));
    let take = values.len().min(k);
    let sum: f32 = values[..take].iter().copied().sum();
    Some(sum / (take as f32))
}

#[uniffi::export]
pub fn analyze_sky(sats: Vec<SatSample>, heading_deg: Option<f32>) -> SkyAnalysis {
    let mut l1_cn0 = Vec::new();
    let mut l5_cn0 = Vec::new();
    let mut merged: HashMap<(u32, u32), SatSample> = HashMap::new();

    for sat in sats {
        let is_l1 = match sat.carrier_freq_mhz {
            None => true,
            Some(f) => (1550.0..=1620.0).contains(&f),
        };
        let is_l5 = sat
            .carrier_freq_mhz
            .is_some_and(|f| (1160.0..=1220.0).contains(&f));

        if sat.cn0_dbhz.is_finite() && sat.cn0_dbhz > 0.0 {
            if is_l1 {
                l1_cn0.push(sat.cn0_dbhz);
            } else if is_l5 {
                l5_cn0.push(sat.cn0_dbhz);
            }
        }

        let key = (sat.gnss_type, sat.svid);
        merged
            .entry(key)
            .and_modify(|existing| {
                let any_used = existing.used || sat.used;
                if sat.cn0_dbhz > existing.cn0_dbhz {
                    *existing = sat.clone();
                }
                existing.used = any_used;
            })
            .or_insert(sat);
    }

    let sats_in_view = merged.len() as u32;
    let sats_used = merged.values().filter(|s| s.used).count() as u32;
    let l1_count = l1_cn0.len() as u32;
    let l5_count = l5_cn0.len() as u32;
    let cn0_top4_l1 = top_k_mean(&mut l1_cn0, 4);
    let cn0_top4_l5 = top_k_mean(&mut l5_cn0, 4);

    let window_side = match heading_deg.filter(|h| h.is_finite()) {
        Some(hdg) => {
            let mut right_cn0 = Vec::new();
            let mut left_cn0 = Vec::new();

            for sat in merged.values() {
                if !sat.cn0_dbhz.is_finite()
                    || sat.cn0_dbhz <= 0.0
                    || !(5.0..=60.0).contains(&sat.elev_deg)
                {
                    continue;
                }
                let mut rel = (sat.azim_deg - hdg) % 360.0;
                if rel > 180.0 {
                    rel -= 360.0;
                }
                if rel <= -180.0 {
                    rel += 360.0;
                }
                if (15.0..=165.0).contains(&rel) {
                    right_cn0.push(sat.cn0_dbhz);
                } else if (-165.0..=-15.0).contains(&rel) {
                    left_cn0.push(sat.cn0_dbhz);
                }
            }

            let count_diff = (right_cn0.len() as i32) - (left_cn0.len() as i32);
            if count_diff >= 2 {
                "Destra"
            } else if count_diff <= -2 {
                "Sinistra"
            } else {
                let r_mean = top_k_mean(&mut right_cn0, 3).unwrap_or(0.0);
                let l_mean = top_k_mean(&mut left_cn0, 3).unwrap_or(0.0);
                if r_mean - l_mean >= 5.0 {
                    "Destra"
                } else if l_mean - r_mean >= 5.0 {
                    "Sinistra"
                } else {
                    "Bilanciato"
                }
            }
        }
        None => "Bilanciato",
    }
    .to_string();

    SkyAnalysis {
        sats_in_view,
        sats_used,
        window_side,
        cn0_top4_l1,
        cn0_top4_l5,
        l1_count,
        l5_count,
    }
}

struct Cn0DropInner {
    history: VecDeque<f32>,
    prev_active: bool,
    drop_count: u32,
}

impl Cn0DropInner {
    fn new() -> Self {
        Self {
            history: VecDeque::with_capacity(CN0_MAX_HISTORY),
            prev_active: false,
            drop_count: 0,
        }
    }
}

#[derive(uniffi::Object)]
pub struct Cn0DropEngine {
    inner: Mutex<Cn0DropInner>,
}

#[uniffi::export]
impl Cn0DropEngine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(Cn0DropInner::new()),
        })
    }

    pub fn reset(&self) {
        let mut inner = self.inner.lock().unwrap();
        *inner = Cn0DropInner::new();
    }

    pub fn push(&self, cn0_dbhz: f32) -> Cn0DropState {
        let mut inner = self.inner.lock().unwrap();

        let len = inner.history.len();
        let baseline_dbhz = if len >= CN0_WINDOW_NEAR + CN0_MIN_BASELINE_SAMPLES - 1 {
            // Indices corresponding to [45..=15] ticks ago relative to current sample
            let start = len.saturating_sub(CN0_WINDOW_FAR);
            let end_inclusive = len - CN0_WINDOW_NEAR;
            let count = end_inclusive - start + 1;
            if count >= CN0_MIN_BASELINE_SAMPLES {
                let mut vals: Vec<f32> = inner
                    .history
                    .range(start..=end_inclusive)
                    .copied()
                    .collect();
                vals.sort_by(|a, b| a.total_cmp(b));
                let mid = vals.len() / 2;
                let med = if vals.len() % 2 == 1 {
                    vals[mid]
                } else {
                    0.5 * (vals[mid - 1] + vals[mid])
                };
                Some(med)
            } else {
                None
            }
        } else {
            None
        };

        if inner.history.len() == CN0_MAX_HISTORY {
            inner.history.pop_front();
        }
        inner.history.push_back(cn0_dbhz);

        let (active, delta_dbhz) = match baseline_dbhz {
            Some(med) => {
                let delta = med - cn0_dbhz;
                let is_active = med >= 25.0 && delta >= 8.0;
                (is_active, Some(delta))
            }
            None => (false, None),
        };

        if active && !inner.prev_active {
            inner.drop_count += 1;
        }
        inner.prev_active = active;

        Cn0DropState {
            active,
            drop_count: inner.drop_count,
            baseline_dbhz,
            delta_dbhz,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dead_reckoning_moving_and_stationary() {
        assert!(compute_dead_reckoning(45.0, 9.0, 100.0, Some(90.0), Some(10.0), 1500).is_none());
        assert!(
            compute_dead_reckoning(45.0, 9.0, 100.0, Some(90.0), Some(10.0), 1_801_000).is_none()
        );

        let dr = compute_dead_reckoning(45.0, 9.0, 200.0, Some(0.0), Some(10.0), 10_000).unwrap();
        assert!(dr.is_moving);
        assert_eq!(dr.age_s, 10);
        assert!(dr.lat > 45.01);
        // growth = clamp(200 * 0.04 = 8.0, 1.5, 10.0) = 8.0 -> acc = 10 + 80 = 90
        assert!((dr.accuracy_m - 90.0).abs() < 0.01);

        let st = compute_dead_reckoning(45.0, 9.0, 0.5, Some(0.0), None, 10_000).unwrap();
        assert!(!st.is_moving);
        assert!((st.lat - 45.0).abs() < 1e-9);
        // base_acc = 50 + 1.5 * 10 = 65
        assert!((st.accuracy_m - 65.0).abs() < 0.01);
    }

    #[test]
    fn sky_analysis_merges_bands_and_detects_window_side() {
        let sats = vec![
            // Same sat on L1 and L5, right side of heading 0° (azim 90°)
            SatSample {
                gnss_type: 1,
                svid: 5,
                cn0_dbhz: 36.0,
                elev_deg: 30.0,
                azim_deg: 90.0,
                used: true,
                carrier_freq_mhz: Some(1575.42),
            },
            SatSample {
                gnss_type: 1,
                svid: 5,
                cn0_dbhz: 38.0,
                elev_deg: 30.0,
                azim_deg: 90.0,
                used: false,
                carrier_freq_mhz: Some(1176.45),
            },
            SatSample {
                gnss_type: 1,
                svid: 10,
                cn0_dbhz: 34.0,
                elev_deg: 25.0,
                azim_deg: 110.0,
                used: true,
                carrier_freq_mhz: None,
            },
        ];

        let sky = analyze_sky(sats, Some(0.0));
        assert_eq!(sky.sats_in_view, 2);
        assert_eq!(sky.sats_used, 2);
        assert_eq!(sky.l1_count, 2);
        assert_eq!(sky.l5_count, 1);
        assert!((sky.cn0_top4_l1.unwrap() - 35.0).abs() < 1e-3);
        assert!((sky.cn0_top4_l5.unwrap() - 38.0).abs() < 1e-3);
        assert_eq!(sky.window_side, "Destra");
    }

    #[test]
    fn cn0_drop_engine_triggers_on_rising_edge() {
        let engine = Cn0DropEngine::new();
        // Feed 40 stable samples at 35 dB-Hz
        for _ in 0..40 {
            let st = engine.push(35.0);
            assert!(!st.active);
            assert_eq!(st.drop_count, 0);
        }

        // Drop by 10 dB-Hz -> active, count increments to 1
        let st1 = engine.push(25.0);
        assert!(st1.active);
        assert_eq!(st1.drop_count, 1);
        assert!((st1.baseline_dbhz.unwrap() - 35.0).abs() < 1e-3);
        assert!((st1.delta_dbhz.unwrap() - 10.0).abs() < 1e-3);

        // Stay dropped -> still active, count stays 1
        let st2 = engine.push(24.0);
        assert!(st2.active);
        assert_eq!(st2.drop_count, 1);

        // Recover -> inactive
        let st3 = engine.push(34.0);
        assert!(!st3.active);
        assert_eq!(st3.drop_count, 1);

        // Second drop -> count increments to 2
        let st4 = engine.push(20.0);
        assert!(st4.active);
        assert_eq!(st4.drop_count, 2);
    }
}
