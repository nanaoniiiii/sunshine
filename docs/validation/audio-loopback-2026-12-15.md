# Android playback loopback validation — 2026-12-15

Candidate 3c0dac8 (based on main ad0c7f1; v2026.12.10.2).
Host: Samsung Galaxy S20+ SM-G9860. Client: Windows Moonlight 6.2.46, stereo WASAPI.
The candidate release APK was installed over the existing version with the same signing certificate. Existing app data was preserved.
A temporary standalone app generated a 48 kHz stereo 440 Hz tone with amplitude 4096/32768, usage MEDIA and ALLOW_CAPTURE_BY_ALL.

## Host volume changes

| Android media volume (0–15) | Windows received 440 Hz amplitude | Host capture peak | Captured frames during sample | Delivered frames during sample |
|---:|---:|---:|---:|---:|
| 0 | 0.2710385 | 0.12500 | 98400 | 98400 |
| 5 | 0.2709005 | 0.12500 | 99360 | 99360 |
| 10 | 0.2710224 | 0.12500 | 99360 | 99360 |
| 0 | 0.2714102 | 0.12500 | 98400 | 97920 |

The 440 Hz component was measured from the Windows default output WASAPI loopback (two seconds per condition). The maximum difference between conditions was under 0.2%; the host was silent at volume zero but the streamed component remained nonzero. No capture errors were reported.

## Client application volume changes

Host media volume was kept at zero. Adjusted the Windows Moonlight audio session only (restored after the test).

| Windows Moonlight application volume | Received 440 Hz amplitude | Host capture peak | Delivered frames during sample |
|---:|---:|---:|---:|
| 100% | 0.2709442 | 0.12500 | 52320 |
| 50% | 0.2085166 | 0.12497 | 51360 |
| 0% | 0.0000000 | 0.12500 | 51360 |
| 100% | 0.2713371 | 0.12500 | 48960 |

The client mute produced zero output while host PCM capture and delivery continued. Restoring client volume restored audio. S20+ media volume was restored to its original zero and the test stream was stopped.

The measurements verify actual decoded Windows output, not only receipt of RTP packets. OEM/application capture restrictions outside the tested setup are not ruled out.

## Xiaomi Moonlight client

Android 17 Redmi M098FE, Moonlight fork 12.1-260502. Connected the existing paired host S20+ and launched Desktop. With the same 440 Hz tone, the host media volume was changed through 0/5/10/0. The host continued capturing and delivering ~176–178k frames per sample, with peak 0.125 and no capture error. Xiaomi AudioTrackImpl reported nonzero decoded stereo 48 kHz PCM over the test (maxAmplitude 4090–4098), consistent with the source PCM16 peak of 4096. The owner listened and confirmed the audio test was normal, then closed the stream.

The ordinary scrcpy playback duplication recording was zero on this client, despite the AudioTrack logs and audible confirmation. It is not used as an amplitude measurement or proof of silence. Windows WASAPI measurements above provide the quantitative output-volume comparison.
