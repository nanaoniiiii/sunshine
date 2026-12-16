import importlib.util
import pathlib
import struct
import socket
import threading
import unittest

spec = importlib.util.spec_from_file_location(
    "usb_peer", pathlib.Path(__file__).resolve().parents[1] / "usb_peer.py")
usb_peer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(usb_peer)


class UsbPeerProtocolTest(unittest.TestCase):
    def test_plain_loopback_frame_has_no_token(self):
        received = []
        with socket.socket() as server:
            server.bind(("127.0.0.1", 0))
            server.listen(1)
            server.settimeout(3)
            def serve():
                with server.accept()[0] as peer, peer.makefile("rb") as inp:
                    received.append(inp.read(5))
                    peer.sendall(struct.pack(">i", 2) + b"[]")
            worker = threading.Thread(target=serve, daemon=True)
            worker.start()
            self.assertEqual(b"[]", usb_peer.exchange(server.getsockname()[1], 6))
            worker.join(3)
            self.assertEqual([struct.pack(">BI", 6, 0)], received)

    def test_identity(self):
        name = "/dev/bus/usb/002/109"
        self.assertEqual(usb_peer.identity(123, name),
                         struct.pack(">iH", 123, len(name)) + name.encode())
        for invalid in (None, "/tmp/abc", "/dev/bus/usb/../123"):
            with self.assertRaises(ValueError):
                usb_peer.identity(123, invalid)

    def test_transfer_in_out(self):
        name = "/dev/bus/usb/002/109"
        prefix = usb_peer.identity(123, name)
        self.assertEqual(usb_peer.transfer_payload(123, name, 0, 0x81, 64),
                         prefix + struct.pack(">BBH", 0, 0x81, 64))
        self.assertEqual(usb_peer.transfer_payload(123, name, 2, 2, 2, b"xy"),
                         prefix + struct.pack(">BBH", 2, 2, 2) + b"xy")
        self.assertEqual(usb_peer.transfer_result(b"\x00\x02ab", 64, True), (2, b"ab"))
        self.assertEqual(usb_peer.transfer_result(b"\x00\x02", 2, False), (2, b""))

    def test_invalid_requests_and_responses(self):
        name = "/dev/bus/usb/002/109"
        for interface, endpoint, count, data in (
            (0, 0, 5, b""), (0, 0x91, 5, b""), (0, 0x81, 4097, b""),
            (0, 0x81, 2, b"ab"), (0, 2, 2, b"x"), (256, 0x81, 2, b"")):
            with self.assertRaises(ValueError):
                usb_peer.transfer_payload(123, name, interface, endpoint, count, data)
        for value in (b"", b"\x00\x03ab", b"\x00\x04abcd"):
            with self.assertRaises(ValueError):
                usb_peer.transfer_result(value, 2, True)


if __name__ == "__main__":
    unittest.main()