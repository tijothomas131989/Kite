"""Where each view was taken from: structure from motion (COLMAP), the four cameras held
together as one rig with the measured calibration, so distances come out in metres.

Then the result is levelled into the world frame: z up, the road at z = 0, x along the car's
first heading, origin at its first place.
"""

import os
import shutil
from dataclasses import dataclass

import cv2
import numpy as np
import pycolmap

from . import movers
from . import rig as rigs


@dataclass
class Shot:
    name: str  # "<view>/<frame>.png"
    view: str
    frame: int
    cam_from_world: np.ndarray  # 4x4


@dataclass
class Scene:
    shots: list
    points: np.ndarray  # (N, 3) in the world frame
    colours: np.ndarray  # (N, 3) RGB 0..255
    car_path: dict  # frame number -> world_from_car 4x4
    report: dict


def write_images(work, views, kept, hidden=None):
    """work/images/<view>/<frame>.png and work/masks/<view>/<frame>.png.png (COLMAP's naming)."""
    for view in views:
        os.makedirs(os.path.join(work, "images", view.name), exist_ok=True)
        os.makedirs(os.path.join(work, "masks", view.name), exist_ok=True)
        for number, frame in kept:
            # Keep feature points off things that move, and away from the edge to the grey.
            mask = movers.usable(view, number, hidden or {}).astype(np.uint8) * 255
            mask = cv2.erode(mask, np.ones((7, 7), np.uint8))
            name = f"{number:06d}.png"
            cv2.imwrite(os.path.join(work, "images", view.name, name), rigs.render_view(view, frame))
            cv2.imwrite(os.path.join(work, "masks", view.name, name + ".png"), mask)


def pairs(views, frames):
    """Which pictures to compare: close in time, and looking at overlapping ground."""
    out = []
    forward = {v.name: v.rotation[2] for v in views}
    names = [v.name for v in views]
    near = 8
    # Moments taken a few frames apart cover little road each, so the far ties must reach further.
    thick = max(1, round(5 / float(np.median(np.diff(frames))))) if len(frames) > 1 else 1
    for i, a in enumerate(names):
        for b in names[i:]:
            angle = np.degrees(np.arccos(np.clip(forward[a] @ forward[b], -1, 1)))
            if angle > 100:
                continue
            reach = near if a == b else 5
            for x, fx in enumerate(frames):
                low = x + 1 if a == b else max(0, x - reach)
                for y in range(low, min(len(frames), x + reach + 1)):
                    out.append((f"{a}/{fx:06d}.png", f"{b}/{frames[y]:06d}.png"))
    # The same view far apart in time, to tie the whole drive together.
    for a in names:
        for x in range(0, len(frames), 3):
            for y in range(x + near + 3, min(len(frames), x + 30 * thick), 6 * thick):
                out.append((f"{a}/{frames[x]:06d}.png", f"{a}/{frames[y]:06d}.png"))
    return out


def spaced(scene, apart=0.6):
    """Leaves out pictures from moments less than `apart` metres after the last one used.

    The camera path keeps every moment; only the pictures to learn from and test with are thinned.
    """
    used, last = set(), None
    for frame in sorted({s.frame for s in scene.shots}):
        here = scene.car_path[frame][:3, 3]
        if last is None or np.linalg.norm(here - last) >= apart:
            used.add(frame)
            last = here
    scene.shots = [s for s in scene.shots if s.frame in used]
    scene.report["moments_used"] = len(used)
    return scene


def rig_config(views):
    """The calibration as COLMAP's rig: every view relative to the first one."""
    reference = views[0]
    cameras = []
    for view in views:
        entry = pycolmap.RigConfigCamera()
        entry.image_prefix = view.name + "/"
        if view is reference:
            entry.ref_sensor = True
        else:
            relative = view.cam_from_car @ np.linalg.inv(reference.cam_from_car)
            entry.cam_from_rig = pycolmap.Rigid3d(relative[:3])
        cameras.append(entry)
    config = pycolmap.RigConfig()
    config.cameras = cameras
    return config


def solve(work, views, kept, log=print, hidden=None):
    # COLMAP prints a line for every picture; on a phone that buries the progress and the result.
    pycolmap.logging.minloglevel = pycolmap.logging.Level.ERROR.value
    frames = [n for n, _ in kept]
    write_images(work, views, kept, hidden)
    database = os.path.join(work, "colmap.db")
    if os.path.exists(database):
        os.remove(database)
    images = os.path.join(work, "images")

    reader = pycolmap.ImageReaderOptions()
    reader.camera_model = "PINHOLE"
    k = rigs.intrinsics()
    reader.camera_params = f"{k[0, 0]},{k[1, 1]},{k[0, 2]},{k[1, 2]}"
    reader.mask_path = os.path.join(work, "masks")
    extraction = pycolmap.FeatureExtractionOptions()
    extraction.sift.peak_threshold = 0.004  # the road has faint texture only
    log(f"finding points in {len(frames) * len(views)} pictures")
    pycolmap.extract_features(
        database, images, camera_mode=pycolmap.CameraMode.PER_FOLDER, reader_options=reader, extraction_options=extraction
    )
    db = pycolmap.Database.open(database)
    pycolmap.apply_rig_config([rig_config(views)], db)
    db.close()

    listing = os.path.join(work, "pairs.txt")
    wanted = pairs(views, frames)
    with open(listing, "w") as f:
        f.writelines(f"{a} {b}\n" for a, b in wanted)
    log(f"matching {len(wanted)} picture pairs")
    pairing = pycolmap.ImportedPairingOptions()
    pairing.match_list_path = listing
    pycolmap.match_image_pairs(database, pairing_options=pairing)

    sparse = os.path.join(work, "sparse")
    shutil.rmtree(sparse, ignore_errors=True)
    os.makedirs(sparse)
    log("solving the camera path")
    models = pycolmap.global_mapping(database, images, sparse, options=_global_options())
    if not models:
        raise RuntimeError("no camera path found: too little texture, or the pictures do not overlap")
    best = max(models.values(), key=lambda m: m.num_reg_images())

    # Distances from the car's movement must agree with the distances from the rig. Each
    # camera's height above the road is measured, so the road it sees gives the scale.
    scale = road_scale(best, views)
    log(f"scale seen on the road: {scale}")
    if scale is not None and abs(scale - 1) > 0.04:
        rescale_motion(best, views, 1 / scale)
        fixed = os.path.join(work, "rescaled")
        shutil.rmtree(fixed, ignore_errors=True)
        os.makedirs(fixed)
        options = pycolmap.IncrementalPipelineOptions()
        options.ba_refine_focal_length = False
        options.ba_refine_extra_params = False
        options.ba_refine_principal_point = False
        options.ba_refine_sensor_from_rig = False
        options.random_seed = 1
        options.fix_existing_frames = True
        options.mapper.fix_existing_frames = True
        best = pycolmap.triangulate_points(best, database, images, fixed, clear_points=True, options=options)
    scene = level(best, views, frames, len(models), log)
    scene.report["scale_correction"] = None if scale is None else round(1 / scale, 3)
    after = road_scale(best, views)
    scene.report["scale_left_over"] = None if after is None else round(after, 3)
    log(f"path: {scene.report}")
    return scene


def _global_options():
    """All moments are solved together (COLMAP's global mapper). Adding them one at a time lost
    most of a fast drive: each spot on the road is in too few pictures to carry the path on."""
    options = pycolmap.GlobalPipelineOptions()
    options.random_seed = 1
    mapper = options.mapper
    mapper.refine_sensor_from_rig = False  # the rig is measured
    mapper.rotation_averaging.refine_sensor_from_rig = False
    mapper.global_positioning.refine_sensor_from_rig = False
    mapper.global_positioning.use_gpu = False
    mapper.global_positioning.random_seed = 1
    mapper.bundle_adjustment.refine_sensor_from_rig = False
    mapper.bundle_adjustment.refine_focal_length = False
    mapper.bundle_adjustment.refine_extra_params = False
    mapper.bundle_adjustment.ceres.use_gpu = False
    return options


def unbroken(car, fastest=1.6):
    """The longest stretch of the path with no impossible jump, and the number of jumps.

    car: frame number -> pose. fastest: metres per video frame (1.6 at 25 a second is 144 km/h).
    """
    order = sorted(car)
    parts = [[order[0]]]
    for a, b in zip(order, order[1:]):
        if np.linalg.norm(car[b][:3, 3] - car[a][:3, 3]) > fastest * (b - a):
            parts.append([])
        parts[-1].append(b)
    return max(parts, key=len), len(parts) - 1


def _car_poses(model, views):
    """frame number -> world_from_car, in the model's own frame."""
    by_view = {v.name: v for v in views}
    car = {}
    for image in model.images.values():
        if not image.has_pose:
            continue
        view_name, file = image.name.split("/")
        pose = np.linalg.inv(_matrix(image.cam_from_world())) @ by_view[view_name].cam_from_car
        car.setdefault(int(file.split(".")[0]), pose)
    return car


def road_scale(model, views):
    """How many times too large the model is, from the height each camera has above the road.

    1.0 is right. None when too little road was triangulated to tell.
    """
    by_view = {v.name: v for v in views}
    car = _car_poses(model, views)
    ratios = []
    for image in model.images.values():
        if not image.has_pose:
            continue
        view_name, file = image.name.split("/")
        view = by_view[view_name]
        pose = car[int(file.split(".")[0])]
        centre = image.projection_center()
        for point in image.points2D:
            if not point.has_point3D():
                continue
            xyz = model.points3D[point.point3D_id].xyz
            local = (xyz - pose[:3, 3]) @ pose[:3, :3]
            if abs(local[0]) < 5 and abs(local[1]) < 3.5 and -1.2 < local[2] < 0.35:
                ratios.append(float((centre - xyz) @ pose[:3, 2]) / view.position[2])  # the road may slope
    return float(np.median(ratios)) if len(ratios) > 200 else None


def rescale_motion(model, views, factor):
    """Multiplies the car's movement by factor; the cameras stay where they are on the car."""
    car = _car_poses(model, views)
    by_view = {v.name: v for v in views}
    origin = car[min(car)][:3, 3]
    done = set()
    for image in list(model.images.values()):
        if not image.has_pose or image.frame_id in done:
            continue
        done.add(image.frame_id)
        view_name, file = image.name.split("/")
        old = car[int(file.split(".")[0])]
        new = old.copy()
        new[:3, 3] = origin + (old[:3, 3] - origin) * factor
        cam_from_world = by_view[view_name].cam_from_car @ np.linalg.inv(new)
        frame = model.frame(image.frame_id)
        frame.set_cam_from_world(image.camera_id, pycolmap.Rigid3d(cam_from_world[:3]))


def _matrix(rigid):
    m = np.eye(4)
    m[:3] = rigid.matrix()
    return m


def level(model, views, frames, parts, log=print):
    """Turns COLMAP's arbitrary frame into the world frame and checks it against the road."""
    car = _car_poses(model, views)
    order, breaks = unbroken(car)
    if breaks:
        log(f"the camera path breaks in {breaks} place(s): using the longest stretch, {len(order)} of {len(car)} moments")
    car = {f: car[f] for f in order}
    shots, used = [], set()
    for number, image in model.images.items():
        if not image.has_pose:
            continue
        view_name, file = image.name.split("/")
        frame = int(file.split(".")[0])
        if frame in car:
            used.add(number)
            shots.append(Shot(image.name, view_name, frame, _matrix(image.cam_from_world())))

    up = np.mean([car[f][:3, 2] for f in order], axis=0)
    up /= np.linalg.norm(up)
    ahead = car[order[0]][:3, 0]
    ahead = ahead - up * (ahead @ up)
    ahead /= np.linalg.norm(ahead)
    turn = np.stack([ahead, np.cross(up, ahead), up])  # old world -> levelled
    origin = car[order[0]][:3, 3]
    ground = np.median([(turn @ (car[f][:3, 3] - origin))[2] for f in order])
    world_from_old = np.eye(4)
    world_from_old[:3, :3] = turn
    world_from_old[:3, 3] = -turn @ origin - [0, 0, ground]
    old_from_world = np.linalg.inv(world_from_old)

    for s in shots:
        s.cam_from_world = s.cam_from_world @ old_from_world
    car = {f: world_from_old @ car[f] for f in order}

    xyz, rgb = [], []
    for p in model.points3D.values():
        if p.error < 2.0 and p.track.length() >= 3 and any(e.image_id in used for e in p.track.elements):
            xyz.append(p.xyz)
            rgb.append(p.color)
    if len(xyz) < 100:
        raise RuntimeError(f"only {len(xyz)} points found: the camera path cannot be trusted")
    points = np.array(xyz) @ world_from_old[:3, :3].T + world_from_old[:3, 3]
    colours = np.array(rgb, dtype=np.float32)

    road = road_height(points, car)
    path = np.array([car[f][:3, 3] for f in order])
    report = {
        "moments": len(frames),
        "moments_placed": len(order),
        "pictures": len(frames) * len(views),
        "pictures_placed": len(shots),
        "separate_parts": parts,
        "path_breaks": breaks,
        "points": len(points),
        "reprojection_error_px": round(float(model.compute_mean_reprojection_error()), 3),
        "path_length_m": round(float(np.linalg.norm(np.diff(path, axis=0), axis=1).sum()), 2),
        "road_height_under_car_m": None if road is None else round(road, 3),
        "car_height_spread_m": round(float(path[:, 2].std()), 3),
    }
    return Scene(shots, points.astype(np.float32), colours, car, report)


def road_height(points, car):
    """Height of the road seen close to the car; 0 when the scale and the level are right."""
    heights = []
    for pose in list(car.values())[::3]:
        local = (points - pose[:3, 3]) @ pose[:3, :3]
        near = (np.abs(local[:, 0]) < 5) & (np.abs(local[:, 1]) < 3) & (local[:, 2] < 0.3) & (local[:, 2] > -1.0)
        heights.extend(local[near, 2].tolist())
    return float(np.median(heights)) if len(heights) > 50 else None
