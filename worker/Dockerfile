# CPU-only offline vocal-separation worker (ONNX Runtime + UVR-MDX-NET-Inst_HQ_3).
# Base image pinned by tag + Docker Hub manifest digest (verified 2026-12-17).
FROM python:3.12-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64

# Official Ultimate Vocal Remover (TRvlvr/model_repo) release asset & trusted
# upstream SHA-256 checksum (66,759,214 bytes), cross-verified across 3 independent
# Git-LFS pointer records (seanghay/uvr_models, Politrees/UVR_resources,
# Blane187/all_public_uvr_models) before downloading.
ARG MODEL_URL="https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/UVR-MDX-NET-Inst_HQ_3.onnx"
ARG MODEL_SIZE="66759214"
ARG MODEL_SHA256="317554b07fe1ea5279a77f2b1520a41ea4b93432560c4ffd08792c30fddf9adc"

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    OMP_NUM_THREADS=2 \
    OPENBLAS_NUM_THREADS=2 \
    MKL_NUM_THREADS=2 \
    NUMEXPR_NUM_THREADS=2 \
    VECLIB_MAXIMUM_THREADS=2 \
    ORT_MODEL_PATH=/app/models/UVR-MDX-NET-Inst_HQ_3.onnx

RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg util-linux ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd -g 10001 worker \
    && useradd -u 10001 -g 10001 -m -s /usr/sbin/nologin worker \
    && mkdir -p /app/models

WORKDIR /app

COPY requirements.txt /app/requirements.txt
RUN pip install --no-cache-dir --only-binary=:all: -r /app/requirements.txt

RUN python3 -c "import urllib.request; urllib.request.urlretrieve('${MODEL_URL}', '/app/models/UVR-MDX-NET-Inst_HQ_3.onnx')" \
    && test "$(wc -c < /app/models/UVR-MDX-NET-Inst_HQ_3.onnx)" -eq "${MODEL_SIZE}" \
    && echo "${MODEL_SHA256}  /app/models/UVR-MDX-NET-Inst_HQ_3.onnx" | sha256sum -c - \
    && chmod 0444 /app/models/UVR-MDX-NET-Inst_HQ_3.onnx

COPY separate.py /app/separate.py
RUN chmod 0555 /app/separate.py /app /app/models

USER 10001:10001

ENTRYPOINT ["nice", "-n", "19", "python3", "-u", "/app/separate.py"]
