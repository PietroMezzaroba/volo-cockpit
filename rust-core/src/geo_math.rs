use std::f64::consts::PI;

pub const EARTH_RADIUS_KM: f64 = 6371.0;
pub const EARTH_RADIUS_M: f64 = 6_371_000.0;

#[derive(Debug, Clone, Copy, uniffi::Record)]
pub struct GeoPoint {
    pub lat: f64,
    pub lon: f64,
}

#[uniffi::export]
pub fn haversine_km(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    let d_lat = (lat2 - lat1).to_radians();
    let d_lon = (lon2 - lon1).to_radians();
    let a = (d_lat / 2.0).sin().powi(2)
        + lat1.to_radians().cos() * lat2.to_radians().cos() * (d_lon / 2.0).sin().powi(2);
    let c = 2.0 * a.clamp(0.0, 1.0).sqrt().asin();
    EARTH_RADIUS_KM * c
}

#[uniffi::export]
pub fn haversine_meters(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    haversine_km(lat1, lon1, lat2, lon2) * 1000.0
}

#[uniffi::export]
pub fn bearing_deg(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    let phi1 = lat1.to_radians();
    let phi2 = lat2.to_radians();
    let d_lam = (lon2 - lon1).to_radians();
    let y = d_lam.sin() * phi2.cos();
    let x = phi1.cos() * phi2.sin() - phi1.sin() * phi2.cos() * d_lam.cos();
    (y.atan2(x).to_degrees() + 360.0) % 360.0
}

#[uniffi::export]
pub fn destination_point(lat: f64, lon: f64, bearing_deg: f64, dist_m: f64) -> GeoPoint {
    let phi1 = lat.to_radians();
    let lam1 = lon.to_radians();
    let brng = bearing_deg.to_radians();
    let delta = dist_m / EARTH_RADIUS_M;

    let sin_phi2 = phi1.sin() * delta.cos() + phi1.cos() * delta.sin() * brng.cos();
    let phi2 = sin_phi2.clamp(-1.0, 1.0).asin();
    let y = brng.sin() * delta.sin() * phi1.cos();
    let x = delta.cos() - phi1.sin() * phi2.sin();
    let mut lam2 = lam1 + y.atan2(x);
    lam2 = (lam2 + 3.0 * PI) % (2.0 * PI) - PI;

    GeoPoint {
        lat: phi2.to_degrees(),
        lon: lam2.to_degrees(),
    }
}

#[uniffi::export]
pub fn compass_sector(deg: f64) -> String {
    const SECTORS: [&str; 8] = ["N", "NE", "E", "SE", "S", "SO", "O", "NO"];
    let norm = ((deg.round() as i32 % 360) + 360) % 360;
    let idx = ((norm + 22) / 45) % 8;
    SECTORS[idx as usize].to_string()
}
