//! Land cover tiles (`.klc`, docs/MAP-PLAN.md M4; written by tools/map/build_imagery.py,
//! read the same way by LandCoverReader.kt): gzip of "KLC1", u16 width, u16 height,
//! f64 south, west, north, east (big-endian), then width × height ESA WorldCover
//! class bytes, row by row from the north-west corner.

use crate::gzip::gunzip;
use crate::kmap::Error;

pub const NONE: u8 = 0;
pub const TREES: u8 = 10;
pub const CROPS: u8 = 40;
pub const BUILT_UP: u8 = 50;
pub const WATER: u8 = 80;

/// Largest grid accepted (a tile is 1024 × 1024).
const MAX_CELLS: usize = 4096 * 4096;

#[derive(Debug)]
pub struct LandCover {
    pub width: usize,
    pub height: usize,
    pub south: f64,
    pub west: f64,
    pub north: f64,
    pub east: f64,
    pub classes: Vec<u8>,
}

fn f64_at(b: &[u8], at: usize) -> f64 {
    let mut a = [0u8; 8];
    a.copy_from_slice(&b[at..at + 8]);
    f64::from_be_bytes(a)
}

pub fn read_klc(data: &[u8]) -> Result<LandCover, Error> {
    let raw = gunzip(data, MAX_CELLS + 64)?;
    if raw.len() < 40 || &raw[..4] != b"KLC1" {
        return Err(Error::NotKmap);
    }
    let width = u16::from_be_bytes([raw[4], raw[5]]) as usize;
    let height = u16::from_be_bytes([raw[6], raw[7]]) as usize;
    let (south, west, north, east) = (f64_at(&raw, 8), f64_at(&raw, 16), f64_at(&raw, 24), f64_at(&raw, 32));
    if width == 0 || height == 0 || width * height > MAX_CELLS {
        return Err(Error::Bad("land cover size"));
    }
    if !(north > south && east > west) || south < -90.0 || north > 90.0 || west < -180.0 || east > 180.0 {
        return Err(Error::Bad("land cover box"));
    }
    let body = &raw[40..];
    if body.len() < width * height {
        return Err(Error::Truncated);
    }
    Ok(LandCover { width, height, south, west, north, east, classes: body[..width * height].to_vec() })
}

impl LandCover {
    /// The class at a point, or [NONE] outside the tile.
    pub fn class_at(&self, lat: f64, lon: f64) -> u8 {
        if !(lat >= self.south && lat <= self.north && lon >= self.west && lon <= self.east) {
            return NONE;
        }
        let r = (((self.north - lat) / (self.north - self.south) * self.height as f64) as usize).min(self.height - 1);
        let c = (((lon - self.west) / (self.east - self.west) * self.width as f64) as usize).min(self.width - 1);
        self.classes[r * self.width + c]
    }
}
