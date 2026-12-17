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
