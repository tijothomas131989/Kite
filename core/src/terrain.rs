//! Terrain from the map's ground-height grid: height, the grade of the road
//! ahead, and the slope of the ground. The base for the car's pitch and the
//! follow camera (docs/MAP-PLAN.md M5, M6). No allocation: safe per GPS fix.
//!
//! The grid is a surface model on about a 30 m grid: trees and roofs add noise,
//! so callers smooth over 50–100 m, never a single cell.

use crate::kmap::DemGrid;
use crate::proj::EARTH_R;

/// Anything that knows the ground height at a point: one tile's grid, or the
/// world made of several tiles (crate::world::World).
pub trait Ground {
    /// Metres above sea level, or None where there is no value.
    fn height_m(&self, lat: f64, lon: f64) -> Option<f32>;
}

impl Ground for DemGrid {
    fn height_m(&self, lat: f64, lon: f64) -> Option<f32> {
        height_m(self, lat, lon)
    }
}

/// Metres above sea level by bilinear interpolation, or None outside the grid or
/// where it has no value. The same numbers as Ground.heightM in the app.
pub fn height_m(g: &DemGrid, lat: f64, lon: f64) -> Option<f32> {
    if g.rows < 2 || g.cols < 2 || g.dm.len() < g.rows * g.cols {
        return None;
    }
    let r = (g.lat - lat) / g.step;
    let c = (lon - g.lon) / g.step;
    if r.is_nan() || c.is_nan() || r < 0.0 || c < 0.0 || r > (g.rows - 1) as f64 || c > (g.cols - 1) as f64 {
        return None;
    }
    let r0 = (r.floor() as usize).min(g.rows - 2);
    let c0 = (c.floor() as usize).min(g.cols - 2);
    let fr = (r - r0 as f64) as f32;
    let fc = (c - c0 as f64) as f32;
    let at = |row: usize, col: usize| g.dm[row * g.cols + col];
    let (a, b, d, e) = (at(r0, c0), at(r0, c0 + 1), at(r0 + 1, c0), at(r0 + 1, c0 + 1));
    if [a, b, d, e].contains(&DemGrid::NONE) {
        return None;
    }
    let (a, b, d, e) = (a as f32, b as f32, d as f32, e as f32);
    let top = a + (b - a) * fc;
    let bottom = d + (e - d) * fc;
    Some((top + (bottom - top) * fr) * g.unit_m)
}

/// The point `dist_m` metres from (lat, lon) toward `heading_deg` (0 = north, clockwise).
pub fn offset(lat: f64, lon: f64, heading_deg: f32, dist_m: f32) -> (f64, f64) {
    let h = (heading_deg as f64).to_radians();
    let k = std::f64::consts::PI / 180.0 * EARTH_R;
    let north = dist_m as f64 * h.cos();
    let east = dist_m as f64 * h.sin();
    (lat + north / k, lon + east / (k * lat.to_radians().cos()))
}

/// Grade in percent along `heading_deg`: from `behind_m` behind the point to
/// `ahead_m` in front. Positive is uphill. None if either end has no height.
pub fn grade_percent<G: Ground + ?Sized>(g: &G, lat: f64, lon: f64, heading_deg: f32, ahead_m: f32, behind_m: f32) -> Option<f32> {
    let span = ahead_m + behind_m;
    if span <= 0.0 {
        return None;
    }
    let (la, lo) = offset(lat, lon, heading_deg, ahead_m);
    let (lb, lob) = offset(lat, lon, heading_deg, -behind_m);
    Some((g.height_m(la, lo)? - g.height_m(lb, lob)?) / span * 100.0)
}

/// Pitch angle in degrees for a grade in percent (nose up is positive).
pub fn pitch_deg(grade_percent: f32) -> f32 {
    (grade_percent / 100.0).atan().to_degrees()
}

/// Steepest slope of the ground around a point, measured `half_m` metres to each
/// side: (percent, downhill direction in degrees from north, clockwise).
pub fn slope<G: Ground + ?Sized>(g: &G, lat: f64, lon: f64, half_m: f32) -> Option<(f32, f32)> {
    let east = grade_percent(g, lat, lon, 90.0, half_m, half_m)?;
    let north = grade_percent(g, lat, lon, 0.0, half_m, half_m)?;
    let pct = (east * east + north * north).sqrt();
    // Downhill is against the rise: the vector (-east, -north).
    let downhill = (-east).atan2(-north).to_degrees();
    Some((pct, if downhill < 0.0 { downhill + 360.0 } else { downhill }))
}
