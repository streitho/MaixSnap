"""
MaixPy v4 compatible `maix.nn` module backed by Snapdragon 8 Gen 3+ Hexagon HTP NPU (ONNX Runtime QNN).
Supports standard MaixCAM 2 `.mud` files and classes: YOLO11, YOLOv8, YOLOv5, YOLO11_Pose, Classifier, NN.
"""
from maix import _bridge, image


class Object:
    """Detected object bounding box (matches MaixPy `nn.Object`)."""

    def __init__(self, x, y, w, h, class_id, score, points=None):
        self.x = int(x)
        self.y = int(y)
        self.w = int(w)
        self.h = int(h)
        self.class_id = int(class_id)
        self.score = float(score)
        self.points = points if points is not None else []

    def __repr__(self):
        return f"Object(x={self.x}, y={self.y}, w={self.w}, h={self.h}, class_id={self.class_id}, score={self.score:.3f})"


class MUD:
    """Parser view for `.mud` Model Universal Description files."""

    def __init__(self, path=""):
        self.path = str(path)
        self.type = "onnx"
        self.items = {}
        if path:
            self.load(path)

    def load(self, path):
        resolved = str(_bridge.get_virtual_fs().resolvePathString(str(path)))
        self.path = resolved
        section = "basic"
        self.items = {"basic": {}}
        with open(resolved, "r", encoding="utf-8") as f:
            for raw in f:
                line = raw.strip()
                if not line or line.startswith("#") or line.startswith(";"):
                    continue
                if line.startswith("[") and line.endswith("]"):
                    section = line[1:-1].strip().lower()
                    self.items.setdefault(section, {})
                elif "=" in line:
                    k, v = line.split("=", 1)
                    self.items[section][k.strip().lower()] = v.strip()
        self.type = self.items.get("basic", {}).get("type", "onnx")
        return self


class _BaseModel:
    def __init__(self, model="", dual_buff=True):
        self._engine = _bridge.get_nn()
        self._handle = -1
        self.labels = []
        self.backend = ""
        self.resolution_note = ""
        if model:
            self.load_model(model, dual_buff=dual_buff)

    def load_model(self, model, dual_buff=True):
        if self._handle >= 0:
            self._engine.unloadModel(self._handle)
        self._handle = int(self._engine.loadModel(str(model), bool(dual_buff)))
        self.labels = [str(x) for x in self._engine.getLabels(self._handle)]
        self.backend = str(self._engine.getBackendName(self._handle))
        self.resolution_note = str(self._engine.getResolutionNote(self._handle))
        print(f"[maix.nn] Loaded '{model}' on {self.backend} ({self.input_width()}x{self.input_height()})")
        if self.resolution_note:
            print(f"[maix.nn] {self.resolution_note}")

    def __del__(self):
        try:
            if getattr(self, "_handle", -1) >= 0:
                self._engine.unloadModel(self._handle)
        except Exception:
            pass

    def input_width(self):
        return int(self._engine.inputWidth(self._handle))

    def input_height(self):
        return int(self._engine.inputHeight(self._handle))

    def input_size(self):
        return (self.input_width(), self.input_height())

    def input_format(self):
        return int(self._engine.inputFormat(self._handle))

    def mean(self):
        return [0.0, 0.0, 0.0]

    def scale(self):
        return [1.0 / 255.0, 1.0 / 255.0, 1.0 / 255.0]


class _YoloBase(_BaseModel):
    _variant = "yolo11"

    def detect(self, img, conf_th=0.5, iou_th=0.45, fit=image.Fit.FIT_CONTAIN, sort=0):
        if not isinstance(img, image.Image):
            raise TypeError("Expected maix.image.Image")
        raw = self._engine.detectYolo(
            self._handle,
            img.handle,
            float(conf_th),
            float(iou_th),
            int(fit),
            self._variant,
        )
        objs = []
        for row in raw:
            parts = str(row).split("\t")
            if len(parts) < 6:
                continue
            kpts = []
            if len(parts) >= 7 and parts[6]:
                kpts = [int(v) for v in parts[6].split(",") if v]
            objs.append(
                Object(
                    int(parts[0]),
                    int(parts[1]),
                    int(parts[2]),
                    int(parts[3]),
                    int(parts[4]),
                    float(parts[5]),
                    points=kpts,
                )
            )
        if sort > 0:
            objs.sort(key=lambda o: o.w * o.h, reverse=True)
        elif sort < 0:
            objs.sort(key=lambda o: o.w * o.h)
        return objs

    def draw_pose(self, img, points, radius=4, color=image.COLOR_GREEN, thickness=2):
        img.draw_keypoints(points, color=color, size=radius, thickness=thickness)


class YOLO11(_YoloBase):
    _variant = "yolo11"


class YOLOv8(_YoloBase):
    _variant = "yolov8"


class YOLOv5(_YoloBase):
    _variant = "yolov5"


class YOLO11_Pose(_YoloBase):
    _variant = "yolo11_pose"


class YOLOv8_Pose(_YoloBase):
    _variant = "yolov8_pose"


class Classifier(_BaseModel):
    def classify(self, img, softmax=True, fit=image.Fit.FIT_CONTAIN, top_k=5):
        if not isinstance(img, image.Image):
            raise TypeError("Expected maix.image.Image")
        raw = self._engine.classify(
            self._handle,
            img.handle,
            int(top_k),
            bool(softmax),
            int(fit),
        )
        results = []
        for row in raw:
            parts = str(row).split("\t")
            if len(parts) >= 2:
                results.append((int(parts[0]), float(parts[1])))
        return results


class NN(_BaseModel):
    """Generic neural network executor matching `maix.nn.NN`."""

    def forward_image(self, img, mean=None, scale=None, fit=image.Fit.FIT_CONTAIN, copy_result=True):
        if not isinstance(img, image.Image):
            raise TypeError("Expected maix.image.Image")
        out_map = self._engine.forwardImage(self._handle, img.handle, int(fit))
        result = {}
        for k in out_map.keySet().toArray():
            arr = out_map.get(k)
            result[str(k)] = [float(v) for v in arr]
        return result

    forward = forward_image

    def outputs_info(self):
        shape_map = self._engine.getOutputShapes(self._handle)
        info = {}
        for k in shape_map.keySet().toArray():
            dims = shape_map.get(k)
            info[str(k)] = [int(d) for d in dims]
        return info
