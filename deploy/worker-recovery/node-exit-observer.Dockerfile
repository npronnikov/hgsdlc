FROM rust:1.84.0-bookworm@sha256:e6e40c05cfe7dd55ad13794333d31b6d0818f0c6086876e7dc65871e6c8c0b21 AS build
COPY node_exit_observer.c /tmp/node_exit_observer.c
RUN cc -std=c17 -O2 -Wall -Wextra -Werror -static /tmp/node_exit_observer.c -o /node-exit-observer

FROM scratch
COPY --from=build /node-exit-observer /node-exit-observer
ENTRYPOINT ["/node-exit-observer"]
