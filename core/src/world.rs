//! The world the car drives in: the ground of every map tile the app has
//! loaded (the 2 × 2 block around the car, D57). Queries look up the tile
//! that holds the point, so a grade measured across a tile edge still works.
//!
//! For now it keeps only the ground grids; roads and buildings join it when
//! the 3D world moves into the core (docs/MAP-PLAN.md M6).

use crate::kmap::{read_kmap, DemGrid, Error};
use crate::terrain::{self, Ground};

#[derive(Default)]
pub struct World {
    grounds: Vec<DemGrid>,
    maps: usize,
}

impl World {
    pub fn new() -> Self {
        World::default()
    }

    /// Reads one `.kmap` file and keeps its ground grid (if it has one).
    pub fn add_kmap(&mut self, bytes: &[u8]) -> Result<(), Error> {
        let pack = read_kmap(bytes)?;
        if let Some(g) = pack.ground {
            if g.rows >= 2 && g.cols >= 2 {
                self.grounds.push(g);
            }
        }
        self.maps += 1;
        Ok(())
    }

    /// Map files read so far.
    pub fn maps(&self) -> usize {
        self.maps
    }

    /// Ground grids held (maps without heights add none).
    pub fn grounds(&self) -> usize {
        self.grounds.len()
    }
}

impl Ground for World {
    fn height_m(&self, lat: f64, lon: f64) -> Option<f32> {
        self.grounds.iter().find_map(|g| terrain::height_m(g, lat, lon))
    }
}
