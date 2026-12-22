use std::collections::HashSet;
use std::sync::{Arc, Mutex};

use crate::cellular_bands::{timing_advance_distance, CellTech};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum CheckStatus {
    Ok,
    Warn,
    Alert,
    Info,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct CellSnapshot {
    pub key: String,
    pub tech: CellTech,
    pub registered: bool,
    pub operator_name: String,
    pub mcc: Option<String>,
    pub mnc: Option<String>,
    pub cell_id: Option<i64>,
    pub node_id: Option<i64>,
    pub sector_id: Option<i32>,
    pub pci: Option<i32>,
    pub tac: Option<i32>,
    pub arfcn: Option<i32>,
    pub bandwidth_khz: Option<i32>,
    pub rsrp_dbm: Option<i32>,
    pub rsrq_db: Option<i32>,
    pub sinr_db: Option<i32>,
    pub cqi: Option<i32>,
    pub timing_advance: Option<i32>,
    pub ta_distance_m: Option<i32>,
    pub ta_uncertainty_m: Option<i32>,
    pub band: Option<String>,
    pub freq_mhz: Option<f64>,
    pub level: i32,
    pub is_endc_available: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SecurityCheck {
    pub id: String,
    pub title: String,
    pub detail: String,
    pub status: CheckStatus,
    pub points: i32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SecurityEvent {
    pub epoch_ms: i64,
    pub severity: CheckStatus,
    pub title: String,
    pub detail: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ImsiAssessment {
    pub score: i32,
    pub level: u32,
    pub summary: String,
    pub checks: Vec<SecurityCheck>,
    pub new_events: Vec<SecurityEvent>,
    pub unique_cells: u32,
    pub unique_tacs: u32,
    pub handover_count: u32,
}

#[derive(Default)]
struct EngineState {
    seen_cells: HashSet<String>,
    seen_tacs: HashSet<i32>,
    last_cell_key: Option<String>,
    handover_count: u32,

    highest_gen: u32,
    last_tech: Option<CellTech>,
    downgrade_hold_until_ms: i64,

    last_tac: Option<i32>,
    tac_hold_until_ms: i64,
    last_tac_jump_detail: Option<String>,

    ta_geo_alert_active: bool,

    last_neighbor_count: u32,
    neighbor_drop_streak: u32,

    last_plmn: Option<String>,
    plmn_hold_until_ms: i64,
    last_plmn_change_detail: Option<String>,
}

#[derive(uniffi::Object)]
pub struct ImsiDetectorEngine {
    inner: Mutex<EngineState>,
}

impl Default for ImsiDetectorEngine {
    fn default() -> Self {
        Self {
            inner: Mutex::new(EngineState::default()),
        }
    }
}

#[uniffi::export]
impl ImsiDetectorEngine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }

    pub fn reset(&self) {
        let mut state = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        *state = EngineState::default();
    }

    #[allow(clippy::too_many_arguments)]
    pub fn evaluate(
        &self,
        now_ms: i64,
        serving: Option<CellSnapshot>,
        display_tech: CellTech,
        neighbor_count: u32,
        user_speed_kmh: Option<f32>,
        tower_distance_m: Option<i32>,
        is_roaming: bool,
    ) -> ImsiAssessment {
        let mut state = self.inner.lock().unwrap_or_else(|e| e.into_inner());

        let Some(cell) = serving else {
            return ImsiAssessment {
                score: 0,
                level: 0,
                summary: "Nessuna cella servente".to_string(),
                checks: Vec::new(),
                new_events: Vec::new(),
                unique_cells: state.seen_cells.len() as u32,
                unique_tacs: state.seen_tacs.len() as u32,
                handover_count: state.handover_count,
            };
        };

        let mut checks = Vec::with_capacity(5);
        let mut new_events = Vec::new();

        // Session cell / handover / TAC tracking
        if !cell.key.is_empty() {
            state.seen_cells.insert(cell.key.clone());
            if let Some(ref prev_key) = state.last_cell_key {
                if prev_key != &cell.key {
                    state.handover_count = state.handover_count.saturating_add(1);
                }
            }
            state.last_cell_key = Some(cell.key.clone());
        }
        if let Some(tac) = cell.tac {
            state.seen_tacs.insert(tac);
        }

        let effective_tech = if display_tech != CellTech::Unknown {
            display_tech
        } else {
            cell.tech
        };
        let current_gen = effective_tech.generation().max(cell.tech.generation());
        state.highest_gen = state.highest_gen.max(current_gen);

        // 1. Downgrade check
        let downgrade_check = match effective_tech {
            CellTech::Gsm => {
                let pts = if state.highest_gen >= 4 { 55 } else { 35 };
                state.downgrade_hold_until_ms =
                    state.downgrade_hold_until_ms.max(now_ms.saturating_add(120_000));
                let detail = if state.highest_gen >= 4 {
                    format!(
                        "Downgrade attivo su 2G GSM (picco sessione {}G)",
                        state.highest_gen
                    )
                } else {
                    "Connessione attiva su rete 2G GSM".to_string()
                };
                if state.last_tech != Some(CellTech::Gsm) {
                    new_events.push(SecurityEvent {
                        epoch_ms: now_ms,
                        severity: CheckStatus::Alert,
                        title: "Downgrade 2G rilevato".to_string(),
                        detail: detail.clone(),
                    });
                }
                SecurityCheck {
                    id: "downgrade".to_string(),
                    title: "Downgrade rete".to_string(),
                    detail,
                    status: CheckStatus::Alert,
                    points: pts,
                }
            }
            CellTech::Wcdma if state.highest_gen >= 4 => {
                state.downgrade_hold_until_ms =
                    state.downgrade_hold_until_ms.max(now_ms.saturating_add(60_000));
                let detail = format!(
                    "Downgrade attivo su 3G WCDMA (picco sessione {}G)",
                    state.highest_gen
                );
                if state.last_tech != Some(CellTech::Wcdma) {
                    new_events.push(SecurityEvent {
                        epoch_ms: now_ms,
                        severity: CheckStatus::Warn,
                        title: "Downgrade 3G rilevato".to_string(),
                        detail: detail.clone(),
                    });
                }
                SecurityCheck {
                    id: "downgrade".to_string(),
                    title: "Downgrade rete".to_string(),
                    detail,
                    status: CheckStatus::Warn,
                    points: 22,
                }
            }
            _ => {
                if now_ms < state.downgrade_hold_until_ms {
                    let rem_s = (state.downgrade_hold_until_ms - now_ms) / 1000;
                    SecurityCheck {
                        id: "downgrade".to_string(),
                        title: "Downgrade rete".to_string(),
                        detail: format!("Downgrade recente in finestra di osservazione ({rem_s}s)"),
                        status: CheckStatus::Warn,
                        points: 15,
                    }
                } else {
                    SecurityCheck {
                        id: "downgrade".to_string(),
                        title: "Downgrade rete".to_string(),
                        detail: format!("Tecnologia attiva {}", effective_tech.label()),
                        status: CheckStatus::Ok,
                        points: 0,
                    }
                }
            }
        };
        state.last_tech = Some(effective_tech);
        checks.push(downgrade_check);

        // 2. TAC jump check
        if let Some(tac) = cell.tac {
            if let Some(prev_tac) = state.last_tac {
                if tac != prev_tac {
                    let stationary = user_speed_kmh.map(|s| s < 5.0).unwrap_or(true);
                    if stationary {
                        state.tac_hold_until_ms =
                            state.tac_hold_until_ms.max(now_ms.saturating_add(180_000));
                        let detail = format!("TAC cambiato da {prev_tac} a {tac} da fermo");
                        state.last_tac_jump_detail = Some(detail.clone());
                        new_events.push(SecurityEvent {
                            epoch_ms: now_ms,
                            severity: CheckStatus::Warn,
                            title: "Salto TAC da fermo".to_string(),
                            detail,
                        });
                    } else {
                        let spd = user_speed_kmh.unwrap_or(0.0);
                        new_events.push(SecurityEvent {
                            epoch_ms: now_ms,
                            severity: CheckStatus::Info,
                            title: "Cambio TAC in movimento".to_string(),
                            detail: format!("TAC {prev_tac} -> {tac} ({spd:.1} km/h)"),
                        });
                    }
                }
            }
            state.last_tac = Some(tac);
        }
        let tac_check = if now_ms < state.tac_hold_until_ms {
            SecurityCheck {
                id: "tac".to_string(),
                title: "Coerenza TAC".to_string(),
                detail: state
                    .last_tac_jump_detail
                    .clone()
                    .unwrap_or_else(|| "Salto TAC recente da fermo".to_string()),
                status: CheckStatus::Warn,
                points: 20,
            }
        } else {
            let detail = match cell.tac {
                Some(t) => format!("TAC stabile ({t})"),
                None => "TAC non disponibile".to_string(),
            };
            SecurityCheck {
                id: "tac".to_string(),
                title: "Coerenza TAC".to_string(),
                detail,
                status: CheckStatus::Ok,
                points: 0,
            }
        };
        checks.push(tac_check);

        // 3. TA vs Geo distance check
        let ta_m = cell.ta_distance_m.or_else(|| {
            cell.timing_advance
                .and_then(|ta| timing_advance_distance(effective_tech, ta).map(|d| d.distance_m))
        });
        let rsrp = cell.rsrp_dbm;

        let ta_geo_check = match (ta_m, tower_distance_m) {
            (Some(ta_dist), Some(tower_dist)) => {
                let delta = (ta_dist - tower_dist).abs();
                if delta > 3500 && ta_dist < 400 && rsrp.map(|r| r > -75).unwrap_or(false) {
                    let detail = format!(
                        "TA {ta_dist}m vs torre {tower_dist}m (Δ {delta}m), RSRP {} dBm",
                        rsrp.unwrap_or(0)
                    );
                    if !state.ta_geo_alert_active {
                        state.ta_geo_alert_active = true;
                        new_events.push(SecurityEvent {
                            epoch_ms: now_ms,
                            severity: CheckStatus::Alert,
                            title: "Anomalia TA / distanza torre".to_string(),
                            detail: detail.clone(),
                        });
                    }
                    SecurityCheck {
                        id: "ta_geo".to_string(),
                        title: "Coerenza TA / Geo".to_string(),
                        detail,
                        status: CheckStatus::Alert,
                        points: 25,
                    }
                } else if delta > 2500 {
                    state.ta_geo_alert_active = false;
                    SecurityCheck {
                        id: "ta_geo".to_string(),
                        title: "Coerenza TA / Geo".to_string(),
                        detail: format!("Scarto TA {ta_dist}m vs torre {tower_dist}m (Δ {delta}m)"),
                        status: CheckStatus::Info,
                        points: 10,
                    }
                } else {
                    state.ta_geo_alert_active = false;
                    SecurityCheck {
                        id: "ta_geo".to_string(),
                        title: "Coerenza TA / Geo".to_string(),
                        detail: format!("TA {ta_dist}m coerente con torre {tower_dist}m"),
                        status: CheckStatus::Ok,
                        points: 0,
                    }
                }
            }
            (Some(ta_dist), None) => {
                if rsrp.map(|r| r > -65).unwrap_or(false) && ta_dist > 1500 {
                    let detail = format!(
                        "Segnale molto forte ({} dBm) con TA elevato ({ta_dist}m)",
                        rsrp.unwrap_or(0)
                    );
                    if !state.ta_geo_alert_active {
                        state.ta_geo_alert_active = true;
                        new_events.push(SecurityEvent {
                            epoch_ms: now_ms,
                            severity: CheckStatus::Warn,
                            title: "Incoerenza RSRP / TA".to_string(),
                            detail: detail.clone(),
                        });
                    }
                    SecurityCheck {
                        id: "ta_geo".to_string(),
                        title: "Coerenza TA / Geo".to_string(),
                        detail,
                        status: CheckStatus::Warn,
                        points: 18,
                    }
                } else {
                    state.ta_geo_alert_active = false;
                    SecurityCheck {
                        id: "ta_geo".to_string(),
                        title: "Coerenza TA / Geo".to_string(),
                        detail: format!("TA {ta_dist}m (posizione torre non nota)"),
                        status: CheckStatus::Ok,
                        points: 0,
                    }
                }
            }
            _ => {
                state.ta_geo_alert_active = false;
                SecurityCheck {
                    id: "ta_geo".to_string(),
                    title: "Coerenza TA / Geo".to_string(),
                    detail: "Timing Advance non disponibile".to_string(),
                    status: CheckStatus::Info,
                    points: 0,
                }
            }
        };
        checks.push(ta_geo_check);

        // 4. Neighbor cells sudden drop check
        if neighbor_count > 0 {
            state.last_neighbor_count = neighbor_count;
            state.neighbor_drop_streak = 0;
        } else if state.last_neighbor_count >= 3 && rsrp.map(|r| r > -80).unwrap_or(false) {
            state.neighbor_drop_streak = state.neighbor_drop_streak.saturating_add(1);
        } else {
            state.neighbor_drop_streak = 0;
        }

        let neighbors_check = if state.neighbor_drop_streak >= 3 {
            let detail = format!(
                "0 celle adiacenti con RSRP {} dBm (prima: {}, streak: {})",
                rsrp.unwrap_or(0),
                state.last_neighbor_count,
                state.neighbor_drop_streak
            );
            if state.neighbor_drop_streak == 3 {
                new_events.push(SecurityEvent {
                    epoch_ms: now_ms,
                    severity: CheckStatus::Warn,
                    title: "Sparizione celle adiacenti".to_string(),
                    detail: detail.clone(),
                });
            }
            SecurityCheck {
                id: "neighbors".to_string(),
                title: "Celle adiacenti".to_string(),
                detail,
                status: CheckStatus::Warn,
                points: 20,
            }
        } else {
            SecurityCheck {
                id: "neighbors".to_string(),
                title: "Celle adiacenti".to_string(),
                detail: format!("{neighbor_count} celle adiacenti rilevate"),
                status: CheckStatus::Ok,
                points: 0,
            }
        };
        checks.push(neighbors_check);

        // 5. Unexpected PLMN change check
        let current_plmn = match (cell.mcc.as_deref(), cell.mnc.as_deref()) {
            (Some(mcc), Some(mnc)) if !mcc.is_empty() && !mnc.is_empty() => {
                Some(format!("{mcc}-{mnc}"))
            }
            _ => None,
        };
        if let Some(plmn) = current_plmn {
            let plmn_change = state
                .last_plmn
                .as_ref()
                .filter(|prev| *prev != &plmn && !is_roaming)
                .map(|prev| format!("PLMN cambiato da {prev} a {plmn} senza roaming"));
            if let Some(detail) = plmn_change {
                state.plmn_hold_until_ms =
                    state.plmn_hold_until_ms.max(now_ms.saturating_add(180_000));
                state.last_plmn_change_detail = Some(detail.clone());
                new_events.push(SecurityEvent {
                    epoch_ms: now_ms,
                    severity: CheckStatus::Warn,
                    title: "Cambio PLMN imprevisto".to_string(),
                    detail,
                });
            }
            state.last_plmn = Some(plmn);
        }
        let plmn_check = if now_ms < state.plmn_hold_until_ms {
            SecurityCheck {
                id: "plmn".to_string(),
                title: "Coerenza PLMN".to_string(),
                detail: state
                    .last_plmn_change_detail
                    .clone()
                    .unwrap_or_else(|| "Cambio PLMN recente senza roaming".to_string()),
                status: CheckStatus::Warn,
                points: 20,
            }
        } else {
            let detail = match state.last_plmn.as_deref() {
                Some(p) => format!("PLMN coerente ({p})"),
                None => "PLMN non disponibile".to_string(),
            };
            SecurityCheck {
                id: "plmn".to_string(),
                title: "Coerenza PLMN".to_string(),
                detail,
                status: CheckStatus::Ok,
                points: 0,
            }
        };
        checks.push(plmn_check);

        let raw_score: i32 = checks.iter().map(|c| c.points).sum();
        let score = raw_score.clamp(0, 100);
        let level: u32 = if score >= 55 {
            3
        } else if score >= 30 {
            2
        } else if score >= 15 {
            1
        } else {
            0
        };
        let summary = match level {
            3 => "Allerta alta: possibili indicatori IMSI catcher".to_string(),
            2 => "Anomalia rilevata: verificare parametri di rete".to_string(),
            1 => "Attenzione lieve: monitoraggio attivo".to_string(),
            _ => "Rete coerente: nessuna anomalia rilevata".to_string(),
        };

        ImsiAssessment {
            score,
            level,
            summary,
            checks,
            new_events,
            unique_cells: state.seen_cells.len() as u32,
            unique_tacs: state.seen_tacs.len() as u32,
            handover_count: state.handover_count,
        }
    }
}

fn csv_escape(value: &str) -> String {
    if value.contains(',') || value.contains('"') || value.contains('\n') || value.contains('\r') {
        format!("\"{}\"", value.replace('"', "\"\""))
    } else {
        value.to_string()
    }
}

fn opt_i32(v: Option<i32>) -> String {
    v.map(|x| x.to_string()).unwrap_or_default()
}

fn opt_i64(v: Option<i64>) -> String {
    v.map(|x| x.to_string()).unwrap_or_default()
}

fn opt_f64(v: Option<f64>) -> String {
    v.map(|x| format!("{x:.6}")).unwrap_or_default()
}

fn opt_f32(v: Option<f32>) -> String {
    v.map(|x| format!("{x:.2}")).unwrap_or_default()
}

#[uniffi::export]
pub fn format_cell_csv_header() -> String {
    [
        "timestamp_ms",
        "lat",
        "lon",
        "speed_kmh",
        "key",
        "tech",
        "registered",
        "operator_name",
        "mcc",
        "mnc",
        "cell_id",
        "node_id",
        "sector_id",
        "pci",
        "tac",
        "arfcn",
        "bandwidth_khz",
        "rsrp_dbm",
        "rsrq_db",
        "sinr_db",
        "cqi",
        "timing_advance",
        "ta_distance_m",
        "ta_uncertainty_m",
        "band",
        "freq_mhz",
        "level",
        "is_endc_available",
        "neighbor_count",
        "imsi_score",
        "imsi_level",
    ]
    .join(",")
}

#[allow(clippy::too_many_arguments)]
#[uniffi::export]
pub fn format_cell_csv_row(
    timestamp_ms: i64,
    lat: Option<f64>,
    lon: Option<f64>,
    speed_kmh: Option<f32>,
    cell: CellSnapshot,
    neighbor_count: u32,
    imsi_score: i32,
    imsi_level: u32,
) -> String {
    let fields: [String; 31] = [
        timestamp_ms.to_string(),
        opt_f64(lat),
        opt_f64(lon),
        opt_f32(speed_kmh),
        csv_escape(&cell.key),
        csv_escape(cell.tech.label()),
        cell.registered.to_string(),
        csv_escape(&cell.operator_name),
        csv_escape(cell.mcc.as_deref().unwrap_or("")),
        csv_escape(cell.mnc.as_deref().unwrap_or("")),
        opt_i64(cell.cell_id),
        opt_i64(cell.node_id),
        opt_i32(cell.sector_id),
        opt_i32(cell.pci),
        opt_i32(cell.tac),
        opt_i32(cell.arfcn),
        opt_i32(cell.bandwidth_khz),
        opt_i32(cell.rsrp_dbm),
        opt_i32(cell.rsrq_db),
        opt_i32(cell.sinr_db),
        opt_i32(cell.cqi),
        opt_i32(cell.timing_advance),
        opt_i32(cell.ta_distance_m),
        opt_i32(cell.ta_uncertainty_m),
        csv_escape(cell.band.as_deref().unwrap_or("")),
        cell.freq_mhz.map(|f| format!("{f:.2}")).unwrap_or_default(),
        cell.level.to_string(),
        cell.is_endc_available.to_string(),
        neighbor_count.to_string(),
        imsi_score.to_string(),
        imsi_level.to_string(),
    ];
    fields.join(",")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_cell(tech: CellTech) -> CellSnapshot {
        CellSnapshot {
            key: "222-10-12345".to_string(),
            tech,
            registered: true,
            operator_name: "Vodafone IT".to_string(),
            mcc: Some("222".to_string()),
            mnc: Some("10".to_string()),
            cell_id: Some(12345),
            node_id: Some(48),
            sector_id: Some(1),
            pci: Some(120),
            tac: Some(30100),
            arfcn: Some(1500),
            bandwidth_khz: Some(20000),
            rsrp_dbm: Some(-85),
            rsrq_db: Some(-10),
            sinr_db: Some(15),
            cqi: Some(12),
            timing_advance: Some(5),
            ta_distance_m: Some(391),
            ta_uncertainty_m: Some(39),
            band: Some("B3".to_string()),
            freq_mhz: Some(1835.0),
            level: 4,
            is_endc_available: false,
        }
    }

    #[test]
    fn test_2g_downgrade_alert_and_hold() {
        let engine = ImsiDetectorEngine::new();
        let lte = sample_cell(CellTech::Lte);
        let a1 = engine.evaluate(1_000, Some(lte.clone()), CellTech::Lte, 4, Some(0.0), None, false);
        assert_eq!(a1.score, 0);
        assert_eq!(a1.level, 0);

        let mut gsm = sample_cell(CellTech::Gsm);
        gsm.key = "222-10-999".to_string();
        let a2 = engine.evaluate(2_000, Some(gsm), CellTech::Gsm, 4, Some(0.0), None, false);
        assert_eq!(a2.score, 55);
        assert_eq!(a2.level, 3);
        assert_eq!(a2.handover_count, 1);
        assert!(a2.checks.iter().any(|c| c.id == "downgrade" && c.status == CheckStatus::Alert && c.points == 55));
        assert!(a2.new_events.iter().any(|e| e.severity == CheckStatus::Alert));

        // Return to LTE within 120s hold -> +15 WARN
        let a3 = engine.evaluate(50_000, Some(lte.clone()), CellTech::Lte, 4, Some(0.0), None, false);
        assert_eq!(a3.score, 15);
        assert_eq!(a3.level, 1);
        assert!(a3.checks.iter().any(|c| c.id == "downgrade" && c.status == CheckStatus::Warn && c.points == 15));

        // After 120s hold expires -> 0 OK
        let a4 = engine.evaluate(130_000, Some(lte), CellTech::Lte, 4, Some(0.0), None, false);
        assert_eq!(a4.score, 0);
        assert_eq!(a4.level, 0);
    }

    #[test]
    fn test_stationary_tac_jump_and_moving_tac_info() {
        let engine = ImsiDetectorEngine::new();
        let mut cell = sample_cell(CellTech::Lte);
        engine.evaluate(1_000, Some(cell.clone()), CellTech::Lte, 4, Some(0.0), None, false);

        // Jump TAC while stationary (< 5 km/h)
        cell.tac = Some(30200);
        let a = engine.evaluate(2_000, Some(cell.clone()), CellTech::Lte, 4, Some(1.5), None, false);
        assert_eq!(a.score, 20);
        assert_eq!(a.level, 1);
        assert_eq!(a.unique_tacs, 2);
        assert!(a.checks.iter().any(|c| c.id == "tac" && c.status == CheckStatus::Warn && c.points == 20));
        assert!(a.new_events.iter().any(|e| e.severity == CheckStatus::Warn));

        // After hold expires, jump TAC while moving (>= 5 km/h) -> INFO event, 0 points
        cell.tac = Some(30300);
        let b = engine.evaluate(200_000, Some(cell), CellTech::Lte, 4, Some(50.0), None, false);
        assert_eq!(b.score, 0);
        assert!(b.new_events.iter().any(|e| e.severity == CheckStatus::Info));
    }

    #[test]
    fn test_neighbor_drop_streak_fires_once_at_3() {
        let engine = ImsiDetectorEngine::new();
        let mut cell = sample_cell(CellTech::Lte);
        cell.rsrp_dbm = Some(-70); // > -80

        engine.evaluate(1_000, Some(cell.clone()), CellTech::Lte, 5, Some(0.0), None, false);

        let t1 = engine.evaluate(2_000, Some(cell.clone()), CellTech::Lte, 0, Some(0.0), None, false);
        assert_eq!(t1.score, 0);
        assert!(t1.new_events.is_empty());

        let t2 = engine.evaluate(3_000, Some(cell.clone()), CellTech::Lte, 0, Some(0.0), None, false);
        assert_eq!(t2.score, 0);
        assert!(t2.new_events.is_empty());

        let t3 = engine.evaluate(4_000, Some(cell.clone()), CellTech::Lte, 0, Some(0.0), None, false);
        assert_eq!(t3.score, 20);
        assert!(t3.checks.iter().any(|c| c.id == "neighbors" && c.status == CheckStatus::Warn && c.points == 20));
        assert_eq!(t3.new_events.len(), 1);

        // 4th tick: still +20 WARN, but NO duplicate event
        let t4 = engine.evaluate(5_000, Some(cell), CellTech::Lte, 0, Some(0.0), None, false);
        assert_eq!(t4.score, 20);
        assert!(t4.new_events.is_empty());
    }

    #[test]
    fn test_ta_geo_mismatch_and_fallback() {
        let engine = ImsiDetectorEngine::new();
        let mut cell = sample_cell(CellTech::Lte);
        cell.ta_distance_m = Some(156); // < 400
        cell.rsrp_dbm = Some(-68); // > -75

        // delta = |156 - 4200| = 4044 > 3500 -> +25 ALERT
        let a = engine.evaluate(1_000, Some(cell.clone()), CellTech::Lte, 4, Some(0.0), Some(4200), false);
        assert_eq!(a.score, 25);
        assert!(a.checks.iter().any(|c| c.id == "ta_geo" && c.status == CheckStatus::Alert && c.points == 25));

        // delta = 3000 (> 2500, but ta_m >= 400) -> +10 INFO
        cell.ta_distance_m = Some(500);
        let b = engine.evaluate(2_000, Some(cell.clone()), CellTech::Lte, 4, Some(0.0), Some(3500), false);
        assert_eq!(b.score, 10);
        assert!(b.checks.iter().any(|c| c.id == "ta_geo" && c.status == CheckStatus::Info && c.points == 10));

        // Fallback without tower_distance_m: rsrp > -65 && ta_m > 1500 -> +18 WARN
        cell.rsrp_dbm = Some(-60);
        cell.ta_distance_m = Some(2000);
        let c = engine.evaluate(3_000, Some(cell), CellTech::Lte, 4, Some(0.0), None, false);
        assert_eq!(c.score, 18);
        assert!(c.checks.iter().any(|c| c.id == "ta_geo" && c.status == CheckStatus::Warn && c.points == 18));
    }

    #[test]
    fn test_plmn_change_and_reset() {
        let engine = ImsiDetectorEngine::new();
        let mut cell = sample_cell(CellTech::Lte);
        engine.evaluate(1_000, Some(cell.clone()), CellTech::Lte, 4, Some(0.0), None, false);

        // Unexpected PLMN change while not roaming -> +20 WARN
        cell.mnc = Some("88".to_string());
        let a = engine.evaluate(2_000, Some(cell.clone()), CellTech::Lte, 4, Some(0.0), None, false);
        assert_eq!(a.score, 20);
        assert!(a.checks.iter().any(|c| c.id == "plmn" && c.status == CheckStatus::Warn && c.points == 20));
        assert!(a.new_events.iter().any(|e| e.severity == CheckStatus::Warn));

        // Reset clears all holds and counters
        engine.reset();
        let b = engine.evaluate(3_000, Some(cell), CellTech::Lte, 4, Some(0.0), None, false);
        assert_eq!(b.score, 0);
        assert_eq!(b.unique_cells, 1);
        assert_eq!(b.handover_count, 0);
    }

    #[test]
    fn test_csv_header_and_row_rfc4180() {
        let header = format_cell_csv_header();
        assert_eq!(header.split(',').count(), 31);

        let mut cell = sample_cell(CellTech::Lte);
        cell.operator_name = "Op, \"Quoted\"".to_string();
        let row = format_cell_csv_row(
            1_700_000_000_000,
            Some(45.123456),
            Some(9.654321),
            Some(12.5),
            cell,
            4,
            25,
            1,
        );
        assert!(row.contains("\"Op, \"\"Quoted\"\"\""));
        // Verify non-quoted row has exact 31 columns
        let plain = format_cell_csv_row(
            1_700_000_000_000,
            Some(45.0),
            Some(9.0),
            None,
            sample_cell(CellTech::NrSa),
            2,
            0,
            0,
        );
        assert_eq!(plain.split(',').count(), 31);
    }
}
