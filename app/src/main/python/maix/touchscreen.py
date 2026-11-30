"""MaixPy v4 compatible `maix.touchscreen` module."""
from maix import _bridge


class TouchScreen:
    def __init__(self, device="", open=True):
        self._disp = _bridge.get_display()
        self._opened = bool(open)

    def read(self):
        if not self._opened:
            return (0, 0, False)
        arr = self._disp.readTouch()
        return (int(arr[0]), int(arr[1]), bool(int(arr[2]) != 0))

    def read0(self):
        return self.read()

    def available(self):
        return self._opened

    def close(self):
        self._opened = False
