//! Reader for `.kmap` files, version 1 (format: docs/MAP-PLAN.md; written by
//! tools/map/build_pack.py). Mirrors app/.../data/map/KmapReader.kt; CI runs
//! both readers on the same test file so they cannot drift apart.

use crate::gzip::gunzip;

pub const VERSION: u16 = 1;
/// Largest unpacked file we accept (a 0.1° tile is a few MB).
const MAX_BYTES: usize = 256 << 20;

#[derive(Debug, PartialEq)]
pub enum Error {
    NotKmap,
    Version(u16),
    Truncated,
    Bad(&'static str),
    UnknownSection(u8),
}

impl std::fmt::Display for Error {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Error::NotKmap => write!(f, "not a Kite map file"),
            Error::Version(v) => write!(f, "map file version {v}; this core reads version {VERSION}"),
            Error::Truncated => write!(f, "map file is cut short"),
            Error::Bad(what) => write!(f, "bad {what} in map file"),
            Error::UnknownSection(t) => write!(f, "unknown map section {t} (a newer map file?)"),
        }
    }
}

impl std::error::Error for Error {}

/// Lines or rings of one layer: feature `i` has points `starts[i]..starts[i + 1]`,
/// as metres east and north of the file's origin, interleaved in `xy`.
#[derive(Debug, Default)]
pub struct Shapes {
    pub starts: Vec<u32>,
    pub xy: Vec<f32>,
}

impl Shapes {
    pub fn count(&self) -> usize {
        self.starts.len().saturating_sub(1)
    }
    pub fn points(&self, i: usize) -> &[f32] {
        &self.xy[self.starts[i] as usize * 2..self.starts[i + 1] as usize * 2]
    }
}

#[derive(Debug, Default)]
pub struct Roads {
    pub shapes: Shapes,
    pub class: Vec<u8>,
    /// Bit 0 one-way (points in the travel direction), bit 1 bridge, bit 2 tunnel.
    pub flags: Vec<u8>,
    /// Width from the map in decimetres, 0 = not mapped.
    pub width_dm: Vec<u32>,
    pub lanes: Vec<u8>,
    pub max_speed: Vec<u8>,
    pub name: Vec<u32>,
}

#[derive(Debug, Default)]
pub struct Buildings {
    pub shapes: Shapes,
    /// Height from the map in decimetres, 0 = not mapped.
    pub height_dm: Vec<u32>,
    pub levels: Vec<u8>,
    pub kind: Vec<u8>,
}

/// Land areas (section 3) and waterways (section 4).
#[derive(Debug, Default)]
pub struct Kinds {
    pub shapes: Shapes,
    pub kind: Vec<u8>,
    pub name: Vec<u32>,
}

#[derive(Debug, Default)]
pub struct Places {
    pub x: Vec<f32>,
    pub y: Vec<f32>,
    pub kind: Vec<u8>,
    pub name: Vec<u32>,
}

/// Ground height on a lat/lon grid: row 0 is the north edge (`lat`), column 0 the west edge (`lon`).
#[derive(Debug)]
pub struct DemGrid {
    pub lat: f64,
    pub lon: f64,
    pub step: f64,
    pub rows: usize,
    pub cols: usize,
    /// Decimetres (or metres, see `unit_m`); [`DemGrid::NONE`] where there is no value.
    pub dm: Vec<i16>,
    /// Metres per stored unit: 0.1 (section 6) or 1.0 (section 7, ground above 3276 m, D85).
    pub unit_m: f32,
}

impl DemGrid {
    pub const NONE: i16 = i16::MIN;
}

#[derive(Debug)]
pub struct MapPack {
    pub name: String,
    pub built: String,
    pub sources: String,
    pub lat0: f64,
    pub lon0: f64,
    pub south: f64,
    pub west: f64,
    pub north: f64,
    pub east: f64,
    pub names: Vec<String>,
    pub roads: Roads,
    pub buildings: Buildings,
    pub areas: Kinds,
    pub waterways: Kinds,
    pub places: Places,
    pub ground: Option<DemGrid>,
}

impl MapPack {
    pub fn contains(&self, lat: f64, lon: f64) -> bool {
        (self.south..=self.north).contains(&lat) && (self.west..=self.east).contains(&lon)
    }
}

struct Cursor<'a> {
    b: &'a [u8],
    i: usize,
}

impl<'a> Cursor<'a> {
    fn take(&mut self, n: usize) -> Result<&'a [u8], Error> {
        let end = self.i.checked_add(n).ok_or(Error::Truncated)?;
        let s = self.b.get(self.i..end).ok_or(Error::Truncated)?;
        self.i = end;
        Ok(s)
    }
    fn u8(&mut self) -> Result<u8, Error> {
        Ok(self.take(1)?[0])
    }
    fn u16(&mut self) -> Result<u16, Error> {
        let s = self.take(2)?;
        Ok(u16::from_be_bytes([s[0], s[1]]))
    }
    fn f64(&mut self) -> Result<f64, Error> {
        let s = self.take(8)?;
        Ok(f64::from_be_bytes(s.try_into().unwrap()))
    }
    fn var(&mut self) -> Result<u32, Error> {
        let mut result: u64 = 0;
        let mut shift = 0;
        loop {
            let b = self.u8()?;
            result |= ((b & 0x7f) as u64) << shift;
            if b & 0x80 == 0 {
                break;
            }
            shift += 7;
            if shift > 35 {
                return Err(Error::Bad("number"));
            }
        }
        if result > i32::MAX as u64 {
            return Err(Error::Bad("number"));
        }
        Ok(result as u32)
    }
    fn svar(&mut self) -> Result<i32, Error> {
        let v = self.var()?;
        Ok((v >> 1) as i32 ^ -((v & 1) as i32))
    }
    fn text(&mut self) -> Result<String, Error> {
        let n = self.var()? as usize;
        if n > 1_000_000 {
            return Err(Error::Bad("text"));
        }
        String::from_utf8(self.take(n)?.to_vec()).map_err(|_| Error::Bad("text"))
    }
    fn line(&mut self, shapes: &mut Shapes) -> Result<(), Error> {
        let k = self.var()?;
        if k > 1_000_000 {
            return Err(Error::Bad("line"));
        }
        let (mut x, mut y) = (0i32, 0i32);
        for _ in 0..k {
            x = x.wrapping_add(self.svar()?);
            y = y.wrapping_add(self.svar()?);
            shapes.xy.push(x as f32 / 10.0);
            shapes.xy.push(y as f32 / 10.0);
        }
        shapes.starts.push((shapes.xy.len() / 2) as u32);
        Ok(())
    }
}

fn shapes_with(count: usize) -> Shapes {
    let mut s = Shapes { starts: Vec::with_capacity(count + 1), xy: Vec::new() };
    s.starts.push(0);
    s
}

/// Reads a whole `.kmap` file (gzip-compressed bytes).
pub fn read_kmap(file: &[u8]) -> Result<MapPack, Error> {
    let raw = gunzip(file, MAX_BYTES)?;
    let mut d = Cursor { b: &raw, i: 0 };
    if d.take(4)? != b"KMAP" {
        return Err(Error::NotKmap);
    }
    let version = d.u16()?;
    if version != VERSION {
        return Err(Error::Version(version));
    }
    let name = d.text()?;
    let built = d.text()?;
    let sources = d.text()?;
    let (lat0, lon0) = (d.f64()?, d.f64()?);
    let (south, west, north, east) = (d.f64()?, d.f64()?, d.f64()?, d.f64()?);
    let n_names = d.var()? as usize;
    if n_names > 10_000_000 {
        return Err(Error::Bad("names"));
    }
    let mut names = Vec::with_capacity(n_names.min(1 << 16));
    for _ in 0..n_names {
        names.push(d.text()?);
    }
    let mut pack = MapPack {
        name,
        built,
        sources,
        lat0,
        lon0,
        south,
        west,
        north,
        east,
        names,
        roads: Roads { shapes: shapes_with(0), ..Default::default() },
        buildings: Buildings { shapes: shapes_with(0), ..Default::default() },
        areas: Kinds { shapes: shapes_with(0), ..Default::default() },
        waterways: Kinds { shapes: shapes_with(0), ..Default::default() },
        places: Places::default(),
        ground: None,
    };
    loop {
        let tag = d.u8()?;
        if tag == 0 {
            break;
        }
        let count = d.var()? as usize;
        if count > 50_000_000 {
            return Err(Error::Bad("count"));
        }
        let cap = count.min(1 << 20);
        match tag {
            1 => {
                let mut r = Roads { shapes: shapes_with(cap), ..Default::default() };
                for _ in 0..count {
                    r.class.push(d.u8()?);
                    r.flags.push(d.u8()?);
                    r.width_dm.push(d.var()?);
                    r.lanes.push(d.u8()?);
                    r.max_speed.push(d.u8()?);
                    r.name.push(d.var()?);
                    d.line(&mut r.shapes)?;
                }
                pack.roads = r;
            }
            2 => {
                let mut b = Buildings { shapes: shapes_with(cap), ..Default::default() };
                for _ in 0..count {
                    b.height_dm.push(d.var()?);
                    b.levels.push(d.u8()?);
                    b.kind.push(d.u8()?);
                    d.line(&mut b.shapes)?;
                }
                pack.buildings = b;
            }
            3 | 4 => {
                let mut k = Kinds { shapes: shapes_with(cap), ..Default::default() };
                for _ in 0..count {
                    k.kind.push(d.u8()?);
                    k.name.push(d.var()?);
                    d.line(&mut k.shapes)?;
                }
                if tag == 3 {
                    pack.areas = k;
                } else {
                    pack.waterways = k;
                }
            }
            5 => {
                let mut p = Places::default();
                for _ in 0..count {
                    p.kind.push(d.u8()?);
                    p.name.push(d.var()?);
                    p.x.push(d.svar()? as f32 / 10.0);
                    p.y.push(d.svar()? as f32 / 10.0);
                }
                pack.places = p;
            }
            // Ground height: 6 in decimetres, 7 in whole metres (high ground, D85).
            6 | 7 => {
                let (lat, lon, step) = (d.f64()?, d.f64()?, d.f64()?);
                let rows = d.var()? as usize;
                let cols = d.var()? as usize;
                if rows < 2 || cols < 2 || rows * cols > 4_000_000 {
                    return Err(Error::Bad("ground grid size"));
                }
                let bytes = d.take(rows * cols * 2)?;
                let dm = bytes.as_chunks::<2>().0.iter().map(|c| i16::from_be_bytes(*c)).collect();
                let unit_m = if tag == 7 { 1.0 } else { 0.1 };
                pack.ground = Some(DemGrid { lat, lon, step, rows, cols, dm, unit_m });
            }
            t => return Err(Error::UnknownSection(t)),
        }
    }
    let n = pack.names.len() as u32;
    let bad_name = pack.roads.name.iter().chain(&pack.areas.name).chain(&pack.waterways.name).chain(&pack.places.name).any(|&i| i >= n);
    if bad_name {
        return Err(Error::Bad("name index"));
    }
    Ok(pack)
}
