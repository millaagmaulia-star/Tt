# rsp/live — Digital Audio Mixer & Live Karaoke

**rsp/live** adalah aplikasi konsol mixer audio digital dan karaoke live berlatensi ultra-rendah (*zero-latency feel*) untuk Android 10+, dibangun menggunakan **Google Oboe (C++17 NDK)** dan pemutar lirik **YouTube Player** terintegrasi dalam tata letak **Landscape Split-View**.

---

## Fitur Utama

### 1. Antarmuka Dark Studio Pro (Landscape Split-View)
- **Sisi Kiri (45%) — Pemutar Video Lirik YouTube**:
  - Terintegrasi dengan `com.pierfrancescosoffritti.androidyoutubeplayer:core:12.1.0`.
  - Kolom pencarian / input URL & Video ID YouTube + tombol **PLAY** serta daftar antrean cepat & riwayat lagu karaoke.
- **Sisi Kanan (55%) — Konsol Mixer ala GP Mix**:
  - **4 Channel Strip Vertikal** (`C1 MIC VOKAL OTG`, `C2 MIC TAMU`, `C3 MUSIK YT INTERNAL`, `C4 LINE-IN`).
  - Setiap kanal dilengkapi: 4 Slot Insert Effects (`DNS`, `EQ`, `CMP`, `PRS`), rotary **Gain**, tombol **HPF 100Hz** & **Phase Invert (Ø)**, **Fader vertikal (-36 s/d +6 dB)**, **LED VU Meter 60fps** (hijau-kuning-merah), **Panning**, serta tombol **Mute (M)** dan **Solo (S)**.
  - **6 Sample Pads** instan berbasis RAM di bawah C3 & C4: *Tepuk Tangan, Tawa, Jingle, Airhorn, Drum Roll, Cheer*.
  - **Master Bus** dengan Stereo Peak VU Meter (L/R), Master Fader, **Soft Limiter**, kontrol return **Aux Reverb 1** & **Aux Delay 2**, dropdown **Preset** (*Karaoke Clear*, *Warm Studio*, *Live Pop*), dan tombol **Save Project (JSON)**.

### 2. Arsitektur Mesin Audio C++ Oboe (`app/src/main/cpp/`)
- **Ultra-Low Latency Streams**: Menggunakan `oboe::PerformanceMode::LowLatency`, `oboe::SharingMode::Exclusive` (dengan fallback otomatis ke `Shared`), `oboe::AudioFormat::Float`, dan ukuran buffer `2 * framesPerBurst`.
- **Rantai Sinyal `ChannelStrip`**:
  `Input Gain -> Phase Invert -> High-Pass Filter (100Hz) -> 4 Insert Effects (VoiceDenoise -> ParametricEQ -> VocalCompressor -> PresenceBoost) -> Constant Power Panning -> Fader -> Pre/Post-Fader Aux Sends -> Master Bus`.
- **Aux Bus**: `StereoReverb` (8-comb + 4-allpass Schroeder/Freeverb) dan `StereoDelay` ping-pong terisolasi tanpa alokasi heap di audio thread.
- **Proteksi Master Bus**: `SoftLimiter` (`std::tanhf`) menjaga output live streaming tetap bersih dan bebas clipping digital.
- **SamplePadEngine**: Buffer stereo float tersimpan langsung di RAM (*zero allocation* di dalam `onAudioReady`).

### 3. Routing Hardware & Capture Internal YouTube (Android 10+)
- **USB OTG & Output Locking**: `AudioManager` + `AudioDeviceCallback` mengunci input C1 ke perangkat USB Audio/Soundcard OTG (seperti F999) saat terpasang, dan mengunci output Master ke Jack 3.5mm / Wired Headset atau USB DAC.
- **Internal YouTube Audio Capture tanpa Feedback Loop**:
  - `InternalAudioCapturer` memakai `AudioPlaybackCaptureConfiguration` (`MediaProjection`) dengan foreground service `MediaProjectionService` (`foregroundServiceType="mediaProjection"`).
  - Menangkap `AudioAttributes.USAGE_MEDIA` dari pemutar YouTube sambil mengecualikan (`excludeUsage`) `AudioAttributes.USAGE_GAME` yang digunakan oleh output Master Oboe, kemudian menyalurkan float stereo melalui `LockFreeStereoRingBuffer` menuju **Channel 3 (C3)** tanpa menimbulkan *feedback loop*.

---

## Struktur File Penting
- `app/src/main/cpp/CMakeLists.txt` — Konfigurasi CMake & Oboe Prefab (`1.9.0`).
- `app/src/main/cpp/AudioEffect.h` — Interface DSP, `BiquadFilter`, dan `LockFreeStereoRingBuffer`.
- `app/src/main/cpp/VocalEffects.h` — `HighPass100Hz`, `VoiceDenoise`, `ParametricEQ`, `VocalCompressor`, `PresenceBoost`, `StereoReverb`, `StereoDelay`, dan `SoftLimiter`.
- `app/src/main/cpp/SamplePadEngine.h` — Engine pad efek suara pre-loaded di RAM.
- `app/src/main/cpp/ChannelStrip.h` / `.cpp` — Pemrosesan DSP per kanal & kalkulasi VU meter.
- `app/src/main/cpp/AudioEngine.h` / `.cpp` — Pengelola stream Oboe, routing C1–C4, Aux Bus, dan Master Limiter.
- `app/src/main/cpp/native-lib.cpp` — Bridge JNI ke `com.rsp.live.AudioEngineBridge`.
- `app/src/main/java/com/rsp/live/InternalAudioCapturer.kt` — Penangkapan audio internal Android 10+.
- `app/src/main/java/com/rsp/live/PresetManager.kt` — Pengelola preset & ekspor proyek JSON.
- `app/src/main/java/com/rsp/live/MainActivity.kt` & `app/src/main/res/layout/activity_main.xml` — Antarmuka Landscape Split-View & polling VU 60fps.
- `.github/workflows/android-build.yml` — Workflow CI otomatis untuk menghasilkan `app-debug.apk`.

---

## Panduan Instalasi & Build
1. **Persyaratan**: Android Studio Hedgehog/Ladybug+, Android SDK 36, NDK (r26/r27+), CMake 3.22.1+, JDK 17.
2. **Build Lokal**:
   ```bash
   gradle :app:assembleDebug
   ```
   APK hasil kompilasi tersedia di `app/build/outputs/apk/debug/app-debug.apk`.
3. **GitHub Actions**:
   Setiap *push* ke branch `main`/`master` otomatis menjalankan workflow `.github/workflows/android-build.yml` dan menghasilkan artefak `rsp-live-debug-apk`.
4. **Penggunaan Live Karaoke**:
   - Sambungkan Soundcard OTG (mis. F999) dan earphone monitor pada jack 3.5mm / DAC.
   - Berikan izin mikrofon (`RECORD_AUDIO`).
   - Tempel URL atau Video ID YouTube pada panel kiri lalu tekan **PLAY**.
   - Tekan **YT -> C3** di bilah atas dan izinkan perekaman audio internal agar suara video YouTube masuk ke fader **C3 MUSIK YT**.
