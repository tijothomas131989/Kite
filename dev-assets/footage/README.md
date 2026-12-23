# Development footage (never in the app)

Real footage from the owner's car, for building the reality view (D86). These files are
for development and tests only. **They are not app assets**: nothing in `dev-assets/` is
packed into the APK or the AAB, and CI fails if any video file is found inside them
(`tools/check_no_media.sh`).

| File | What | Size |
|---|---|---|
| `360-quad-19s.mp4` | 19 s of the car's 360° camera, 1280×720, H.264, 25 fps, no sound. A 19 s cut of a 3-minute recording (the full file was too big to send). | 6.5 MB |

## Picture layout

One 2×2 picture per frame, each quarter a fisheye view (about 190°):

| | left half | right half |
|---|---|---|
| top | front | rear |
| bottom | left side (under the left mirror) | right side |

## What happens in it (read by `FootageMotion`, checked against the frames)

- 0:00–0:05 reversing slowly, turning about 30° right
- 0:05–0:10 standing still
- 0:10–0:19 driving forward, turning about 90° right into a lane, up to about 20 km/h

## Using it

On a device: copy the file to the phone or tablet, open Kite → Files → Recordings →
Reality view → Choose video, and pick it. To check the movement estimate on a computer, the
estimator is plain Kotlin (`app/src/main/java/app/kite/probe/domain/usecase/FootageMotion.kt`);
feed it 640×360 grey frames, for example from
`ffmpeg -i 360-quad-19s.mp4 -vf scale=640:360,format=gray -f rawvideo gray.raw`.

`360-quad-night-8s.mp4` is 9.5–17.5 s of the same clip made dark and warm like night video
(ffmpeg eq gamma 0.5, colour mixer, noise), to test the colour fix (D89) in the CI screenshots.

The owner's own recording. Do not publish it outside this repository.
