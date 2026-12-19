//! The follow camera behind the car (docs/MAP-PLAN.md M6), from the car's
//! motion (motion.rs). Downhill the camera rises and looks further down, so the
//! road falling away stays in view; uphill it drops and looks more level;
//! in a turn it looks into the turn; reversing it swings round to look behind
//! the car, like a reversing camera. All changes are smoothed, so the view
//! never jumps. Pure maths; the renderer places the camera from these numbers.

use crate::motion::{delta_deg, norm_deg, MotionState};

/// Where the camera is, relative to the car.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct CameraRig {
    /// Direction the camera looks, degrees from north clockwise.
    pub yaw_deg: f32,
    /// Degrees below the horizon.
    pub down_deg: f32,
    /// Metres from the car, against the look direction.
    pub back_m: f32,
    /// Metres above the road under the car.
    pub up_m: f32,
    /// Degrees, right side down positive (a little of the car's body roll).
    pub roll_deg: f32,
}

pub const BASE_BACK_M: f32 = 9.0;
pub const BASE_UP_M: f32 = 4.0;
pub const BASE_DOWN_DEG: f32 = 15.0;
/// Seconds of turn to look ahead into a bend, and the most it may look aside.
const TURN_LEAD_S: f32 = 0.8;
const MAX_TURN_LOOK_DEG: f32 = 25.0;
const TAU_S: f32 = 0.6;
/// The reversing view swings round more slowly, so it reads as a turn, not a cut.
const YAW_TAU_S: f32 = 0.8;

/// Where the camera wants to be for this motion, before smoothing.
pub fn target(m: &MotionState) -> CameraRig {
    let nose = m.nose_deg.unwrap_or(0.0);
    let speed = m.speed_ms.abs();
    if m.reversing {
        // Low and close over the car, looking behind it.
        return CameraRig { yaw_deg: norm_deg(nose + 180.0), down_deg: 20.0, back_m: 5.0, up_m: 3.0, roll_deg: 0.0 };
    }
    let look = (m.turn_dps * TURN_LEAD_S).clamp(-MAX_TURN_LOOK_DEG, MAX_TURN_LOOK_DEG);
    // pitch_deg < 0 downhill: look further down by the slope, and rise to see over the crest.
    let down = (BASE_DOWN_DEG - 1.5 * m.pitch_deg).clamp(4.0, 30.0);
    let up = (BASE_UP_M - 0.25 * m.grade_pct).clamp(2.5, 8.0);
    let back = (BASE_BACK_M + 0.25 * speed).min(18.0);
    CameraRig { yaw_deg: norm_deg(nose + look), down_deg: down, back_m: back, up_m: up, roll_deg: 0.5 * m.roll_deg }
}

/// The smoothed camera. One update per motion update or per drawn frame.
#[derive(Debug, Default)]
pub struct FollowCamera {
    rig: Option<CameraRig>,
}

fn ease(old: f32, new: f32, a: f32) -> f32 {
    old + (new - old) * a
}

impl FollowCamera {
    pub fn new() -> Self {
        FollowCamera::default()
    }

    /// Moves the camera toward its target for `dt_s` seconds and returns it.
    pub fn update(&mut self, m: &MotionState, dt_s: f32) -> CameraRig {
        let want = target(m);
        let rig = match self.rig {
            None => want,
            Some(old) if dt_s > 0.0 => {
                let a = 1.0 - (-dt_s / TAU_S).exp();
                let ay = 1.0 - (-dt_s / YAW_TAU_S).exp();
                CameraRig {
                    yaw_deg: norm_deg(old.yaw_deg + delta_deg(old.yaw_deg, want.yaw_deg) * ay),
                    down_deg: ease(old.down_deg, want.down_deg, a),
                    back_m: ease(old.back_m, want.back_m, a),
                    up_m: ease(old.up_m, want.up_m, a),
                    roll_deg: ease(old.roll_deg, want.roll_deg, a),
                }
            }
            Some(old) => old,
        };
        self.rig = Some(rig);
        rig
    }
}
