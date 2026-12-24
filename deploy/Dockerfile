# Enzign Archive server image. Build from the repository root with the
# server module as the context:
#   docker buildx build -f deploy/Dockerfile --build-arg VERSION=1.2.3 server
# The Go stage cross-compiles on the build machine. Only package installs and
# the small voice-denoise program build under emulation for a foreign platform.

FROM --platform=$BUILDPLATFORM golang:1.27.5-alpine@sha256:116c17d8c68fa18fe4d06e6701246279c4640780f2b45d91282fa33b3bc8e3b1 AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN --mount=type=cache,target=/go/pkg/mod go mod download
COPY . .
# UPDATER_TAGS=smoke is for tests/deploy/updater.sh only: that updater trusts
# unsigned images.
ARG TARGETOS TARGETARCH VERSION=dev UPDATER_TAGS=
# SQLite is the pure-Go modernc driver, so the binary needs no cgo.
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH go build -trimpath \
      -tags "${UPDATER_TAGS}" \
      -ldflags "-s -w -X github.com/ensignenterprises/enzign-audio/server/internal/platform/buildinfo.Version=${VERSION}" \
      -o /out/ ./cmd/enzign-audio ./cmd/enzign-updater

# Speech cleanup runs as a separate process, like FFmpeg (ADR 0022). The model
# is DPDFNet-4 from https://huggingface.co/Ceva-IP/DPDFNet, under Apache-2.0.
FROM alpine:3.25@sha256:69447917796609cfd4bc55d0e4989e311549510ca3c5ee4eb768e25dce5f78bc AS voice
RUN apk add --no-cache gcc musl-dev onnxruntime-dev
COPY cmd/voice-denoise/denoise.c /src/
RUN gcc -O2 -Wall -Wextra -Werror -I/usr/include/onnxruntime /src/denoise.c \
      -o /usr/local/bin/voice-denoise -lonnxruntime -lm
ADD --chmod=0644 --checksum=sha256:42a386d3601922f474c4309927e1f471cce422e9bd8e3fd3967bb943bac36c01 \
      https://huggingface.co/Ceva-IP/DPDFNet/resolve/dd6818d00f50c836fed43a6243ebe49116de5964/onnx/dpdfnet4.onnx \
      /usr/local/share/enzign-audio/dpdfnet4.onnx
ADD --chmod=0644 --checksum=sha256:c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4 \
      https://raw.githubusercontent.com/ceva-ip/DPDFNet/9bd9844a227bb6aa57e55588d8d0e961fcff1c46/LICENSE \
      /usr/local/share/enzign-audio/dpdfnet4.LICENSE

# The updater is an image of its own (--target updater), so the server never
# comes with Docker's tools (ADR 0027).
FROM alpine:3.25@sha256:69447917796609cfd4bc55d0e4989e311549510ca3c5ee4eb768e25dce5f78bc AS updater
RUN apk add --no-cache docker-cli docker-cli-compose cosign
COPY --from=build /out/enzign-updater /usr/local/bin/enzign-updater
VOLUME /state
ENTRYPOINT ["enzign-updater"]

FROM alpine:3.25@sha256:69447917796609cfd4bc55d0e4989e311549510ca3c5ee4eb768e25dce5f78bc
# FFmpeg and FFprobe run as separate processes for scanning and transcoding.
# ONNX Runtime runs the voice model. curl only serves the health check over
# the admin socket. tzdata lets TZ set the time shown on pairing codes.
RUN apk add --no-cache ffmpeg onnxruntime curl tzdata \
    && install -d -m 0700 -o 10001 -g 10001 /data
COPY --from=build /out/enzign-audio /usr/local/bin/enzign-audio
COPY --from=voice /usr/local/bin/voice-denoise /usr/local/bin/voice-denoise
COPY --from=voice /usr/local/share/enzign-audio /usr/local/share/enzign-audio

# Inside a container the server binds every interface. Set
# ENZIGN_AUDIO_LAN_ADVERTISE to the host's LAN IP and publish the same port.
ENV ENZIGN_AUDIO_DATA_DIR=/data \
    ENZIGN_AUDIO_LISTEN=0.0.0.0:4533 \
    ENZIGN_AUDIO_VOICE_DENOISER=voice-denoise \
    ENZIGN_AUDIO_VOICE_MODEL=/usr/local/share/enzign-audio/dpdfnet4.onnx
USER 10001:10001
EXPOSE 4533
VOLUME /data

# The HTTPS port answers only paired devices, so the check asks the admin
# socket, which needs no credential (ADR 0012).
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --start-interval=2s --retries=3 \
    CMD curl -fsS -o /dev/null --unix-socket "$ENZIGN_AUDIO_DATA_DIR/admin.sock" http://admin/api/v1/system/health || exit 1

ENTRYPOINT ["enzign-audio"]
