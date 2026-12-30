//! Car motion and the follow camera on made-up drives over a tilted plane.

use kite_core::camera::{self, FollowCamera, BASE_DOWN_DEG, BASE_UP_M};
use kite_core::motion::{delta_deg, Motion, MotionState, Sample};
use kite_core::proj::LocalProjection;
use kite_core::terrain::{offset, Ground};

const LAT0: f64 = 9.6;
const LON0: f64 = 76.5;

/// Ground that rises `east` percent toward the east and `north` percent toward the north.
struct Plane {
    east: f32,
    north: f32,
}

impl Ground for Plane {
    fn height_m(&self, lat: f64, lon: f64) -> Option<f32> {
        let p = LocalProjection::new(LAT0, LON0);
        Some(100.0 + self.east / 100.0 * p.x(lon) as f32 + self.north / 100.0 * p.y(lat) as f32)
    }
}

/// Drives `fixes` one-second fixes. `travel(i)` is the GPS bearing, `speed(i)` m/s.
struct Drive {
    m: Motion,
    lat: f64,
    lon: f64,
    t: f64,
}

impl Drive {
    fn new() -> Self {
        Drive { m: Motion::new(), lat: LAT0, lon: LON0, t: 0.0 }
    }
    fn go(&mut self, g: &Plane, fixes: usize, bearing: impl Fn(usize) -> f32, speed: f32) -> MotionState {
        for i in 0..fixes {
            let b = bearing(i);
            if speed > 0.0 {
                (self.lat, self.lon) = offset(self.lat, self.lon, b, speed);
            }
            self.t += 1.0;
            let s = Sample { t_s: self.t, lat: self.lat, lon: self.lon, speed_ms: Some(speed), bearing_deg: Some(b), compass_deg: None };
            self.m.update(g, &s);
        }
        *self.m.state()
    }
}

#[test]
fn uphill_and_downhill() {
    let g = Plane { east: 5.0, north: 0.0 };
    let up = Drive::new().go(&g, 10, |_| 90.0, 10.0);
    assert!((up.grade_pct - 5.0).abs() < 0.05, "{up:?}");
    assert!((up.pitch_deg - 2.862).abs() < 0.03);
    assert!(!up.reversing && up.speed_ms == 10.0 && up.turn_dps.abs() < 1e-3);
    let down = Drive::new().go(&g, 10, |_| 270.0, 10.0);
    assert!((down.grade_pct + 5.0).abs() < 0.05);
    assert!(down.pitch_deg < -2.8);

    // Downhill the camera rises and looks further down; uphill it drops and looks more level.
    let (cu, cd) = (camera::target(&up), camera::target(&down));
    assert!(cd.up_m > BASE_UP_M && cd.down_deg > BASE_DOWN_DEG, "{cd:?}");
    assert!(cu.up_m < BASE_UP_M && cu.down_deg < BASE_DOWN_DEG, "{cu:?}");
    assert!((cu.yaw_deg - 90.0).abs() < 1e-3);
}

#[test]
fn grade_is_smoothed_not_jumpy() {
    let g = Plane { east: 5.0, north: 0.0 };
    let mut d = Drive::new();
    d.go(&g, 5, |_| 0.0, 10.0); // flat going north
    let after_one = d.go(&g, 1, |_| 90.0, 10.0); // then turn east, uphill
    assert!(after_one.grade_pct > 0.5 && after_one.grade_pct < 3.0, "{after_one:?}");
}

#[test]
fn reversing_after_a_stop() {
    let g = Plane { east: 0.0, north: 3.0 };
    let mut d = Drive::new();
    d.go(&g, 5, |_| 0.0, 5.0); // forward, north, uphill
    let stopped = d.go(&g, 2, |_| 0.0, 0.0);
    assert_eq!(stopped.nose_deg, Some(0.0));
    assert_eq!(stopped.speed_ms, 0.0);
    // Backing down the hill: GPS says south, the nose still points north.
    let first = d.go(&g, 1, |_| 180.0, 2.0);
    assert!(!first.reversing && first.nose_deg == Some(0.0), "one fix is not enough: {first:?}");
    let back = d.go(&g, 1, |_| 180.0, 2.0);
    assert!(back.reversing, "{back:?}");
    assert_eq!(back.nose_deg, Some(0.0));
    assert_eq!(back.speed_ms, -2.0);
    assert!(back.grade_pct > 2.5, "grade is along the nose (uphill), not the travel: {back:?}");
    // The camera swings round to look behind the car.
    let c = camera::target(&back);
    assert!((c.yaw_deg - 180.0).abs() < 1e-3 && c.back_m < 9.0, "{c:?}");
    // Forward again.
    let fwd = d.go(&g, 2, |_| 0.0, 3.0);
    assert!(!fwd.reversing && fwd.speed_ms == 3.0, "{fwd:?}");
}

#[test]
fn one_noisy_bearing_does_not_flip_the_car() {
    let g = Plane { east: 0.0, north: 0.0 };
    let mut d = Drive::new();
    d.go(&g, 5, |_| 0.0, 3.0);
    let glitch = d.go(&g, 1, |_| 180.0, 3.0);
    assert!(!glitch.reversing && glitch.nose_deg == Some(0.0), "{glitch:?}");
    let next = d.go(&g, 1, |_| 2.0, 3.0);
    assert!(!next.reversing && next.nose_deg == Some(2.0));
}

#[test]
fn too_fast_to_be_reversing() {
    let g = Plane { east: 0.0, north: 0.0 };
    let mut d = Drive::new();
    d.go(&g, 5, |_| 0.0, 20.0);
    let s = d.go(&g, 3, |_| 180.0, 20.0);
    assert!(!s.reversing && s.nose_deg == Some(180.0), "{s:?}");
}

#[test]
fn turning_right_rolls_left_and_the_camera_looks_into_the_turn() {
    let g = Plane { east: 0.0, north: 0.0 };
    let s = Drive::new().go(&g, 8, |i| (i as f32 * 10.0) % 360.0, 10.0);
    assert!(s.turn_dps > 5.0 && s.turn_dps <= 10.0, "{s:?}");
    assert!(s.roll_deg < 0.0);
    let c = camera::target(&s);
    let look = delta_deg(s.nose_deg.unwrap(), c.yaw_deg);
    assert!(look > 4.0 && look <= 25.0, "{look}");
}

#[test]
fn old_fixes_and_long_gaps() {
    let g = Plane { east: 5.0, north: 0.0 };
    let mut m = Motion::new();
    let s = |t: f64, b: f32| Sample { t_s: t, lat: LAT0, lon: LON0, speed_ms: Some(10.0), bearing_deg: Some(b), compass_deg: None };
    m.update(&g, &s(10.0, 90.0));
    let before = *m.state();
    assert_eq!(*m.update(&g, &s(9.0, 0.0)), before); // older fix: ignored
    m.update(&g, &s(100.0, 0.0)); // 90 s later: starts again, no turn rate from the gap
    assert_eq!(m.state().turn_dps, 0.0);
    assert_eq!(m.state().nose_deg, Some(0.0));
}

#[test]
fn compass_breaks_the_tie_on_the_first_move() {
    let g = Plane { east: 0.0, north: 0.0 };
    let mut m = Motion::new();
    let s = Sample { t_s: 1.0, lat: LAT0, lon: LON0, speed_ms: Some(2.0), bearing_deg: Some(180.0), compass_deg: Some(5.0) };
    let st = *m.update(&g, &s);
    assert!(st.reversing && st.nose_deg == Some(0.0), "{st:?}");
}

#[test]
fn camera_moves_smoothly() {
    let g = Plane { east: 0.0, north: 3.0 };
    let mut d = Drive::new();
    let fwd = d.go(&g, 5, |_| 0.0, 5.0);
    let mut cam = FollowCamera::new();
    let start = cam.update(&fwd, 0.0);
    assert!(start.yaw_deg.abs() < 1e-3);
    d.go(&g, 2, |_| 0.0, 0.0);
    d.go(&g, 2, |_| 180.0, 2.0);
    let back = *d.m.state();
    assert!(back.reversing);
    // One frame later the camera has only started to swing round; after 5 s it looks behind.
    let f1 = cam.update(&back, 1.0 / 30.0);
    assert!(delta_deg(0.0, f1.yaw_deg).abs() < 10.0, "{f1:?}");
    let mut last = f1;
    for _ in 0..150 {
        last = cam.update(&back, 1.0 / 30.0);
    }
    assert!((delta_deg(180.0, last.yaw_deg)).abs() < 1.0, "{last:?}");
}
