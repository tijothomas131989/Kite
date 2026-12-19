//! Bridge to the Android app (D58). Written by hand against the JNI function
//! table, so the core needs no extra crate. The Kotlin side is
//! app/src/main/java/app/kite/probe/data/world/WorldNative.kt; the names below
//! must match its package, class and functions.
//!
//! The app owns a World through the handle `open` returns and calls `close`
//! once. Kotlin serialises every call (WorldCore is synchronized), so a World
//! is never used from two threads at once. No call panics on bad input: a
//! panic would abort the app (panic = "abort").
#![allow(non_snake_case)]

use std::ffi::c_void;

use crate::drive::{Drive, NoGround, OUT_LEN};
use crate::kmap::Error;
use crate::motion::Sample;
use crate::terrain::{self, Ground};
use crate::world::World;

/// JNIEnv: a pointer to a pointer to the JNI function table (jni.h).
type Env = *mut *const [*const c_void; 229];
type JObject = *mut c_void;

// Positions in the JNI function table (jni.h, JNINativeInterface).
const GET_ARRAY_LENGTH: usize = 171;
const GET_BYTE_ARRAY_REGION: usize = 200;
const SET_FLOAT_ARRAY_REGION: usize = 213;
const EXCEPTION_CHECK: usize = 228;

type GetArrayLength = unsafe extern "system" fn(Env, JObject) -> i32;
type GetByteArrayRegion = unsafe extern "system" fn(Env, JObject, i32, i32, *mut i8);
type SetFloatArrayRegion = unsafe extern "system" fn(Env, JObject, i32, i32, *const f32);
type ExceptionCheck = unsafe extern "system" fn(Env) -> u8;

/// Largest map file the app may hand over (a 0.1° tile is a few MB).
const MAX_FILE_BYTES: i32 = 64 << 20;

unsafe fn table(env: Env, index: usize) -> *const c_void {
    (**env)[index]
}

unsafe fn world<'a>(handle: i64) -> Option<&'a mut World> {
    (handle as *mut World).as_mut()
}

/// Codes for `add`; WorldNative.kt turns them into words for the log.
fn code(e: &Error) -> i32 {
    match e {
        Error::NotKmap => 1,
        Error::Version(_) => 2,
        Error::Truncated => 3,
        Error::Bad(_) => 4,
        Error::UnknownSection(_) => 5,
    }
}

/// A new, empty world. Returns its handle.
#[no_mangle]
pub extern "system" fn Java_app_kite_probe_data_world_WorldNative_open(_env: Env, _class: JObject) -> i64 {
    Box::into_raw(Box::new(World::new())) as i64
}

/// Frees a world.
///
/// # Safety
/// `handle` is 0 or came from `open` and was not closed before.
#[no_mangle]
pub unsafe extern "system" fn Java_app_kite_probe_data_world_WorldNative_close(_env: Env, _class: JObject, handle: i64) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut World));
    }
}

/// Reads one `.kmap` file (the bytes of a Java byte[]) into the world.
/// 0 when it worked; 1–5 a map file error; negative a bad call.
///
/// # Safety
/// `env` is the JNIEnv of this call and `handle` a live world.
#[no_mangle]
pub unsafe extern "system" fn Java_app_kite_probe_data_world_WorldNative_add(
    env: Env,
    _class: JObject,
    handle: i64,
    bytes: JObject,
) -> i32 {
    let Some(w) = world(handle) else { return -1 };
    match java_bytes(env, bytes) {
        Ok(buf) => match w.add_kmap(&buf) {
            Ok(()) => 0,
            Err(e) => code(&e),
        },
        Err(c) => c,
    }
}

/// Reads one `.klc` land cover file into the world. Same answers as `add`.
///
/// # Safety
/// `env` is the JNIEnv of this call and `handle` a live world.
#[no_mangle]
pub unsafe extern "system" fn Java_app_kite_probe_data_world_WorldNative_addLandCover(
    env: Env,
    _class: JObject,
    handle: i64,
    bytes: JObject,
) -> i32 {
    let Some(w) = world(handle) else { return -1 };
    match java_bytes(env, bytes) {
        Ok(buf) => match w.add_klc(&buf) {
            Ok(()) => 0,
            Err(e) => code(&e),
        },
        Err(c) => c,
    }
}

/// Copies a Java byte[] (at most MAX_FILE_BYTES). Err: a negative code for `add`.
unsafe fn java_bytes(env: Env, bytes: JObject) -> Result<Vec<u8>, i32> {
    if env.is_null() || bytes.is_null() {
        return Err(-2);
    }
    let length: GetArrayLength = std::mem::transmute::<*const c_void, GetArrayLength>(table(env, GET_ARRAY_LENGTH));
    let len = length(env, bytes);
    if len <= 0 || len > MAX_FILE_BYTES {
        return Err(-3);
    }
    let mut buf = vec![0u8; len as usize];
    let region: GetByteArrayRegion =
        std::mem::transmute::<*const c_void, GetByteArrayRegion>(table(env, GET_BYTE_ARRAY_REGION));
    region(env, bytes, 0, len, buf.as_mut_ptr() as *mut i8);
    let check: ExceptionCheck = std::mem::transmute::<*const c_void, ExceptionCheck>(table(env, EXCEPTION_CHECK));
    if check(env) != 0 {
        return Err(-4);
    }
    Ok(buf)
}

/// ESA WorldCover class at a point (10 trees, 40 crops, 50 built-up, 80 water, …), 0 where unknown.
///
/// # Safety
/// `handle` is 0 or a live world.
#[no_mangle]
pub unsafe extern "system" fn Java_app_kite_probe_data_world_WorldNative_landCover(
    _env: Env,
    _class: JObject,
    handle: i64,
    lat: f64,
    lon: f64,
) -> i32 {
    world(handle).map_or(0, |w| i32::from(w.land_cover(lat, lon)))
}

/// Ground grids in the world.
///
/// # Safety
/// `handle` is 0 or a live world.
#[no_mangle]
pub unsafe extern "system" fn Java_app_kite_probe_data_world_WorldNative_grounds(_env: Env, _class: JObject, handle: i64) -> i32 {
    world(handle).map_or(0, |w| w.grounds() as i32)
}

/// Ground height in metres, or NaN where the world has none.
///
/// # Safety
/// `handle` is 0 or a live world.
#[no_mangle]
pub unsafe extern "system" fn Java_app_kite_probe_data_world_WorldNative_height(
    _env: Env,
    _class: JObject,
    handle: i64,
    lat: f64,
    lon: f64,
) -> f64 {
    world(handle).and_then(|w| w.height_m(lat, lon)).map_or(f64::NAN, f64::from)
}

/// Grade of the way ahead in percent (uphill positive), or NaN.
///
/// # Safety
/// `handle` is 0 or a live world.
#[no_mangle]
pub unsafe extern "system" fn Java_app_kite_probe_data_world_WorldNative_grade(
    _env: Env,
    _class: JObject,
    handle: i64,
    lat: f64,
    lon: f64,
    heading: f32,
    ahead: f32,
    behind: f32,
) -> f32 {
    if !(heading.is_finite() && ahead.is_finite() && behind.is_finite()) {
        return f32::NAN;
    }
    world(handle)
        .and_then(|w| terrain::grade_percent(w, lat, lon, heading, ahead, behind))
        .unwrap_or(f32::NAN)
}

/// Steepest slope around a point. Writes [percent, downhill bearing] into `out`
/// (a float[] of at least 2) and returns 1, or returns 0 where there is no ground.
///
/// # Safety
/// `env` is the JNIEnv of this call and `handle` 0 or a live world.
#[no_mangle]
pub unsafe extern "system" fn Java_app_kite_probe_data_world_WorldNative_slope(
    env: Env,
    _class: JObject,
    handle: i64,
    lat: f64,
    lon: f64,
    half: f32,
    out: JObject,
) -> u8 {
    if env.is_null() || out.is_null() || !half.is_finite() {
        return 0;
    }
    let Some((pct, downhill)) = world(handle).and_then(|w| terrain::slope(w, lat, lon, half)) else { return 0 };
    let length: GetArrayLength = std::mem::transmute::<*const c_void, GetArrayLength>(table(env, GET_ARRAY_LENGTH));
    if length(env, out) < 2 {
        return 0;
    }
    let set: SetFloatArrayRegion =
        std::mem::transmute::<*const c_void, SetFloatArrayRegion>(table(env, SET_FLOAT_ARRAY_REGION));
    let v = [pct, downhill];
    set(env, out, 0, 2, v.as_ptr());
    1
}

/// A new car-motion tracker (MAP-PLAN M5). Returns its handle.
#[no_mangle]
pub extern "system" fn Java_app_kite_probe_data_world_WorldNative_driveOpen(_env: Env, _class: JObject) -> i64 {
    Box::into_raw(Box::new(Drive::new())) as i64
}

/// Frees a tracker.
///
/// # Safety
/// `handle` is 0 or came from `driveOpen` and was not closed before.
#[no_mangle]
pub unsafe extern "system" fn Java_app_kite_probe_data_world_WorldNative_driveClose(_env: Env, _class: JObject, handle: i64) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut Drive));
    }
}

fn finite(v: f32) -> Option<f32> {
    if v.is_finite() { Some(v) } else { None }
}

/// One GPS fix in, the car's motion and the camera out: writes the row described
/// at `drive::OUT_LEN` into `out` (a float[] of at least that length) and returns 1;
/// 0 for a bad call. NaN speed, bearing or compass means "not known". `world` may
/// be 0 (no map: the grade stays 0).
///
/// # Safety
/// `env` is the JNIEnv of this call, `drive` 0 or a live tracker, `world` 0 or a live world.
#[no_mangle]
pub unsafe extern "system" fn Java_app_kite_probe_data_world_WorldNative_driveStep(
    env: Env,
    _class: JObject,
    drive: i64,
    world_handle: i64,
    t_s: f64,
    lat: f64,
    lon: f64,
    speed: f32,
    bearing: f32,
    compass: f32,
    out: JObject,
) -> u8 {
    let Some(d) = (drive as *mut Drive).as_mut() else { return 0 };
    if env.is_null() || out.is_null() || !(t_s.is_finite() && lat.is_finite() && lon.is_finite()) {
        return 0;
    }
    let length: GetArrayLength = std::mem::transmute::<*const c_void, GetArrayLength>(table(env, GET_ARRAY_LENGTH));
    if length(env, out) < OUT_LEN as i32 {
        return 0;
    }
    let s = Sample { t_s, lat, lon, speed_ms: finite(speed), bearing_deg: finite(bearing), compass_deg: finite(compass) };
    let row = match world(world_handle) {
        Some(w) => d.step(w, &s),
        None => d.step(&NoGround, &s),
    };
    let set: SetFloatArrayRegion =
        std::mem::transmute::<*const c_void, SetFloatArrayRegion>(table(env, SET_FLOAT_ARRAY_REGION));
    set(env, out, 0, OUT_LEN as i32, row.as_ptr());
    1
}
