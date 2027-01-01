# Issue #42: opt-in host media mute

The PCM loopback path in v2026.12.18.1 already allows primary-display capture to continue independently of the phone's media volume (Samsung S20+ to Windows Moonlight measured in [audio-loopback-2026-12-15.md](../validation/audio-loopback-2026-12-15.md)). That evidence used manually adjusted media volume, not this new automatic mute operation.

The new Settings → Audio → Mute host during streaming switch defaults to off.

- Only mute STREAM_MUSIC via AudioManager ADJUST_MUTE after the primary-display AudioRecord has started and the encoder has first pulled a nonempty PCM packet; no capture gain or stream volume index changes. Release with ADJUST_UNMUTE after the last client, capture failure/stop, service/engine teardown, explicit disable, or switching to the independent desktop's isolated audio mix. Other media on the same local media stream is also muted while the option is active. Other Android audio streams are not selected.
- Preserve the previous mute state by not acquiring a lease for an already muted/zero-volume host. Poll actual mute and route while owned; an observed manual unmute or route change stops automatic adjustment until the group of streams ends (or the option is explicitly disabled and enabled). Avoid restoring a different route, stale reboot, or old process lease. For an unexpected route change, Android may retain its mute state: check the media volume manually, rather than risk unmuting another route.
- Use media routing attributes on Android 13+; Android 10–12 expose connected output topology only. A fixed-volume/unknown route is not automatically muted. If the platform rejects the API call or state cannot be verified, show the status in Settings.
- A private synchronous journal records boot, route identity and observed ownership before mute, and refreshes at 15-second intervals during healthy ownership. On a subsequent application launch, a recent (within 60 seconds), same-boot, same-route, still-muted lease may be recovered. Stale or ambiguous leases are never used to unmute. This is best-effort; Android does not grant an atomic per-app media mute lease with globally reliable ownership across all OEMs, and a very quick mute/unmute sequence between observations cannot be distinguished.
- Capture failures remain bounded by the existing reader retry policy. Active capture restarting after a temporary pause can reacquire unless ownership was revoked by an observed manual intervention. No global mute in independent desktop mode.

## Verification

JVM tests exercise the production ownership controller with a deterministic platform fake. They do not prove OEM-specific routing, audio policy or decoded client sound. Before release, verify the exact APK with a test tone on a Samsung phone and another OEM:

1. Off by default: no system mute changes.
2. Enable: two clients stream the primary display, verify local media is muted and both clients receive sound. Disconnect one client: remain muted. Disconnect last: restore previous media index and state.
3. Start already muted/at zero: never unmute it at disconnect. Change media volume manually midstream: do not re-mute, and retain the user's new volume.
4. Toggle setting during a stream, switch screen-off/independent desktop modes, revoke projection, simulate engine-process death, and test recent host-process recovery with same route. Ensure no unrelated audio stream changes.
5. Plug/unplug Bluetooth or wired outputs, test fixed-volume outputs and reboot. Verify a changed route is not automatically adjusted and the Settings warning is clear.

References: [Android AudioManager](https://developer.android.com/reference/android/media/AudioManager), [Android playback-capture API](https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration).
