# USB management (opt-in)

Open **Settings > Experimental > Developer Options > USB Management**. Nothing is enumerated, authorized, or forwarded at installation. Turning the switch off removes the control surface and closes the peer session. Leaving the page ends the peer session. Switching apps permits staged text and clipboard exchanges for at most two minutes from opening the session; backgrounding Sunshine immediately revokes DAPLink forwarding. No background clipboard reads or writes occur, and no pairing token or transfer is saved.

## Sunshine Android input

Open a Sunshine secondary desktop, then use the USB Management touchpad on a *different display*. Tap the control area to focus it. This ports the DroidDeck GPL-3.0 touchpad gesture implementation and GuestKeys, Evdev and PC-key scan fallback, retaining recognized Android keys and modifiers. The focused view routes supported gestures, matching physical USB mouse/touchpad input and mapped hardware keyboard events to the active secondary display. USB identity must match a currently attached vendor/product pair; virtual and Bluetooth-only devices are not forwarded. The on-screen second-display panel is focus scoped; it does not reinject local touches into the same display. Separately, the USB master switch now starts an independent global physical-pointer service.

## Sunshine reference peer

On the USB Management page, explicitly open a peer session. It listens only on Android loopback with a new random session token. For a DroidDeck guest on the **same Android device**, use the shown device port from the guest if its environment shares Android loopback. For a computer already authorized for **USB ADB**, forward a chosen local port to that device port and run the reference client on that computer:

```sh
adb -s SERIAL forward tcp:LOCAL_PORT tcp:DEVICE_PORT
python tools/usb_peer.py LOCAL_PORT text < text.txt
python tools/usb_peer.py LOCAL_PORT clipboard-send < copy.txt
python tools/usb_peer.py LOCAL_PORT clipboard-read > copied.txt
python tools/usb_peer.py LOCAL_PORT text-read > text-out.txt
adb -s SERIAL forward --remove tcp:LOCAL_PORT
```

Enter the displayed token when prompted. Input and clipboard text are UTF-8, up to 64 KiB. Received text is staged and displayed. With an active, distinct Sunshine second display, explicitly send TEXT to its focused field: representable short ASCII uses key events; Unicode uses the approved Android clipboard and targeted paste key. An Android app that ignores paste keys needs manual paste. CLIPBOARD transfers never inject keys; they take effect only when explicitly applied. On the primary display paste manually. Android clipboard reads happen only when the foreground user selects **Offer current clipboard once**; the next successful authenticated read takes the offer. The reference peer uses stdin/stdout, not either OS clipboard automatically. No DroidDeck changes or companion APK are required or included. The reference protocol is a Sunshine-specific test/ADB transport; the original DroidDeck does not negotiate it. For stock DroidDeck, use the existing Android keyboard and system clipboard pathway; DroidDeck already publishes Android clipboard text to its Wayland/Xwayland guest while its session has focus. Actual guest delivery must be validated separately. This is not arbitrary Android USB-gadget or Android-to-Android cable support.

## DAPLink

Connect the lab's Horco CMSIS-DAP v2 device (faed:4874) via OTG. The **Read firmware version** button requests Android USB permission if needed. To use the same hardware via the reference peer, open a peer session and separately confirm **Authorize DAPLink for this peer**. This allows explicit bounded standard CMSIS-DAP transactions only against that selected physical device/interface. It does not automatically flash, erase, or execute a command. Do not authorize an untrusted peer. Raw command and reply packets can be exchanged by `python tools/usb_peer.py LOCAL_PORT dap < command.bin > reply.bin`. Input is capped at the USB packet size and vendor/nested-command opcodes are not forwarded. Revoking permission in the UI or closing the peer session prevents new transfers; an in-flight USB transaction is bounded by its timeout and releases the interface.

This replaces the DroidDeck-specific encrypted private-file mailbox with a locally paired reference transport; its private guest mailbox clients are not wire-compatible without an adapter.

## Source and licensing

TouchpadGestures, PointerGestures, TouchTiming, GuestKeys and EvdevKeys are adapted from [DroidDeck f51233c](https://github.com/nanaoniiiii/DroidDeck/commit/f51233c), GPL-3.0. The DAPLink transport follows the local DroidDeck STM32 prototype device/interface selection; the new authenticated transport does not reuse its private-file keys or require access to another app sandbox.

## Verification (2026-12-15)

- Sunshine release: 315 unit tests, 0 failures; lint and universal/ABI APK packaging passed. Actual loopback peer TCP tests verified token rejection, bilingual UTF-8 text/clipboard transfers, and DAP callback enable/revoke. Kotlin and Python reference peers interoperated with the actual Kotlin server.
- Integration of Sunshine audio, startup recovery, experimental defaults and this USB branch passed 319 release tests, lint, APK assembly and signature verification in a separate local integration worktree.
- Xiaomi M098FE (Android 17): startup defaults for USB management, global controller, and high refresh were OFF. Android detected Horco CMSIS-DAP (faed:4874) and a YJX-CHIP USB receiver (a8a5:2255) exposing mouse and keyboard input devices. After granting access to the exact Horco device, Sunshine read the real firmware string `V208 v0.1` via DAP_Info; no flash, erase, or target writes were performed.
- The OTG hub repeatedly disconnected and re-enumerated during testing, invalidating per-connection permission. Wrong-token rejection was confirmed through the real phone peer; a text acknowledgement was received, but UI delivery was not independently verified. DAP peer forwarding returned no payload during this unstable connection. Physical keyboard/touchpad forwarding to a secondary display and actual stock DroidDeck guest delivery are still unverified.
- Optional USB host declaration, service lookup fallback and unsigned 16-bit VID/PID normalization were added. The combined Sunshine integration build subsequently passed 321 unit tests, lint, and release APK assembly.

- Samsung Tab S8+ SM-X806C: the existing independent DroidDeck DAPLink Bridge (local.nana.s8dapbridge) held the USB default association. After temporarily disabling that helper (without uninstalling or deleting its data), the integrated Sunshine APK installed over the existing version. The Horco device was detected and authorized, and direct read returned V208 v0.1. Through an authenticated local TCP session forwarded over wireless ADB, the physical DAP_Info request was rejected before DAP authorization (-1), returned 12 bytes and V208 v0.1 after authorization, and a wrong token was rejected. Synthetic bilingual TEXT and CLIPBOARD each returned ACK 0 and were displayed exactly in Sunshine; both staged transfers were discarded without replacing the user's original clipboard. Test forwarding was removed. This does not verify actual stock DroidDeck guest delivery or physical input routed to an active secondary desktop.

- Scope clarification: only Sunshine is to be changed. On the Tab S8+ the unmodified original DroidDeck 0.8.0085 was launched into its existing Linux desktop; the temporary independent QA application was removed. End-to-end stock guest input and clipboard tests remain pending.

- Sunshine-only text correction: the native InputBroker formerly dropped text that Android KeyCharacterMap could not encode (e.g. Chinese). Text packets are now serialized in the Sunshine host process. Normal mapped key events remain unchanged; with USB management explicitly enabled, a live current stream, and an unlocked main-screen target, unsupported Unicode uses Android clipboard plus Ctrl+V. The user-visible reference peer remains one-shot, and the original DroidDeck can use its existing focus-gated Android/Wayland clipboard bridge. No code or package changes to DroidDeck. Combined Sunshine build: 323 unit tests, 0 failures, lint and release APK assembly passed. Original DroidDeck desktop was opened, but verified guest clipboard delivery was deferred because no restorable plain-text clipboard was available before ADB disconnected.


## Global external keyboard touchpad correction

With USB management enabled and Sunshine's service running, an independent Shizuku UserService claims only verified attached USB relative-pointer nodes and the exact Samsung Pogo pointer `sec_touchpad_pogo` (strict native device capability and identity checks). No active Moonlight stream, no gamepad adapter toggle, and no changes to UU, Moonlight, DroidDeck, keyboards, touchscreen or other apps are needed. Pogo type-B touch coordinates are transformed once using Android's logical display rotation (0/90/180/270) and emitted through a standard virtual relative mouse. Physical USB relative mouse deltas are passed through without Pogo rotation. The real virtual pointer supplies normal Android input as well as relative pointer-capture events; supports one-finger movement/tap, two-finger tap/scroll, and physical click/drag buttons. The USB toggle releases all physical grabs and removes the virtual pointer; service/binder death also releases the grabs. If uinput is unavailable or a grab fails, original system input remains available.

Tab S8+ SM-X806C: the Pogo touchpad reports ABS X 0–819 and Y 0–1559, while its attached receiver exposes REL_X and REL_Y. The installed Sunshine-only build (326 tests, 0 failures, lint and APK assembly passed) created a real `Sunshine USB Pointer` relative USB mouse with no active streaming client, reported two claimed pointer devices and rotation 1 (landscape). OFF removed the virtual pointer, ON recreated it. No DroidDeck or UU APK modifications. Actual right/down gesture validation inside the user's apps still awaits a physical movement sample; do not claim the end-to-end direction is confirmed from the service status alone.


### Additional real-device acceptance (2026-12-16)

- The exact installed Sunshine APK's compiled PogoPointer reducer and native virtual relative mouse were exercised with synthetic raw reports for rotations 0, 1, 2 and 3. A temporary Android pointer-capture test activity received right=(120,0) and down=(0,120) for every rotation (SOURCE_MOUSE_RELATIVE, source 131076). These were controlled synthetic reports, not physical finger movements.
- On stock unmodified DroidDeck 0.8.0085 Linux desktop, Android reported SessionActivity as the current pointer-capture window. Controlled native mouse movements (140,0) then (0,110) moved the visible guest pointer approximately (475,283) -> (535,283) -> (535,330) in a 1200-pixel-wide screenshot: expected direction, no swapping. No Sunshine streaming client was connected. Direct physical-swiping confirmation in UU/Moonlight remains pending.
- Real stock DroidDeck guest clipboard: Sunshine's authenticated reference peer sent the synthetic UTF-8 text Sunshine USB ABC123 中文同步; Sunshine explicitly wrote it to Android clipboard. Returning to the full-screen stock guest and pasting into the Foundation Sunshine search field displayed the complete text exactly. The temporary clipboard-protection fixture restored the original clipboard, was uninstalled, and ADB forwarding was removed. This verifies actual guest clipboard delivery and bilingual paste, not native Moonlight UTF-8 packet arrival.
