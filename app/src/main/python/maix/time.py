"""MaixPy v4 compatible `maix.time` module."""
import time as _t

_fps_last = _t.perf_counter()
_fps_val = 0.0


def ticks_ms():
    return int(_t.monotonic() * 1000)


def ticks_us():
    return int(_t.monotonic() * 1_000_000)


def ticks_s():
    return _t.monotonic()


def ticks_diff(ticks1, ticks2):
    return ticks1 - ticks2


def sleep(seconds):
    _t.sleep(float(seconds))


def sleep_ms(ms):
    _t.sleep(float(ms) / 1000.0)


def sleep_us(us):
    _t.sleep(float(us) / 1_000_000.0)


def fps_start():
    global _fps_last
    _fps_last = _t.perf_counter()


def fps_end():
    global _fps_last, _fps_val
    now = _t.perf_counter()
    dt = now - _fps_last
    _fps_last = now
    if dt > 0:
        _fps_val = 1.0 / dt
    return _fps_val


def fps():
    return fps_end()
