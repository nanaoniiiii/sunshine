import hashlib
import struct
import sys
import unittest
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import stm32_readonly as s


class Probe:
    def __init__(self, chip=0x413):
        self.selected = 0
        self.tar = 0
        self.csw = 0x23000052
        self.power = 0
        self.requests = []
        self.image = bytes(range(216))
        self.chip = chip
        self.memory_reads = []

    def __call__(self, p):
        self.requests.append(p)
        op = p[0]
        if op == 2:
            return bytes([2, 1])
        if op != 5:
            return bytes([op, 0])
        request = p[3]
        addr = request & 12
        ap, read = bool(request & 1), bool(request & 2)
        result = None
        if read:
            if not ap:
                result = 0x2BA01477 if addr == 0 else self.power | 0xA0000000
            elif self.selected == 0xF0:
                result = 0x24770011
            elif addr == 0:
                result = self.csw
            elif addr == 12:
                self.memory_reads.append(self.tar)
                result = {s.CPUID: 0x410FC241, s.DBGMCU_IDCODE: self.chip, s.DHCSR: 0}.get(self.tar)
                if result is None:
                    off = self.tar - s.FLASH_START
                    result = struct.unpack_from('<I', self.image, off)[0]
        else:
            value = struct.unpack_from('<I', p, 4)[0]
            if not ap:
                if addr == 4:
                    self.power = value
                elif addr == 8:
                    self.selected = value
            elif addr == 0:
                self.csw = value
            elif addr == 4:
                self.tar = value
            else:
                raise AssertionError('unexpected AP write to DRW/target')
        return bytes([5, 1, 1]) + (struct.pack('<I', result) if result is not None else b'')


class TestReadOnly(unittest.TestCase):
    def test_expected_candidate(self):
        p = Probe()
        result = s.inspect(p)
        self.assertEqual(result['sha256'], hashlib.sha256(p.image).hexdigest())
        self.assertFalse(result['halted_before'])
        self.assertFalse(result['halted_after'])
        self.assertEqual(result['bytes_read'], 216)
        self.assertEqual(p.requests[-1], b'\x03')
        self.assertEqual(p.power, 0)
        self.assertEqual(p.csw, 0x23000052)
        self.assertEqual([x for x in p.memory_reads if x >= s.FLASH_START and x < s.FLASH_START + 216], list(range(s.FLASH_START, s.FLASH_START + 216, 4)))

    def test_wrong_target_never_reads_flash(self):
        p = Probe(0x999)
        with self.assertRaisesRegex(RuntimeError, 'expected STM32'):
            s.inspect(p)
        self.assertEqual(p.memory_reads, [s.CPUID, s.DBGMCU_IDCODE])
        self.assertEqual(p.requests[-1], b'\x03')

    def test_address_restriction(self):
        dap = s.ReadOnlyDap(None)
        for addr in (0x20000000, 0xE000EDFC, s.FLASH_START + 216, s.FLASH_START + 1):
            with self.assertRaises(ValueError):
                dap.read_word(addr)


if __name__ == '__main__':
    unittest.main()
