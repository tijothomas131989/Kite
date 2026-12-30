//! Local flat projection: metres east (x) and north (y) of an origin. The same
//! numbers as the app (LocalProjection.kt) and the pipeline (build_pack.py).

pub const EARTH_R: f64 = 6_371_008.8;

#[derive(Clone, Copy, Debug)]
pub struct LocalProjection {
    pub lat0: f64,
    pub lon0: f64,
    k: f64,
    c: f64,
}

impl LocalProjection {
    pub fn new(lat0: f64, lon0: f64) -> Self {
        LocalProjection { lat0, lon0, k: std::f64::consts::PI / 180.0 * EARTH_R, c: lat0.to_radians().cos() }
    }
    pub fn x(&self, lon: f64) -> f64 {
        (lon - self.lon0) * self.c * self.k
    }
    pub fn y(&self, lat: f64) -> f64 {
        (lat - self.lat0) * self.k
    }
    pub fn lat(&self, y: f64) -> f64 {
        self.lat0 + y / self.k
    }
    pub fn lon(&self, x: f64) -> f64 {
        self.lon0 + x / (self.c * self.k)
    }
}
