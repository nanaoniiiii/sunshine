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

Release unit tests (309), lint and APK packaging pass. The candidate installed over the original APK with matching signing certificate. On the Xiaomi device the management API returned captureAuthorized=true, backgroundLaunchAllowed=true, engineReady=true and captureReady=true. The device then locked before the instant-connect setting could be toggled; enablement, task removal recovery, actual client reconnection and cold boot are not yet verified.

Android/OEM policies can still stop or disallow background services. Do not override explicit force-stop or system prompts. If the platform refuses silent projection, visible user consent is required.
