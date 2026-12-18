FROM rust:1.71.0-bookworm AS builder
RUN apt-get update \
    && apt-get install -y --no-install-recommends libssl-dev pkg-config \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /build/rathole
COPY --from=rathole_source . .
RUN cargo build --locked --release --bin rathole

FROM rust:1.92-bookworm AS client
WORKDIR /build/client
COPY --from=summer_source Cargo.toml Cargo.lock ./
COPY --from=summer_source src ./src
RUN cargo build --locked --release --bin summer-client && strip target/release/summer-client

FROM debian:bookworm-slim
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates libssl3 \
    && rm -rf /var/lib/apt/lists/*
ARG RATHOLE_REVISION
ARG RATHOLE_VERSION
LABEL org.opencontainers.image.title="Summer-managed rathole" \
      org.opencontainers.image.version="${RATHOLE_VERSION}" \
      org.opencontainers.image.revision="${RATHOLE_REVISION}"
COPY --from=builder /build/rathole/target/release/rathole /usr/local/bin/rathole
COPY --from=client /build/client/target/release/summer-client /usr/local/bin/summer-client
USER 1000:1000
ENTRYPOINT ["/usr/local/bin/summer-client", "network"]
