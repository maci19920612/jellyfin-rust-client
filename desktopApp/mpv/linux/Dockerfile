# Builds the Linux libmpv bundle from Ubuntu 22.04's libmpv1 (mpv 0.34.1); see bundle-libmpv.sh.
# The bundle uses the user's glibc, so the image sets the floor: glibc 2.35 (Ubuntu 22.04, Debian 12
# and later). mpv 0.34 has everything the player calls, the software render API included (0.33+).
# Pinned by digest (a multi-arch index with amd64 and arm64).
FROM ubuntu:jammy-20261114.1@sha256:b000e69a50ff940390233025e7a337fb8469b509e2334fa4d018ac30f3e18cdb
RUN apt-get update \
 && apt-get install -y --no-install-recommends libmpv1 patchelf \
 && rm -rf /var/lib/apt/lists/*
COPY bundle-libmpv.sh /usr/local/bin/bundle-libmpv.sh
ENTRYPOINT ["bash", "/usr/local/bin/bundle-libmpv.sh", "/out"]
