"""
Bridge helpers connecting the Python `maix` package to MaixSnap's native Android/Snapdragon services.
"""

try:
    from java import jclass
    ANDROID_MODE = True
except ImportError:
    jclass = None
    ANDROID_MODE = False


def get_image_store():
    return jclass("com.maixsnap.vision.MaixImageStore")


def get_virtual_fs():
    return jclass("com.maixsnap.vision.VirtualFs")


def get_camera():
    return jclass("com.maixsnap.camera.MaixCameraController")


def get_display():
    return jclass("com.maixsnap.display.MaixDisplayBridge")


def get_nn():
    return jclass("com.maixsnap.npu.MaixNnEngine")


def get_uart():
    return jclass("com.maixsnap.comm.MaixUartManager")


def get_comm_server():
    return jclass("com.maixsnap.comm.MaixCommServer")


def get_jpeg_streamer():
    return jclass("com.maixsnap.comm.MaixJpegStreamer")


def get_audio():
    return jclass("com.maixsnap.comm.MaixAudioBridge")


def get_network_util():
    return jclass("com.maixsnap.comm.NetworkUtil")


def get_runner():
    return jclass("com.maixsnap.python.PythonRunner")
