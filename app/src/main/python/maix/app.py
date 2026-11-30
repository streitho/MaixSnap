"""MaixPy v4 compatible `maix.app` module."""
from maix import _bridge


def need_exit():
    return bool(_bridge.get_display().needExit())


def set_exit_flag(flag=True):
    _bridge.get_display().setExitFlag(bool(flag))


def app_id():
    return "maixsnap"


def get_sys_config_kv(section, key, default_val=""):
    return str(_bridge.get_display().getSysConfigKv(str(section), str(key), str(default_val)))


def set_sys_config_kv(section, key, value):
    _bridge.get_display().setSysConfigKv(str(section), str(key), str(value))
