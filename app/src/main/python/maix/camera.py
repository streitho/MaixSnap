"""MaixPy v4 compatible `maix.camera` module backed by Android Camera2."""
from maix import _bridge, image


def list_devices():
    return [str(d) for d in _bridge.get_camera().listDevices()]


class Camera:
    def __init__(
        self,
        width=640,
        height=480,
        fmt=image.Format.FMT_RGB888,
        device="",
        fps=30,
        buff_num=3,
        open=True,
        raw=False,
    ):
        self._cam = _bridge.get_camera()
        self._width = int(width) if int(width) > 0 else 640
        self._height = int(height) if int(height) > 0 else 480
        self._fmt = int(fmt)
        self._device = str(device) if device else ""
        self._fps = int(fps) if int(fps) > 0 else 30
        if open:
            self.open()

    def open(self):
        return bool(self._cam.open(self._width, self._height, self._fmt, self._device, self._fps))

    def read(self, block=True, block_ms=1000):
        handle = int(self._cam.read(bool(block), int(block_ms)))
        if handle < 0:
            return None
        return image.Image(_handle=handle)

    def width(self):
        return int(self._cam.width())

    def height(self):
        return int(self._cam.height())

    def format(self):
        return int(self._cam.format())

    def is_opened(self):
        return bool(self._cam.isOpened())

    def hmirror(self, en=True):
        self._cam.setHMirror(bool(en))

    def vflip(self, en=True):
        self._cam.setVFlip(bool(en))

    def exposure(self, value=0):
        self._cam.setExposure(int(value))

    def gain(self, value=0):
        self._cam.setGain(int(value))

    def close(self):
        self._cam.close()
