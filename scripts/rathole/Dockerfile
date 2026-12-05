FROM rust:1.71.0-bookworm AS builder
RUN apt-get update \
    && apt-get install -y --no-install-recommends libssl-dev pkg-config \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /build/rathole
COPY --from=rathole_source . .
RUN cargo build --locked --release --bin rathole

FROM debian:bookworm-slim
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates libssl3 python3 \
    && rm -rf /var/lib/apt/lists/*
ARG RATHOLE_REVISION
ARG RATHOLE_VERSION
LABEL org.opencontainers.image.title="Summer-managed rathole" \
      org.opencontainers.image.version="${RATHOLE_VERSION}" \
      org.opencontainers.image.revision="${RATHOLE_REVISION}"
COPY --from=builder /build/rathole/target/release/rathole /usr/local/bin/rathole
COPY agent.py /opt/rathole/agent.py
USER 1000:1000
ENTRYPOINT ["python3", "/opt/rathole/agent.py"]
