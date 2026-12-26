# Reaching the car cameras (D40)

**Update 16 Dec 2026 (field report 1, D51):** the unit is really a FlyAudio head unit on a MediaTek MT6768 (AC8257) board running **Android 10**, with Mali-G52 graphics, 853×480 dp, and 3 cameras visible through Camera2 (one gives the 360° 2×2 picture). The box text below is what the seller claimed.

The owner's car unit was sold as an X30 head unit: Android 15, 4 GB RAM, 1280×720 screen, MediaTek Helio with a PowerVR GE8320 graphics chip. Its box says "1080P AHD camera support" and "360° support". AHD cameras are analogue HD cameras wired into the unit, not USB webcams. A decoder chip inside the unit turns them into video. Often only the maker's own app (the floating 360 button) can read them.

Whether Kite can reach these cameras is the biggest risk for R1. The Probe answers it.

## The roads, best first

| # | Road | What it gives | How the Probe tests it |
|---|------|---------------|------------------------|
| 1 | **Direct.** Android lists the AHD cameras as normal cameras (Camera2). Some units do this. | Full quality, each camera separately, any app can record. | Camera list, a still and a 10 s clip from each camera. |
| 2 | **Hidden ids.** The cameras answer but are not in Android's list. | Same as direct, if they open. | Asks for ids 0–15 and 100–103. Any that answer join the camera list with a note, so stills, clips and the stress test try them too. |
| 3 | **USB camera.** An extra USB (UVC) camera instead of the AHD ones. | A camera Kite controls fully. Costs a camera. | USB device list with UVC formats. |
| 4 | **Screen capture.** Kite records the screen while the maker's 360 app shows the cameras. | Works on most units. Limited to the screen size (1280×720 here) and to the view that app draws: often 360 bird's-eye plus one camera, not four clean feeds. | **Screen capture test**: 15 s at the screen size, counts frames a second, saves one frame, and checks the picture is not black. A black picture means the maker protects that layer. |
| 5 | **None.** | Kite works without the car cameras: dashboard, OBD, GPS, papers, expenses and health. Pictures would come from the phone as a camera (a later release) or a dashcam. | The report says so and lists what it found. |

## What the Probe records (all read-only)

- `/dev/video*` nodes and their driver names from `/sys/class/video4linux`. The driver name often names the AHD decoder chip (for example TP2825 or NVP6158). Kite never opens these devices: Android blocks normal apps from them anyway.
- Launcher apps that look like a camera, 360, AVM or DVR app (through a `<queries>` entry for launcher apps only).
- System properties about cameras, AHD, 360 and reverse gear, from `getprop`. Serial numbers, MAC addresses and other identifiers are filtered out.

## Roads Kite does not take

- Root, a system signature or replacing the maker's app: not for normal users, and it can break the unit.
- A vendor SDK: only if a maker offers one with a licence we can accept (rule 6), after the owner agrees.
- Reading another app's private service or intents: not without a documented interface.

## What R1 does with the answer

- Road 1 or 2: R1 records the cameras directly, as planned.
- Road 4: R1 records the screen while the 360 app runs. It captures at screen size, crops the camera tiles if the layout is fixed, and marks the recording "screen capture" so later steps know the quality.
- Road 3 or 5: the owner decides between a USB camera and the phone as a camera.
