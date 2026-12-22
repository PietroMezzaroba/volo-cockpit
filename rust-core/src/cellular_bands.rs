#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum CellTech {
    NrSa,
    NrNsa,
    LteCa,
    Lte,
    Wcdma,
    Gsm,
    Unknown,
}

impl CellTech {
    pub fn label(self) -> &'static str {
        match self {
            CellTech::NrSa => "5G SA",
            CellTech::NrNsa => "5G NSA",
            CellTech::LteCa => "4G+",
            CellTech::Lte => "4G LTE",
            CellTech::Wcdma => "3G",
            CellTech::Gsm => "2G",
            CellTech::Unknown => "—",
        }
    }

    pub fn generation(self) -> u32 {
        match self {
            CellTech::NrSa => 5,
            CellTech::NrNsa => 5,
            CellTech::LteCa => 4,
            CellTech::Lte => 4,
            CellTech::Wcdma => 3,
            CellTech::Gsm => 2,
            CellTech::Unknown => 0,
        }
    }
}

#[uniffi::export]
pub fn cell_tech_label(tech: CellTech) -> String {
    tech.label().to_string()
}

#[uniffi::export]
pub fn cell_tech_generation(tech: CellTech) -> u32 {
    tech.generation()
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct BandInfo {
    pub band: String,
    pub freq_mhz: f64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct TaDistance {
    pub distance_m: i32,
    pub uncertainty_m: i32,
}

struct LteBandDef {
    name: &'static str,
    f_dl_low: f64,
    n_min: i32,
    n_max: i32,
}

const LTE_BANDS: [LteBandDef; 23] = [
    LteBandDef { name: "B1", f_dl_low: 2110.0, n_min: 0, n_max: 599 },
    LteBandDef { name: "B2", f_dl_low: 1930.0, n_min: 600, n_max: 1199 },
    LteBandDef { name: "B3", f_dl_low: 1805.0, n_min: 1200, n_max: 1949 },
    LteBandDef { name: "B4", f_dl_low: 2110.0, n_min: 1950, n_max: 2399 },
    LteBandDef { name: "B5", f_dl_low: 869.0, n_min: 2400, n_max: 2649 },
    LteBandDef { name: "B7", f_dl_low: 2620.0, n_min: 2750, n_max: 3449 },
    LteBandDef { name: "B8", f_dl_low: 925.0, n_min: 3450, n_max: 3799 },
    LteBandDef { name: "B12", f_dl_low: 729.0, n_min: 5010, n_max: 5179 },
    LteBandDef { name: "B13", f_dl_low: 746.0, n_min: 5180, n_max: 5279 },
    LteBandDef { name: "B17", f_dl_low: 734.0, n_min: 5730, n_max: 5849 },
    LteBandDef { name: "B20", f_dl_low: 791.0, n_min: 6150, n_max: 6449 },
    LteBandDef { name: "B25", f_dl_low: 1930.0, n_min: 8040, n_max: 8689 },
    LteBandDef { name: "B26", f_dl_low: 859.0, n_min: 8690, n_max: 9039 },
    LteBandDef { name: "B28", f_dl_low: 758.0, n_min: 9210, n_max: 9659 },
    LteBandDef { name: "B32", f_dl_low: 1452.0, n_min: 9920, n_max: 10359 },
    LteBandDef { name: "B38", f_dl_low: 2570.0, n_min: 37750, n_max: 38249 },
    LteBandDef { name: "B39", f_dl_low: 1880.0, n_min: 38250, n_max: 38649 },
    LteBandDef { name: "B40", f_dl_low: 2300.0, n_min: 38650, n_max: 39649 },
    LteBandDef { name: "B41", f_dl_low: 2496.0, n_min: 39650, n_max: 41589 },
    LteBandDef { name: "B42", f_dl_low: 3400.0, n_min: 41590, n_max: 43589 },
    LteBandDef { name: "B43", f_dl_low: 3600.0, n_min: 43590, n_max: 45589 },
    LteBandDef { name: "B66", f_dl_low: 2110.0, n_min: 66436, n_max: 67335 },
    LteBandDef { name: "B71", f_dl_low: 617.0, n_min: 68586, n_max: 68935 },
];

#[uniffi::export]
pub fn lookup_lte_earfcn(earfcn: i32) -> Option<BandInfo> {
    for b in &LTE_BANDS {
        if earfcn >= b.n_min && earfcn <= b.n_max {
            let freq_mhz = b.f_dl_low + 0.1 * (earfcn - b.n_min) as f64;
            return Some(BandInfo {
                band: b.name.to_string(),
                freq_mhz,
            });
        }
    }
    None
}

const NR_BAND_RANGES: [(f64, f64, &str); 14] = [
    (617.0, 652.0, "n71"),
    (758.0, 803.0, "n28"),
    (791.0, 821.0, "n20"),
    (925.0, 960.0, "n8"),
    (1805.0, 1880.0, "n3"),
    (2110.0, 2170.0, "n1"),
    (2300.0, 2400.0, "n40"),
    (2570.0, 2620.0, "n38"),
    (2620.0, 2690.0, "n7"),
    (3300.0, 3800.0, "n78"),
    (3800.0, 4200.0, "n77"),
    (4400.0, 5000.0, "n79"),
    (24250.0, 27500.0, "n258"),
    (26500.0, 29500.0, "n257"),
];

fn nr_band_from_freq_mhz(freq_mhz: f64) -> &'static str {
    for &(low, high, name) in &NR_BAND_RANGES {
        if freq_mhz >= low && freq_mhz <= high {
            return name;
        }
    }
    "NR"
}

#[uniffi::export]
pub fn lookup_nr_arfcn(nrarfcn: i32, reported_band: Option<String>) -> Option<BandInfo> {
    let freq_mhz = match nrarfcn {
        0..=599_999 => (nrarfcn as f64) * 0.005,
        600_000..=2_016_666 => 3000.0 + ((nrarfcn - 600_000) as f64) * 0.015,
        2_016_667..=3_279_165 => 24250.08 + ((nrarfcn - 2_016_667) as f64) * 0.06,
        _ => return None,
    };

    let band = reported_band
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| nr_band_from_freq_mhz(freq_mhz).to_string());

    Some(BandInfo { band, freq_mhz })
}

#[uniffi::export]
pub fn timing_advance_distance(tech: CellTech, ta: i32) -> Option<TaDistance> {
    match tech {
        CellTech::Lte | CellTech::LteCa | CellTech::NrNsa if (0..=1282).contains(&ta) => {
            Some(TaDistance {
                distance_m: ((ta as f64) * 78.12).round() as i32,
                uncertainty_m: 39,
            })
        }
        CellTech::NrSa if (0..=2000).contains(&ta) => Some(TaDistance {
            distance_m: ((ta as f64) * 149.9).round() as i32,
            uncertainty_m: 75,
        }),
        CellTech::Gsm if (0..=63).contains(&ta) => Some(TaDistance {
            distance_m: ((ta as f64) * 553.5).round() as i32,
            uncertainty_m: 277,
        }),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_cell_tech_labels_and_generations() {
        assert_eq!(cell_tech_label(CellTech::NrSa), "5G SA");
        assert_eq!(cell_tech_label(CellTech::NrNsa), "5G NSA");
        assert_eq!(cell_tech_label(CellTech::LteCa), "4G+");
        assert_eq!(cell_tech_label(CellTech::Lte), "4G LTE");
        assert_eq!(cell_tech_label(CellTech::Wcdma), "3G");
        assert_eq!(cell_tech_label(CellTech::Gsm), "2G");
        assert_eq!(cell_tech_label(CellTech::Unknown), "—");

        assert_eq!(cell_tech_generation(CellTech::NrSa), 5);
        assert_eq!(cell_tech_generation(CellTech::NrNsa), 5);
        assert_eq!(cell_tech_generation(CellTech::LteCa), 4);
        assert_eq!(cell_tech_generation(CellTech::Lte), 4);
        assert_eq!(cell_tech_generation(CellTech::Wcdma), 3);
        assert_eq!(cell_tech_generation(CellTech::Gsm), 2);
        assert_eq!(cell_tech_generation(CellTech::Unknown), 0);
    }

    #[test]
    fn test_lte_earfcn_b3_b7_b20() {
        let b3 = lookup_lte_earfcn(1500).expect("B3");
        assert_eq!(b3.band, "B3");
        assert!((b3.freq_mhz - 1835.0).abs() < 1e-6);

        let b7 = lookup_lte_earfcn(3100).expect("B7");
        assert_eq!(b7.band, "B7");
        assert!((b7.freq_mhz - 2655.0).abs() < 1e-6);

        let b20 = lookup_lte_earfcn(6300).expect("B20");
        assert_eq!(b20.band, "B20");
        assert!((b20.freq_mhz - 806.0).abs() < 1e-6);

        assert!(lookup_lte_earfcn(-1).is_none());
        assert!(lookup_lte_earfcn(99_999).is_none());
    }

    #[test]
    fn test_nr_arfcn_n78_n28_and_reported_band() {
        // n78: 640_000 -> 3000 + 40_000 * 0.015 = 3600 MHz
        let n78 = lookup_nr_arfcn(640_000, None).expect("n78");
        assert_eq!(n78.band, "n78");
        assert!((n78.freq_mhz - 3600.0).abs() < 1e-6);

        // n28: 155_000 -> 155_000 * 0.005 = 775 MHz
        let n28 = lookup_nr_arfcn(155_000, None).expect("n28");
        assert_eq!(n28.band, "n28");
        assert!((n28.freq_mhz - 775.0).abs() < 1e-6);

        // Reported band overrides fallback
        let custom = lookup_nr_arfcn(155_000, Some("n28a".to_string())).expect("custom");
        assert_eq!(custom.band, "n28a");

        // Out-of-range
        assert!(lookup_nr_arfcn(-1, None).is_none());
        assert!(lookup_nr_arfcn(4_000_000, None).is_none());
    }

    #[test]
    fn test_timing_advance_distance() {
        let lte = timing_advance_distance(CellTech::Lte, 10).expect("LTE TA");
        assert_eq!(lte, TaDistance { distance_m: 781, uncertainty_m: 39 });

        let nsa = timing_advance_distance(CellTech::NrNsa, 10).expect("NSA TA");
        assert_eq!(nsa, lte);

        let sa = timing_advance_distance(CellTech::NrSa, 10).expect("NR SA TA");
        assert_eq!(sa, TaDistance { distance_m: 1499, uncertainty_m: 75 });

        let gsm = timing_advance_distance(CellTech::Gsm, 2).expect("GSM TA");
        assert_eq!(gsm, TaDistance { distance_m: 1107, uncertainty_m: 277 });

        assert!(timing_advance_distance(CellTech::Gsm, 64).is_none());
        assert!(timing_advance_distance(CellTech::Lte, -1).is_none());
        assert!(timing_advance_distance(CellTech::Wcdma, 5).is_none());
    }
}
