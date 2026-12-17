# CPU-only offline vocal-separation worker (ONNX Runtime + UVR_MDXNET_1_9703).
# Base image pinned by tag + Docker Hub manifest digest (verified 2026-12-17).
FROM python:3.12-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64

# Official Ultimate Vocal Remover (TRvlvr/model_repo) release asset & trusted
# upstream SHA-256 checksum (29,704,436 bytes), cross-verified across 3 independent
# Git-LFS pointer records (seanghay/uvr_models, Politrees/UVR_resources,
# Blane187/all_public_uvr_models) before downloading.
ARG MODEL_URL="https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/UVR_MDXNET_1_9703.onnx"
ARG MODEL_SIZE="29704436"
ARG MODEL_SHA256="229ad3bb96a037e89d8ed86732d6d3675856e6a07c3e3f02896eac01ec7ee4be"

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    OMP_NUM_THREADS=2 \
    OPENBLAS_NUM_THREADS=2 \
    MKL_NUM_THREADS=2 \
    NUMEXPR_NUM_THREADS=2 \
    VECLIB_MAXIMUM_THREADS=2 \
    ORT_MODEL_PATH=/app/models/UVR_MDXNET_1_9703.onnx

RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg util-linux ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd -g 10001 worker \
    && useradd -u 10001 -g 10001 -m -s /usr/sbin/nologin worker \
    && mkdir -p /app/models

WORKDIR /app

COPY requirements.txt /app/requirements.txt
RUN pip install --no-cache-dir --only-binary=:all: -r /app/requirements.txt

RUN python3 -c "import urllib.request; urllib.request.urlretrieve('${MODEL_URL}', '/app/models/UVR_MDXNET_1_9703.onnx')" \
    && test "$(wc -c < /app/models/UVR_MDXNET_1_9703.onnx)" -eq "${MODEL_SIZE}" \
    && echo "${MODEL_SHA256}  /app/models/UVR_MDXNET_1_9703.onnx" | sha256sum -c - \
    && chmod 0444 /app/models/UVR_MDXNET_1_9703.onnx

COPY separate.py /app/separate.py
RUN chmod 0555 /app/separate.py /app /app/models

USER 10001:10001

ENTRYPOINT ["nice", "-n", "19", "python3", "-u", "/app/separate.py"]
