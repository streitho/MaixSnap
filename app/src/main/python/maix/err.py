"""MaixPy v4 compatible `maix.err` module."""


class Err:
    ERR_NONE = 0
    ERR_ARGS = 1
    ERR_NO_MEM = 2
    ERR_NOT_IMPL = 3
    ERR_NOT_READY = 4
    ERR_NOT_INIT = 5
    ERR_NOT_OPEN = 6
    ERR_NOT_PERMIT = 7
    ERR_REOPEN = 8
    ERR_BUSY = 9
    ERR_READ = 10
    ERR_WRITE = 11
    ERR_TIMEOUT = 12
    ERR_RUNTIME = 13
    ERR_IO = 14
    ERR_NOT_FOUND = 15


def check_raise(err_code, msg=""):
    if err_code != Err.ERR_NONE:
        raise RuntimeError(f"Maix Err({err_code}): {msg}")
