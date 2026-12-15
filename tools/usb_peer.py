"""Sunshine local USB peer: explicit authorization; uses stdin/stdout, never OS clipboard."""
import argparse
import getpass
import json
import re
import socket
import struct
import sys


def exchange(port, token, mode, payload=b""):
    if len(token) != 32 or any(c not in "0123456789abcdef" for c in token):
        raise ValueError("invalid pairing token")
    if len(payload) > 65536:
        raise ValueError("64 KiB payload limit")
    with socket.create_connection(("127.0.0.1", port), timeout=5) as sock:
        sock.sendall(token.encode("ascii") + struct.pack(">BI", mode, len(payload)) + payload)
        with sock.makefile("rb") as stream:
            header = stream.read(4)
            if len(header) != 4:
                raise ConnectionError("pairing refused or session closed")
            size = struct.unpack(">i", header)[0]
            if size < 0:
                raise RuntimeError("transfer denied, unavailable, or not yet accepted")
            if size > 65536:
                raise RuntimeError("invalid response length")
            value = stream.read(size)
            if len(value) != size:
                raise ConnectionError("incomplete transfer")
            return value


def identity(device_id, device_name):
    if not isinstance(device_id, int) or not 0 <= device_id <= 0x7fffffff:
        raise ValueError("device ID must match usb-list")
    if not device_name or not re.fullmatch(r"/dev/bus/usb/[0-9]+/[0-9]+", device_name):
        raise ValueError("device name must match usb-list")
    name = device_name.encode("ascii")
    if len(name) > 256:
        raise ValueError("device name too long")
    return struct.pack(">iH", device_id, len(name)) + name


def transfer_payload(device_id, device_name, iface, endpoint, length, data=b""):
    if not isinstance(iface, int) or not 0 <= iface <= 255:
        raise ValueError("interface ID must match usb-list")
    if not isinstance(endpoint, int) or not 0 <= endpoint <= 255 or endpoint & 0x70 or not endpoint & 15:
        raise ValueError("invalid USB endpoint address")
    if not isinstance(length, int) or not 1 <= length <= 4096:
        raise ValueError("transfer length must be 1..4096")
    if endpoint & 0x80:
        if data:
            raise ValueError("IN requests do not contain a data payload")
    elif len(data) != length:
        raise ValueError("OUT payload size does not match length")
    return identity(device_id, device_name) + struct.pack(">BBH", iface, endpoint, length) + data


def transfer_result(value, requested, is_in):
    if len(value) < 2:
        raise ValueError("missing transferred byte count")
    count = struct.unpack_from(">H", value)[0]
    if count > requested or len(value) != 2 + (count if is_in else 0):
        raise ValueError("invalid USB transfer response")
    return count, value[2:]


def serial_pty(port, token, payload, configured=False):
    """Expose an authenticated CDC byte stream as one POSIX PTY."""
    import os
    import pty
    import select
    import tty

    if not re.fullmatch(r"[0-9a-f]{32}", token):
        raise ValueError("invalid pairing token")
    with socket.create_connection(("127.0.0.1", port), timeout=5) as sock, sock.makefile("rb") as stream:
        sock.sendall(token.encode("ascii") + struct.pack(">BI", 9, len(payload)) + payload)

        def count():
            value = stream.read(4)
            if len(value) != 4:
                raise ConnectionError("serial session closed")
            return struct.unpack(">i", value)[0]

        if count() != 0:
            if configured:
                raise RuntimeError("serial session refused or exact CDC line coding could not be verified")
            raise RuntimeError("serial session refused (permission, unsupported CDC device, or busy)")
        master, slave = pty.openpty()
        try:
            tty.setraw(slave)
            print(os.ttyname(slave), flush=True)
            while True:
                ready, _, _ = select.select([master], [], [], 0.05)
                if ready:
                    data = os.read(master, 4096)
                    sent = 0
                    while sent < len(data):
                        chunk = data[sent:]
                        sock.sendall(struct.pack(">BH", 2, len(chunk)) + chunk)
                        n = count()
                        if not 0 < n <= len(chunk):
                            raise RuntimeError("USB serial write failed")
                        sent += n
                sock.sendall(struct.pack(">BH", 1, 4096))
                n = count()
                if not 0 <= n <= 4096:
                    raise RuntimeError("USB serial read failed")
                if n:
                    data = stream.read(n)
                    if len(data) != n:
                        raise ConnectionError("incomplete USB serial read")
                    pending = memoryview(data)
                    while pending:
                        if not select.select([], [master], [], 1)[1]:
                            raise RuntimeError("PTY reader stopped consuming bytes")
                        pending = pending[os.write(master, pending):]
        finally:
            try:
                sock.sendall(b"\x00")
            except OSError:
                pass
            os.close(master)
            os.close(slave)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("port", type=int)
    parser.add_argument("command", choices=["text", "clipboard-send", "clipboard-read", "dap", "text-read",
                                           "usb-list", "usb-in", "usb-out", "usb-descriptor", "usb-serial-pty"])
    parser.add_argument("--device-id", type=int)
    parser.add_argument("--device-name")
    parser.add_argument("--interface", type=lambda v: int(v, 0))
    parser.add_argument("--endpoint", type=lambda v: int(v, 0))
    parser.add_argument("--length", type=int)
    parser.add_argument("--baud", type=int, choices=[2400, 4800, 9600, 19200, 38400, 57600,
                                                     115200, 230400, 460800, 921600])
    parser.add_argument("--data-bits", type=int, choices=[7, 8])
    parser.add_argument("--parity", choices=["none", "odd", "even"])
    parser.add_argument("--stop-bits", type=int, choices=[1, 2])
    args = parser.parse_args()
    mode = {"text": 1, "clipboard-send": 2, "clipboard-read": 3, "dap": 4, "text-read": 5,
            "usb-list": 6, "usb-in": 7, "usb-out": 7, "usb-descriptor": 8, "usb-serial-pty": 9}[args.command]
    try:
        coding_option = any(v is not None for v in (args.baud, args.data_bits, args.parity, args.stop_bits))
        if coding_option and (mode != 9 or args.baud is None):
            raise ValueError("serial line coding requires usb-serial-pty and an explicit --baud")
        token = getpass.getpass("Sunshine pairing token: ")
        if mode == 9:
            payload = identity(args.device_id, args.device_name)
            if coding_option:
                payload += struct.pack("<IBBB", args.baud, 2 if args.stop_bits == 2 else 0,
                                       {"none": 0, "odd": 1, "even": 2}[args.parity or "none"],
                                       args.data_bits or 8)
            serial_pty(args.port, token, payload, configured=coding_option)
        elif mode == 7:
            direction_in = args.command == "usb-in"
            if args.endpoint is None or bool(args.endpoint & 0x80) != direction_in:
                raise ValueError("endpoint direction must match the command")
            data = b"" if direction_in else sys.stdin.buffer.read(4097)
            length = args.length if direction_in else len(data)
            if not direction_in and args.length is not None and args.length != len(data):
                raise ValueError("OUT payload size does not match --length")
            payload = transfer_payload(args.device_id, args.device_name, args.interface,
                                       args.endpoint, length, data)
            result = exchange(args.port, token, mode, payload)
            count, data = transfer_result(result, length, direction_in)
            if direction_in:
                sys.stdout.buffer.write(data)
            else:
                print(count)
        elif mode == 8:
            result = exchange(args.port, token, mode, identity(args.device_id, args.device_name))
            if len(result) != 18 or result[0] != 18 or result[1] != 1:
                raise ValueError("invalid USB device descriptor")
            print(json.dumps({
                "vendorId": int.from_bytes(result[8:10], "little"),
                "productId": int.from_bytes(result[10:12], "little"),
                "deviceClass": result[4],
                "deviceSubclass": result[5],
                "deviceProtocol": result[6],
                "maxPacketSize0": result[7],
                "numConfigurations": result[17]
            }, indent=2))
        else:
            payload = b"" if mode in (3, 5, 6) else sys.stdin.buffer.read(1025 if mode == 4 else 65537)
            result = exchange(args.port, token, mode, payload)
            if mode in (3, 4, 5):
                sys.stdout.buffer.write(result)
            elif mode == 6:
                print(json.dumps(json.loads(result.decode("utf-8")), ensure_ascii=False, indent=2))
    except (ValueError, RuntimeError, OSError) as exc:
        parser.exit(1, f"Sunshine USB: {exc}\n")


if __name__ == "__main__":
    main()
