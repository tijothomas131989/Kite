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

1. **Install.** Get `kite-probe-….apk` onto the tablet (USB stick, Nearby Share, or the phone's hotspot and a download). Open it and allow "install from this source" when asked.
2. **Open Kite.** It opens on the car dashboard. Allow every permission it asks for (location, nearby devices, camera). The tablet checks then run by themselves; you can watch them under **Settings**.
3. **Plug in** the cameras as they normally connect to the tablet. If the app shows a prompt about a USB device, tap OK.
4. **Pair the OBD adapter** (Vgate iCar Pro 2S) in the tablet's Bluetooth settings first: choose `Android-Vlink` and enter `1234` (if that fails, try `0000`). After that Kite connects by itself every time it opens (or tap **Connect** on the dashboard and choose it). Do not install or run Vgate's firmware updater. Do not use **Demo car**: it is pretend data.
5. **Start the engine.** The dashboard should show speed and rpm, with "OBD: live" at the top. If it does not, note what it says and carry on.
6. **Cross-check, three times.** With the car parked and engine running, then again with the car stopped after a short drive, and once more with a passenger doing it at a slow speed. Each time:
   - Tap **Take reading** in the app.
   - Read the car's own dashboard and type what it shows (speed, rpm if shown, how many fuel bars, where the temperature needle is).
   - (The photo of the car's dashboard comes in a later version. Take one with the phone and send it with the zip.)
7. **Cameras.** Parked: **Settings → Cameras → Take a still from every camera**, then **Record 10 s clip** on each camera.
8. **Drive a loop** of about 10 minutes (city and a faster road if possible) with Kite open on the dashboard. It logs GPS, sensors and OBD by itself. Do not touch the tablet while moving.
9. **Stress test.** Parked, with the car's air conditioning on: **Settings → Stress test**, 5 minutes, **Start**. If the tablet gets very hot the app stops by itself.
10. **Export.** **Settings → Report and logs → Build the report**. Leave "reduce location" and "leave out VIN" switched on. Then:
   - **Share** the zip to the phone (Nearby Share), and send it by WhatsApp or email to Thomas.
   - Also **Save to…** the USB stick as a backup.
11. **Tell Thomas** anything odd: a camera that did not show up, a gauge that did not move, a very hot tablet, any crash.

## If something goes wrong

- The app closes: open it again. Settings will show a crash note. Export the report anyway; the crash note is inside.
- A step fails: skip it and carry on. The report records what happened.
- Nothing works with the cameras: take a photo of the cable and connector box and send it.
