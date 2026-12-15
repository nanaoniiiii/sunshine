"""DroidDeck reference peer: explicit local/ADB tunnel; uses stdin/stdout, never OS clipboard."""
import argparse
import getpass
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
                raise RuntimeError("no transfer available or pending transfer not yet accepted")
            if size > 65536:
                raise RuntimeError("invalid response length")
            value = stream.read(size)
            if len(value) != size:
                raise ConnectionError("incomplete transfer")
            return value

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("port", type=int)
    parser.add_argument("command", choices=["text", "clipboard-send", "clipboard-read", "dap", "text-read"])
    args = parser.parse_args()
    mode = {"text": 1, "clipboard-send": 2, "clipboard-read": 3, "dap": 4, "text-read": 5}[args.command]
    token = getpass.getpass("Sunshine pairing token: ")
    data = b"" if mode in (3, 5) else sys.stdin.buffer.read(1025 if mode == 4 else 65537)
    result = exchange(args.port, token, mode, data)
    if mode in (3, 4, 5):
        sys.stdout.buffer.write(result)

if __name__ == "__main__":
    main()
