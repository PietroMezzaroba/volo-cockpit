use std::sync::Arc;

use crate::geo_math::{bearing_deg, compass_sector, haversine_km};

const MAX_CITY_DIST_KM: f64 = 400.0;
const KM_PER_DEG_LAT: f64 = 111.2;

#[derive(Debug, Clone, uniffi::Record)]
pub struct OverflightInfo {
    pub country: Option<String>,
    pub iso2: Option<String>,
    pub sea: Option<String>,
    pub nearest_city: Option<String>,
    pub city_country: Option<String>,
    pub city_region: Option<String>,
    pub city_dist_km: Option<f64>,
    pub city_bearing_deg: Option<f64>,
    pub city_compass: Option<String>,
    pub summary: String,
}

#[derive(Debug, Clone)]
struct Ring {
    points: Vec<(f64, f64)>,
    min_lat: f64,
    max_lat: f64,
    min_lon: f64,
    max_lon: f64,
}

#[derive(Debug, Clone)]
struct GeoPolygon {
    name: String,
    iso2: Option<String>,
    rings: Vec<Ring>,
    min_lat: f64,
    max_lat: f64,
    min_lon: f64,
    max_lon: f64,
    bbox_area: f64,
}

impl GeoPolygon {
    fn new(name: String, iso2: Option<String>) -> Self {
        Self {
            name,
            iso2,
            rings: Vec::new(),
            min_lat: f64::INFINITY,
            max_lat: f64::NEG_INFINITY,
            min_lon: f64::INFINITY,
            max_lon: f64::NEG_INFINITY,
            bbox_area: f64::INFINITY,
        }
    }

    fn push_ring(&mut self, ring: Ring) {
        if ring.min_lat < self.min_lat {
            self.min_lat = ring.min_lat;
        }
        if ring.max_lat > self.max_lat {
            self.max_lat = ring.max_lat;
        }
        if ring.min_lon < self.min_lon {
            self.min_lon = ring.min_lon;
        }
        if ring.max_lon > self.max_lon {
            self.max_lon = ring.max_lon;
        }
        self.bbox_area = (self.max_lat - self.min_lat) * (self.max_lon - self.min_lon);
        self.rings.push(ring);
    }

    fn contains(&self, lat: f64, lon: f64) -> bool {
        if self.rings.is_empty()
            || lat < self.min_lat
            || lat > self.max_lat
            || lon < self.min_lon
            || lon > self.max_lon
        {
            return false;
        }
        self.rings.iter().any(|ring| point_in_ring(lat, lon, ring))
    }
}

#[derive(Debug, Clone)]
struct GeoPlace {
    name: String,
    country: String,
    region: String,
    lat: f64,
    lon: f64,
    pop_factor: f64,
}

enum ActivePoly {
    None,
    Country(usize),
    Sea(usize),
}

fn parse_ring(coord_list: &str) -> Option<Ring> {
    let mut points = Vec::new();
    let mut min_lat = f64::INFINITY;
    let mut max_lat = f64::NEG_INFINITY;
    let mut min_lon = f64::INFINITY;
    let mut max_lon = f64::NEG_INFINITY;

    for pair in coord_list.split(';') {
        let pair = pair.trim();
        if pair.is_empty() {
            continue;
        }
        let Some((lat_s, lon_s)) = pair.split_once(',') else {
            continue;
        };
        let (Ok(lat_i), Ok(lon_i)) = (lat_s.trim().parse::<i32>(), lon_s.trim().parse::<i32>())
        else {
            continue;
        };
        let lat = lat_i as f64 / 100.0;
        let lon = lon_i as f64 / 100.0;
        if lat < min_lat {
            min_lat = lat;
        }
        if lat > max_lat {
            max_lat = lat;
        }
        if lon < min_lon {
            min_lon = lon;
        }
        if lon > max_lon {
            max_lon = lon;
        }
        points.push((lat, lon));
    }

    if points.len() < 3 {
        return None;
    }

    Some(Ring {
        points,
        min_lat,
        max_lat,
        min_lon,
        max_lon,
    })
}

fn point_in_ring(lat: f64, lon: f64, ring: &Ring) -> bool {
    if lat < ring.min_lat || lat > ring.max_lat || lon < ring.min_lon || lon > ring.max_lon {
        return false;
    }
    let pts = &ring.points;
    let n = pts.len();
    if n < 3 {
        return false;
    }
    let mut inside = false;
    let mut j = n - 1;
    for i in 0..n {
        let (yi, xi) = pts[i];
        let (yj, xj) = pts[j];
        let crosses =
            ((yi > lat) != (yj > lat)) && (lon < (xj - xi) * (lat - yi) / (yj - yi) + xi);
        if crosses {
            inside = !inside;
        }
        j = i;
    }
    inside
}

fn find_smallest_containing(polys: &[GeoPolygon], lat: f64, lon: f64) -> Option<&GeoPolygon> {
    let mut best: Option<&GeoPolygon> = None;
    for poly in polys {
        if let Some(curr) = best {
            if poly.bbox_area >= curr.bbox_area {
                continue;
            }
        }
        if poly.contains(lat, lon) {
            best = Some(poly);
        }
    }
    best
}

#[derive(uniffi::Object)]
pub struct FlightGeoEngine {
    countries: Vec<GeoPolygon>,
    seas: Vec<GeoPolygon>,
    /// Sorted by ascending latitude for fast range lookup
    places: Vec<GeoPlace>,
}

#[uniffi::export]
impl FlightGeoEngine {
    #[uniffi::constructor]
    pub fn from_text(data: String) -> Arc<Self> {
        let mut countries: Vec<GeoPolygon> = Vec::new();
        let mut seas: Vec<GeoPolygon> = Vec::new();
        let mut places: Vec<GeoPlace> = Vec::new();
        let mut active = ActivePoly::None;

        for raw_line in data.lines() {
            let line = raw_line.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }

            let mut parts = line.split('|');
            let Some(tag) = parts.next() else {
                continue;
            };

            match tag {
                "C" => {
                    if let Some(name) = parts.next() {
                        let iso2 = parts
                            .next()
                            .map(|s| s.trim().to_string())
                            .filter(|s| !s.is_empty());
                        countries.push(GeoPolygon::new(name.trim().to_string(), iso2));
                        active = ActivePoly::Country(countries.len() - 1);
                    }
                }
                "S" => {
                    if let Some(name) = parts.next() {
                        seas.push(GeoPolygon::new(name.trim().to_string(), None));
                        active = ActivePoly::Sea(seas.len() - 1);
                    }
                }
                "R" => {
                    if let Some(coords) = parts.next() {
                        if let Some(ring) = parse_ring(coords) {
                            match active {
                                ActivePoly::Country(idx) => countries[idx].push_ring(ring),
                                ActivePoly::Sea(idx) => seas[idx].push_ring(ring),
                                ActivePoly::None => {}
                            }
                        }
                    }
                }
                "P" => {
                    let (
                        Some(name),
                        Some(country),
                        Some(region),
                        Some(pop_s),
                        Some(lat_s),
                        Some(lon_s),
                    ) = (
                        parts.next(),
                        parts.next(),
                        parts.next(),
                        parts.next(),
                        parts.next(),
                        parts.next(),
                    )
                    else {
                        continue;
                    };

                    let (Ok(lat_i), Ok(lon_i)) =
                        (lat_s.trim().parse::<i32>(), lon_s.trim().parse::<i32>())
                    else {
                        continue;
                    };
                    let pop = pop_s.trim().parse::<u64>().unwrap_or(0);
                    let pop_factor = 1.0 + (1.0 + pop as f64 / 50_000.0).log10();

                    places.push(GeoPlace {
                        name: name.trim().to_string(),
                        country: country.trim().to_string(),
                        region: region.trim().to_string(),
                        lat: lat_i as f64 / 10_000.0,
                        lon: lon_i as f64 / 10_000.0,
                        pop_factor,
                    });
                }
                _ => {}
            }
        }

        places.sort_by(|a, b| a.lat.total_cmp(&b.lat));

        Arc::new(Self {
            countries,
            seas,
            places,
        })
    }

    pub fn lookup(&self, lat: f64, lon: f64) -> OverflightInfo {
        let country_hit = find_smallest_containing(&self.countries, lat, lon);
        let (country, iso2) = match country_hit {
            Some(c) => (Some(c.name.clone()), c.iso2.clone()),
            None => (None, None),
        };

        let sea = if country.is_none() {
            find_smallest_containing(&self.seas, lat, lon).map(|s| s.name.clone())
        } else {
            None
        };

        // City scan within +-(400.0 / 111.2) deg lat and equirectangular rough_km <= 400.0
        let max_dlat = MAX_CITY_DIST_KM / KM_PER_DEG_LAT;
        let min_lat = lat - max_dlat;
        let max_lat = lat + max_dlat;
        let cos_lat = lat.to_radians().cos().abs().max(0.01);

        let start_idx = self.places.partition_point(|p| p.lat < min_lat);
        let mut best_city: Option<(&GeoPlace, f64)> = None;

        for place in &self.places[start_idx..] {
            if place.lat > max_lat {
                break;
            }
            let d_lat_km = (place.lat - lat) * KM_PER_DEG_LAT;
            let mut d_lon = place.lon - lon;
            if d_lon > 180.0 {
                d_lon -= 360.0;
            } else if d_lon < -180.0 {
                d_lon += 360.0;
            }
            let d_lon_km = d_lon * KM_PER_DEG_LAT * cos_lat;
            let rough_km = (d_lat_km * d_lat_km + d_lon_km * d_lon_km).sqrt();
            if rough_km <= MAX_CITY_DIST_KM {
                let score = rough_km / place.pop_factor;
                let better = match best_city {
                    None => true,
                    Some((_, best_score)) => score < best_score,
                };
                if better {
                    best_city = Some((place, score));
                }
            }
        }

        let (
            nearest_city,
            city_country,
            city_region,
            city_dist_km,
            city_bearing_deg,
            city_compass,
        ) = match best_city {
            Some((city, _)) => {
                let dist = haversine_km(lat, lon, city.lat, city.lon);
                let brng = bearing_deg(city.lat, city.lon, lat, lon);
                let comp = compass_sector(brng);
                (
                    Some(city.name.clone()),
                    if city.country.is_empty() {
                        None
                    } else {
                        Some(city.country.clone())
                    },
                    if city.region.is_empty() {
                        None
                    } else {
                        Some(city.region.clone())
                    },
                    Some(dist),
                    Some(brng),
                    Some(comp),
                )
            }
            None => (None, None, None, None, None, None),
        };

        let loc_part = match (&country, &iso2, &sea) {
            (Some(c), Some(code), _) if !code.is_empty() => format!("{} ({})", c, code),
            (Some(c), _, _) => c.clone(),
            (None, _, Some(s)) => s.clone(),
            _ => String::new(),
        };

        let city_part = match (&nearest_city, city_dist_km, &city_compass) {
            (Some(city), Some(dist), Some(comp)) => {
                if dist < 1.0 {
                    format!("Sopra {}", city)
                } else {
                    format!("{} km {} da {}", dist.round() as i64, comp, city)
                }
            }
            _ => String::new(),
        };

        let summary = match (loc_part.is_empty(), city_part.is_empty()) {
            (false, false) => format!("{} · {}", loc_part, city_part),
            (false, true) => loc_part,
            (true, false) => city_part,
            (true, true) => "Acque internazionali".to_string(),
        };

        OverflightInfo {
            country,
            iso2,
            sea,
            nearest_city,
            city_country,
            city_region,
            city_dist_km,
            city_bearing_deg,
            city_compass,
            summary,
        }
    }

    pub fn stats_summary(&self) -> String {
        format!(
            "{} paesi, {} mari, {} città",
            self.countries.len(),
            self.seas.len(),
            self.places.len()
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const SAMPLE_GEO: &str = "\
# Synthetic test dataset
C|Italia|IT
R|4100,1150;4100,1450;4450,1450;4450,1150
C|San Marino|SM
R|4388,1238;4388,1252;4400,1252;4400,1238
S|Mar Tirreno
R|3950,1000;3950,1350;4150,1350;4150,1000
P|Roma|IT|Lazio|2870000|419028|124964
P|Tivoli|IT|Lazio|56000|419631|127967
P|Napoli|IT|Campania|960000|408518|142681
P|San Marino|SM|San Marino|4500|439356|124473
";

    #[test]
    fn parses_stats_and_country_lookup() {
        let engine = FlightGeoEngine::from_text(SAMPLE_GEO.to_string());
        assert_eq!(engine.stats_summary(), "2 paesi, 1 mari, 4 città");

        // Point NE of Rome inside Italy
        let info = engine.lookup(41.98, 12.60);
        assert_eq!(info.country.as_deref(), Some("Italia"));
        assert_eq!(info.iso2.as_deref(), Some("IT"));
        assert_eq!(info.sea, None);
        assert_eq!(info.nearest_city.as_deref(), Some("Roma"));
        assert_eq!(info.city_compass.as_deref(), Some("NE"));
        assert!(info.city_dist_km.unwrap() > 10.0 && info.city_dist_km.unwrap() < 15.0);
        assert!(info.summary.starts_with("Italia (IT) · "));
        assert!(info.summary.ends_with(" NE da Roma"));
    }

    #[test]
    fn enclave_beats_surrounding_country() {
        let engine = FlightGeoEngine::from_text(SAMPLE_GEO.to_string());

        // Inside San Marino (which is completely inside Italia's bbox & polygon)
        let info = engine.lookup(43.94, 12.45);
        assert_eq!(info.country.as_deref(), Some("San Marino"));
        assert_eq!(info.iso2.as_deref(), Some("SM"));
        assert_eq!(info.sea, None);
    }

    #[test]
    fn sea_checked_only_when_no_country() {
        let engine = FlightGeoEngine::from_text(SAMPLE_GEO.to_string());

        // Over Mar Tirreno west of Napoli, outside Italia polygon
        let info = engine.lookup(40.85, 13.40);
        assert_eq!(info.country, None);
        assert_eq!(info.iso2, None);
        assert_eq!(info.sea.as_deref(), Some("Mar Tirreno"));
        assert_eq!(info.nearest_city.as_deref(), Some("Napoli"));
        assert_eq!(info.city_compass.as_deref(), Some("O"));
        assert!(info.summary.starts_with("Mar Tirreno · "));
        assert!(info.summary.ends_with(" O da Napoli"));
    }

    #[test]
    fn international_waters_far_from_all() {
        let engine = FlightGeoEngine::from_text(SAMPLE_GEO.to_string());
        let info = engine.lookup(0.0, -30.0);
        assert_eq!(info.country, None);
        assert_eq!(info.sea, None);
        assert_eq!(info.nearest_city, None);
        assert_eq!(info.summary, "Acque internazionali");
    }
}
