# LUMINAengine & LUMINAremote (`v2.0`) — XGIMI Titan Noir / Max

> *Next-gen dynamic dimming based on the psychophysics of human vision.*
> Retinal & pupil adaptation (`deg²` FOV + Stanley & Davies dynamics), pre-LUT zero-clip luminance/chroma shaping with Dark-Toe Pull, sequential + intra-frame ANSI contrast modeling, Weber–Fechner laser dimming (`3..1000` RAM), and smooth FFTB blackout.

Native, zero-bloat real-time **Auto Colorimeter-Calibrated Laser Dimming (`3..1000` RAM)**, **always-active 256-point 12-bit hardware Dynamic Gamma LUT (`0..4095`)**, **Post-TMO / Post-DTM HDR10, HLG, HDR10+ & Dolby Vision Signal Detection**, **Per-Iris F-Stop Memory (`f/2.0`, `f/3.0`, `f/4.0`, `f/5.5`, `f/7.0`, `Dynamic Mode`)**, **H0063 Factory `tempcoeff.json` Electro-Optical Diode Curve + 3/5-Segment Lens Support**, **White-Point Normalized Low-Laser RGB Trim (`±20%`)**, **Immediate Fade-to-Black (FFTB) Laser Blackout**, **Bilingual (`PT / EN`) Offline Android BLE Companion (`LUMINAremote-v2.0.apk`)**, and **Built-In iPhone / Browser Wi-Fi Web Remote (`http://<projector-ip>:8765`)** for the **XGIMI Titan Noir / Max** (`H0063` / MediaTek MT5877-MT9681 / Android 14).

- **100% RAM-only hardware writes** — zero flash/NVRAM wear (`bSave=false` laser writes and pure RAM `disp_set_gamma_curve` 256-pt LUT writes). Turning the engine off or uninstalling restores factory laser and neutral identity LUT.
- **No Shizuku, no root** — Android companion **`LUMINAremote-v2.0.apk`** uses 100% offline **Bluetooth BLE** (zero `INTERNET` permission, zero GPS permission on Android 12+), while iPhones and desktop browsers connect directly over LAN IP to **`http://<projector-ip>:8765`**.
- **One-click Windows installer & uninstaller included** (`Install.bat` / `Uninstall.bat`).

---

## Key Features in `LUMINAengine v2.0`

1. **Colorimeter Auto Solver (`Auto Native 0-Clip`) + Always-On 256-pt 12-bit Hardware LUT**
   - **Per-F-Stop Iris Memory (Manual Selection):** Independent **Peak Nits**, **Native On/Off Contrast**, and **ANSI Contrast** profiles for `f/2.0`, `f/3.0`, `f/4.0`, `f/5.5`, `f/7.0`, and `Dynamic Mode` — switch manually in the app to match your projector's iris setting.
   - **Factory `tempcoeff.json` Diode Curve & 3/5-Segment Lens Support:** Uses the H0063 cubic electro-optical `cg(u)` diode curves and reads `getLensDispMode()` (`current.ini` vs `current01.ini`) for accurate low-laser coupling down to `3/1000`.
   - **Psychophysical Vision Model:** Retinal adaptation (screen size & viewing distance FOV in `deg²`), Dark-Toe Pull (`0%..30%`), adaptive knee (`78%..90%`), up to `7.2x` clean near-black compensation, intra-frame ANSI scatter modeling, and finite-contrast DMD leakage pedestal compensation.
2. **Cinema-Matched Pre-LUT Analysis (`VSSCapture MON_OUT`) & Immediate FFTB**
   - Real-time `MON_OUT` pre-LUT luma/chroma percentiles (`P90/P95/P99/P99.5`), subtitle-immune 2.39:1 letterbox crop with rapid IMAX release, pure-black subtitle readability floor (~`15.5 nits`), and smooth Weber-Fechner FFTB blackout with smart hard-cut wake.
3. **Streamlined Quick-Tune Overlay, Top HUD & Conflict-Free Remote Shortcuts**
   - **`D-Pad Left / Right (◄ / ►)` or `OK`:** Step any setting backward/forward.
   - **`2x Star` or `Hold Menu / Settings / Info` (0.6s):** Open/close 12-item Quick-Tune Sidebar over live video.
   - **`Hold Back` (0.75s):** Toggle top HUD telemetry bar ON/OFF.
   - **`2x Mute` (< 0.75s):** Instant A/B Bypass while preserving the projector's audio state.
4. **Companion Controls: `LUMINAremote` (Android BLE) & iPhone Web Remote (`:8765`)**
   - **Android (`LUMINAremote-v2.0.apk`):** Pure-OLED `#000000` app with **PT / EN** language toggle (`EN ⇄ PT`), adaptive crystal hexagon icon, BLE auto-discovery, haptic `ENGINE` & `BYPASS A/B` buttons, alert banner, and 3 tabs:
     - **`1. Cinema`:** `LUMINAengine` logo, 6 Iris F-stops, Shadow Detail, Dark-Toe Pull (`0..30%`), Subtitle Mask, FFTB controls, and Projector HUD/Quick-Tune toggles.
     - **`2. Telemetria`:** Real-time laser bar, live 256-pt 12-bit LUT + Knee + RGB Trim curve graph, Sequential vs Intra-Scene ANSI contrast, diode currents, optical/sensor **Temperature (`°C`)**, Lens/Signal format status.
     - **`3. Calibração`:** Direct numeric entry + fine steppers for Peak Nits, Native On/Off Contrast, ANSI Contrast, **Screen Size (`40..250"`)**, and **Viewing Distance (`1.00..10.00 m`)**, plus Diode Curve and `-20%..+20%` Low-Laser RGB Trim sliders.
   - **iPhone / Safari / Desktop Browser:** Open **`http://<projector-ip>:8765`** on the same Wi-Fi/LAN for the full 3-tab OLED interface with live HTML5 Canvas LUT graph.

---

## Recommended Projector Menu Settings (Titan Noir / Max)

- **DBLE (Dynamic Black Level Enhancement):** **`OFF`** *(Disable manually in the projector menu before running LUMINAengine).*
- **Physical Iris:** Match the F-stop selected on the projector manually in LUMINAengine / LUMINAremote.
- **HDR Dynamic Tone Mapping (DTM):** **`ON`** for internal apps, streaming, and UHD Blu-ray *(or **`OFF`** when feeding pre-tone-mapped HDR such as madVR / HGIG).*

---

## One-Click Installation (Windows)

1. Enable **USB debugging** in **Settings -> System -> Developer options** on your XGIMI Titan Noir / Max and note its IP address.
2. Double-click **`Install.bat`** (or run `.\Install-XgimiTitanNoir.ps1` in PowerShell) and enter your projector's IP address to install **`LUMINAengine-v2.0.apk`**.
3. On Android phones, install **`LUMINAremote-v2.0.apk`** (BLE). On iPhones, open **`http://<projector-ip>:8765`** in Safari.

---

## Building from Source (Windows)

Requires JDK 11+ and Android SDK (`ANDROID_HOME` or `%LOCALAPPDATA%\Android\Sdk`):

```powershell
.\build_apk.ps1
```

---

## Clean Uninstall (100% Factory Restore)

Double-click **`Uninstall.bat`** (or run `.\Uninstall-XgimiTitanNoir.ps1`) to restore factory laser and identity LUT, unbind the hotkey service, and uninstall `com.xgimi.dynamicengine`.
