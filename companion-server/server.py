#!/usr/bin/env python3
"""
TV MusicMute — LAN PC Companion Server (Mode 3)

Receives real-time stereo PCM16 frames from the Android / Google TV app over WebSocket,
removes background music using either:
  - Demucs (htdemucs) if PyTorch + Demucs are installed (GPU recommended), or
  - Fast NumPy Mid/Side + STFT vocal isolation fallback (works on any CPU).

Binary frame format (little-endian):
  [0..3]   ASCII magic "TMM1"
  [4..7]   uint32 sequence number
  [8..11]  uint32 sample_rate
  [12..13] uint16 channels (2 = stereo)
  [14..15] uint16 reserved (0)
  [16..]   interleaved PCM16 samples
"""

import argparse
import asyncio
import json
import logging
import struct
import sys
from collections import deque

import numpy as np

try:
    import websockets
except ImportError:
    print("ERROR: Missing 'websockets'. Install with: pip install -r requirements.txt")
    sys.exit(1)

MAGIC = b"TMM1"
HEADER_STRUCT = struct.Struct("<4sIIHH")
HEADER_SIZE = HEADER_STRUCT.size

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s",
)
log = logging.getLogger("tv-music-mute-server")


class SpectralFallbackSeparator:
    """Zero-GPU real-time Mid/Side + spectral speech-band suppressor."""

    name = "spectral-ms-fast"

    def __init__(self, sample_rate: int = 48000, strength: float = 0.80):
        self.sample_rate = sample_rate
        self.strength = float(np.clip(strength, 0.25, 1.0))

    def set_params(self, sample_rate: int, strength: float) -> None:
        self.sample_rate = sample_rate
        self.strength = float(np.clip(strength, 0.25, 1.0))

    def process_chunk(self, stereo_f32: np.ndarray) -> np.ndarray:
        """
        stereo_f32: shape (frames, 2), range [-1, 1]
        returns:    shape (frames, 2), range [-1, 1]
        """
        if stereo_f32.shape[0] < 16:
            return stereo_f32

        left = stereo_f32[:, 0]
        right = stereo_f32[:, 1]
        mid = 0.5 * (left + right)
        side = 0.5 * (left - right)

        n = len(mid)
        win = np.hanning(n).astype(np.float32)
        m_spec = np.fft.rfft(mid * win)
        s_spec = np.fft.rfft(side * win)
        freqs = np.fft.rfftfreq(n, d=1.0 / self.sample_rate)

        # Wide stereo rejection (music tends to be wide; speech is centered)
        m_mag = np.abs(m_spec)
        s_mag = np.abs(s_spec)
        side_penalty = 1.8 + self.strength * 4.5
        ratio = (s_mag * side_penalty) / (m_mag + 1e-6)
        center_mask = 1.0 / (1.0 + ratio * ratio)

        # Smooth speech band weighting (keep dialogue & mid SFX, cut sub-bass & cymbal shimmer)
        band = np.ones_like(freqs, dtype=np.float32)
        band[freqs < 90.0] = 0.08
        ramp = (freqs >= 90.0) & (freqs < 160.0)
        band[ramp] = 0.08 + 0.92 * ((freqs[ramp] - 90.0) / 70.0)
        high = freqs > 4200.0
        band[high] = np.clip(1.0 - (freqs[high] - 4200.0) / 4000.0, 0.20, 1.0)
        band_mask = 1.0 - self.strength * (1.0 - band)

        mask = np.clip(center_mask * band_mask, 0.04, 1.0)
        cleaned = np.fft.irfft(m_spec * mask, n=n).astype(np.float32)

        # Compensate Hann window attenuation conservatively
        cleaned = np.tanh(cleaned * 1.45).astype(np.float32)
        return np.stack([cleaned, cleaned], axis=1)


class DemucsSeparator:
    """High-quality AI source separation using Meta's Hybrid Demucs (htdemucs)."""

    def __init__(
        self,
        sample_rate: int = 48000,
        strength: float = 0.85,
        keep_sfx_ratio: float = 0.12,
        device: str | None = None,
        window_seconds: float = 1.2,
    ):
        import torch
        from demucs.pretrained import get_model

        self.torch = torch
        self.device = device or ("cuda" if torch.cuda.is_available() else "cpu")
        self.model = get_model("htdemucs")
        self.model.to(self.device)
        self.model.eval()
        self.model_sr = int(self.model.samplerate)
        self.sources = list(self.model.sources)  # ['drums', 'bass', 'other', 'vocals']
        self.vocal_idx = self.sources.index("vocals") if "vocals" in self.sources else -1
        self.drum_idx = self.sources.index("drums") if "drums" in self.sources else -1

        self.sample_rate = sample_rate
        self.strength = float(np.clip(strength, 0.25, 1.0))
        self.keep_sfx_ratio = float(np.clip(keep_sfx_ratio, 0.0, 0.4))
        self.window_frames = int(self.model_sr * window_seconds)
        self.ring = deque(maxlen=self.window_frames)
        self.name = f"demucs-htdemucs ({self.device})"
        log.info("Loaded %s | sources=%s", self.name, self.sources)

    def set_params(self, sample_rate: int, strength: float) -> None:
        self.sample_rate = sample_rate
        self.strength = float(np.clip(strength, 0.25, 1.0))

    def _resample(self, audio: np.ndarray, src_sr: int, dst_sr: int) -> np.ndarray:
        if src_sr == dst_sr or audio.shape[0] < 2:
            return audio
        ratio = dst_sr / float(src_sr)
        out_len = max(1, int(round(audio.shape[0] * ratio)))
        x_old = np.linspace(0.0, 1.0, audio.shape[0], endpoint=False)
        x_new = np.linspace(0.0, 1.0, out_len, endpoint=False)
        left = np.interp(x_new, x_old, audio[:, 0])
        right = np.interp(x_new, x_old, audio[:, 1])
        return np.stack([left, right], axis=1).astype(np.float32)

    def process_chunk(self, stereo_f32: np.ndarray) -> np.ndarray:
        from demucs.apply import apply_model

        orig_frames = stereo_f32.shape[0]
        chunk_model = self._resample(stereo_f32, self.sample_rate, self.model_sr)
        for frame in chunk_model:
            self.ring.append(frame)

        # Wait until enough context accumulates
        if len(self.ring) < int(self.model_sr * 0.45):
            return stereo_f32 * (1.0 - 0.5 * self.strength)

        buf = np.array(self.ring, dtype=np.float32)  # (T, 2)
        wav = self.torch.from_numpy(buf.T).unsqueeze(0).to(self.device)  # (1, 2, T)

        with self.torch.no_grad():
            stems = apply_model(self.model, wav, split=False, overlap=0.0, progress=False)[0]
            stems_np = stems.cpu().numpy()  # (S, 2, T)

        vocals = stems_np[self.vocal_idx].T if self.vocal_idx >= 0 else np.zeros_like(buf)
        mixed = vocals
        if self.drum_idx >= 0 and self.keep_sfx_ratio > 0.0:
            # Blend tiny portion of percussive stem to keep punchy impacts/SFX
            mixed = mixed + stems_np[self.drum_idx].T * self.keep_sfx_ratio

        # Mix back small fraction of original depending on strength slider
        out_full = mixed * self.strength + buf * (1.0 - self.strength)
        tail = out_full[-chunk_model.shape[0]:]
        out = self._resample(tail, self.model_sr, self.sample_rate)

        if out.shape[0] != orig_frames:
            idx = np.linspace(0, max(0, out.shape[0] - 1), orig_frames).astype(np.int32)
            out = out[idx]
        return np.clip(out, -1.0, 1.0).astype(np.float32)


def build_separator(backend: str, keep_sfx_ratio: float):
    if backend in ("auto", "demucs"):
        try:
            return DemucsSeparator(keep_sfx_ratio=keep_sfx_ratio)
        except Exception as exc:
            if backend == "demucs":
                log.error("Demucs requested but failed to load: %s", exc)
                sys.exit(1)
            log.warning("Demucs unavailable (%s). Falling back to fast NumPy separator.", exc)
    return SpectralFallbackSeparator()


async def handle_client(ws, separator):
    peer = getattr(ws, "remote_address", "unknown")
    log.info("TV connected: %s", peer)

    await ws.send(json.dumps({"type": "ready", "backend": separator.name}))

    try:
        async for message in ws:
            if isinstance(message, str):
                try:
                    data = json.loads(message)
                except json.JSONDecodeError:
                    continue
                mtype = data.get("type")
                if mtype == "ping":
                    await ws.send(json.dumps({"type": "status", "backend": separator.name}))
                elif mtype == "config":
                    sr = int(data.get("sample_rate", 48000))
                    strength = float(data.get("strength", 0.8))
                    separator.set_params(sr, strength)
                    log.info("Client config: sample_rate=%d strength=%.2f", sr, strength)
                    await ws.send(json.dumps({"type": "ready", "backend": separator.name}))
                continue

            if len(message) <= HEADER_SIZE:
                continue

            magic, seq, sr, channels, reserved = HEADER_STRUCT.unpack_from(message, 0)
            if magic != MAGIC or channels != 2:
                continue

            payload = message[HEADER_SIZE:]
            samples_i16 = np.frombuffer(payload, dtype=np.int16)
            frames = samples_i16.size // 2
            if frames <= 0:
                continue

            stereo_f32 = samples_i16[: frames * 2].reshape(frames, 2).astype(np.float32) / 32768.0
            separator.set_params(sr, separator.strength)

            cleaned_f32 = await asyncio.to_thread(separator.process_chunk, stereo_f32)
            out_i16 = np.clip(cleaned_f32 * 32767.0, -32768, 32767).astype(np.int16)
            header = HEADER_STRUCT.pack(MAGIC, seq, sr, 2, reserved)
            await ws.send(header + out_i16.tobytes())

    except websockets.ConnectionClosed:
        log.info("TV disconnected: %s", peer)
    except Exception as exc:
        log.exception("Client handler error: %s", exc)


async def main():
    parser = argparse.ArgumentParser(description="TV MusicMute LAN AI Companion Server")
    parser.add_argument("--host", default="0.0.0.0", help="Bind IP (default 0.0.0.0)")
    parser.add_argument("--port", type=int, default=8765, help="WebSocket port (default 8765)")
    parser.add_argument(
        "--backend",
        choices=["auto", "demucs", "spectral"],
        default="auto",
        help="Separation backend (default auto)",
    )
    parser.add_argument(
        "--keep-sfx",
        type=float,
        default=0.12,
        help="Blend small portion of drums/impacts stem in Demucs mode (0.0..0.4)",
    )
    args = parser.parse_args()

    separator = build_separator(args.backend, args.keep_sfx)
    log.info("Starting TV MusicMute Server on ws://%s:%d/ws (%s)", args.host, args.port, separator.name)

    async with websockets.serve(
        lambda ws: handle_client(ws, separator),
        args.host,
        args.port,
        max_size=2 * 1024 * 1024,
        ping_interval=15,
    ):
        await asyncio.Future()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        log.info("Server stopped.")
