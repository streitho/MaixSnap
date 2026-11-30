"""
MaixPy v4 compatible `maix.image` module backed by native Android Bitmap & Canvas operations.
"""
from maix import _bridge


class Format:
    FMT_RGB888 = 0
    FMT_BGR888 = 1
    FMT_RGBA8888 = 2
    FMT_BGRA8888 = 3
    FMT_GRAYSCALE = 4
    FMT_JPEG = 5


class Fit:
    FIT_FILL = 0
    FIT_CONTAIN = 1
    FIT_COVER = 2


class Color:
    def __init__(self, r=255, g=255, b=255, a=255):
        self.r = int(r)
        self.g = int(g)
        self.b = int(b)
        self.a = int(a)

    @classmethod
    def from_rgb(cls, r, g, b):
        return cls(r, g, b, 255)

    @classmethod
    def from_rgba(cls, r, g, b, a=255):
        return cls(r, g, b, a)

    @classmethod
    def from_gray(cls, v):
        return cls(v, v, v, 255)

    def to_rgba(self):
        return (self.r, self.g, self.b, self.a)

    def __repr__(self):
        return f"Color({self.r}, {self.g}, {self.b}, {self.a})"


COLOR_RED = Color(255, 45, 45)
COLOR_GREEN = Color(45, 235, 95)
COLOR_BLUE = Color(45, 135, 255)
COLOR_WHITE = Color(255, 255, 255)
COLOR_BLACK = Color(0, 0, 0)
COLOR_YELLOW = Color(255, 225, 40)
COLOR_ORANGE = Color(255, 145, 30)
COLOR_PURPLE = Color(190, 75, 255)
COLOR_GRAY = Color(140, 140, 140)
COLOR_CYAN = Color(40, 235, 235)


def _unpack_color(color):
    if isinstance(color, Color):
        return color.r, color.g, color.b, color.a
    if isinstance(color, (tuple, list)):
        if len(color) >= 4:
            return int(color[0]), int(color[1]), int(color[2]), int(color[3])
        if len(color) == 3:
            return int(color[0]), int(color[1]), int(color[2]), 255
        if len(color) == 1:
            v = int(color[0])
            return v, v, v, 255
    return 255, 255, 255, 255


class Blob:
    def __init__(self, x, y, w, h, cx, cy, pixels, area, code):
        self._x = int(x)
        self._y = int(y)
        self._w = int(w)
        self._h = int(h)
        self._cx = int(cx)
        self._cy = int(cy)
        self._pixels = int(pixels)
        self._area = int(area)
        self._code = int(code)

    def x(self): return self._x
    def y(self): return self._y
    def w(self): return self._w
    def h(self): return self._h
    def cx(self): return self._cx
    def cy(self): return self._cy
    def pixels(self): return self._pixels
    def area(self): return self._area
    def code(self): return self._code
    def rect(self): return (self._x, self._y, self._w, self._h)
    def corners(self):
        return [
            (self._x, self._y),
            (self._x + self._w, self._y),
            (self._x + self._w, self._y + self._h),
            (self._x, self._y + self._h),
        ]

    def __repr__(self):
        return f"Blob(x={self._x}, y={self._y}, w={self._w}, h={self._h}, pixels={self._pixels})"


class QRCode:
    def __init__(self, x, y, w, h, payload, corners, fmt="QR_CODE"):
        self._x = int(x)
        self._y = int(y)
        self._w = int(w)
        self._h = int(h)
        self._payload = str(payload)
        self._corners = corners
        self._format = fmt

    def x(self): return self._x
    def y(self): return self._y
    def w(self): return self._w
    def h(self): return self._h
    def rect(self): return (self._x, self._y, self._w, self._h)
    def payload(self): return self._payload
    def corners(self): return self._corners
    def format(self): return self._format

    def __repr__(self):
        return f"QRCode(payload={self._payload!r}, rect={self.rect()})"


class Barcode(QRCode):
    def type(self):
        return self._format


class Line:
    def __init__(self, x1, y1, x2, y2, length, theta):
        self._x1 = int(x1)
        self._y1 = int(y1)
        self._x2 = int(x2)
        self._y2 = int(y2)
        self._length = int(length)
        self._theta = int(theta)

    def x1(self): return self._x1
    def y1(self): return self._y1
    def x2(self): return self._x2
    def y2(self): return self._y2
    def length(self): return self._length
    def theta(self): return self._theta
    def line(self): return (self._x1, self._y1, self._x2, self._y2)


class Statistics:
    def __init__(self, raw):
        vals = list(raw) if raw is not None else [0] * 15
        self._l = vals[0:4]
        self._a = vals[4:8]
        self._b = vals[8:12]
        self._rgb = vals[12:15]

    def l_mean(self): return int(self._l[0])
    def l_min(self): return int(self._l[1])
    def l_max(self): return int(self._l[2])
    def l_stdev(self): return int(self._l[3])
    def a_mean(self): return int(self._a[0])
    def a_min(self): return int(self._a[1])
    def a_max(self): return int(self._a[2])
    def a_stdev(self): return int(self._a[3])
    def b_mean(self): return int(self._b[0])
    def b_min(self): return int(self._b[1])
    def b_max(self): return int(self._b[2])
    def b_stdev(self): return int(self._b[3])
    def r_mean(self): return int(self._rgb[0])
    def g_mean(self): return int(self._rgb[1])
    def b_rgb_mean(self): return int(self._rgb[2])


class Image:
    def __init__(self, width=320, height=240, fmt=Format.FMT_RGB888, bg=COLOR_BLACK, _handle=None):
        self._store = _bridge.get_image_store()
        if _handle is not None:
            self._handle = int(_handle)
        else:
            r, g, b, a = _unpack_color(bg)
            self._handle = int(self._store.create(int(width), int(height), int(fmt), r, g, b, a))

    def __del__(self):
        try:
            if getattr(self, "_handle", -1) >= 0:
                self._store.release(self._handle)
        except Exception:
            pass

    @property
    def handle(self):
        return self._handle

    def width(self):
        return int(self._store.width(self._handle))

    def height(self):
        return int(self._store.height(self._handle))

    def format(self):
        return int(self._store.format(self._handle))

    def copy(self):
        return Image(_handle=int(self._store.cloneImage(self._handle)))

    def save(self, path, quality=95):
        return bool(self._store.save(self._handle, str(path), int(quality)))

    def to_jpeg(self, quality=85):
        raw = self._store.toJpegBytes(self._handle, int(quality))
        return bytes(raw)

    def to_bytes(self):
        raw = self._store.toBytes(self._handle)
        return bytes(raw)

    def to_format(self, fmt):
        return Image(_handle=int(self._store.toFormat(self._handle, int(fmt))))

    def resize(self, width, height, fit=Fit.FIT_FILL):
        return Image(_handle=int(self._store.resize(self._handle, int(width), int(height), int(fit))))

    def crop(self, x, y, w, h):
        return Image(_handle=int(self._store.crop(self._handle, int(x), int(y), int(w), int(h))))

    def rotation(self, angle):
        return Image(_handle=int(self._store.rotate(self._handle, float(angle))))

    def flip(self, horizontal=True, vertical=False):
        return Image(_handle=int(self._store.flip(self._handle, bool(horizontal), bool(vertical))))

    def get_pixel(self, x, y):
        px = self._store.getPixel(self._handle, int(x), int(y))
        return [int(px[0]), int(px[1]), int(px[2])]

    def set_pixel(self, x, y, color):
        r, g, b, _ = _unpack_color(color)
        self._store.setPixel(self._handle, int(x), int(y), r, g, b)
        return self

    def invert(self):
        self._store.invert(self._handle)
        return self

    def find_edges(self, edge_type=0, threshold=(40, 120)):
        low = int(threshold[0]) if isinstance(threshold, (tuple, list)) else 40
        high = int(threshold[1]) if isinstance(threshold, (tuple, list)) and len(threshold) > 1 else 120
        self._store.findEdges(self._handle, low, high)
        return self

    # ---- Drawing API ----

    def draw_rect(self, x, y, w, h, color=COLOR_WHITE, thickness=1):
        r, g, b, a = _unpack_color(color)
        self._store.drawRect(self._handle, int(x), int(y), int(w), int(h), r, g, b, a, int(thickness))
        return self

    # Alias used in MaixPy examples
    draw_box = draw_rect

    def draw_line(self, x1, y1, x2, y2, color=COLOR_WHITE, thickness=1):
        r, g, b, a = _unpack_color(color)
        self._store.drawLine(self._handle, int(x1), int(y1), int(x2), int(y2), r, g, b, a, int(thickness))
        return self

    def draw_circle(self, x, y, radius, color=COLOR_WHITE, thickness=1):
        r, g, b, a = _unpack_color(color)
        self._store.drawCircle(self._handle, int(x), int(y), int(radius), r, g, b, a, int(thickness))
        return self

    def draw_ellipse(self, x, y, rx, ry, rot=0, start_angle=0, end_angle=360, color=COLOR_WHITE, thickness=1):
        r, g, b, a = _unpack_color(color)
        self._store.drawEllipse(self._handle, int(x), int(y), int(rx), int(ry), r, g, b, a, int(thickness))
        return self

    def draw_cross(self, x, y, color=COLOR_WHITE, size=5, thickness=1):
        r, g, b, a = _unpack_color(color)
        self._store.drawCross(self._handle, int(x), int(y), int(size), r, g, b, a, int(thickness))
        return self

    def draw_arrow(self, x1, y1, x2, y2, color=COLOR_WHITE, thickness=1):
        r, g, b, a = _unpack_color(color)
        self._store.drawArrow(self._handle, int(x1), int(y1), int(x2), int(y2), r, g, b, a, int(thickness))
        return self

    def draw_string(self, x, y, string, color=COLOR_WHITE, scale=1.0, thickness=1, wrap=False, wrap_space=4, wrap_len=-1, font=""):
        r, g, b, a = _unpack_color(color)
        self._store.drawString(self._handle, int(x), int(y), str(string), r, g, b, a, float(scale), int(thickness))
        return self

    def draw_image(self, x, y, img):
        if isinstance(img, Image):
            self._store.drawImage(self._handle, int(x), int(y), img._handle)
        return self

    def draw_keypoints(self, points, color=COLOR_GREEN, size=4, thickness=2, fill=True):
        flat = []
        if points:
            if isinstance(points[0], (tuple, list)):
                for p in points:
                    flat.extend([int(p[0]), int(p[1])])
            else:
                flat = [int(v) for v in points]
        r, g, b, a = _unpack_color(color)
        self._store.drawKeypoints(self._handle, flat, r, g, b, a, int(size), int(thickness))
        return self

    # ---- Classical CV API ----

    def find_blobs(
        self,
        thresholds,
        invert=False,
        roi=(0, 0, 0, 0),
        x_stride=2,
        y_stride=2,
        area_threshold=100,
        pixels_threshold=100,
        merge=False,
        margin=10,
    ):
        flat = []
        for th in thresholds:
            if len(th) >= 6:
                flat.extend([int(th[0]), int(th[1]), int(th[2]), int(th[3]), int(th[4]), int(th[5])])
            elif len(th) == 2:
                flat.extend([int(th[0]), int(th[1]), -128, 127, -128, 127])
        rx, ry, rw, rh = (int(roi[0]), int(roi[1]), int(roi[2]), int(roi[3])) if len(roi) == 4 else (0, 0, 0, 0)
        res = self._store.findBlobs(
            self._handle,
            flat,
            rx,
            ry,
            rw,
            rh,
            int(x_stride),
            int(y_stride),
            int(area_threshold),
            int(pixels_threshold),
            bool(merge),
            int(margin),
        )
        blobs = []
        vals = list(res)
        for i in range(0, len(vals), 9):
            blobs.append(Blob(*vals[i : i + 9]))
        return blobs

    def find_qrcodes(self):
        raw_list = self._store.findQrCodes(self._handle)
        return self._parse_codes(raw_list, QRCode)

    def find_barcodes(self):
        raw_list = self._store.findBarcodes(self._handle)
        return self._parse_codes(raw_list, Barcode)

    def _parse_codes(self, raw_list, cls):
        out = []
        for rec in raw_list:
            parts = str(rec).split("\t", 6)
            if len(parts) < 7:
                continue
            x, y, w, h = int(parts[0]), int(parts[1]), int(parts[2]), int(parts[3])
            fmt = parts[4]
            corners = []
            if parts[5]:
                for pair in parts[5].split(";"):
                    xy = pair.split(",")
                    if len(xy) == 2:
                        corners.append((int(xy[0]), int(xy[1])))
            payload = parts[6].replace("\\n", "\n")
            out.append(cls(x, y, w, h, payload, corners, fmt))
        return out

    def find_lines(self, roi=(0, 0, 0, 0), x_stride=2, y_stride=1, threshold=1000, theta_margin=25, rho_margin=25):
        vals = list(self._store.findLines(self._handle, int(threshold)))
        lines = []
        for i in range(0, len(vals), 6):
            lines.append(Line(*vals[i : i + 6]))
        return lines

    def get_statistics(self, roi=(0, 0, 0, 0)):
        rx, ry, rw, rh = (int(roi[0]), int(roi[1]), int(roi[2]), int(roi[3])) if len(roi) == 4 else (0, 0, 0, 0)
        return Statistics(self._store.getStatistics(self._handle, rx, ry, rw, rh))

    def __repr__(self):
        return f"Image({self.width()}x{self.height()}, fmt={self.format()})"


def load(path, fmt=Format.FMT_RGB888):
    store = _bridge.get_image_store()
    h = int(store.load(str(path)))
    return Image(_handle=h)


def new(size=(320, 240), color=COLOR_BLACK, mode=Format.FMT_RGB888):
    return Image(width=int(size[0]), height=int(size[1]), fmt=int(mode), bg=color)


def from_bytes(width, height, fmt, data):
    store = _bridge.get_image_store()
    h = int(store.fromBytes(int(width), int(height), int(fmt), bytes(data)))
    return Image(_handle=h)


def string_size(string, scale=1.0, thickness=1, font=""):
    store = _bridge.get_image_store()
    sz = store.stringSize(str(string), float(scale))
    return (int(sz[0]), int(sz[1]))
