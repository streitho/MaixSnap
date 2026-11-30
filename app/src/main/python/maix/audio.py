"""MaixPy v4 compatible `maix.audio` module."""
from maix import _bridge


class Recorder:
    def __init__(self, sample_rate=16000, channel=1):
        self._audio = _bridge.get_audio()
        self.sample_rate = int(sample_rate)
        self.channel = int(channel)
        self._audio.startRecorder(self.sample_rate, self.channel)

    def record(self, record_ms=100):
        num_bytes = int(self.sample_rate * self.channel * 2 * (record_ms / 1000.0))
        return bytes(self._audio.recordBytes(max(256, num_bytes)))

    def close(self):
        self._audio.stopRecorder()


class Player:
    def __init__(self, sample_rate=16000, channel=1):
        self._audio = _bridge.get_audio()
        self.sample_rate = int(sample_rate)
        self.channel = int(channel)

    def play(self, pcm_bytes):
        self._audio.playPcm(bytes(pcm_bytes), self.sample_rate, self.channel)
