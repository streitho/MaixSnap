"""MaixPy v4 compatible `maix.uart` module backed by Android USB-OTG Serial."""
from maix import _bridge

PARITY_NONE = 0
PARITY_ODD = 1
PARITY_EVEN = 2

STOPBITS_ONE = 1
STOPBITS_TWO = 2

BITS_5 = 5
BITS_6 = 6
BITS_7 = 7
BITS_8 = 8


def list_devices():
    return [str(d) for d in _bridge.get_uart().listDevices()]


class UART:
    def __init__(self, device="/dev/ttyUSB0", baudrate=115200, bits=BITS_8, parity=PARITY_NONE, stopbits=STOPBITS_ONE):
        self._uart = _bridge.get_uart()
        self.device = str(device)
        self.baudrate = int(baudrate)
        self._uart.open(int(baudrate), int(bits), int(stopbits), int(parity))

    def write(self, data):
        if isinstance(data, str):
            data = data.encode("utf-8")
        return int(self._uart.write(bytes(data)))

    def write_str(self, s):
        return self.write(str(s).encode("utf-8"))

    def read(self, length=256, timeout=100):
        raw = self._uart.read(int(length), int(timeout))
        return bytes(raw)

    def readline(self, timeout=200):
        return self.read(256, timeout)

    def is_opened(self):
        return bool(self._uart.isOpened())

    def close(self):
        self._uart.close()
