"""MaixPy v4 compatible `maix.comm` module supporting Maix CommProtocol over TCP (5555) or USB-OTG UART."""
from maix import _bridge, app, protocol, uart


class CommProtocol:
    def __init__(self, buff_size=1024, method=None, tcp_port=5555, baudrate=115200):
        self._method = (method or app.get_sys_config_kv("comm", "method", "tcp")).lower()
        self._server = _bridge.get_comm_server()
        self._uart = None
        if self._method == "uart":
            self._uart = uart.UART(baudrate=baudrate)
        else:
            self._server.startTcp(int(tcp_port))

    def report(self, cmd, body=b""):
        frame = protocol.encode(cmd, body, flags=0)
        if self._uart is not None:
            return self._uart.write(frame)
        return int(self._server.sendTcp(frame))

    def resp_ok(self, cmd, body=b""):
        frame = protocol.encode(cmd, body, flags=protocol.FLAG_IS_RESP | protocol.FLAG_RESP_OK)
        if self._uart is not None:
            return self._uart.write(frame)
        return int(self._server.sendTcp(frame))

    def resp_err(self, cmd, err_code=1, msg=""):
        body = bytes([err_code & 0xFF]) + msg.encode("utf-8")
        frame = protocol.encode(cmd, body, flags=protocol.FLAG_IS_RESP)
        if self._uart is not None:
            return self._uart.write(frame)
        return int(self._server.sendTcp(frame))

    def get_msg(self, timeout=50):
        if self._uart is not None:
            raw = self._uart.read(512, timeout)
        else:
            raw = bytes(self._server.pollTcp(int(timeout)))
        if not raw:
            return None
        return protocol.decode(raw)

    def close(self):
        if self._uart is not None:
            self._uart.close()
        else:
            self._server.stopTcp()
