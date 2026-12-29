# GyroVR 0.7 — Android VR Game Mode

Based on GyroVR 0.6. This release adds a dedicated Android Game Mode that launches an installed app on an existing secondary display and presents that display as a large stereoscopic cinema screen in the headset renderer. The V0.6 Spatial Desktop remains available.

## Build

Use JDK 21, Android SDK Platform 35, and run `gradlew.bat assembleDebug` on Windows. Set `sdk.dir` in `local.properties` to your Android SDK path.

## Android Game Mode

1. Start Shizuku and grant GyroVR permission.
2. Enable a simulated secondary display in Developer Options (or connect a supported external display).
3. Pair the DualShock 4 controller and verify gyro readings in GyroVR.
4. Tap **VR Game Mode (V0.7)**, choose an installed app and secondary display, then tap **Play in VR**.
5. GyroVR launches the selected app on that display, captures frames through the Shizuku shell bridge, and displays them on a large screen in the stereo VR view.
6. OPTIONS recenters. D-pad and common DS4 face/shoulder buttons are forwarded as Android key events to the game display.

## Important limitations

- The capture path is still `screencap` polling (250 ms interval, nominally up to ~4 captures/second). This is a functional prototype, not smooth real-time game streaming. Fast games will look choppy and latency will be noticeable.
- This is virtual-cinema VR: the game remains a flat 2D image shown to both eyes. It does not create real stereoscopic game depth or 6DoF game rendering.
- Android/HyperOS may deny shell screenshot capture of some displays.
- Key-event forwarding is best-effort. Many games require touch or native gamepad input and may ignore injected key events. This build does not yet provide a virtual gamepad device.
- Audio is not captured/routed from the secondary display.
- DS4 yaw can drift because the controller IMU has no absolute heading reference. Recenter with OPTIONS.

## V0.7 changes

- Version code/name updated to 7 / `0.7-android-vr-gaming`.
- Added dedicated **VR Game Mode** launcher flow.
- Added game-mode stereo cinema screen rendering for captured secondary-display frames.
- Enabled display capture bridge for both Game Mode and Spatial Desktop.
- Added best-effort forwarding of common DS4 buttons and D-pad keys in Game Mode.
- Preserved V0.6 Spatial Desktop and video cinema paths.
