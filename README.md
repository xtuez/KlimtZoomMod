<div align="center">

**English** | [Bahasa Indonesia](README.id.md)

</div>

# KlimtZoomMod

An Xposed/LSPosed module designed to enhance the stock HyperOS Camera app (`com.android.camera`) on the **Xiaomi 15T Pro (`klimt`)**. This module focuses on expanding zoom controls, smoothing lens transitions, and fixing orientation and freezing bugs when switching between front and rear cameras during active video recording.

> **Disclaimer**
> This project is developed independently for educational purposes and personal device customization. **KlimtZoomMod is not affiliated with, endorsed by, or in any official collaboration with Xiaomi, POCO, or Redmi.** All trademarks belong to their respective owners.

---

## Tested Environment

* **Device:** Xiaomi 15T Pro (`klimt`)
* **OS:** HyperOS 4
* **Camera Version:** `6.7.000480.0` (`com.android.camera`)
* **Framework:** LSPosed / Vector (Zygisk)

---

## Key Features

### 1. Custom Zoom Presets & Video Zoom Unlock
* Injects additional zoom preset buttons directly into the native camera UI (`10x`, `15x`, up to `25x`) without relying on external floating overlays.
* Locks custom zoom presets so they do not revert to stock values (`0.6x`, `1x`, `2x`, `5x`) once video recording starts.
* Unlocks maximum zoom in Video mode up to `25x`.

### 2. Smooth Zoom Transitions
* Interpolates lens switching using `Choreographer` and *Cubic Bezier easing* curves.
* Eliminates lens-switch jitter and abrupt zoom flashes when tapping preset buttons, while making manual zoom slider dragging significantly smoother.

### 3. Seamless Video Camera Switching (Front ↔ Rear)
* Fixes camera freezing issues when switching between the rear and front cameras mid-recording.
* Uses an *OpenGL ES 3.0 Surface Proxy* and locks MediaTek HAL vendor flip tags (`xiaomi.flip.enabled`, `com.mediatek.control.capture.flipmode`, `com.xiaomi.camera.video.recordSwitch`) to ensure recorded footage stays upright without 180° inversion in both **Portrait** and **Landscape** orientations.

### 4. In-App Mod Settings
* Injects a dedicated module settings menu directly inside the stock Camera **Settings** page for quick configuration.

---

## Screenshots

| Mod Settings Menu | Custom Zoom Presets | Video Recording & Switch |
| :---: | :---: | :---: |
| <img src="screenshots/1.jpg" width="240" alt="Mod Settings" /> | <img src="screenshots/2.jpg" width="240" alt="Custom Zoom" /> | <img src="screenshots/3.jpg" width="240" alt="Video Switch" /> |

---

## Installation

1. Download and install the latest `KlimtZoomMod.apk` from the **Releases** page.
2. Open **LSPosed / Vector Manager** → go to **Modules** → enable **KlimtZoomMod**.
3. Ensure **Camera (`com.android.camera`)** is checked in the module's **Scope** list.
4. **Force Stop** the Camera app (or run `adb shell am force-stop com.android.camera`), then reopen it.
