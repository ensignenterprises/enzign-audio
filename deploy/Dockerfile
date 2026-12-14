# Enzign Archive server image. Build from the repository root with the
# server module as the context:
#   docker buildx build -f deploy/Dockerfile --build-arg VERSION=1.2.3 server
# The Go stage cross-compiles on the build machine, so only the runtime
# stage's package install runs under emulation for a foreign platform.

FROM --platform=$BUILDPLATFORM golang:1.27.5-alpine@sha256:116c17d8c68fa18fe4d06e6701246279c4640780f2b45d91282fa33b3bc8e3b1 AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN --mount=type=cache,target=/go/pkg/mod go mod download
COPY . .
ARG TARGETOS TARGETARCH VERSION=dev
# SQLite is the pure-Go modernc driver, so the binary needs no cgo.
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH go build -trimpath \
      -ldflags "-s -w -X github.com/ensignenterprises/enzign-audio/server/internal/platform/buildinfo.Version=${VERSION}" \
      -o /out/enzign-audio ./cmd/enzign-audio

FROM alpine:3.25@sha256:69447917796609cfd4bc55d0e4989e311549510ca3c5ee4eb768e25dce5f78bc
# FFmpeg and FFprobe run as separate processes for scanning and transcoding.
# curl only serves the health check over the admin socket. tzdata lets TZ
# set the time shown on pairing codes.
RUN apk add --no-cache ffmpeg curl tzdata \
    && install -d -m 0700 -o 10001 -g 10001 /data
COPY --from=build /out/enzign-audio /usr/local/bin/enzign-audio

# Inside a container the server binds every interface. Set
# ENZIGN_AUDIO_LAN_ADVERTISE to the host's LAN IP and publish the same port.
ENV ENZIGN_AUDIO_DATA_DIR=/data \
    ENZIGN_AUDIO_LISTEN=0.0.0.0:4533
USER 10001:10001
EXPOSE 4533
VOLUME /data

# The HTTPS port answers only paired devices, so the check asks the admin
# socket, which needs no credential (ADR 0012).
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --start-interval=2s --retries=3 \
    CMD curl -fsS -o /dev/null --unix-socket "$ENZIGN_AUDIO_DATA_DIR/admin.sock" http://admin/api/v1/system/health || exit 1

ENTRYPOINT ["enzign-audio"]
