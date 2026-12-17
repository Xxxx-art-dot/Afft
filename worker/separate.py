#!/usr/bin/env python3
"""Offline CPU-only vocal-separation worker (UVR_MDXNET_1_9703 via ONNX Runtime).

Enforces AGENTS.md §2.4 and §2.7:
- Low CPU/IO priority (nice -n 19 + ionice -c3 with graceful fallback warning).
- Strictly capped CPU threads (intra_op=2, inter_op=1, ORT_SEQUENTIAL) and
  disabled ORT CPU memory arena/pattern to keep peak RSS low.
- Night-only UTC window (default 01:00-06:00 UTC), checked before and between
  chunks so no half-written output is left behind when the window closes.
- Pre-flight host MemAvailable check (default >= 1536 MiB).
- Single-instance mutual exclusion via fcntl.flock on /stems/.worker.lock.
- Strict input validation (--song-id regex, realpath(--input) under /music/).
- Atomic output staging under /stems/.tmp_<song_id>_<pid>/ -> /stems/<song_id>/.
"""

from __future__ import annotations

import argparse
import errno
import fcntl
import gc
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timezone

import numpy as np
import onnxruntime as ort

ort.disable_telemetry_events()

# Upstream model provenance:
#   URL: https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/UVR_MDXNET_1_9703.onnx
#   SHA-256: verified against Git-LFS pointers in seanghay/uvr_models,
#            Politrees/UVR_resources, and Blane187/all_public_uvr_models.
MODEL_PATH = os.environ.get("ORT_MODEL_PATH", "/app/models/UVR_MDXNET_1_9703.onnx")
MODEL_NAME = "UVR_MDXNET_1_9703.onnx"
MODEL_SIZE = 29704436
MODEL_SHA256 = "229ad3bb96a037e89d8ed86732d6d3675856e6a07c3e3f02896eac01ec7ee4be"

# MDX-Net hyperparameters (TRvlvr/application_data model_data_new.json,
# key a3cd63058945e777505c01d2507daf37):
#   mdx_n_fft_scale_set=6144, mdx_dim_f_set=2048, mdx_dim_t_set=8 (2**8=256),
#   hop_length=1024, compensate=1.03, primary_stem=Vocals.
SAMPLE_RATE = 44100
N_FFT = 6144
HOP_LENGTH = 1024
DIM_F = 2048
N_BINS = N_FFT // 2 + 1  # 3073 (bins >= DIM_F zero-padded on iSTFT)
DIM_T = 256
CHUNK_SIZE = HOP_LENGTH * (DIM_T - 1)  # 261120 samples (~5.921s) -> 256 centered frames
TRIM = N_FFT // 2  # 3072 samples reflect-padded on each side
COMPENSATE = 1.03
PRIMARY_STEM = "Vocals"
CHUNK_OVERLAP = 0.25

SONG_ID_RE = re.compile(r"^[A-Za-z0-9_-]+$")
MUSIC_ROOT = "/music"
STEMS_ROOT = "/stems"
LOCK_PATH = os.path.join(STEMS_ROOT, ".worker.lock")

WINDOW_START = os.environ.get("SEPARATION_WINDOW_START", "01:00")
WINDOW_END = os.environ.get("SEPARATION_WINDOW_END", "06:00")
MIN_FREE_RAM_MB = int(os.environ.get("SEPARATION_MIN_FREE_RAM_MB", "1536"))


def log(msg: str) -> None:
    ts = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    print(f"[worker {ts}] {msg}", flush=True)


def apply_low_priority() -> tuple[int, bool, str]:
    """Ensure nice >= 19 and attempt ionice -c3 (idle), warning on rejection."""
    cur_nice = os.nice(0)
    if cur_nice < 19:
        try:
            cur_nice = os.nice(19 - cur_nice)
        except OSError as exc:
            log(f"WARN: could not raise niceness to 19 (currently {cur_nice}): {exc}")

    pid = str(os.getpid())
    try:
        res = subprocess.run(
            ["ionice", "-c", "3", "-p", pid],
            capture_output=True,
            text=True,
            check=False,
        )
        if res.returncode == 0:
            qry = subprocess.run(
                ["ionice", "-p", pid],
                capture_output=True,
                text=True,
                check=False,
            )
            detail = (qry.stdout or "idle").strip()
            return cur_nice, True, detail
        err = (res.stderr or res.stdout or f"rc={res.returncode}").strip()
        log(f"WARN: ionice -c3 rejected ({err}); continuing with nice -n {cur_nice}")
        return cur_nice, False, err
    except FileNotFoundError as exc:
        log(f"WARN: ionice binary not found ({exc}); continuing with nice -n {cur_nice}")
        return cur_nice, False, str(exc)


def _parse_hhmm(val: str) -> int:
    hh, mm = val.strip().split(":")
    h, m = int(hh), int(mm)
    if not (0 <= h <= 23 and 0 <= m <= 59):
        raise ValueError(f"invalid HH:MM: {val!r}")
    return h * 60 + m


def in_night_window(now_utc: datetime | None = None) -> bool:
    now = now_utc or datetime.now(timezone.utc)
    cur = now.hour * 60 + now.minute
    start = _parse_hhmm(WINDOW_START)
    end = _parse_hhmm(WINDOW_END)
    if start == end:
        return True
    if start < end:
        return start <= cur < end
    return cur >= start or cur < end


def get_mem_available_mb() -> float:
    with open("/proc/meminfo", "r", encoding="utf-8") as fh:
        for line in fh:
            if line.startswith("MemAvailable:"):
                kb = int(line.split()[1])
                return kb / 1024.0
    raise RuntimeError("MemAvailable not found in /proc/meminfo")


def verify_model_file(path: str = MODEL_PATH) -> tuple[int, str]:
    size = os.path.getsize(path)
    if size != MODEL_SIZE:
        raise RuntimeError(f"model size mismatch: got {size}, expected {MODEL_SIZE}")
    digest = hashlib.sha256()
    with open(path, "rb") as fh:
        while True:
            buf = fh.read(1048576)
            if not buf:
                break
            digest.update(buf)
    got = digest.hexdigest()
    if got != MODEL_SHA256:
        raise RuntimeError(f"model sha256 mismatch: got {got}, expected {MODEL_SHA256}")
    return size, got


def build_session(path: str = MODEL_PATH) -> ort.InferenceSession:
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 2
    opts.inter_op_num_threads = 1
    opts.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
    opts.enable_cpu_mem_arena = False
    opts.enable_mem_pattern = False
    return ort.InferenceSession(
        path,
        sess_options=opts,
        providers=["CPUExecutionProvider"],
    )


def make_stft_helpers() -> tuple[np.ndarray, np.ndarray]:
    """Return periodic Hann window (N_FFT,) and inverse interior squared-window envelope."""
    win = (0.5 - 0.5 * np.cos(2.0 * np.pi * np.arange(N_FFT, dtype=np.float64) / N_FFT)).astype(
        np.float32
    )
    env = np.zeros(CHUNK_SIZE + N_FFT, dtype=np.float32)
    win_sq = win * win
    for k in range(DIM_T):
        off = k * HOP_LENGTH
        env[off : off + N_FFT] += win_sq
    interior = env[TRIM : TRIM + CHUNK_SIZE]
    if np.min(interior) <= 1e-6:
        raise RuntimeError(f"degenerate STFT COLA envelope min={np.min(interior)}")
    return win, (1.0 / interior).astype(np.float32)


def stft_chunk(x_2ch: np.ndarray, win: np.ndarray) -> np.ndarray:
    """Centered periodic-Hann STFT matching torch.stft(..., center=True, pad_mode='reflect').

    Input:  (2, 261120) float32
    Output: (1, 4, 3072, 256) float32 [L_real, L_imag, R_real, R_imag]
    """
    padded = np.pad(x_2ch, ((0, 0), (TRIM, TRIM)), mode="reflect")
    frames = np.lib.stride_tricks.sliding_window_view(padded, N_FFT, axis=1)[:, ::HOP_LENGTH, :]
    spec = np.fft.rfft(frames * win, n=N_FFT, axis=-1)  # (2, 256, 3073)
    spec = np.transpose(spec, (0, 2, 1))[:, :DIM_F, :]  # (2, 3072, 256)
    out = np.empty((1, 4, DIM_F, DIM_T), dtype=np.float32)
    out[0, 0] = spec[0].real
    out[0, 1] = spec[0].imag
    out[0, 2] = spec[1].real
    out[0, 3] = spec[1].imag
    return out


def istft_chunk(pred: np.ndarray, win: np.ndarray, inv_env: np.ndarray) -> np.ndarray:
    """Centered periodic-Hann iSTFT, padding Nyquist bin (3072 -> 3073) with zeros.

    Input:  (1, 4, 3072, 256) float32
    Output: (2, 261120) float32
    """
    spec_full = np.zeros((2, N_BINS, DIM_T), dtype=np.complex64)
    spec_full[0, :DIM_F, :] = pred[0, 0] + 1j * pred[0, 1]
    spec_full[1, :DIM_F, :] = pred[0, 2] + 1j * pred[0, 3]
    time_frames = np.fft.irfft(np.transpose(spec_full, (0, 2, 1)), n=N_FFT, axis=-1).astype(
        np.float32
    )
    time_frames *= win
    out = np.zeros((2, CHUNK_SIZE + N_FFT), dtype=np.float32)
    for k in range(DIM_T):
        off = k * HOP_LENGTH
        out[:, off : off + N_FFT] += time_frames[:, k, :]
    return out[:, TRIM : TRIM + CHUNK_SIZE] * inv_env


def decode_audio(input_path: str) -> np.ndarray:
    cmd = [
        "ffmpeg",
        "-nostdin",
        "-v",
        "error",
        "-i",
        input_path,
        "-f",
        "f32le",
        "-ac",
        "2",
        "-ar",
        str(SAMPLE_RATE),
        "pipe:1",
    ]
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    assert proc.stdout is not None and proc.stderr is not None
    buf = bytearray()
    while True:
        part = proc.stdout.read(1048576)
        if not part:
            break
        buf.extend(part)
    err = proc.stderr.read().decode(errors="replace").strip()
    rc = proc.wait()
    if rc != 0:
        raise RuntimeError(f"ffmpeg decode failed (rc={rc}): {err}")
    n_bytes = (len(buf) // 8) * 8
    if n_bytes == 0:
        raise RuntimeError("ffmpeg decode produced 0 bytes")
    arr = np.frombuffer(buf, dtype=np.float32, count=n_bytes // 4).reshape(-1, 2).T.copy()
    del buf
    gc.collect()
    return arr


def extract_chunk(mix: np.ndarray, start: int, length: int) -> np.ndarray:
    """Copy [start, start+length) from (2, n_orig) into a zero-padded (2, length) chunk."""
    out = np.zeros((2, length), dtype=np.float32)
    src_s = max(0, start)
    src_e = min(mix.shape[1], start + length)
    if src_e > src_s:
        dst_s = src_s - start
        out[:, dst_s : dst_s + (src_e - src_s)] = mix[:, src_s:src_e]
    return out


def encode_opus(audio_2ch: np.ndarray, out_path: str, bitrate: str) -> None:
    cmd = [
        "ffmpeg",
        "-nostdin",
        "-v",
        "error",
        "-y",
        "-f",
        "f32le",
        "-ar",
        str(SAMPLE_RATE),
        "-ac",
        "2",
        "-i",
        "pipe:0",
        "-c:a",
        "libopus",
        "-b:a",
        bitrate,
        "-vbr",
        "on",
        out_path,
    ]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)
    assert proc.stdin is not None and proc.stderr is not None
    block = SAMPLE_RATE * 2  # ~2s interleaved float32 chunks (~705 KiB)
    n_samples = audio_2ch.shape[1]
    try:
        for start in range(0, n_samples, block):
            seg = np.ascontiguousarray(audio_2ch[:, start : start + block].T, dtype=np.float32)
            np.clip(seg, -1.0, 1.0, out=seg)
            proc.stdin.write(seg.tobytes())
        proc.stdin.close()
    except BrokenPipeError:
        pass
    err = proc.stderr.read().decode(errors="replace").strip()
    rc = proc.wait()
    if rc != 0:
        raise RuntimeError(f"ffmpeg encode failed for {out_path} (rc={rc}): {err}")


def run_self_test() -> int:
    uid, gid = os.getuid(), os.getgid()
    assert uid == 10001 and gid == 10001, f"expected 10001:10001, got {uid}:{gid}"
    nice_val, ionice_ok, ionice_detail = apply_low_priority()
    log(f"self-test: uid:gid={uid}:{gid} nice={nice_val} ionice_ok={ionice_ok} ({ionice_detail})")
    assert nice_val == 19, f"expected nice=19, got {nice_val}"

    # Verify /music is read-only and UID 10001:10001 can read + decode a real MP3 track.
    probe_path = os.path.join(MUSIC_ROOT, ".ro_probe")
    try:
        with open(probe_path, "wb"):
            pass
        raise AssertionError("/music is unexpectedly writable!")
    except OSError as exc:
        assert exc.errno in (errno.EROFS, errno.EACCES, errno.EPERM), f"unexpected errno: {exc}"
    log("self-test: /music read-only check OK")

    mp3s = sorted(
        f for f in os.listdir(MUSIC_ROOT) if f.lower().endswith(".mp3") and os.path.isfile(os.path.join(MUSIC_ROOT, f))
    )
    assert mp3s, "no .mp3 files found in /music to verify read access"
    sample_track = os.path.join(MUSIC_ROOT, mp3s[0])
    with open(sample_track, "rb") as fh:
        head = fh.read(65536)
    assert len(head) > 0, "could not read bytes from sample track"
    dec = subprocess.run(
        ["ffmpeg", "-nostdin", "-v", "error", "-t", "0.5", "-i", sample_track, "-f", "f32le", "-ac", "2", "-ar", "44100", "pipe:1"],
        capture_output=True,
        check=True,
    )
    assert len(dec.stdout) > 0, "ffmpeg failed to decode 0.5s from sample track"
    log(f"self-test: /music read+decode OK ({len(mp3s)} mp3s visible, read={len(head)}B, decoded={len(dec.stdout)}B)")

    # Verify /tmp writability (tmpfs under read_only rootfs).
    with tempfile.NamedTemporaryFile(dir="/tmp", delete=True) as tf:
        tf.write(b"ok")
        tf.flush()
    log("self-test: /tmp writable OK")

    # Verify flock mutual exclusion on /stems/.selftest.lock and clean up afterward.
    test_lock = os.path.join(STEMS_ROOT, ".selftest.lock")
    fd1 = fd2 = None
    try:
        fd1 = os.open(test_lock, os.O_CREAT | os.O_RDWR, 0o644)
        fcntl.flock(fd1, fcntl.LOCK_EX | fcntl.LOCK_NB)
        fd2 = os.open(test_lock, os.O_RDWR)
        try:
            fcntl.flock(fd2, fcntl.LOCK_EX | fcntl.LOCK_NB)
            raise AssertionError("second flock unexpectedly succeeded!")
        except BlockingIOError:
            pass
    finally:
        if fd2 is not None:
            os.close(fd2)
        if fd1 is not None:
            os.close(fd1)
        if os.path.exists(test_lock):
            os.unlink(test_lock)
    log("self-test: /stems flock mutual exclusion OK (cleaned up .selftest.lock)")

    # Verify libopus encoder availability.
    enc = subprocess.run(["ffmpeg", "-nostdin", "-hide_banner", "-encoders"], capture_output=True, text=True, check=True)
    assert "libopus" in enc.stdout, "libopus encoder missing in ffmpeg"
    log("self-test: ffmpeg libopus OK")

    # Verify baked model size & SHA-256.
    m_size, m_sha = verify_model_file(MODEL_PATH)
    log(f"self-test: model verified size={m_size} sha256={m_sha}")

    # Verify STFT -> Nyquist zero-pad -> iSTFT round-trip accuracy on band-limited stereo signal.
    win, inv_env = make_stft_helpers()
    t = np.arange(CHUNK_SIZE, dtype=np.float64) / SAMPLE_RATE
    left = (
        0.3 * np.sin(2 * np.pi * 110.0 * t)
        + 0.2 * np.cos(2 * np.pi * 440.0 * t)
        + 0.15 * np.sin(2 * np.pi * 3000.0 * t)
        + 0.1 * np.cos(2 * np.pi * 10000.0 * t)
    )
    right = (
        0.25 * np.cos(2 * np.pi * 220.0 * t)
        + 0.2 * np.sin(2 * np.pi * 1000.0 * t)
        + 0.15 * np.cos(2 * np.pi * 5000.0 * t)
        + 0.1 * np.sin(2 * np.pi * 12000.0 * t)
    )
    taper = np.hanning(CHUNK_SIZE).astype(np.float32)
    sig = (np.vstack([left, right]) * taper).astype(np.float32)
    spec = stft_chunk(sig, win)
    assert spec.shape == (1, 4, DIM_F, DIM_T), f"bad stft shape: {spec.shape}"
    rec = istft_chunk(spec, win, inv_env)
    assert rec.shape == sig.shape, f"bad istft shape: {rec.shape}"
    max_err = float(np.max(np.abs(sig - rec)))
    assert max_err < 1e-5, f"STFT/iSTFT round-trip error too large: {max_err}"
    log(f"self-test: STFT/iSTFT round-trip OK (max_abs_err={max_err:.2e})")

    # Verify offline ONNX Runtime session load & single dummy inference frame.
    t0 = time.monotonic()
    sess = build_session(MODEL_PATH)
    inp = sess.get_inputs()[0]
    out = sess.get_outputs()[0]
    providers = sess.get_providers()
    assert inp.shape[1:] == [4, DIM_F, DIM_T], f"unexpected input shape: {inp.shape}"
    assert out.shape[1:] == [4, DIM_F, DIM_T], f"unexpected output shape: {out.shape}"
    dummy = np.zeros((1, 4, DIM_F, DIM_T), dtype=np.float32)
    y = sess.run(None, {inp.name: dummy})[0]
    assert y.shape == (1, 4, DIM_F, DIM_T), f"unexpected output tensor shape: {y.shape}"
    dt = time.monotonic() - t0
    avail = get_mem_available_mb()
    log(
        f"self-test: ORT providers={providers} in={inp.shape} out={out.shape} "
        f"load+1frame={dt:.2f}s host_mem_avail={avail:.1f}MiB"
    )
    print("SELF-TEST OK", flush=True)
    return 0


def separate_song(song_id: str, input_path: str, allow_daytime: bool, force: bool) -> int:
    nice_val, ionice_ok, ionice_detail = apply_low_priority()
    log(f"start song_id={song_id} nice={nice_val} ionice_ok={ionice_ok} ({ionice_detail})")

    if not SONG_ID_RE.match(song_id):
        log(f"ERROR: invalid --song-id {song_id!r} (must match ^[A-Za-z0-9_-]+$)")
        return 2

    real_music_root = os.path.realpath(MUSIC_ROOT)
    real_input = os.path.realpath(input_path)
    if not real_input.startswith(real_music_root + os.sep) or not os.path.isfile(real_input):
        log(f"ERROR: invalid --input path (must be an existing file strictly under {MUSIC_ROOT}/)")
        return 2

    if not allow_daytime and not in_night_window():
        log(f"outside night window ({WINDOW_START}-{WINDOW_END} UTC); refusing daytime run (leave queued for tonight)")
        return 0

    avail_mb = get_mem_available_mb()
    if avail_mb < MIN_FREE_RAM_MB:
        log(f"host MemAvailable={avail_mb:.1f} MiB < {MIN_FREE_RAM_MB} MiB; skipping for retry later")
        return 0

    # Acquire persistent single-instance lock (never unlink .worker.lock to avoid inode race).
    lock_fd = os.open(LOCK_PATH, os.O_CREAT | os.O_RDWR, 0o644)
    try:
        try:
            fcntl.flock(lock_fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            log("another worker instance holds /stems/.worker.lock; exiting")
            return 0

        target_dir = os.path.join(STEMS_ROOT, song_id)
        if os.path.exists(target_dir):
            is_nonempty = (not os.path.isdir(target_dir)) or bool(os.listdir(target_dir))
            if is_nonempty and not force:
                log(f"target {target_dir} already exists and is non-empty (pass --force to replace); skipping")
                return 0

        t_start = time.monotonic()
        verify_model_file(MODEL_PATH)
        sess = build_session(MODEL_PATH)
        inp_name = sess.get_inputs()[0].name
        win, inv_env = make_stft_helpers()

        mix = decode_audio(real_input)
        n_orig = mix.shape[1]
        log(f"decoded {n_orig} samples ({n_orig / SAMPLE_RATE:.2f}s @ {SAMPLE_RATE} Hz stereo)")

        step = int(CHUNK_SIZE * (1.0 - CHUNK_OVERLAP))
        pad_l = CHUNK_SIZE // 2
        n_chunks = max(1, int(np.ceil((n_orig + pad_l) / step)))

        fade = np.hanning(CHUNK_SIZE + 2)[1:-1].astype(np.float32)
        primary_acc = np.zeros((2, n_orig), dtype=np.float32)
        w_acc = np.zeros(n_orig, dtype=np.float32)

        tmp_dir = os.path.join(STEMS_ROOT, f".tmp_{song_id}_{os.getpid()}")
        try:
            for idx in range(n_chunks):
                if not allow_daytime and not in_night_window():
                    log(f"night window closed at chunk {idx}/{n_chunks}; aborting cleanly without writing output")
                    return 0
                src_start = idx * step - pad_l
                chunk = extract_chunk(mix, src_start, CHUNK_SIZE)
                spec_in = stft_chunk(chunk, win)
                pred = sess.run(None, {inp_name: spec_in})[0]
                y_chunk = istft_chunk(pred, win, inv_env)
                dst_s = max(0, src_start)
                dst_e = min(n_orig, src_start + CHUNK_SIZE)
                if dst_e > dst_s:
                    cs = dst_s - src_start
                    ce = cs + (dst_e - dst_s)
                    primary_acc[:, dst_s:dst_e] += y_chunk[:, cs:ce] * fade[cs:ce]
                    w_acc[dst_s:dst_e] += fade[cs:ce]
                if (idx + 1) % 10 == 0 or (idx + 1) == n_chunks:
                    log(f"progress {idx + 1}/{n_chunks} chunks ({time.monotonic() - t_start:.1f}s)")

            del sess
            gc.collect()
            primary = (primary_acc / np.maximum(w_acc, 1e-8)).astype(np.float32, copy=False) * COMPENSATE
            del primary_acc, w_acc
            gc.collect()

            if PRIMARY_STEM == "Vocals":
                vocals = primary
                inst = (mix - vocals).astype(np.float32, copy=False)
            else:
                inst = primary
                vocals = (mix - inst).astype(np.float32, copy=False)
            del mix, primary
            gc.collect()

            os.makedirs(tmp_dir, mode=0o755, exist_ok=False)
            inst_path = os.path.join(tmp_dir, "instrumental.opus")
            voc_path = os.path.join(tmp_dir, "vocals.opus")
            meta_path = os.path.join(tmp_dir, "meta.json")
            encode_opus(inst, inst_path, "128k")
            del inst
            gc.collect()
            encode_opus(vocals, voc_path, "96k")
            del vocals
            gc.collect()

            elapsed = time.monotonic() - t_start
            meta = {
                "song_id": song_id,
                "model": MODEL_NAME,
                "model_sha256": MODEL_SHA256,
                "primary_stem": PRIMARY_STEM,
                "sample_rate": SAMPLE_RATE,
                "samples": n_orig,
                "duration_sec": round(n_orig / SAMPLE_RATE, 3),
                "compensate": COMPENSATE,
                "n_fft": N_FFT,
                "hop_length": HOP_LENGTH,
                "dim_f": DIM_F,
                "dim_t": DIM_T,
                "elapsed_sec": round(elapsed, 2),
                "created_utc": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            }
            with open(meta_path, "w", encoding="utf-8") as mf:
                json.dump(meta, mf, indent=2)

            # Atomic publish (safe swap if target_dir already exists).
            if os.path.exists(target_dir):
                old_dir = os.path.join(STEMS_ROOT, f".old_{song_id}_{os.getpid()}")
                os.rename(target_dir, old_dir)
                try:
                    os.rename(tmp_dir, target_dir)
                except OSError:
                    os.rename(old_dir, target_dir)
                    raise
                if os.path.isdir(old_dir):
                    shutil.rmtree(old_dir)
                else:
                    os.unlink(old_dir)
            else:
                os.rename(tmp_dir, target_dir)

            log(f"done song_id={song_id} elapsed={elapsed:.2f}s -> {target_dir}")
            return 0
        finally:
            if os.path.isdir(tmp_dir):
                shutil.rmtree(tmp_dir, ignore_errors=True)
    finally:
        os.close(lock_fd)


def main() -> int:
    parser = argparse.ArgumentParser(description="CPU-only MDX-Net vocal-separation worker")
    parser.add_argument("--self-test", action="store_true", help="Verify runtime guards, model hash, STFT, and ORT")
    parser.add_argument("--song-id", help="Navidrome song ID (^[A-Za-z0-9_-]+$)")
    parser.add_argument("--input", help="Input audio path strictly under /music/")
    parser.add_argument("--allow-daytime", action="store_true", help="Override 01:00-06:00 UTC window (owner approval only)")
    parser.add_argument("--force", action="store_true", help="Replace existing non-empty /stems/<song-id>/")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test()
    if not args.song_id or not args.input:
        parser.error("--song-id and --input are required unless --self-test is passed")
    return separate_song(args.song_id, args.input, args.allow_daytime, args.force)


if __name__ == "__main__":
    sys.exit(main())
