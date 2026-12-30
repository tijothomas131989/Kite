//! The car's motion from GPS fixes and the map's ground (docs/MAP-PLAN.md M5):
//! which way the nose points, signed speed (negative when reversing), turn
//! rate, pitch from the road grade and body roll in turns. The follow camera
//! (camera.rs) and later the 3D car are driven by this state.
//!
//! Plain rules, no learned model. GPS gives the direction of travel; the nose
//! is the same direction when driving forward and the opposite one when
//! reversing. Reversing is decided only at low speed and only after two fixes
//! agree, so one noisy GPS bearing cannot flip the car. No allocation: one
//! update per GPS fix (about 1 Hz) or per replayed sample.

use crate::terrain::{self, Ground};

/// One GPS fix (or a replayed one).
#[derive(Clone, Copy, Debug, Default)]
pub struct Sample {
    /// Seconds, any steady clock.
    pub t_s: f64,
    pub lat: f64,
    pub lon: f64,
    /// Ground speed in m/s, always positive (GPS does not know about reverse).
    pub speed_ms: Option<f32>,
    /// Direction of travel, degrees from north clockwise.
    pub bearing_deg: Option<f32>,
    /// Compass heading of the device, if trusted. Only a tie-breaker: a car's
    /// metal and motors bend the compass.
    pub compass_deg: Option<f32>,
}

/// What the car is doing now.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct MotionState {
    pub lat: f64,
    pub lon: f64,
    /// Where the nose points (degrees from north, clockwise). None until known.
    pub nose_deg: Option<f32>,
    /// m/s; negative when reversing.
    pub speed_ms: f32,
    pub reversing: bool,
    /// Degrees per second, clockwise positive (turning right).
    pub turn_dps: f32,
    /// Road grade under the car along the nose, percent (smoothed); uphill positive.
    pub grade_pct: f32,
    /// Nose up positive, degrees.
    pub pitch_deg: f32,
    /// Body roll in degrees, right side down positive (a left turn rolls the body right).
    pub roll_deg: f32,
}

/// Below this speed GPS bearings are noise.
pub const MOVING_MS: f32 = 1.0;
/// Reversing faster than this (about 29 km/h) is not believed.
pub const MAX_REVERSE_MS: f32 = 8.0;
/// Grade measured from this far behind the car to this far in front (MAP-PLAN M5: 50–100 m).
pub const GRADE_HALF_M: f32 = 40.0;
const GRADE_TAU_S: f32 = 2.0;
const TURN_TAU_S: f32 = 1.5;
/// Body roll per m/s² of sideways acceleration, and its limit.
const ROLL_PER_MS2: f32 = 0.5;
const MAX_ROLL_DEG: f32 = 5.0;
/// A gap longer than this starts the smoothing again.
const MAX_GAP_S: f64 = 10.0;

#[derive(Debug, Default)]
pub struct Motion {
    state: MotionState,
    last_t: Option<f64>,
    /// Fixes in a row that say "the opposite of the current mode".
    flip_votes: u8,
}

/// Difference b − a in degrees, in (−180, 180].
pub fn delta_deg(a: f32, b: f32) -> f32 {
    let d = (b - a).rem_euclid(360.0);
    if d > 180.0 { d - 360.0 } else { d }
}

/// Degrees in [0, 360).
pub fn norm_deg(d: f32) -> f32 {
    d.rem_euclid(360.0)
}

fn smooth(old: f32, new: f32, dt: f32, tau: f32) -> f32 {
    if dt <= 0.0 {
        return old;
    }
    old + (new - old) * (1.0 - (-dt / tau).exp())
}

impl Motion {
    pub fn new() -> Self {
        Motion::default()
    }

    pub fn state(&self) -> &MotionState {
        &self.state
    }

    /// Takes one fix and returns the new state. `ground` gives the road grade.
    pub fn update<G: Ground + ?Sized>(&mut self, ground: &G, s: &Sample) -> &MotionState {
        let dt = match self.last_t {
            Some(t) if s.t_s > t && s.t_s - t <= MAX_GAP_S => (s.t_s - t) as f32,
            Some(t) if s.t_s <= t => return &self.state, // old or repeated fix
            _ => 0.0,                                    // first fix or after a long gap
        };
        self.last_t = Some(s.t_s);
        let first = dt == 0.0;
        let old_nose = self.state.nose_deg;
        let speed = s.speed_ms.unwrap_or(0.0).max(0.0);
        let travel = s.bearing_deg.filter(|b| b.is_finite() && speed >= MOVING_MS);

        let mut reversing = self.state.reversing;
        let nose = match (travel, old_nose) {
            (Some(tr), Some(n)) => {
                let off = delta_deg(n, tr).abs(); // 0: travelling where the nose points
                let says_reverse = off > 135.0 && speed < MAX_REVERSE_MS;
                let says_forward = off < 45.0;
                if (says_reverse && !reversing) || (says_forward && reversing) {
                    self.flip_votes += 1;
                    if self.flip_votes >= 2 {
                        reversing = !reversing;
                        self.flip_votes = 0;
                    }
                } else {
                    self.flip_votes = 0;
                }
                if speed >= MAX_REVERSE_MS {
                    reversing = false; // too fast to be reversing
                    self.flip_votes = 0;
                }
                if self.flip_votes > 0 {
                    n // one fix disagrees: hold the nose until the next one decides
                } else if reversing {
                    norm_deg(tr + 180.0)
                } else {
                    tr
                }
            }
            (Some(tr), None) => {
                // First movement: forward, unless a trusted compass says the nose points the other way.
                reversing = s.compass_deg.is_some_and(|c| delta_deg(c, tr).abs() > 135.0) && speed < MAX_REVERSE_MS;
                if reversing { norm_deg(tr + 180.0) } else { tr }
            }
            (None, Some(n)) => n,
            (None, None) => match s.compass_deg {
                Some(c) => norm_deg(c),
                None => {
                    self.state.lat = s.lat;
                    self.state.lon = s.lon;
                    self.state.speed_ms = 0.0;
                    return &self.state;
                }
            },
        };

        let turn_now = match old_nose {
            Some(n) if !first && dt > 0.0 => delta_deg(n, nose) / dt,
            _ => 0.0,
        };
        let turn = if first { 0.0 } else { smooth(self.state.turn_dps, turn_now, dt, TURN_TAU_S) };

        let grade_now = terrain::grade_percent(ground, s.lat, s.lon, nose, GRADE_HALF_M, GRADE_HALF_M);
        let grade = match (grade_now, first) {
            (Some(g), true) => g,
            (Some(g), false) => smooth(self.state.grade_pct, g, dt, GRADE_TAU_S),
            (None, _) => self.state.grade_pct, // off the map: keep the last grade
        };

        // Sideways acceleration v·ω pushes the body to the outside of the turn.
        let lateral = speed * turn.to_radians();
        let roll = (-lateral * ROLL_PER_MS2).clamp(-MAX_ROLL_DEG, MAX_ROLL_DEG);

        self.state = MotionState {
            lat: s.lat,
            lon: s.lon,
            nose_deg: Some(nose),
            speed_ms: if reversing { -speed } else { speed },
            reversing,
            turn_dps: turn,
            grade_pct: grade,
            pitch_deg: terrain::pitch_deg(grade),
            roll_deg: roll,
        };
        &self.state
    }
}
