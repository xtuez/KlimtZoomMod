<div align="center">

**English** | [Bahasa Indonesia](README.id.md)

</div>

# KlimtZoomMod

An Xposed/LSPosed module designed to enhance the stock HyperOS Camera app (`com.android.camera`) on the **Xiaomi 15T Pro (`klimt`)**. This module focuses on expanding zoom controls, adding a smart left/right-hand arc zoom slider, smoothing lens transitions, fixing video camera-switching bugs, and bundling a one-tap Camera HAL fix flasher.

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
* Injects additional zoom preset buttons directly into the native camera UI (`10x`, `15x`, up to `30x`) without relying on external floating overlays.
* Locks custom zoom presets so they do not revert to stock values (`0.6x`, `1x`, `2x`, `5x`) once video recording starts.
* Unlocks maximum zoom in Video mode beyond stock limits.

### 2. Smooth Zoom Transitions & Smart Side Zoom
* Interpolates lens switching using `Choreographer` and *Cubic Bezier easing* curves with a live-editable graph.
* **Smart Side Zoom (Arc Slider):** Automatically switches between left and right edges using the Xiaomi IMU hand-grip sensor, with a gliding indicator and live zoom readout matching the native animation curve.
* **Hide Native Zoom Bar:** Option to hide the stock zoom bar on modes that support Smart Side Zoom while preserving native visibility in Front camera, Pro mode, and Landscape.

### 3. Seamless Video Camera Switching (Front ↔ Rear)
* Fixes camera freezing issues when switching between the rear and front cameras mid-recording.
* Uses an *OpenGL ES 3.0 Surface Proxy* and locks MediaTek HAL vendor flip tags (`xiaomi.flip.enabled`, `com.mediatek.control.capture.flipmode`, `com.xiaomi.camera.video.recordSwitch`) to ensure recorded footage stays upright without 180° inversion in both **Portrait** and **Landscape** orientations.

### 4. HyperOS-Style Mod Tab & Built-in KSU Flasher
* Redesigned in-app **Mod** tab inside stock Camera **Settings** with HyperOS dark cards, animated pill switches, and a thick pill smoothness slider.
* **Built-in Camera HAL Fix (Root / KSU / APatch / Magisk):** Bundles `KlimtCameraFix-Combined-KSU.zip` (Tele EIS jitter fix + UW/Tele pre-warm via `satsettings.json`), auto-detects installation status from `/odm/etc/camera/`, and supports one-tap flashing and rebooting.

---

## Screenshots

| Mod Settings Menu | Custom Zoom Presets | Video Recording & Switch | Smart Side Zoom & KSU Flasher |
| :---: | :---: | :---: | :---: |
| <img src="screenshots/1.jpg?v=2" width="200" alt="Mod Settings" /> | <img src="screenshots/2.jpg?v=2" width="200" alt="Custom Zoom" /> | <img src="screenshots/3.jpg" width="200" alt="Video Switch" /> | <img src="screenshots/4.jpg" width="200" alt="Smart Side Zoom & KSU Flasher" /> |

---

## Installation

1. Download and install the latest `KlimtZoomMod.apk` from the **Releases** page.
2. Open **LSPosed / Vector Manager** → go to **Modules** → enable **KlimtZoomMod**.
3. Ensure **Camera (`com.android.camera`)** is checked in the module's **Scope** list.
4. *(Optional)* Grant root access to **KlimtZoomMod** if you want to flash the bundled Camera HAL Fix directly from **Camera Settings → Mod**.
5. **Force Stop** the Camera app (or run `adb shell am force-stop com.android.camera`), then reopen it.


