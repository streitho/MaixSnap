"""MaixPy v4 compatible `maix.sys` module reporting Snapdragon hardware & network info."""
from maix import _bridge


def device_name():
    info = _bridge.get_nn().getDeviceNpuInfo()
    return f"MaixSnap ({info.getSocModel()})"


def device_id():
    return str(_bridge.get_nn().getDeviceNpuInfo().getSocModel())


def ip_address():
    return str(_bridge.get_network_util().getLocalIpAddress())


def npu_info():
    info = _bridge.get_nn().getDeviceNpuInfo()
    return {
        "soc": str(info.getSocModel()),
        "manufacturer": str(info.getSocManufacturer()),
        "snapdragon_8_gen3_plus": bool(info.isSnapdragon8Gen3Plus()),
        "qnn_available": bool(info.getQnnAvailable()),
        "active_backend": str(info.getActiveBackend()),
        "last_inference_ms": float(info.getLastInferenceMs()),
        "total_inferences": int(info.getTotalInferences()),
    }
