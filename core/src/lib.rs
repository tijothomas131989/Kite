//! Kite world core (D58). One reader for the map files, shared with every
//! platform Kite runs on, and the terrain maths the car's motion and the
//! follow camera are built on (docs/MAP-PLAN.md M3–M6).
//!
//! Pure Rust, no I/O of its own: callers hand in bytes. No allocation in
//! per-sample functions (terrain queries), so they can run every GPS fix.

pub mod camera;
pub mod drive;
pub mod gzip;
pub mod jni;
pub mod kmap;
pub mod landcover;
pub mod motion;
pub mod proj;
pub mod terrain;
pub mod world;

pub use kmap::{read_kmap, MapPack};
pub use world::World;
