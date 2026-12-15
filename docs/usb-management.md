# USB management (opt-in)

Open **Settings > Experimental > Developer Options > USB Management**. Nothing is enumerated, authorized, or forwarded at installation. Turning the switch off removes the control surface and closes the peer session. Leaving the page ends the peer session. Switching apps permits staged text and clipboard exchanges for at most two minutes from opening the session; backgrounding Sunshine immediately revokes DAPLink forwarding. No background clipboard reads or writes occur, and no pairing token or transfer is saved.

## Sunshine Android input

Open a Sunshine secondary desktop, then use the USB Management touchpad on a *different display*. Tap the control area to focus it. This ports the DroidDeck GPL-3.0 touchpad gesture implementation and GuestKeys, Evdev and PC-key scan fallback, retaining recognized Android keys and modifiers. The focused view routes supported gestures, matching physical USB mouse/touchpad input and mapped hardware keyboard events to the active secondary display. USB identity must match a currently attached vendor/product pair; virtual and Bluetooth-only devices are not forwarded. This is not global input interception and deliberately does not reinject events into the same or primary display. Ordinary Moonlight input is unchanged.

## DroidDeck reference peer

On the USB Management page, explicitly open a peer session. It listens only on Android loopback with a new random session token. For a DroidDeck guest on the **same Android device**, use the shown device port from the guest if its environment shares Android loopback. For a computer already authorized for **USB ADB**, forward a chosen local port to that device port and run the reference client on that computer:

```sh
adb -s SERIAL forward tcp:LOCAL_PORT tcp:DEVICE_PORT
python tools/usb_peer.py LOCAL_PORT text < text.txt
python tools/usb_peer.py LOCAL_PORT clipboard-send < copy.txt
python tools/usb_peer.py LOCAL_PORT clipboard-read > copied.txt
python tools/usb_peer.py LOCAL_PORT text-read > text-out.txt
adb -s SERIAL forward --remove tcp:LOCAL_PORT
```

Enter the displayed token when prompted. Input and clipboard text are UTF-8, up to 64 KiB. Received text is staged and displayed. With an active, distinct Sunshine second display, explicitly send TEXT to its focused field: representable short ASCII uses key events; Unicode uses the approved Android clipboard and targeted paste key. An Android app that ignores paste keys needs manual paste. CLIPBOARD transfers never inject keys; they take effect only when explicitly applied. On the primary display paste manually. Android clipboard reads happen only when the foreground user selects **Offer current clipboard once**; the next successful authenticated read takes the offer. The reference peer uses stdin/stdout, not either OS clipboard automatically. The existing DroidDeck APK does not negotiate this protocol. Apply [the Android companion patch](../tools/droiddeck-peer/droiddeck-f51233c.patch) to a clean DroidDeck f51233c checkout and rebuild that APK. In a running guest, open Input Settings > Sunshine USB management, enter the ephemeral Sunshine port/token and choose a single transfer. Incoming text uses the existing focused Wayland/IME text input; incoming clipboard uses the existing Wayland/Xwayland clipboard publisher. Outgoing clipboard is a one-shot snapshot of the current guest clipboard. The companion also supports explicitly entered DAP packets when the host authorizes forwarding. This is not arbitrary Android USB-gadget or Android-to-Android cable support.

## DAPLink

Connect the lab's Horco CMSIS-DAP v2 device (faed:4874) via OTG. The **Read firmware version** button requests Android USB permission if needed. To use the same hardware via the reference peer, open a peer session and separately confirm **Authorize DAPLink for this peer**. This allows explicit bounded standard CMSIS-DAP transactions only against that selected physical device/interface. It does not automatically flash, erase, or execute a command. Do not authorize an untrusted peer. Raw command and reply packets can be exchanged by `python tools/usb_peer.py LOCAL_PORT dap < command.bin > reply.bin`. Input is capped at the USB packet size and vendor/nested-command opcodes are not forwarded. Revoking permission in the UI or closing the peer session prevents new transfers; an in-flight USB transaction is bounded by its timeout and releases the interface.

This replaces the DroidDeck-specific encrypted private-file mailbox with a locally paired reference transport; its private guest mailbox clients are not wire-compatible without an adapter.

## Source and licensing

TouchpadGestures, PointerGestures, TouchTiming, GuestKeys and EvdevKeys are adapted from [DroidDeck f51233c](https://github.com/nanaoniiiii/DroidDeck/commit/f51233c), GPL-3.0. The companion integration patch targets that revision. The DAPLink transport follows the local DroidDeck STM32 prototype device/interface selection; the new authenticated transport does not reuse its private-file keys or require access to another app sandbox.

## Verification (2026-12-15)

- Sunshine release: 315 unit tests, 0 failures; lint and universal/ABI APK packaging passed. Actual loopback peer TCP tests verified token rejection, bilingual UTF-8 text/clipboard transfers, and DAP callback enable/revoke. Kotlin and Python reference peers interoperated with the actual Kotlin server.
- The DroidDeck companion patch applied cleanly to a detached f51233c checkout. The **full Android Kotlin compilation** passed with the repository's skipRust flag, after fetching required Maven dependencies:

  `gradlew.bat :app:compileDebugKotlin -PskipRust=true --no-configuration-cache --console=plain --max-workers=2 -x :app:buildVkBridgeServer -x :app:stageRuntimeAssets -x :app:stageSessionScripts -x :app:stageShortcuts`

  This verifies the real SessionActivity, InputSettingsPage, Wayland input and SessionClipboard component interfaces against the full source tree. It does not produce a complete DroidDeck APK; native Rust/runtime components were intentionally excluded and the host lacks rustup. No original DroidDeck working tree was modified.
- Integration of Sunshine audio, startup recovery, experimental defaults and this USB branch passed 319 release tests, lint, APK assembly and signature verification in a separate local integration worktree.
- Xiaomi M098FE (Android 17): startup defaults for USB management, global controller, and high refresh were OFF. Android detected Horco CMSIS-DAP (faed:4874) and a YJX-CHIP USB receiver (a8a5:2255) exposing mouse and keyboard input devices. After granting access to the exact Horco device, Sunshine read the real firmware string `V208 v0.1` via DAP_Info; no flash, erase, or target writes were performed.
- The OTG hub repeatedly disconnected and re-enumerated during testing, invalidating per-connection permission. Wrong-token rejection was confirmed through the real phone peer; a text acknowledgement was received, but UI delivery was not independently verified. DAP peer forwarding returned no payload during this unstable connection. Physical keyboard/touchpad forwarding to a secondary display and the installed DroidDeck companion are still unverified.
- Optional USB host declaration, service lookup fallback and unsigned 16-bit VID/PID normalization were added. The combined Sunshine integration build subsequently passed 321 unit tests, lint, and release APK assembly.

- Samsung Tab S8+ SM-X806C: the existing independent DroidDeck DAPLink Bridge (local.nana.s8dapbridge) held the USB default association. After temporarily disabling that helper (without uninstalling or deleting its data), the integrated Sunshine APK installed over the existing version. The Horco device was detected and authorized, and direct read returned V208 v0.1. Through an authenticated local TCP session forwarded over wireless ADB, the physical DAP_Info request was rejected before DAP authorization (-1), returned 12 bytes and V208 v0.1 after authorization, and a wrong token was rejected. Synthetic bilingual TEXT and CLIPBOARD each returned ACK 0 and were displayed exactly in Sunshine; both staged transfers were discarded without replacing the user's original clipboard. Test forwarding was removed. This does not verify the installed DroidDeck companion or physical input routed to an active secondary desktop.

- DroidDeck installed on the Tab S8+ reported 0.8.0085, source commit 4e33cc20ea84b83ff79d5a64880a5be3b4a4923a. The separate [4e33cc2 companion patch](../tools/droiddeck-peer/droiddeck-4e33cc2.patch) adapts the changed Input Settings home without touching other settings. Full Kotlin/Java compilation and debug APK assembly passed against that exact source. For a local side-by-side QA APK only, the 319 asset/native-library entries from the matching installed APK were reused byte-for-byte; alignment, test signing, package identity (com.droiddeck.launcher.sunshinepeer) and presence of the compiled peer classes were verified. The official APK uses a different certificate and was not replaced. The parallel QA package has not been installed or launched yet because Tab S8 wireless ADB is unreachable. Actual guest IME text delivery, guest clipboard and physical key/touchpad mapping are still pending; do not treat the earlier Sunshine-side staged text test as a guest test.
