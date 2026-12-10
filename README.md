# KlimtZoomMod

Modul Xposed/LSPosed untuk memodifikasi aplikasi kamera bawaan HyperOS (`com.android.camera`) pada **Xiaomi 15T Pro (`klimt`)**. Modul ini berfokus pada peningkatan kontrol zoom, animasi transisi lensa yang lebih halus, serta perbaikan bug orientasi dan freeze saat berpindah kamera depan/belakang di tengah perekaman video.

> **Disclaimer**
> Proyek ini dikembangkan secara independen untuk tujuan edukasi dan kustomisasi perangkat pribadi. **KlimtZoomMod tidak berafiliasi, tidak didukung, dan tidak memiliki kolaborasi resmi dalam bentuk apa pun dengan Xiaomi, POCO, maupun Redmi.** Semua merek dagang adalah milik masing-masing pemegang hak cipta.

---

## Tested Environment

* **Device:** Xiaomi 15T Pro (`klimt`)
* **OS:** HyperOS 4
* **Camera Version:** `6.7.000480.0` (`com.android.camera`)
* **Framework:** LSPosed / Vector (Zygisk)

---

## Fitur Utama

### 1. Custom Zoom Presets & Video Zoom Unlock
* Menambahkan preset tombol zoom tambahan langsung ke UI bawaan kamera (seperti `10x`, `15x`, hingga `25x`) tanpa overlay terpisah.
* Mengunci preset zoom agar tidak ter-reset kembali ke bawaan (`0.6x`, `1x`, `2x`, `5x`) saat tombol rekam video ditekan.
* Membuka batas maksimal zoom pada mode Video hingga `25x`.

### 2. Smooth Zoom Transition
* Menginterpolasi perpindahan antar-lensa menggunakan `Choreographer` dan kurva *Cubic Bezier easing*.
* Menghilangkan efek patah-patah (*jitter*), kilatan lompatan zoom (*zoom flash*) saat mengetuk preset tombol, serta membuat geseran slider zoom jauh lebih mulus.

### 3. Seamless Video Camera Switching (Front ↔ Back)
* Memperbaiki bug kamera macet (*freeze*) saat berpindah antara kamera belakang dan kamera depan di tengah perekaman video.
* Menyisipkan *OpenGL ES 3.0 Surface Proxy* serta mengontrol vendor tag HAL MediaTek (`xiaomi.flip.enabled`, `com.mediatek.control.capture.flipmode`, `com.xiaomi.camera.video.recordSwitch`) agar hasil video tetap tegak dan tidak terbalik 180° baik dalam posisi **Portrait** maupun **Landscape**.

### 4. In-App Mod Settings
* Menyuntikkan menu pengaturan khusus modul langsung ke dalam halaman **Settings** aplikasi Kamera bawaan untuk memudahkan konfigurasi.

---

## Screenshots

| Menu Mod Settings | Custom Zoom Presets | Video Recording & Switch |
| :---: | :---: | :---: |
| <img src="screenshots/1.jpg" width="240" alt="Mod Settings" /> | <img src="screenshots/2.jpg" width="240" alt="Custom Zoom" /> | <img src="screenshots/3.jpg" width="240" alt="Video Switch" /> |

*(Simpan hasil screenshot HP di folder `screenshots/` dengan nama `1.jpg`, `2.jpg`, dan `3.jpg` — ukuran otomatis menyesuaikan rasio asli layar `klimt` tanpa terpotong.)*

---

## Cara Instalasi

1. Unduh dan pasang file `KlimtZoomMod.apk` dari halaman **Releases**.
2. Buka **LSPosed / Vector Manager** → masuk ke tab **Modules** → aktifkan **KlimtZoomMod**.
3. Pastikan aplikasi **Camera (`com.android.camera`)** sudah tercentang pada daftar **Scope**.
4. Lakukan **Force Stop** pada aplikasi Kamera (atau jalankan `adb shell am force-stop com.android.camera`), lalu buka kembali aplikasi Kamera.
