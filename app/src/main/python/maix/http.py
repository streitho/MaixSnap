"""MaixPy v4 compatible `maix.http` module with live MJPEG JpegStreamer (default port 8000)."""
from maix import _bridge, image


class JpegStreamer:
    def __init__(self, host="0.0.0.0", port=8000):
        self._host = host
        self._port = int(port)
        self._srv = _bridge.get_jpeg_streamer()
        self._id = int(self._srv.start(self._port))
        ip = str(_bridge.get_network_util().getLocalIpAddress())
        print(f"[maix.http] JpegStreamer listening at http://{ip}:{self._port}/stream")

    def write(self, img, quality=80):
        if isinstance(img, image.Image):
            self._srv.writeImage(self._id, img.handle, int(quality))

    def host(self):
        return self._host

    def port(self):
        return self._port

    def close(self):
        self._srv.stop(self._id)
