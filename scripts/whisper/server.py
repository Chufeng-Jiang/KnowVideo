"""Loopback-only OpenAI-compatible local Whisper transcription service."""
import os
import threading
from contextlib import asynccontextmanager

import numpy as np
from fastapi import FastAPI, File, Form, HTTPException, UploadFile
from faster_whisper import WhisperModel
from faster_whisper.audio import decode_audio

MODEL = os.getenv("WHISPER_MODEL", "small")
DEVICE = os.getenv("WHISPER_DEVICE", "cpu")
COMPUTE = os.getenv("WHISPER_COMPUTE_TYPE", "int8")
engine = None
busy = threading.Lock()
MAX_BYTES = 25 * 1024 * 1024


@asynccontextmanager
async def lifespan(app):
    global engine
    engine = WhisperModel(
        MODEL, device=DEVICE, compute_type=COMPUTE,
        cpu_threads=int(os.getenv("WHISPER_CPU_THREADS", "4")), num_workers=1,
        download_root=os.getenv("WHISPER_MODEL_DIR", ".dev/whisper-models"),
    )
    yield
    engine = None


app = FastAPI(lifespan=lifespan)


@app.get("/health")
def health():
    return {"status": "UP" if engine is not None else "STARTING",
            "service": "knowvideo-whisper", "model": MODEL}


@app.post("/v1/audio/transcriptions")
def transcribe(file: UploadFile = File(...), model: str = Form(...),
               response_format: str = Form("json")):
    if model != MODEL:
        raise HTTPException(400, "Requested model does not match the local Whisper model")
    if response_format != "json":
        raise HTTPException(400, "Only JSON response format is supported")
    if not busy.acquire(blocking=False):
        raise HTTPException(429, "Local Whisper is busy", headers={"Retry-After": "5"})
    try:
        if engine is None:
            raise HTTPException(503, "Whisper is loading")
        file.file.seek(0, 2)
        if file.file.tell() > MAX_BYTES:
            raise HTTPException(413, "Audio upload exceeds 25 MiB")
        file.file.seek(0)
        try:
            audio = decode_audio(file.file, sampling_rate=16000)
        except Exception as exc:
            raise HTTPException(400, "Invalid audio") from exc
        # Java sends minute-long chunks. Bound CPU work for accidental long uploads.
        if len(audio) > 75 * 16000:
            raise HTTPException(413, "Split audio into chunks of at most 75 seconds")
        if len(audio) == 0 or not np.isfinite(audio).all():
            raise HTTPException(400, "Empty or invalid audio")
        segments, _ = engine.transcribe(
            audio, beam_size=3, vad_filter=True, condition_on_previous_text=False,
            language=os.getenv("WHISPER_LANGUAGE") or None,
        )
        return {"text": " ".join(segment.text.strip() for segment in segments).strip()}
    finally:
        file.file.close()
        busy.release()


if __name__ == "__main__":
    import uvicorn
    uvicorn.run(app, host="127.0.0.1", port=8178, limit_concurrency=4,
                timeout_graceful_shutdown=30)
