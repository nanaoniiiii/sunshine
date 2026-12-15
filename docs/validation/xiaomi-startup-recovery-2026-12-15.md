# Xiaomi Android startup and service recovery (2026-12-15)

Device: Redmi M098FE, Android 17 (SDK 37). Baseline v2026.12.10.2, target SDK 34.

## Baseline reproduction

- `PROJECT_MEDIA` and `SYSTEM_ALERT_WINDOW` were already allowed but the startup diagnostics reported `captureAuthorized=false` because the code excluded every SDK above 33.
- Android exit-info recorded `SwipeUpClean` killing both the main Sunshine process and its separate engine. A subsequent foreground service record existed while its own dump said `running=false`; the engine process was absent and the local management API closed connections. Thus a notification is not proof of a running server.
- Manually opening the original app restored engine, management and projection. Home-key backgrounding preserved all three and TCP ports 47989, 47984, 48010. OEM recent-task cleanup is distinct from normal Home-key backgrounding.

## Candidate changes

Remove the version ceiling on saved-grant eligibility, continue checking the actual user-enabled AppOps permissions and request a fresh system token for every projection. For Android 14+, request the default display through the platform capture configuration. Optional OEM background AppOps must not invalidate an existing valid grant.

Recover a recreated notification-only foreground service if keep-alive is enabled. Ensure optional controller startup is not a server initialization prerequisite; a notification exit-desktop action must not change a sticky service into a non-sticky one. Expose engine/capture readiness in notifications and service diagnostics.

## Candidate evidence

Release unit tests (309), lint and APK packaging pass. The candidate installed over the original APK with matching signing certificate. On the Xiaomi device the management API returned captureAuthorized=true, backgroundLaunchAllowed=true, engineReady=true and captureReady=true. After the owner unlocked the phone, instant-connect was enabled successfully (instantConnect=true, keepAlive=true, startOnBoot=true).

Android/OEM policies can still stop or disallow background services. Do not override explicit force-stop or system prompts. If the platform refuses silent projection, visible user consent is required.

## Follow-up real-device verification

- First task-removal test: Xiaomi recreated a fresh host and engine; ports opened, but captureReady was false. This exposed a second path: the recreated process received onTaskRemoved without ACTION_START. The follow-up starts automatic capture on that path and retries after the first unlock when necessary.
- With the final candidate, MY_PACKAGE_REPLACED started the service and capture without opening the main activity. At 18:27:22 the engine connected, the fresh MediaProjection was set, and AUTO_CAPTURE reported ready.
- At 18:28:00 actual swiping away Sunshine's recent-task card killed and recreated its process. New process logs showed UI task removal, engine connection, background capture preparation, MediaProjection set and capture ready within approximately 0.33 seconds. At 2, 7 and 17 seconds the API reported all readiness fields true and ports 47989, 47984, 48010 reachable.
- Windows Moonlight re-paired and connected without reopening the Xiaomi Sunshine home. When the phone was dozing/locked it connected but generated no video frames, consistent with the display being asleep. Waking the display without bypassing the lock and reconnecting produced HEVC video at 59.9–60.0 FPS: encoded frames increased from 170 to 290, video data packets 4318 to 5922 and encoded bytes 5,787,887 to 7,938,677 over two seconds. No encoder error. The test client was then closed.
- Full hardware reboot and first unlock were also verified (below).

## Cold boot after owner approval

The owner approved reboot and performed their own normal device unlock. ADB reappeared with a new wireless-debugging endpoint and uptime 47 seconds, confirming a hardware reboot. No Sunshine main activity was opened: the foreground activity was the Xiaomi launcher. The system BOOT_COMPLETED broadcast requested Sunshine at 18:32:05.155, the engine connected at 18:32:05.279, the fresh projection was set at 18:32:05.371, and AUTO_CAPTURE reported ready at 18:32:05.392 (237 ms after the boot broadcast). All API readiness fields were true and ports 47989/47984/48010 reachable.

Windows Moonlight then connected without opening the Sunshine UI. Two samples separated by about two seconds showed encoded frames 144→266, HEVC encoded FPS 60.1074→59.811, sent data packets 3755→7814 and encoded bytes 5,122,400→10,566,798, with no encoder error. The test client was closed. This confirms the complete first-unlock, cold-start and reconnect path on the tested Android 17 Xiaomi device; other OEMs may impose different startup restrictions.
