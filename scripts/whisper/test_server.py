import io
import unittest
from types import SimpleNamespace
from unittest.mock import patch

import numpy as np
from fastapi.testclient import TestClient
import server


class TranscriptionTests(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(server.app)
        self.engine = SimpleNamespace(transcribe=lambda *a, **k: (
            iter([SimpleNamespace(text=" hello world ")]), None))
        server.engine = self.engine

    def request(self, model=None, audio=b"fixture"):
        return self.client.post("/v1/audio/transcriptions",
                                data={"model": model or server.MODEL, "response_format": "json"},
                                files={"file": ("audio.mp3", io.BytesIO(audio), "audio/mpeg")})

    @patch.object(server, "decode_audio", return_value=np.zeros(16000))
    def test_multipart_contract(self, decode):
        self.assertEqual(self.request().json(), {"text": "hello world"})

    def test_wrong_model(self):
        self.assertEqual(self.request(model="wrong").status_code, 400)

    def test_busy_rejected_without_queueing(self):
        server.busy.acquire()
        try:
            self.assertEqual(self.request().status_code, 429)
        finally:
            server.busy.release()

    @patch.object(server, "decode_audio", side_effect=ValueError("bad audio"))
    def test_invalid_audio_releases_slot(self, decode):
        self.assertEqual(self.request().status_code, 400)
        self.assertFalse(server.busy.locked())

    @patch.object(server, "decode_audio", return_value=np.zeros(76 * 16000))
    def test_long_audio_rejected(self, decode):
        self.assertEqual(self.request().status_code, 413)

    @patch.object(server, "decode_audio", return_value=np.zeros(16000))
    def test_silence(self, decode):
        server.engine = SimpleNamespace(transcribe=lambda *a, **k: (iter([]), None))
        self.assertEqual(self.request().json(), {"text": ""})


if __name__ == "__main__":
    unittest.main()
