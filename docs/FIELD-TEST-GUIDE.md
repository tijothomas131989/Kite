# Field test guide (for the helper in India)

Thank you for helping. This takes about an hour. You do not need to understand the technology. Follow the steps and send back one file.

## Safety first

- Never use the tablet while the car is moving. The driver watches the road. A passenger does the tapping, or you stop the car.
- Do the readings with the car parked, engine running, or at a safe stop.
- Do not clear any fault codes on any other app while you test.

## What you need

- The car, the tablet with the cameras connected, a phone with internet.
- The OBD-II adapter (Vgate iCar Pro 2S, Bluetooth), plugged into the car's diagnostic port (under the dashboard, driver's side). Unplug it after the test.
- A USB stick (optional but useful).

## Steps

Which app: use the **test app** (`kite-probe-….apk`, named "Kite" with an orange **TEST** tag on its icon). The Play Store app has no stress test and fewer checks. Both can be installed side by side.

The car unit (from the first report, 16 Dec 2026): a FlyAudio head unit, Android 10, no motion sensors, 3 cameras in Android. One camera shows the 360° system's four views in one picture.

1. **Install.** The newest APKs are always on https://github.com/tijothomas131989/Kite/releases/tag/test-build (`kite-test-app-….apk` is the test app). Get it onto the tablet (USB stick, Nearby Share, or the phone's hotspot and a download). Open it and allow "install from this source" when asked.
2. **Open Kite.** It opens on the car dashboard. Allow every permission it asks for (location, nearby devices, camera). The tablet checks then run by themselves; you can watch them under **More**.
3. **Plug in** the cameras as they normally connect to the tablet. If the app shows a prompt about a USB device, tap OK.
4. **Connect the OBD adapter** with Kite's helper: **More → OBD-II adapter → Find and pair an adapter (helper)**, or tap the OBD icon at the top. Choose **Bluetooth**, then follow the 8 steps. Ignition on. The helper turns Bluetooth on, looks for adapters, pairs the adapter itself (it tries PIN 1234, then 0000, 6789, 1111) and connects. The adapter may show two names, `Android-Vlink` (Classic, needs pairing) and `IOS-Vlink` (Low Energy, no pairing): try `Android-Vlink` first, then `IOS-Vlink`. After that Kite connects by itself every time it opens. It only connects by itself to names that look like an OBD adapter, never to a phone, and stops after 6 failed tries. Do not install or run Vgate's firmware updater. Do not use **Demo car**: it is pretend data. A **USB cable** adapter also works: plug it in, open **OBD-II adapter**, choose **USB cable** in the helper (or tap **Connect over USB** on the OBD screen) and allow Android's question.
5. **Start the engine.** The dashboard should show speed and rpm, with "OBD: live" at the top. If it does not, note what it says and carry on.
6. **Cross-check, three times.** With the car parked and engine running, then again with the car stopped after a short drive, and once more with a passenger doing it at a slow speed. Each time:
   - Tap **Take reading** in the app.
   - Read the car's own dashboard and type what it shows (speed, rpm if shown, how many fuel bars, where the temperature needle is).
   - (The photo of the car's dashboard comes in a later version. Take one with the phone and send it with the zip.)
7. **Cameras.** Parked, engine on, all cameras connected:
   - **More → Cameras.** The top card says whether Kite can reach the car cameras.
   - Tap **Take a still from every camera**, then **Record 10 s clip** on each camera.
   - A camera that shows 4 views in one picture gets **Split into 4 views**. Under each view, tap its name until it says what that camera looks at (Front, Rear, Left, Right).
   - **Screen capture test** (even if cameras were found): pick the 360 app in the list, or "None", tap **Start the screen capture test**, and allow Android's question ("Start recording or casting?", choose the whole screen). If you chose "None", press the unit's own floating **360** button now. Keep the 360 view on screen until Kite's notification says "Done" (about 20 s). Then open Kite again.
   - Take a phone photo of the 360 view on the screen, and of the unit's settings page that lists the cameras (often under Car settings → Camera, AHD or 360). Send them with the zip.
8. **Drive a loop** of about 10 minutes (city and a faster road if possible) with Kite open on the dashboard. It logs GPS, sensors and OBD by itself. Do not touch the tablet while moving.
9. **Stress test.** Parked, with the car's air conditioning on: **More → Stress test**, 5 minutes, **Start**. If the tablet gets very hot the app stops by itself.
10. **Export.** **More → Car check → Run all tests and build report** (parked). Leave "reduce location" and "leave out VIN" switched on. It takes a few minutes and shows the Home views one by one; do not press anything while it does. Then, on the same page:
   - **Share** the zip to the phone (Nearby Share), and send it by WhatsApp or email to Thomas.
   - Also **Save to…** the USB stick as a backup.
   - If Kite closes during the tests, open it again: it goes back to Car check, marks the test that closed it and goes on. That is useful, not a failure of yours.
11. **Tell Thomas** anything odd: a camera that did not show up, a gauge that did not move, a very hot tablet, any crash.

## If something goes wrong

- The app closes or freezes: open it again. It is written down by itself (**More → Diagnostics**), and the report carries it.
- A step fails: skip it and carry on. The report records what happened.
- Nothing works with the cameras: take a photo of the cable and connector box and send it.
