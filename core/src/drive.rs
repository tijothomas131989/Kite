//! The car's motion and the follow camera together (MAP-PLAN M5), one step per
//! GPS fix. This is what the app calls through the bridge: it hands in a fix and
//! gets back a flat row of numbers ([OUT_LEN]), so the bridge stays simple.

use crate::camera::{CameraRig, FollowCamera};
use crate::motion::{Motion, MotionState, Sample};
use crate::terrain::Ground;

/// Ground for when no map is loaded: no heights, so the grade stays 0.
pub struct NoGround;

impl Ground for NoGround {
    fn height_m(&self, _lat: f64, _lon: f64) -> Option<f32> {
        None
    }
}

/// Length of the row [Drive::step] returns:
/// 0 nose (degrees, NaN until known), 1 speed m/s (negative when reversing),
/// 2 reversing (0 or 1), 3 turn °/s, 4 grade %, 5 pitch °, 6 roll °,
/// 7 camera yaw °, 8 camera down °, 9 camera back m, 10 camera up m, 11 camera roll °.
pub const OUT_LEN: usize = 12;

#[derive(Debug, Default)]
pub struct Drive {
    motion: Motion,
    camera: FollowCamera,
    last_t: Option<f64>,
}

impl Drive {
    pub fn new() -> Self {
        Drive::default()
    }

    pub fn step<G: Ground + ?Sized>(&mut self, ground: &G, s: &Sample) -> [f32; OUT_LEN] {
        let dt = match self.last_t {
            Some(t) if s.t_s > t => ((s.t_s - t) as f32).min(10.0),
            _ => 0.0,
        };
        if self.last_t.is_none_or(|t| s.t_s > t) {
            self.last_t = Some(s.t_s);
        }
        let m = *self.motion.update(ground, s);
        let c = self.camera.update(&m, dt);
        row(&m, &c)
    }
}

pub fn row(m: &MotionState, c: &CameraRig) -> [f32; OUT_LEN] {
    [
        m.nose_deg.unwrap_or(f32::NAN),
        m.speed_ms,
        if m.reversing { 1.0 } else { 0.0 },
        m.turn_dps,
        m.grade_pct,
        m.pitch_deg,
        m.roll_deg,
        c.yaw_deg,
        c.down_deg,
        c.back_m,
        c.up_m,
        c.roll_deg,
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fix(t: f64, lat: f64, bearing: f32) -> Sample {
        Sample { t_s: t, lat, lon: 76.5, speed_ms: Some(10.0), bearing_deg: Some(bearing), compass_deg: None }
    }

    #[test]
    fn flat_drive_without_a_map() {
        let mut d = Drive::new();
        let a = d.step(&NoGround, &fix(0.0, 9.5, 0.0));
        assert_eq!(a[0], 0.0);
        assert_eq!(a[2], 0.0);
        assert_eq!(a[4], 0.0);
        let b = d.step(&NoGround, &fix(1.0, 9.50009, 0.0));
        assert!((b[1] - 10.0).abs() < 1e-6);
        assert!((b[8] - crate::camera::BASE_DOWN_DEG).abs() < 0.5, "camera looks down the usual amount: {}", b[8]);
    }

    #[test]
    fn nothing_known_yet() {
        let mut d = Drive::new();
        let s = Sample { t_s: 0.0, lat: 9.5, lon: 76.5, speed_ms: None, bearing_deg: None, compass_deg: None };
        let r = d.step(&NoGround, &s);
        assert!(r[0].is_nan());
        assert!(r.iter().skip(1).all(|v| v.is_finite()));
    }

    #[test]
    fn old_fix_does_not_move_time_back() {
        let mut d = Drive::new();
        d.step(&NoGround, &fix(5.0, 9.5, 90.0));
        let r = d.step(&NoGround, &fix(4.0, 9.5, 90.0));
        assert_eq!(r[0], 90.0);
        assert_eq!(d.last_t, Some(5.0));
    }
}
