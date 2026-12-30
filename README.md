# Magic Trackpad for Windows (Android Bluetooth Precision Touchpad)

Turn a modern Android phone (Android 13+, 90Hz/120Hz+) into a **driverless Apple Magic Trackpad–style Multi-Touch Surface for Windows 10 & Windows 11** over Bluetooth Classic HID.

Windows natively recognizes this app as a genuine **Windows Precision Touchpad (PTP)** — unlocking **zero-install** OS-level smoothness, inertial scrolling, pinch-to-zoom, 3-finger & 4-finger gestures, and full customization in **Windows Settings → Bluetooth & devices → Touchpad**.

---

## Architecture Highlights

- **100% Spec-Compliant Windows Precision Touchpad HID Descriptor (`PtpHidDescriptor.kt`)**:
  - **TLC 1 (Digitizer / Touch Pad `0x0D / 0x05`)**: Parallel-mode 5-finger atomic input report (`Report ID 1`, 29 bytes) at **800 DPI equal X/Y physical resolution (`130.0 × 81.3 mm`)**, plus Device Capabilities (`Report ID 2`, Clickpad `0x00`, 5 max contacts) and the 256-byte **PTPHQA Device Certification Status** feature report (`Report ID 3`, Vendor Page `0xFF00`, Usage `0xC5`).
  - **TLC 2 (Digitizer / Configuration `0x0D / 0x0E`)**: Input Mode (`Report ID 4`, switches cleanly from Mouse `0x00` to Precision Touchpad `0x03`) and Selective Reporting (`Report ID 5`, Surface & Button switches).
  - **TLC 3 (Generic Desktop / Mouse `0x01 / 0x02`)**: Standard relative mouse fallback (`Report ID 6`) for pre-handshake or non-PTP hosts.
- **120Hz+ Unbuffered Digitizer Pipeline (`MagicTrackpadSurfaceView.kt` + `PtpTouchPipeline.kt`)**:
  - Uses `View.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER)` to read raw digitizer interrupts without Compose vsync batching.
  - Dispatches HID packets on a dedicated `THREAD_PRIORITY_URGENT_DISPLAY` Bluetooth transmit thread with zero-allocation reusable byte buffers.
  - Enforces Windows PTP's mandatory `Tip Switch = 0` release frames, strictly monotonic 100 µs Scan Time ticks, and latched `Confidence = 0` palm/bezel rejection.
- **Velocity-Adaptive One-Euro Filter (`OneEuroFilter.kt`)**: Eliminates capacitive micro-jitter during precision pointing while dropping latency to near zero during fast flicks and swipes.
- **Apple Taptic Engine–Style Haptics (`HapticEngine.kt`)**: Crisp Android LRA `PRIMITIVE_CLICK` / `PRIMITIVE_TICK` feedback on Clickpad press, release, and optional full-surface Force Press.
- **Foreground Service (`TrackpadHidService.kt`)**: Android 14+ `connectedDevice` foreground service keeps the Bluetooth HID link active without throttling.

---

## Build & Install

1. Open `C:\Users\abkss\.gemini\antigravity\scratch\magic-trackpad-android` in **Android Studio (Ladybug / 2024.2+)** with JDK 17 and Android SDK 35.
2. Connect your Android 13+ phone via USB debugging (or wireless debugging) and click **Run** (or `./gradlew assembleDebug`).
3. Run unit tests via `./gradlew testDebugUnitTest`.

---

## Pairing & Using with Windows 10 / 11

1. Open **Magic Trackpad** on your Android phone and grant Bluetooth permissions.
2. Tap the **Connect PC** pill at the top → tap **Make Discoverable**.
3. On Windows, open **Settings → Bluetooth & devices → Add device → Bluetooth** and pair your Android phone.
4. Back in the Magic Trackpad app, tap your Windows PC in the **Paired Bluetooth Hosts** list.
5. Within 1–2 seconds, the pill badge turns green and switches from `MOUSE` to **`PTP`** — confirming Windows activated native Precision Touchpad mode!
6. Open **Windows Settings → Bluetooth & devices → Touchpad** to customize sensitivity, natural scroll direction, 3-finger & 4-finger gestures, and tap-to-click natively.
