"""Compare a 216-byte STM32F407 flash image through Sunshine's authorized CMSIS-DAP peer.
No target memory write, halt, reset, erase, or flash programming command. The probe
is exclusively used for the duration of the check; DP/AP setup writes are necessary
for memory reads. Do not run concurrently with another debugger.
"""
import argparse
import getpass
import hashlib
import json
import struct
import time
from pathlib import Path

from usb_peer import exchange

FLASH_START = 0x08000000
IMAGE_LENGTH = 216
CPUID = 0xE000ED00
DHCSR = 0xE000EDF0
DBGMCU_IDCODE = 0xE0042000


class ReadOnlyDap:
    def __init__(self, request):
        self.request = request
        self.connected = False

    def command(self, opcode, data=b''):
        response = self.request(bytes([opcode]) + data)
        if not response or response[0] != opcode:
            raise RuntimeError(f'invalid DAP response to {opcode:#x}')
        return response[1:]

    def status(self, opcode, data=b''):
        if self.command(opcode, data)[:1] != b'\x00':
            raise RuntimeError(f'DAP command {opcode:#x} failed')

    def transfer(self, request, value=None):
        payload = bytes([0, 1, request])
        if value is not None:
            payload += struct.pack('<I', value)
        response = self.command(0x05, payload)
        if len(response) < 2 or response[0] != 1 or response[1] != 1:
            raise RuntimeError(f'DAP register transfer {request:#x} failed ({response[:2].hex()})')
        if request & 2:
            if len(response) < 6:
                raise RuntimeError('missing DAP read data')
            return struct.unpack_from('<I', response, 2)[0]
        return None

    def dp_read(self, address):
        return self.transfer(address | 2)

    def dp_write(self, address, value):
        self.transfer(address, value)

    def ap_read(self, address):
        return self.transfer(address | 3)

    def ap_write(self, address, value):
        self.transfer(address | 1, value)

    def attach(self):
        if self.command(0x02, b'\x01')[:1] != b'\x01':
            raise RuntimeError('probe did not select SWD')
        self.connected = True
        self.status(0x11, struct.pack('<I', 500_000))
        self.status(0x04, struct.pack('<BHH', 0, 100, 0))
        self.status(0x13, b'\x00')
        # SWD link initialization only; does not manipulate target nRESET.
        self.status(0x12, b'\x38' + b'\xff' * 7)
        self.status(0x12, b'\x10\x9e\xe7')
        self.status(0x12, b'\x40' + b'\xff' * 7 + b'\x00')
        self.dpidr = self.dp_read(0)
        self.dp_write(8, 0)
        previous = self.dp_read(4)
        self.power_requests = previous & 0x50000000
        self.dp_write(4, self.power_requests | 0x50000000)
        for _ in range(20):
            if self.dp_read(4) & 0xA0000000 == 0xA0000000:
                break
            time.sleep(.025)
        else:
            raise RuntimeError('debug access power request not acknowledged')
        self.dp_write(8, 0xF0)
        self.apidr = self.ap_read(12)
        if ((self.apidr >> 13) & 0xF) != 8:
            raise RuntimeError('AP0 not a memory access port')
        self.dp_write(8, 0)
        self.old_csw = self.ap_read(0)
        self.ap_write(0, (self.old_csw & ~0x37) | 0x02)

    def read_word(self, address):
        if address & 3 or not (FLASH_START <= address < FLASH_START + IMAGE_LENGTH or address in (CPUID, DHCSR, DBGMCU_IDCODE)):
            raise ValueError('address not in the narrow comparison allowlist')
        self.ap_write(4, address)
        return self.ap_read(12)

    def inspect(self):
        cpuid = self.read_word(CPUID)
        chipid = self.read_word(DBGMCU_IDCODE)
        if (cpuid >> 4) & 0xFFF != 0xC24 or chipid & 0xFFF != 0x413:
            raise RuntimeError('connected target is not the expected STM32F405/407 Cortex-M4 family')
        before = self.read_word(DHCSR)
        image = b''.join(struct.pack('<I', self.read_word(a)) for a in range(FLASH_START, FLASH_START + IMAGE_LENGTH, 4))
        after = self.read_word(DHCSR)
        return {'dpidr': f'{self.dpidr:08x}', 'apidr': f'{self.apidr:08x}', 'cpuid': f'{cpuid:08x}', 'dbgmcu_idcode': f'{chipid:08x}', 'halted_before': bool(before & (1 << 17)), 'halted_after': bool(after & (1 << 17)), 'bytes_read': len(image), 'sha256': hashlib.sha256(image).hexdigest()}

    def close(self):
        if self.connected:
            # Restore AP transfer mode and debug power requests where available.
            try:
                if hasattr(self, 'old_csw'):
                    self.dp_write(8, 0)
                    self.ap_write(0, self.old_csw)
                if hasattr(self, 'power_requests'):
                    self.dp_write(8, 0)
                    self.dp_write(4, self.power_requests)
            finally:
                self.status(0x03)
                self.connected = False


def inspect(request):
    dap = ReadOnlyDap(request)
    try:
        dap.attach()
        return dap.inspect()
    finally:
        dap.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('port', type=int)
    parser.add_argument('--candidate', type=Path, help='local 216-byte known image to compare')
    parser.add_argument('--sha256', help='known SHA-256 of the 216-byte candidate')
    args = parser.parse_args()
    reference = args.sha256
    if args.candidate:
        data = args.candidate.read_bytes()
        if len(data) != IMAGE_LENGTH:
            parser.error('candidate must contain exactly 216 bytes')
        reference = hashlib.sha256(data).hexdigest()
    if reference and (len(reference) != 64 or any(c not in '0123456789abcdef' for c in reference.lower())):
        parser.error('invalid SHA-256')
    token = getpass.getpass('Sunshine pairing token: ')
    result = inspect(lambda payload: exchange(args.port, token, 4, payload))
    if reference:
        result['candidate_match'] = result['sha256'] == reference.lower()
    print(json.dumps(result, indent=2))


if __name__ == '__main__':
    main()
