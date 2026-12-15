# USB management (opt-in)

Open **Settings > Experimental > Developer Options > USB Management**. Nothing is enumerated, authorized, or forwarded at installation. Turning the switch off removes the control surface and closes the peer session. An explicitly paired local session has no elapsed-time limit. Leaving Settings, switching apps or backgrounding Sunshine does not revoke the pairing or its explicitly granted DAPLink forwarding while the Sunshine service/process remains running. Closing the session, disabling USB management, or stopping Sunshine invalidates the token and clears staged data. DAPLink authorization binds to the current physical attachment and is separately revoked on USB disconnect, replacement or system USB permission loss. A fresh connection requires explicit DAP authorization again; Android USB grants themselves are system-managed. No background clipboard reads or writes occur, and no pairing token or transfer is persisted across process termination.

## Sunshine Android input

Open a Sunshine secondary desktop, then use the USB Management touchpad on a *different display*. Tap the control area to focus it. This ports the DroidDeck GPL-3.0 touchpad gesture implementation and GuestKeys, Evdev and PC-key scan fallback, retaining recognized Android keys and modifiers. The focused view routes supported gestures, matching physical USB mouse/touchpad input and mapped hardware keyboard events to the active secondary display. USB identity must match a currently attached vendor/product pair; virtual and Bluetooth-only devices are not forwarded. This is not global input interception and deliberately does not reinject events into the same or primary display. Ordinary Moonlight input is unchanged.

## DroidDeck reference peer

On the USB Management page, explicitly open a long-lived peer session. It listens only on Android loopback with a random session token that stays valid until explicit closure or Sunshine shutdown; it does not expire every two minutes. For a DroidDeck guest on the **same Android device**, use the shown device port from the guest if its environment shares Android loopback. For a computer already authorized for **USB ADB**, forward a chosen local port to that device port and run the reference client on that computer:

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

Connect the lab's Horco CMSIS-DAP v2 device (faed:4874) via OTG. The **Read firmware version** button requests Android USB permission if needed. To use the same hardware via the reference peer, open a peer session and separately confirm **Authorize DAPLink for this peer**. This allows explicit bounded standard CMSIS-DAP transactions only against that selected physical device/interface. It does not automatically flash, erase, or execute a command. Do not authorize an untrusted peer. Raw command and reply packets can be exchanged by `python tools/usb_peer.py LOCAL_PORT dap < command.bin > reply.bin`. Input is capped at the USB packet size and vendor/nested-command opcodes are not forwarded. Revoking permission in the UI, disconnecting/replacing the probe, closing the peer session, disabling USB management or stopping Sunshine prevents new transfers. An in-flight USB transaction is bounded by its timeout and releases the interface; results from a revoked/replaced grant are not returned. The pairing token remains valid for text/clipboard after DAP-only revocation, and the user can reauthorize a newly attached probe. Clipboard offers and acceptance remain explicit one-shot actions; indefinite peer authorization does not monitor the clipboard in the background.

This replaces the DroidDeck-specific encrypted private-file mailbox with a locally paired reference transport; its private guest mailbox clients are not wire-compatible without an adapter.


## Generic USB enumeration and scoped forwarding

The USB management view enumerates Android's attached USB devices even before a peer is opened. Metadata includes VID/PID, product/manufacturer, current attachment identity, and supported endpoints; no serial strings or device contents are read during enumeration. After opening the authenticated loopback session, the user separately confirms each device and grants Android USB permission if needed. Each grant is tied to the current attachment and session, survives backgrounding, and is revoked on detach, permission loss, explicit revocation, or session closure.

As in [Foundation Sunshine's remote USB bridge](https://github.com/AlkaidLab/foundation-sunshine/blob/master/src/remote_usb/loopback_usbip_bridge.h), the device metadata/control plane, transport, and local import are separate. Its [virtual USB device model](https://github.com/AlkaidLab/foundation-sunshine/blob/master/src/virtual_usb/device.h) separates descriptors and endpoint data from the bus transport, and its [host controller](https://github.com/AlkaidLab/foundation-sunshine/blob/master/src/remote_usb/remote_usb_host_controller.h) uses usbip-win2 for Windows imports. The Sunshine Android implementation similarly separates descriptors, scoped grants, and bounded endpoint I/O. It does **not** impersonate a USB host controller or claim USB/IP wire compatibility: on the tested Tab S8+ kernel, CONFIG_USBIP_CORE is disabled and no VHCI importer exists. Unmodified DroidDeck shares the Android kernel, so a native virtual USB bus cannot be created just by an app or Shizuku. A kernel/driver-capable importer is needed for native lsusb/libusb visibility. The direct reference client works from guest userspace without modifying DroidDeck or the kernel.

From the same Android/Linux guest, with the Sunshine reference CLI available, use:

~~~sh
python3 usb_peer.py DEVICE_PORT usb-list
python3 usb_peer.py DEVICE_PORT usb-descriptor --device-id ID --device-name /dev/bus/usb/BUS/DEV
python3 usb_peer.py DEVICE_PORT usb-in --device-id ID --device-name /dev/bus/usb/BUS/DEV --interface ID --endpoint 0x81 --length 64 > received.bin
~~~

Use the exact current identity, interface and endpoint reported by usb-list, not the example numbers. The CLI prompts for the session token. Descriptor reads return only the 18-byte standard device descriptor, and require explicit Android permission and peer grant. The transfer payload is limited to 1..4096 bytes; bulk and interrupt endpoints only, with a bounded request wait. Unsupported interfaces and busy kernel drivers fail safely. No forced claims, vendor control requests, isochronous transfers, network/storage/HID interception, or auto-export. The Horco DAPLink retains its separate existing policy and commands. Other device classes may be enumerated without forwarding them. The raw transport is not an automatic serial/debug driver; sending endpoint data can alter a device, so only granted trusted peers may send it.
## Source and licensing

TouchpadGestures, PointerGestures, TouchTiming, GuestKeys and EvdevKeys are adapted from [DroidDeck f51233c](https://github.com/nanaoniiiii/DroidDeck/commit/f51233c), GPL-3.0. The companion integration patch targets that revision. The DAPLink transport follows the local DroidDeck STM32 prototype device/interface selection; the new authenticated transport does not reuse its private-file keys or require access to another app sandbox.
