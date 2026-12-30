//! The same test file and the same expectations as the app's KmapReaderTest.kt.

use kite_core::kmap::{read_kmap, Error};
use kite_core::proj::LocalProjection;
use kite_core::terrain::{grade_percent, height_m, pitch_deg, slope};

const TINY: &[u8] = include_bytes!("../../app/src/test/resources/maps/tiny.kmap");

#[test]
fn reads_every_layer_of_the_test_file() {
    let m = read_kmap(TINY).unwrap();
    assert_eq!(m.name, "Tiny");
    assert!(m.sources.contains("OpenStreetMap"));
    assert!((m.lat0 - 9.51).abs() < 1e-9 && (m.lon0 - 76.51).abs() < 1e-9);
    assert_eq!(m.roads.shapes.count(), 2);
    assert_eq!(m.roads.class[0], 2); // primary
    assert_eq!(m.roads.flags[0] & 1, 1); // one-way
    assert_eq!(m.roads.flags[1] & 2, 2); // bridge
    assert_eq!(m.roads.width_dm, vec![0, 45]);
    assert_eq!(m.roads.max_speed[0], 50);
    assert_eq!(m.names[m.roads.name[0] as usize], "MC Road");
    assert_eq!(m.roads.shapes.points(0).len(), 6);
    assert_eq!(m.buildings.shapes.count(), 1);
    assert_eq!(m.buildings.levels[0], 3);
    assert_eq!(m.buildings.shapes.points(0).len(), 10);
    assert_eq!(m.names[m.areas.name[0] as usize], "Kulam");
    assert_eq!(m.names[m.waterways.name[0] as usize], "Meenachil");
    assert_eq!(m.places.kind, vec![0]); // fuel
    assert_eq!(m.names[m.places.name[0] as usize], "Fuel ★");
}

#[test]
fn points_land_where_the_projection_puts_them() {
    let m = read_kmap(TINY).unwrap();
    let p = LocalProjection::new(m.lat0, m.lon0);
    let xy = m.roads.shapes.points(0);
    assert!((p.x(76.501) - xy[0] as f64).abs() < 0.06);
    assert!((p.y(9.501) - xy[1] as f64).abs() < 0.06);
    assert!((p.x(76.515) - m.places.x[0] as f64).abs() < 0.06);
    assert!(m.contains(9.51, 76.51));
    assert!((p.lat(p.y(9.60)) - 9.60).abs() < 1e-9);
}

#[test]
fn ground_height_from_the_grid() {
    let g = read_kmap(TINY).unwrap().ground.unwrap();
    assert_eq!(g.rows, 3);
    let h = |lat, lon| height_m(&g, lat, lon);
    assert!((h(9.52, 76.50).unwrap() - 0.0).abs() < 1e-3); // north-west corner
    assert!((h(9.50, 76.52).unwrap() - 80.0).abs() < 1e-3); // south-east corner
    assert!((h(9.51, 76.51).unwrap() - 40.0).abs() < 1e-3); // middle
    assert!((h(9.52, 76.505).unwrap() - 5.0).abs() < 1e-3);
    assert_eq!(h(9.60, 76.51), None);
}

#[test]
fn high_ground_in_whole_metres() {
    // tiny-high.kmap: the same grid at 5000–5080 m, in section 7 (metres, D85).
    let g = read_kmap(include_bytes!("../../app/src/test/resources/maps/tiny-high.kmap")).unwrap().ground.unwrap();
    assert_eq!(g.unit_m, 1.0);
    let h = |lat, lon| height_m(&g, lat, lon);
    assert!((h(9.52, 76.50).unwrap() - 5000.0).abs() < 1e-3);
    assert!((h(9.50, 76.52).unwrap() - 5080.0).abs() < 1e-3);
    assert!((h(9.51, 76.51).unwrap() - 5040.0).abs() < 1e-3);
}

#[test]
fn grade_and_slope_of_the_test_hill() {
    // The test grid rises 10 m per 0.01° east (about 1097 m) and 30 m per 0.01° south (about 1112 m).
    let g = read_kmap(TINY).unwrap().ground.unwrap();
    let east = grade_percent(&g, 9.51, 76.51, 90.0, 200.0, 200.0).unwrap();
    let south = grade_percent(&g, 9.51, 76.51, 180.0, 200.0, 200.0).unwrap();
    let north = grade_percent(&g, 9.51, 76.51, 0.0, 200.0, 200.0).unwrap();
    assert!((east - 0.912).abs() < 0.02, "{east}");
    assert!((south - 2.698).abs() < 0.02, "{south}");
    assert!((north + south).abs() < 1e-3); // driving north is downhill by the same grade
    assert!((pitch_deg(south) - 1.545).abs() < 0.01);
    let (pct, downhill) = slope(&g, 9.51, 76.51, 200.0).unwrap();
    assert!((pct - 2.848).abs() < 0.03, "{pct}");
    assert!((downhill - 341.3).abs() < 0.5, "{downhill}"); // water runs to the north-west
    // Off the grid: no grade.
    assert_eq!(grade_percent(&g, 9.519, 76.51, 0.0, 500.0, 0.0), None);
}

#[test]
fn refuses_other_files() {
    assert_eq!(read_kmap(b"NOPE").unwrap_err(), Error::NotKmap);
    let mut cut = TINY.to_vec();
    cut.truncate(TINY.len() / 2);
    assert!(read_kmap(&cut).is_err());
}

#[test]
fn world_answers_like_the_tile() {
    let bytes = include_bytes!("../../app/src/test/resources/maps/tiny.kmap");
    let mut w = kite_core::World::new();
    w.add_kmap(bytes).unwrap();
    assert_eq!((w.maps(), w.grounds()), (1, 1));
    assert!(w.add_kmap(b"not a map").is_err());
    let pack = kite_core::read_kmap(bytes).unwrap();
    let g = pack.ground.as_ref().unwrap();
    use kite_core::terrain::{self, Ground};
    for (lat, lon) in [(pack.lat0, pack.lon0), (pack.south + 0.0003, pack.west + 0.0004), (pack.north + 1.0, pack.lon0)] {
        assert_eq!(w.height_m(lat, lon), terrain::height_m(g, lat, lon));
    }
    assert_eq!(
        terrain::grade_percent(&w, pack.lat0, pack.lon0, 90.0, 60.0, 40.0),
        terrain::grade_percent(g, pack.lat0, pack.lon0, 90.0, 60.0, 40.0)
    );
    assert_eq!(w.height_m(f64::NAN, pack.lon0), None);
}

#[test]
fn land_cover_tile() {
    // Written by tools/map/build_imagery.py klc_bytes: 2 × 2 over the tiny map, trees and built-up in the north row.
    let bytes = include_bytes!("../../app/src/test/resources/maps/tiny.klc");
    let lc = kite_core::landcover::read_klc(bytes).unwrap();
    assert_eq!((lc.width, lc.height), (2, 2));
    assert_eq!(lc.class_at(9.515, 76.505), kite_core::landcover::TREES);
    assert_eq!(lc.class_at(9.515, 76.515), kite_core::landcover::BUILT_UP);
    assert_eq!(lc.class_at(9.505, 76.505), kite_core::landcover::WATER);
    assert_eq!(lc.class_at(9.505, 76.515), kite_core::landcover::CROPS);
    assert_eq!(lc.class_at(9.6, 76.5), kite_core::landcover::NONE);
    assert_eq!(lc.class_at(f64::NAN, 76.5), kite_core::landcover::NONE);
    let mut w = kite_core::World::new();
    w.add_klc(bytes).unwrap();
    assert_eq!(w.land_cover(9.505, 76.515), kite_core::landcover::CROPS);
    assert!(w.add_klc(include_bytes!("../../app/src/test/resources/maps/tiny.kmap")).is_err());
}
