# ChatService Background Reliability Test Matrix

This document outlines the standard Quality Assurance (QA) physical device test matrix for validating the `ChatService` foreground service in B-Chat. 
Because background execution limits vary heavily across Android OS versions and OEM implementations, these tests **must** be executed on physical hardware rather than emulators.

## Test Environments Required
- Android 10 (API 29)
- Android 11 (API 30)
- Android 12 (API 31) - *Introduced foreground service launch restrictions*
- Android 13 (API 33) - *Introduced runtime notification permission & aggressive battery managers*
- Android 14+ (API 34+) - *Introduced strict foreground service types (e.g., `connectedDevice`)*

---

## 1. Deep Doze Mode & App Standby Testing

**Objective:** Verify that the `connectedDevice` foreground service is not killed during system-enforced deep sleep and can successfully wake the device to trigger notifications.

**Procedure:**
1. Connect two physical devices via B-Chat BLE mesh.
2. Ensure both devices are unplugged from USB power to allow Doze mode to trigger.
3. On Device A (the receiver), turn off the screen.
4. Using ADB over Wi-Fi, force Device A into Deep Doze mode:
   ```bash
   adb shell dumpsys deviceidle force-idle
   ```
5. From Device B, send a chat message to Device A.

**Expected Results:**
- [ ] Device A's `ChatService` remains active and listening.
- [ ] Device A successfully receives the BLE GATT payload while the screen is off.
- [ ] The `DataRepository` processes the message and issues a high-priority system notification, waking the screen or triggering a sound/vibrate alert (bypassing Doze restrictions).

---

## 2. System-Initiated Process Death & Recreation

**Objective:** Verify that B-Chat can recover its socket state if the operating system reclaims the application's memory while in the background.

**Procedure:**
1. Connect two devices via B-Chat.
2. On Device A, press the Home button to place B-Chat in the background.
3. Trigger a system process death simulation via ADB:
   ```bash
   adb shell am kill com.example.bluetoothchattingsystem
   ```
4. Observe the foreground service sticky notification.
5. Bring B-Chat back to the foreground from the recent apps menu.

**Expected Results:**
- [ ] The foreground service notification does not permanently disappear (it may flash as the system restarts the `START_STICKY` service).
- [ ] Upon returning to the foreground, the `ChatViewModel` auto-reconnect loop safely reinstantiates the repository state and successfully re-establishes the connection to Device B without a hard crash.

---

## 3. Mid-Session Permission Revocation

**Objective:** Verify that the application does not crash abruptly if the user strips critical permissions via OS settings while the service is actively running.

**Procedure:**
1. Connect two devices via B-Chat.
2. On Device A, press the Home button and navigate to Android Settings -> Apps -> B-Chat -> Permissions.
3. Revoke **Nearby Devices (Bluetooth)** and **Location** permissions.
4. Return to the B-Chat app.

**Expected Results:**
- [ ] The app does not throw an unhandled `SecurityException` leading to a fatal crash.
- [ ] The `ChatService` gracefully shuts down its active BLE GATT server/client threads.
- [ ] B-Chat presents the user with the standard runtime permission rationales/prompts to re-enable Bluetooth scanning.

---

## OEM Specific Notes
Due to aggressive battery management systems, extra verification is required on the following OEM skins:
- **Samsung OneUI**: Verify that the app is not put to "Deep Sleep" automatically after 3 days of non-use.
- **Xiaomi MIUI / HyperOS**: Verify that the foreground service notification is not silently suppressed by default.
- **Huawei EMUI**: Verify that manual launch management does not kill the Bluetooth socket loop when the screen turns off.
