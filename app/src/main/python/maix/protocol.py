"""MaixPy v4 compatible `maix.protocol` module (0xAA 0xCA 0xAC 0xBB framing + CRC16_IBM)."""
import struct

HEADER = b"\xAA\xCA\xAC\xBB"

FLAG_IS_RESP = 0x80
FLAG_RESP_OK = 0x40


def crc16_ibm(data: bytes) -> int:
    crc = 0xFFFF
    for b in data:
        crc ^= b
        for _ in range(8):
            crc = ((crc >> 1) ^ 0xA001) if (crc & 1) else (crc >> 1)
    return crc & 0xFFFF


class MSG:
    def __init__(self, cmd=0, body=b"", flags=0):
        self.cmd = int(cmd)
        self.body = bytes(body) if not isinstance(body, str) else body.encode("utf-8")
        self.flags = int(flags)

    def encode(self) -> bytes:
        return encode(self.cmd, self.body, self.flags)

    def __repr__(self):
        return f"MSG(cmd=0x{self.cmd:02X}, flags=0x{self.flags:02X}, len={len(self.body)})"


def encode(cmd: int, body: bytes = b"", flags: int = 0) -> bytes:
    if isinstance(body, str):
        body = body.encode("utf-8")
    payload_len = 2 + len(body) + 2
    pkt = HEADER + struct.pack("<IBB", payload_len, flags & 0xFF, cmd & 0xFF) + body
    crc = crc16_ibm(pkt)
    return pkt + struct.pack("<H", crc)


def decode(buf: bytes):
    idx = buf.find(HEADER)
    if idx < 0 or len(buf) - idx < 12:
        return None
    payload_len = struct.unpack_from("<I", buf, idx + 4)[0]
    total_len = 8 + payload_len
    if len(buf) - idx < total_len:
        return None
    frame = buf[idx : idx + total_len]
    expected_crc = struct.unpack_from("<H", frame, total_len - 2)[0]
    if crc16_ibm(frame[:-2]) != expected_crc:
        return None
    flags = frame[8]
    cmd = frame[9]
    body = frame[10 : total_len - 2]
    return MSG(cmd=cmd, body=body, flags=flags)
