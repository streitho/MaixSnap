"""
Internal script runner invoked by Kotlin's PythonRunner.
Captures stdout/stderr in real time and handles MaixPy cooperative exit cleanly.
"""
import io
import os
import sys
import traceback
from maix import _bridge


class _LogStream(io.TextIOBase):
    def __init__(self, prefix=""):
        self._prefix = prefix
        self._buf = ""
        self._runner = _bridge.get_runner() if _bridge.ANDROID_MODE else None

    def write(self, s):
        if not s:
            return 0
        self._buf += str(s)
        while "\n" in self._buf:
            line, self._buf = self._buf.split("\n", 1)
            self._emit(line)
        return len(s)

    def flush(self):
        if self._buf:
            self._emit(self._buf)
            self._buf = ""

    def _emit(self, line):
        msg = f"{self._prefix}{line}" if self._prefix else line
        if self._runner is not None:
            self._runner.appendLog(msg)


def execute_code(code: str, filename: str = "main.py"):
    old_out, old_err = sys.stdout, sys.stderr
    out_stream = _LogStream("")
    err_stream = _LogStream("[stderr] ")
    sys.stdout = out_stream
    sys.stderr = err_stream

    # Add virtual scripts directory to sys.path so multi-file MaixPy projects import cleanly
    if _bridge.ANDROID_MODE:
        scripts_dir = str(_bridge.get_virtual_fs().scriptsDir().getAbsolutePath())
        if scripts_dir not in sys.path:
            sys.path.insert(0, scripts_dir)
        os.chdir(scripts_dir)

    globals_dict = {
        "__name__": "__main__",
        "__file__": filename,
        "__builtins__": __builtins__,
    }
    try:
        compiled = compile(code, filename, "exec")
        exec(compiled, globals_dict)
    except KeyboardInterrupt:
        print("Script interrupted.")
    except SystemExit as e:
        if e.code not in (None, 0):
            print(f"SystemExit: {e.code}")
    except Exception:
        tb = traceback.format_exc()
        err_stream.write(tb + "\n")
    finally:
        out_stream.flush()
        err_stream.flush()
        sys.stdout = old_out
        sys.stderr = old_err
