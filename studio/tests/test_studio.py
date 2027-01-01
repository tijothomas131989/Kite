"""Studio's own checks. No graphics card and no real footage needed.

    python -m unittest discover -s studio/tests
"""

import math
import os
import re
import sys
import tempfile
import unittest

import cv2
import numpy as np
import torch

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, ".."))
sys.path.insert(0, HERE)

import batch  # noqa: E402
import slow_raster  # noqa: E402
from kite_studio import align, colour, frames, movers, poses, report, rig, things, train  # noqa: E402

KOTLIN = os.path.join(HERE, "..", "..", "app", "src", "main", "java", "app", "kite", "probe", "domain", "usecase", "QuadRig.kt")


class CalibrationTest(unittest.TestCase):
    def test_same_numbers_as_the_app(self):
        """QuadRig.kt is x right, y forward; Studio is x forward, y left."""
        source = open(KOTLIN).read()
        cameras = {c["name"]: c for c in rig.load()["cameras"]}
        found = re.findall(r'Cam\("(\w+)",\s*([^)]*)\)', source)
        self.assertEqual(4, len(found))
        for name, numbers in found:
            ox, oy, cx, cy, f, px, py, pz, yaw, pitch, roll = [float(x.strip().rstrip("f")) for x in numbers.split(",")]
            c = cameras[name]
            self.assertEqual([ox, oy], c["quarter"])
            self.assertEqual([cx, cy], c["centre"])
            self.assertEqual(f, c["focal"])
            np.testing.assert_allclose([py, -px, pz], c["position"])
            np.testing.assert_allclose([-yaw, pitch, roll], [c["yaw_left_deg"], c["pitch_down_deg"], c["roll_deg"]])

    def test_each_camera_looks_its_own_way(self):
        cameras = {c["name"]: c for c in rig.load()["cameras"]}
        want = {"front": [1, 0], "rear": [-1, 0], "left": [0, 1], "right": [0, -1]}
        for name, direction in want.items():
            d, _, _ = rig.basis(cameras[name]["yaw_left_deg"], cameras[name]["pitch_down_deg"])
            self.assertGreater(float(d[:2] @ direction), 0.3, name)


def painted(calibration, road, seed=0):
    """A quad frame of what these cameras see of a flat road painted with `road`, 1 cm a pixel."""
    frame = np.zeros((720, 1280, 3), np.uint8)
    for cam in calibration["cameras"]:
        u, v = np.meshgrid(np.arange(640) + 0.5, np.arange(360) + 0.5)
        ray = rig.rays(calibration, cam, u, v)
        far = cam["position"][2] / np.maximum(-ray[..., 2], 0.02)
        x = cam["position"][0] + ray[..., 0] * far
        y = cam["position"][1] + ray[..., 1] * far
        col, row = [((v / 0.01 + road.shape[0] / 2) % road.shape[0]).astype(np.float32) for v in (x, y)]
        seen = cv2.remap(road, col, row, cv2.INTER_LINEAR)
        seen[ray[..., 2] > -0.02] = 128
        ox, oy = cam["quarter"]
        frame[oy : oy + 360, ox : ox + 640] = seen
    return frame


class AlignTest(unittest.TestCase):
    # What the app's own code reads for the dots of app_alignment.json: camera, a place round the
    # car (x right, y ahead, z up), the pixel of the quad picture it paints that place with.
    APP = [
        (0, -5.1, 4.95, 0.0, 141.3367, 158.9951),
        (0, -1.7, 3.75, 0.9, 192.8568, 99.8592),
        (0, 1.7, 4.2, 0.9, 463.9312, 109.0918),
        (0, 5.1, 3.15, 0.0, 582.2656, 182.4378),
        (1, -5.1, -3.0, 0.0, 1231.4839, 225.9963),
        (1, -1.36, -4.8, 0.9, 1064.4629, 109.6796),
        (1, 2.04, -4.65, 0.0, 859.1618, 157.5553),
        (1, 5.1, -4.2, 0.0, 764.7467, 159.4812),
        (2, -5.1, -3.0, 0.0, 141.3317, 452.9126),
        (2, -3.57, -0.75, 0.0, 190.0192, 463.5125),
        (2, -2.04, 1.5, 0.0, 362.7334, 523.6716),
        (2, 0.85, 4.35, 0.0, 566.1337, 679.6818),
        (3, -0.51, 4.8, 0.0, 673.59, 596.1585),
        (3, 2.04, -5.25, 0.0, 1222.4626, 582.1166),
        (3, 3.57, -1.05, 0.0, 1099.6326, 482.245),
        (3, 5.1, 3.15, 0.0, 880.8273, 410.2744),
    ]

    def test_the_owners_dots_are_read_as_the_app_reads_them(self):
        calibration = rig.load()
        name, data = align.find(os.path.join(HERE, "app_alignment.json"))
        dotted, moved, notes = align.dots(calibration, data)
        self.assertEqual((["front", "rear", "left", "right"], []), (moved, notes))
        for index, x, y, z, u, v in self.APP:
            px, py, _, _ = rig.project(dotted, dotted["cameras"][index], np.array([[y, -x, z]]))
            self.assertAlmostEqual(u, float(px[0]), delta=0.1)
            self.assertAlmostEqual(v, float(py[0]), delta=0.1)

    def test_dots_left_where_they_start_change_nothing(self):
        start = {key: {n: " ".join(f"{x},{y}" for x, y in q) for n, q in zip(align.NAMES, align.START)} for key in ("corrected", "fisheye")}
        _, moved, notes = align.dots(rig.load(), {"format": 2, **start})
        self.assertEqual(([], []), (moved, notes))

    def test_a_pixel_and_its_direction_are_one_with_every_correction(self):
        calibration = rig.load()
        _, data = align.find(HERE)
        dotted, _, _ = align.dots(calibration, data)
        params = np.tile([0.02, -0.01, 0.015, 0.02], 4)
        both = align.moved_by(dotted, params)
        u, v = np.meshgrid(np.linspace(200, 440, 5), np.linspace(190, 300, 4))
        for cam in both["cameras"]:
            points = np.array(cam["position"]) + rig.rays(both, cam, u, v) * 4.0
            px, py, _, _ = rig.project(both, cam, points)
            np.testing.assert_allclose(px - cam["quarter"][0], u, atol=0.05)
            np.testing.assert_allclose(py - cam["quarter"][1], v, atol=0.05)

    def test_a_camera_that_has_turned_is_brought_back_by_the_road(self):
        rng = np.random.default_rng(1)
        road = cv2.GaussianBlur(rng.integers(0, 255, (2400, 2400), np.uint8), (0, 0), 2.5)
        road = cv2.cvtColor(cv2.normalize(road, None, 0, 255, cv2.NORM_MINMAX), cv2.COLOR_GRAY2BGR)
        calibration = rig.load()
        really = np.zeros(16)
        really[2 * 4 + 2] = np.radians(2.0)  # the left camera sits 2 degrees round from its figures
        truth = align.moved_by(calibration, really)
        kept = [(n, painted(truth, np.roll(road, n * 37, axis=1))) for n in range(12)]
        chosen, report = align.correct(calibration, kept, log=lambda _: None)
        gaps = report["road_apart_cm"]
        self.assertGreater(gaps["as measured"], 5.0)
        self.assertLess(gaps["as measured, corrected"], 2.0)
        self.assertEqual("as measured, corrected", report["using"])
        left, report = align.correct(calibration, kept, log=lambda _: None, fit=False)
        self.assertEqual("as measured", report["using"])
        self.assertNotIn("turn", left["cameras"][2])

    def test_a_road_with_nothing_to_see_moves_no_camera(self):
        calibration = rig.load()
        flat = [(n, np.full((720, 1280, 3), 120, np.uint8)) for n in range(4)]
        chosen, report = align.correct(calibration, flat, log=lambda _: None)
        self.assertFalse(report["road_checked"])
        self.assertNotIn("turn", chosen["cameras"][0])


class ViewsTest(unittest.TestCase):
    def test_a_marker_on_the_road_lands_where_the_geometry_says(self):
        calibration = rig.load()
        views = {v.name: v for v in rig.make_views(calibration)}
        frame = np.zeros((720, 1280, 3), np.uint8)
        front = calibration["cameras"][0]
        point = np.array([[6.0, 1.0, 0.0]])
        x, y, _, ok = rig.project(calibration, front, point)
        self.assertTrue(ok[0])
        xi, yi = int(x[0]), int(y[0])
        frame[yi - 3 : yi + 4, xi - 3 : xi + 4] = 255
        for view in (views["front_l"], views["front_r"]):
            image = rig.render_view(view, frame)
            cam = view.rotation @ (point[0] - view.position)
            if cam[2] <= 0:
                continue
            u, v = (rig.intrinsics() @ (cam / cam[2]))[:2]
            if 8 < u < rig.VIEW_W - 8 and 8 < v < rig.VIEW_H - 8 and view.valid[int(v), int(u)]:
                lit = image[..., 0] > 160
                vs, us = np.nonzero(lit & view.valid)
                self.assertLess(np.hypot(us.mean() - u, vs.mean() - v), 4, view.name)

    def test_views_are_mostly_picture(self):
        for view in rig.make_views(rig.load()):
            self.assertGreater(view.valid.mean(), 0.6, view.name)


def toy_scene(width=48, height=36):
    """A car driving 3 m along x past coloured splats, seen by one camera ahead."""
    torch.manual_seed(0)
    rng = np.random.default_rng(0)
    K = torch.tensor([[30.0, 0, width / 2], [0, 30.0, height / 2], [0, 0, 1]])
    car, truth_means = {}, np.concatenate([rng.uniform([4, -3, 0], [10, 3, 2], (60, 3))])
    truth = {
        "means": torch.tensor(truth_means, dtype=torch.float32),
        "scales": torch.full((60, 3), np.log(0.35), dtype=torch.float32),
        "quats": torch.tensor([[1.0, 0, 0, 0]]).repeat(60, 1),
        "opacities": torch.full((60,), 3.0),
        "colors": torch.tensor(rng.uniform(-2, 2, (60, 3)), dtype=torch.float32),
    }
    samples, shots = [], []
    for i in range(12):
        pose = np.eye(4)
        pose[0, 3] = i * 0.25
        car[i] = pose
        viewmat = report.look_at(pose[:3, 3] + [0, 0, 1.0], pose[:3, 3] + [5, 0, 0.8])
        m = torch.tensor(viewmat, dtype=torch.float32)
        image, _, _ = slow_raster.render(truth, m, K, width, height)
        samples.append(train.Sample(f"a/{i:06d}.png", "a", i, m, image.clamp(0, 1), torch.ones(height, width, dtype=bool)))
        shots.append(poses.Shot(f"a/{i:06d}.png", "a", i, viewmat))
    points = (truth_means + rng.normal(0, 0.1, truth_means.shape)).astype(np.float32)
    scene = poses.Scene(shots, points, np.full((60, 3), 128.0, np.float32), car, {})
    return scene, samples, K


class TrainingTest(unittest.TestCase):
    def test_the_picture_gets_closer_and_the_report_is_written(self):
        scene, samples, K = toy_scene()
        held, learn = samples[5:6], samples[:5] + samples[6:]
        settings = train.Settings(steps=160, road_spacing=1.0, road_reach=2.0, sky_size=16, refine_from=40, refine_every=40)
        trainer = train.Trainer(scene, learn, K, settings, render=slow_raster.render, device="cpu")

        def error():
            s = held[0]
            image = trainer.picture(s.viewmat, K, 48, 36, trainer.exposure_for(s))
            return float(((image - s.image) ** 2).mean())

        before = error()
        trainer.run(log=lambda m: None)
        after = error()
        self.assertLess(after, before * 0.5, f"{before} -> {after}")
        with tempfile.TemporaryDirectory() as out:
            numbers = report.compare(trainer, held, out)
            self.assertEqual(1, numbers["held_out_pictures"])
            self.assertIsNotNone(numbers["psnr_db"])
            report.save_ply(trainer.params, os.path.join(out, "a.ply"))
            walker = things.Thing("person", (0, 0, 200), False, {0: (1.0, 0.0, 0.0, 0.0)})
            report.fly_through(trainer, scene, out, width=48, height=36, frames_out=3, objects=[walker])
            report.road_from_above(trainer, scene, out, metres=8.0, pixels=64, objects=[walker])
            for name in ("compare.jpg", "a.ply", "free.mp4", "road.jpg"):
                self.assertGreater(os.path.getsize(os.path.join(out, name)), 100, name)


class CarSpaceTest(unittest.TestCase):
    def test_no_splat_stays_where_the_car_has_been(self):
        path = {0: np.eye(4), 3: np.eye(4)}
        path[3][0, 3] = 2.0  # two metres straight ahead
        space = train.CarSpace(path, rig.load(), train.Settings(), "cpu")
        points = {
            "road under the car": ((1.0, 0.0, 0.0), False),
            "between two places the car was": ((1.0, 0.5, 0.8), True),
            "just in front of the front lens at the end": ((4.1, 0.0, 0.6), True),
            "beside the left lens": ((0.75, 1.3, 1.2), True),
            "a wall beside the lane": ((1.0, 1.8, 0.8), False),
            "a branch over the roof": ((1.0, 0.0, 2.4), False),
            "well ahead of the car": ((8.0, 0.0, 0.8), False),
        }
        inside = space.inside(torch.tensor([p for p, _ in points.values()], dtype=torch.float32))
        for (name, (_, expected)), got in zip(points.items(), inside.tolist()):
            self.assertEqual(got, expected, name)


class InViewTest(unittest.TestCase):
    def test_only_splats_before_the_lens_are_drawn(self):
        K = torch.tensor(rig.intrinsics(), dtype=torch.float32)
        points = {
            "ahead": ((0.0, 0.0, 5.0), True),
            "just outside the edge": ((7.0, 0.0, 5.0), True),
            "beside the lens, level with it": ((1.5, 0.3, 0.1), False),
            "far off to the side": ((12.0, 0.0, 1.0), False),
            "closer than anything can be": ((0.0, 0.0, 0.2), False),
            "behind": ((0.0, 0.0, -3.0), False),
        }
        means = torch.tensor([p for p, _ in points.values()], dtype=torch.float32)
        got = train.in_view(means, torch.eye(4), K, rig.VIEW_W, rig.VIEW_H, near=0.45)
        for (name, (_, expected)), value in zip(points.items(), got.tolist()):
            self.assertEqual(value, expected, name)


class RoadTest(unittest.TestCase):
    def test_the_road_follows_a_climbing_path(self):
        rise = np.radians(5.7)  # one metre up in ten
        tilt = np.array([[np.cos(rise), 0, -np.sin(rise)], [0, 1, 0], [np.sin(rise), 0, np.cos(rise)]])
        path = {}
        for i in range(11):
            path[i] = np.eye(4)
            path[i][:3, :3] = tilt
            path[i][:3, 3] = tilt @ [float(i), 0, 0]
        road = train.Road(path)
        beside = np.array([[2.0, 3.0], [8.0, -3.0]])
        np.testing.assert_allclose(road.height(beside), beside[:, 0] * np.tan(rise), atol=0.08)
        points = torch.tensor([[2.0, 3.0, 9.0], [8.0, -3.0, -9.0]])
        np.testing.assert_allclose(road.under(points).numpy(), beside[:, 0] * np.tan(rise), atol=0.08)


class ShadowTest(unittest.TestCase):
    def test_the_ground_beside_the_car_is_left_out(self):
        calibration = rig.load()
        front = np.array(calibration["cameras"][0]["position"])
        rays = np.array([[[1.0, 0, -1.0], [4.0, 0, -0.55], [1.0, 0, 0.1]]])
        rays /= np.linalg.norm(rays, axis=-1, keepdims=True)
        got = rig.beside_car(calibration, front, rays, 1.0)[0]
        self.assertEqual(got.tolist(), [True, False, False])  # just ahead, further off, the sky

    def test_a_folder_of_videos_is_taken_in_name_order(self):
        with tempfile.TemporaryDirectory() as folder:
            os.makedirs(os.path.join(folder, "a"))
            for name in ("195942.mp4", os.path.join("a", "195940.MP4"), "notes.txt"):
                open(os.path.join(folder, name), "w").close()
            self.assertEqual([os.path.basename(p) for p in frames.videos([folder])], ["195940.MP4", "195942.mp4"])

    def test_a_part_of_a_long_drive_can_be_picked(self):
        with tempfile.TemporaryDirectory() as folder:
            path = os.path.join(folder, "long.avi")
            video = cv2.VideoWriter(path, cv2.VideoWriter_fourcc(*"MJPG"), 25, (1280, 720))
            for i in range(60):
                video.write(np.full((720, 1280, 3), i * 4, np.uint8))
            video.release()
            part = list(frames.read([path], start=1.0, seconds=0.4))
            self.assertEqual(len(part), 10)
            self.assertAlmostEqual(float(part[0].mean()), 100, delta=3)  # frame 25

    def test_several_videos_make_one_drive(self):
        with tempfile.TemporaryDirectory() as folder:
            paths = []
            for n in range(2):
                path = os.path.join(folder, f"{n}.avi")
                video = cv2.VideoWriter(path, cv2.VideoWriter_fourcc(*"MJPG"), 25, (1280, 720))
                for _ in range(3):
                    video.write(np.zeros((720, 1280, 3), np.uint8))
                video.release()
                paths.append(path)
            self.assertEqual(sum(1 for _ in frames.read(paths)), 6)


class LongDriveTest(unittest.TestCase):
    def test_a_moment_is_kept_at_least_every_quarter_second_while_moving(self):
        self.assertFalse(frames.due(9.0, 1, 3.0))  # too soon after the last one
        self.assertTrue(frames.due(9.0, 2, 3.0))
        self.assertTrue(frames.due(1.5, 2, 3.0))  # a plain sunlit road shows little movement
        self.assertFalse(frames.due(0.2, 100, 3.0))  # standing still

    def test_an_impossible_jump_ends_a_stretch_of_the_path(self):
        car = {}
        for i, x in enumerate([0, 1, 2, 200, 201, 202, 203]):
            car[i * 5] = np.eye(4)
            car[i * 5][0, 3] = x
        longest, breaks = poses.unbroken(car)
        self.assertEqual((longest, breaks), ([15, 20, 25, 30], 1))

    def test_car_space_is_cleared_along_a_long_bent_path(self):
        path = {}
        for i in range(120):  # out 60 m and back on a lane 10 m away
            path[i] = np.eye(4)
            path[i][:3, 3] = [i, 0, 0] if i < 60 else [119 - i, 10, 0]
        space = train.CarSpace(path, rig.load(), train.Settings(), "cpu")
        points = torch.tensor([[5.0, 0, 0.8], [55.0, 10, 0.8], [30.0, 5, 0.8], [30.0, 0, 3.0], [62.0, 10, 0.8]])
        self.assertEqual(space.inside(points).tolist(), [True, True, False, False, False])


class StepSizeTest(unittest.TestCase):
    def test_a_long_drive_does_not_change_how_far_splats_move(self):
        scene, samples, K = toy_scene()
        far = samples + [train.Sample(s.name, s.view, s.frame + 1000, s.viewmat.clone(), s.image, s.mask) for s in samples]
        for s in far[len(samples):]:
            s.viewmat[0, 3] -= 500.0  # the same pictures again, half a kilometre on
        settings = train.Settings(steps=10, road_spacing=1.0, road_reach=2.0, sky_size=16)
        trainer = train.Trainer(scene, far, K, settings, render=slow_raster.render, device="cpu")
        self.assertEqual(trainer.scene_scale, settings.extent)


class WholeVideoTest(unittest.TestCase):
    def test_three_minutes_are_six_parts_and_a_short_end_joins_the_last(self):
        self.assertEqual(batch.parts(180.0, 30.0), [(30.0 * i, 30.0) for i in range(6)])
        self.assertEqual(batch.parts(185.0, 30.0)[-1], (150.0, 35.0))
        self.assertEqual(batch.parts(200.0, 30.0)[-1], (180.0, 30.0))
        self.assertEqual(batch.parts(19.0, 30.0), [(0.0, 30.0)])

    def test_all_builds_each_part_of_the_video(self):
        with tempfile.TemporaryDirectory() as root:
            video = cv2.VideoWriter(os.path.join(root, "Drive1.avi"), cv2.VideoWriter_fourcc(*"MJPG"), 2, (64, 36))
            for _ in range(2 * 65):
                video.write(np.zeros((36, 64, 3), np.uint8))
            video.release()
            ran = []

            def run(command):
                ran.append((command[command.index("--start") + 1], command[command.index("--seconds") + 1]))
                return 1

            lines = batch.main([root, "Drive1:all", "--seconds", "30", "--out", os.path.join(root, "out")], run=run)
        self.assertEqual(ran, [("0", "30"), ("30", "35")])
        self.assertEqual([line.split(":")[0] for line in lines], ["Drive1-part1", "Drive1-part2"])


class ColourTest(unittest.TestCase):
    def test_the_same_look_as_the_app(self):
        source = open(KOTLIN).read()
        for name in ("LOOK_R", "LOOK_G", "LOOK_B", "LOOK_LIFT", "LOOK_KNEE", "LOOK_TOP"):
            kotlin = float(re.search(rf"const val {name} = ([0-9.]+)f", source).group(1))
            self.assertEqual(kotlin, getattr(colour, name), name)

    def test_a_dark_camera_and_a_tinted_one_come_to_match_the_others(self):
        calibration = rig.load()
        calibration["lens_gain"] = {"a": 0.0, "b": 0.0, "max": 1.0}
        frame = np.full((720, 1280, 3), 110, np.uint8)
        frame[:360, :640] = 80  # the front camera darker
        frame[360:, :640] = (130, 110, 100)  # the left one bluish (BGR)
        done, after, found = colour.match(calibration, [(0, frame), (2, frame)], log=lambda _: None)
        ratios, counts = colour.corner_ratios(done[0][1], colour.lens_map(after), colour.shared_ground(after))
        self.assertTrue((counts > 30).all(), counts)
        self.assertLess(float(np.abs(ratios).max()), 0.06)
        self.assertGreater(found["front"][0], 1.15)
        self.assertLess(found["left"][2], found["left"][0])  # its blue turned down most

    def test_a_step_that_changes_with_distance_is_shaded_away(self):
        calibration = rig.load()
        calibration["lens_gain"] = {"a": 0.0, "b": 0.0, "max": 1.0}
        frame = np.full((720, 1280, 3), 110, np.uint8)
        # the front camera: brighter near the top of its picture (far off) than at the bottom
        frame[:360, :640] = np.linspace(180, 60, 360).astype(np.uint8)[:, None, None]
        samples, lens, one = colour.seam_samples(calibration), colour.lens_map(calibration), np.ones((4, 3))
        before, known = colour.seam_ratios(frame, lens, one, samples)
        done, after, _ = colour.match(calibration, [(0, frame)], log=lambda _: None)
        left, _ = colour.seam_ratios(done[0][1], colour.lens_map(after), one, samples)
        self.assertGreater(float(np.abs(before[:2][known[:2]]).max()), 0.15)
        self.assertLess(float(np.abs(left[known]).max()), 0.08)

    def test_the_shading_leaves_no_step_at_any_seam(self):
        calibration = rig.load()
        ratios = np.random.default_rng(1).uniform(-0.3, 0.3, (4, colour.SEAM_BINS, 3))
        shade = colour.seam_gains(colour.seam_field(calibration), ratios)
        body, slope = calibration["body"], np.tan(colour.SEAM_RAD)
        for k, (end, side) in enumerate(colour.CORNERS):
            sx, sy = (1 if end == 0 else -1), (1 if side == 2 else -1)
            for row in (3, 5):
                t = colour.SEAM_NEAR * colour.SEAM_STEP**row
                spot = np.array([[sx * (body["x"] + t * np.cos(colour.SEAM_RAD)), sy * (body["y"] + t * np.cos(colour.SEAM_RAD) * slope), 0.0]])
                got = []
                for index in (end, side):
                    cam = calibration["cameras"][index]
                    u, v, _, ok = rig.project(calibration, cam, spot)
                    self.assertTrue(ok[0])
                    got.append(shade[index][int(v[0]) - cam["quarter"][1], int(u[0]) - cam["quarter"][0]])
                # each side takes half: together they make up the whole difference
                np.testing.assert_allclose(np.log(got[1] / got[0]), ratios[k, row], atol=0.03)

    def test_matched_frames_need_no_further_lens_correction(self):
        frame = np.full((720, 1280, 3), 100, np.uint8)
        _, after, _ = colour.match(rig.load(), [(0, frame)], log=lambda _: None)
        self.assertTrue(all(np.allclose(v.gain, 1.0) for v in rig.make_views(after)))


def driving(moments, step=0.6):
    """A car driving straight ahead along x, `step` metres a moment (two frames)."""
    path = {}
    for i in range(moments):
        path[2 * i] = np.eye(4)
        path[2 * i][0, 3] = step * i
    return path


def seen_at(path, frame, world, kind="car", score=0.8):
    local = path[frame][:3, :3].T @ (np.array([*world, 0.0]) - path[frame][:3, 3])
    return things.Seen(frame, kind, local[:2], score, (10, 20, 200), False)


class ThingsTest(unittest.TestCase):
    def test_a_point_on_the_road_is_found_again_from_its_pixel(self):
        for view in rig.make_views(rig.load()):
            want = view.position[:2] + 5.0 * view.rotation[2][:2] / np.linalg.norm(view.rotation[2][:2])
            cam = view.rotation @ (np.array([*want, 0.0]) - view.position)
            u = cam[0] / cam[2] * rig.VIEW_F + rig.VIEW_W / 2
            v = cam[1] / cam[2] * rig.VIEW_F + rig.VIEW_H / 2
            np.testing.assert_allclose(things.ground_spot(view, u, v), want, atol=1e-6)
        self.assertIsNone(things.ground_spot(rig.make_views(rig.load())[0], rig.VIEW_W / 2, 10))  # sky

    def test_a_box_becomes_a_thing_beside_the_road_with_the_colour_seen(self):
        view = next(v for v in rig.make_views(rig.load()) if v.name == "front_l")
        picture = np.full((rig.VIEW_H, rig.VIEW_W, 3), (5, 6, 7), np.uint8)
        got = things.sight(view, 4, picture, np.array([[200.0, 120, 260, 220, 0.9, 2]]), movers.KINDS)
        self.assertEqual([("car", (5, 6, 7), False)], [(s.kind, s.colour, s.cut) for s in got])
        self.assertGreater(got[0].at[0], view.position[0])  # ahead of the front camera

    def test_two_views_of_one_car_are_one_car(self):
        a = things.Seen(0, "car", np.array([6.0, 2.0]), 0.9, (0, 0, 0), False)
        b = things.Seen(0, "truck", np.array([6.8, 2.3]), 0.5, (0, 0, 0), False)
        c = things.Seen(0, "person", np.array([6.2, 2.0]), 0.5, (0, 0, 0), False)
        self.assertEqual(["car", "person"], [s.kind for s in things.once([a, b, c])])
        # the same direction from two cameras, their distances apart: one car. From one camera: two.
        near = things.Seen(0, "car", np.array([6.0, -6.0]), 0.5, (0, 0, 0), False, "right")
        far = things.Seen(0, "car", np.array([8.6, -8.2]), 0.9, (0, 0, 0), False, "front")
        self.assertEqual([near], things.once([far, near]))
        far.camera = "right"
        self.assertEqual(2, len(things.once([far, near])))

    def test_a_parked_car_stands_still_and_a_walker_moves(self):
        path = driving(30)
        found = {}
        for i, f in enumerate(sorted(path)):
            wobble = 0.3 * math.sin(i)
            found[f] = [seen_at(path, f, (12 + wobble, 4)), seen_at(path, f, (8 + 0.2 * i, -3), "person")]
        found[10].append(seen_at(path, 10, (3, 9), "dog"))  # once: not a thing
        got = {t.kind: t for t in things.build(found, path)}
        self.assertEqual({"car", "person"}, set(got))
        self.assertTrue(got["car"].still)
        self.assertFalse(got["person"].still)
        x, y, z, heading = got["car"].poses[0]
        self.assertAlmostEqual(x, 12, delta=0.4)
        self.assertAlmostEqual(y, 4, delta=0.05)
        self.assertAlmostEqual(heading, 0.0)  # along the road
        first, last = got["person"].poses[0], got["person"].poses[58]
        self.assertAlmostEqual(last[0] - first[0], 29 * 0.2, delta=1.5)
        self.assertAlmostEqual(got["person"].poses[30][3], 0.0, delta=0.1)  # walking the way we drive
        self.assertEqual({"car, standing": 1, "person, moving": 1}, things.counts(list(got.values())))

    def test_a_parked_car_is_never_put_on_the_strip_we_drove_through(self):
        path = driving(40)
        found = {f: [seen_at(path, f, (10, 0.5))] for f in sorted(path)}
        (car,) = things.build(found, path)
        x, y, _, heading = car.poses[0]
        self.assertGreater(y, things.OUR_HALF_WIDTH + things.SIZES["car"][1] / 2)
        self.assertAlmostEqual(x, 10, delta=0.4)
        self.assertAlmostEqual(heading, 0.0)

    def test_only_a_surely_parked_vehicle_is_built_from_the_pictures(self):
        path = driving(40)
        found = {}
        for f in sorted(path):
            parked, walker = seen_at(path, f, (12, 4)), seen_at(path, f, (8 + 0.1 * f, -3), "person")
            parked.view, parked.box = "front_l", (10.0, 10.0, 60.0, 40.0)
            walker.view, walker.box = "front_r", (70.0, 10.0, 90.0, 60.0)
            found[f] = [parked, walker]
        got = things.build(found, path)
        self.assertEqual({"car": True, "person": False}, {t.kind: t.parked for t in got})
        shown = things.parked_boxes(got)
        self.assertEqual({("front_l", f) for f in path}, set(shown))
        # its boxes are learned from again, but not where another thing stands before it
        detections = {("front_l", 0): [(10.0, 10.0, 60.0, 40.0, 0.9, 2), (40.0, 10.0, 55.0, 70.0, 0.9, 0)]}
        hidden = {key: movers.cover((336, 448), boxes) for key, boxes in detections.items()}
        after = movers.unhide(hidden, detections, shown)[("front_l", 0)]
        self.assertFalse(after[20, 20])
        self.assertTrue(after[20, 45])

    def test_a_car_barely_passed_stays_a_stand_in(self):
        path = driving(3)
        (car,) = things.build({f: [seen_at(path, f, (6, 4))] for f in sorted(path)}, path)
        self.assertTrue(car.still)
        self.assertFalse(car.parked)

    def test_the_shapes_have_the_size_of_their_kind(self):
        for kind, (length, width, height) in things.SIZES.items():
            points = np.array([p for corners, _, _ in things.shape(kind, (100, 100, 100)) for p in corners])
            size = points.max(0) - points.min(0)
            self.assertAlmostEqual(size[0], length, delta=0.12 * length, msg=kind)
            self.assertAlmostEqual(size[1], width, delta=0.2 * width, msg=kind)
            self.assertAlmostEqual(points[:, 2].max(), height, delta=0.06, msg=kind)
            self.assertAlmostEqual(points[:, 2].min(), 0.0, delta=0.01, msg=kind)

    def test_what_moves_shows_only_while_seen_and_a_parked_car_always(self):
        car = things.Thing("car", (0, 0, 0), True, {0: (5.0, 0.0, 0.0, 0.0)})
        dog = things.Thing("dog", (0, 0, 0), False, {0: (6.0, 0.0, 0.0, 0.0)})
        self.assertEqual(len(things.faces([car, dog], 0)), len(things.faces([car], 0)) + len(things.faces([dog], 0)))
        self.assertEqual(len(things.faces([car, dog], 200)), len(things.faces([car], 0)))
        self.assertEqual(things.faces([car], 0, around=(100.0, 0.0)), [])


class MoversTest(unittest.TestCase):
    def test_the_detector_output_is_read(self):
        raw = np.zeros((8400, 85), np.float32)
        cell = 10 * 80 + 20  # stride 8: the cell in column 20, row 10
        raw[cell, 2:4] = np.log([10.0, 5.0])  # 80 x 40 pixels
        raw[cell, 4] = 0.9
        raw[cell, 5 + 2] = 0.8  # a car
        raw[cell + 300, 2:4] = np.log([4.0, 4.0])
        raw[cell + 300, 4] = 0.9
        raw[cell + 300, 5 + 62] = 0.9  # a television: not something that moves
        got = movers.decode(raw.copy(), scale=2.0)
        self.assertEqual(len(got), 1)
        np.testing.assert_allclose(got[0], [60, 30, 100, 50, 0.72, 2], atol=0.01)

    def test_a_box_hides_a_little_more_than_the_thing(self):
        hidden = movers.cover((100, 200), [(50.0, 20.0, 150.0, 70.0)])
        self.assertTrue(hidden[75, 100])  # its shadow below
        self.assertTrue(hidden[40, 46])
        self.assertFalse(hidden[10, 100])
        self.assertFalse(hidden[40, 30])

    def test_hidden_parts_are_not_learned_from(self):
        view = rig.make_views(rig.load())[0]
        hidden = {(view.name, 5): np.ones(view.valid.shape, bool)}
        self.assertEqual(int(movers.usable(view, 5, hidden).sum()), 0)
        np.testing.assert_array_equal(movers.usable(view, 6, hidden), view.valid)


class DrivesTest(unittest.TestCase):
    def test_videos_that_carry_on_are_one_drive_and_others_are_not(self):
        rng = np.random.default_rng(0)
        first, second = (cv2.resize(rng.integers(0, 255, (9, 16, 3), np.uint8), (1280, 720)) for _ in range(2))
        with tempfile.TemporaryDirectory() as folder:
            paths = []
            for n, picture in enumerate([first, first, second]):
                path = os.path.join(folder, f"{n}.avi")
                video = cv2.VideoWriter(path, cv2.VideoWriter_fourcc(*"MJPG"), 25, (1280, 720))
                for _ in range(3):
                    video.write(picture)
                video.release()
                paths.append(path)
            self.assertEqual(frames.drives(paths), [paths[:2], paths[2:]])


class CarViewTest(unittest.TestCase):
    def test_the_car_is_drawn_ahead_of_the_camera_and_can_be_seen_through(self):
        body = rig.load()["body"]
        K = np.array([[480.0, 0, 480], [0, 480, 270], [0, 0, 1]])
        viewmat = report.look_at(np.array([-5.5, 0, 2.3]), [3.0, 0, 0.5])
        grey = np.full((540, 960, 3), 80, np.uint8)
        drawn = report.draw_car(grey.copy(), report.car_faces(body), viewmat, K)
        changed = np.argwhere((drawn != grey).any(2))
        (top, left), (bottom, right) = changed.min(0), changed.max(0)
        self.assertTrue(250 < left < 480 < right < 710, (left, right))  # in the middle, not filling it
        self.assertTrue(120 < top < bottom < 540, (top, bottom))
        middle = drawn[int((top + bottom) / 2), 480]
        self.assertTrue((middle < 250).all() and (middle != 80).any())  # tinted, the road still shows


class OrbitTest(unittest.TestCase):
    def test_the_camera_goes_all_round_and_the_real_picture_faces_the_same_way(self):
        car, level = np.array([10.0, 5.0, 0.0]), np.array([0.0, 1.0, 0.0])
        eyes = []
        for turn in np.linspace(0, 2 * np.pi, 4, endpoint=False):
            viewmat = report.orbit(car, level, turn)
            eyes.append(-viewmat[:3, :3].T @ viewmat[:3, 3] - car)
            self.assertGreater((viewmat[:3, :3] @ car + viewmat[:3, 3])[2], 3.0)  # the car is in front
        # behind, at the right side, in front, at the left side (the car points along +y)
        np.testing.assert_allclose([e[:2] for e in eyes], [[0, -6], [3.5, 0], [0, 6], [-3.5, 0]], atol=1e-9)
        calibration = rig.load()
        picked = [report.facing(calibration, yaw) for yaw in (0, 90, 180, -90)]
        self.assertEqual([camera["name"] for camera, _ in picked], ["front", "left", "rear", "right"])
        self.assertEqual([round(yaw) for _, yaw in picked], [0, 90, -180, -90])


class BatchTest(unittest.TestCase):
    def make(self, root, *paths):
        for path in paths:
            os.makedirs(os.path.dirname(os.path.join(root, path)), exist_ok=True)
            open(os.path.join(root, path), "w").close()

    def test_videos_are_found_by_name_however_it_is_written(self):
        with tempfile.TemporaryDirectory() as root:
            self.make(root, "a/b/Drive1.ts", "a/b/drive 2.MP4", "a/b/Drive10.ts", "drive4/N0001.ts", "drive5/Drive1 copy.txt")
            names = lambda name: [os.path.basename(f) for f in batch.find(root, name)]
            self.assertEqual(names("Drive1"), ["Drive1.ts"])
            self.assertEqual(names("Drive2"), ["drive 2.MP4"])
            self.assertEqual(names("Drive4"), ["N0001.ts"])  # a folder of that name
            self.assertEqual(names("Drive3"), [])

    def test_one_folder_holding_drive_1_to_5(self):
        with tempfile.TemporaryDirectory() as root:
            self.make(root, "drive-1-to-5/N0002.ts", "drive-1-to-5/N0001.ts")
            names = lambda name: [os.path.basename(f) for f in batch.find(root, name)]
            self.assertEqual(names("Drive1"), ["N0001.ts"])
            self.assertEqual(names("Drive2"), ["N0002.ts"])
            self.assertEqual(names("Drive5"), [])

    def test_one_failure_does_not_stop_the_rest_and_time_is_watched(self):
        with tempfile.TemporaryDirectory() as root:
            self.make(root, "in/Drive1.ts", "in/Drive2.ts", "in/Drive3.ts", "in/Drive4.ts")
            out, now, asked = os.path.join(root, "out"), [0.0], []

            def run(command):
                asked.append((os.path.basename(command[2]), command[4], command[6]))
                now[0] += 3600
                folder = command[-1]
                os.makedirs(os.path.join(folder, "work"))
                if "Drive1" in command[2]:
                    return 1
                with open(os.path.join(folder, "report.json"), "w") as f:
                    f.write('{"minutes": 60, "psnr_db": 19.0, "road_psnr_db": 21.0}')
                open(os.path.join(folder, "results.zip"), "w").close()
                return 0

            lines = batch.main(
                [os.path.join(root, "in"), "Drive1", "Drive2:90", "Drive9", "Drive3", "Drive4", "--out", out, "--hours", "3"],
                run=run, clock=lambda: now[0])
            self.assertEqual(asked, [("Drive1.ts", "60", "15"), ("Drive2.ts", "90", "15")])
            self.assertIn("failed", lines[0])
            self.assertIn("19.0 dB", lines[1])
            self.assertIn("no video", lines[2])
            self.assertTrue(all("too little time" in line for line in lines[3:]), lines)
            self.assertTrue(os.path.exists(os.path.join(out, "Drive2-results.zip")))
            self.assertFalse(os.path.exists(os.path.join(out, "Drive1", "work")))


class SpacingTest(unittest.TestCase):
    def test_pictures_too_close_together_are_left_out_but_the_path_stays(self):
        path = {}
        for i, metres in enumerate([0.0, 0.2, 0.4, 0.7, 0.9, 1.4, 3.6]):
            path[2 * i] = np.eye(4)
            path[2 * i][0, 3] = metres
        shots = [poses.Shot(f"{v}/{n:06d}.png", v, n, np.eye(4)) for n in path for v in ("front_l", "rear_l")]
        scene = poses.spaced(poses.Scene(shots, np.zeros((0, 3)), np.zeros((0, 3)), path, {}))
        self.assertEqual(sorted({s.frame for s in scene.shots}), [0, 6, 10, 12])
        self.assertEqual((len(scene.shots), len(scene.car_path), scene.report["moments_used"]), (8, 7, 4))

    def test_far_ties_reach_further_when_moments_are_close(self):
        views = rig.make_views(rig.load())[:1]
        reach = lambda gap: max(
            abs(int(a[-10:-4]) - int(b[-10:-4])) // gap
            for a, b in poses.pairs(views, list(range(0, 200 * gap, gap))))
        self.assertEqual(reach(5), 29)
        self.assertEqual(reach(2), 59)


class HiddenPictureTest(unittest.TestCase):
    def test_a_picture_with_everything_hidden_does_not_break_training(self):
        scene, samples, K = toy_scene()
        for s in samples[:6]:  # a truck alongside: nothing left to learn from
            s.mask = torch.zeros_like(s.mask)
        settings = train.Settings(steps=24, road_spacing=1.0, road_reach=2.0, sky_size=16)
        trainer = train.Trainer(scene, samples, K, settings, render=slow_raster.render, device="cpu")
        trainer.run(log=lambda m: None)
        for name, value in trainer.params.items():
            self.assertTrue(bool(torch.isfinite(value).all()), name)

    def test_nearly_hidden_pictures_are_not_used(self):
        views = rig.make_views(rig.load())[:1]
        shot = poses.Shot("front_l/000000.png", "front_l", 0, np.eye(4))
        scene = poses.Scene([shot], np.zeros((0, 3)), np.zeros((0, 3)), {0: np.eye(4)}, {})
        kept = [(0, np.zeros((720, 1280, 3), np.uint8))]
        hidden = {("front_l", 0): np.ones(views[0].valid.shape, bool)}
        self.assertEqual(train.load_samples(scene, views, kept, "cpu", hidden), ([], []))
        self.assertEqual(len(train.load_samples(scene, views, kept, "cpu")[0]), 1)


class MovementTest(unittest.TestCase):
    def test_scaling_the_movement_keeps_the_cameras_on_the_car(self):
        matrix = report.look_at(np.array([1.0, 2.0, 1.5]), [3.0, 2.0, 1.0])
        np.testing.assert_allclose(matrix[:3, :3] @ matrix[:3, :3].T, np.eye(3), atol=1e-9)
        np.testing.assert_allclose(-matrix[:3, :3].T @ matrix[:3, 3], [1.0, 2.0, 1.5], atol=1e-9)


if __name__ == "__main__":
    unittest.main()
