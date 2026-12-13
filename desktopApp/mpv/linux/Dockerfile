# Builds the Linux libmpv bundle from Debian's libmpv2 package; see bundle-libmpv.sh.
# Pinned by digest (a multi-arch index: amd64 and arm64).
FROM debian:trixie-20261123-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0
RUN apt-get update \
 && apt-get install -y --no-install-recommends libmpv2 patchelf \
 && rm -rf /var/lib/apt/lists/*
COPY bundle-libmpv.sh /usr/local/bin/bundle-libmpv.sh
ENTRYPOINT ["bash", "/usr/local/bin/bundle-libmpv.sh", "/out"]
