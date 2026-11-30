"""MaixPy v4 compatible `maix.display` module streaming to phone screen + MaixVision Web IDE."""
from maix import _bridge, image


def send_to_maixvision(img):
    if isinstance(img, image.Image):
        _bridge.get_display().sendToMaixVision(img.handle)


def set_trans_image_quality(quality=85):
    _bridge.get_display().setTransImageQuality(int(quality))


class Display:
    def __init__(self, width=-1, height=-1, fmt=image.Format.FMT_RGB888, device="", open=True):
        self._disp = _bridge.get_display()
        self._w = int(width)
        self._h = int(height)
        self._opened = bool(open)

    def show(self, img, fit=image.Fit.FIT_CONTAIN):
        if not self._opened or img is None:
            return
        if not isinstance(img, image.Image):
            raise TypeError("Display.show expects maix.image.Image")
        self._disp.showImage(img.handle)

    def width(self):
        return self._w if self._w > 0 else int(self._disp.getDisplayWidth())

    def height(self):
        return self._h if self._h > 0 else int(self._disp.getDisplayHeight())

    def is_opened(self):
        return self._opened

    def close(self):
        self._opened = False
