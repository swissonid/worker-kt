#!/bin/sh
# Runs the integration tests of workers-rs, unmodified, against the Worker in src, which is a port of
# the Rust Worker they were written for. Arguments are passed on to vitest.
#
# The two container tests need Docker, and are skipped unless TEST_CONTAINER_NAME is set, to any name.
set -eu
cd "$(dirname "$0")"

commit=29662fb
suite=build/workers-rs

if [ "$(git -C $suite rev-parse --short=7 HEAD 2>/dev/null)" != $commit ]; then
    rm -rf $suite
    git clone --quiet --filter=blob:none --no-checkout https://github.com/cloudflare/workers-rs $suite
    git -C $suite sparse-checkout set --no-cone /test/tests /test/public /test/container-echo
    git -C $suite checkout --quiet $commit
fi
[ -d node_modules ] || npm install

../gradlew -p ../examples -q :parity-test:buildWorker
rm -rf $suite/test/build
cp -R build/worker $suite/test/build
echo 'export * from "./index.mjs"; export { default } from "./index.mjs";' > $suite/test/build/index.js

if [ -n "${TEST_CONTAINER_NAME:-}" ]; then
    docker build --quiet --tag worker-dev/echocontainer:latest $suite/test/container-echo
    # Miniflare needs this image to connect to containers, but does not download it.
    docker pull --quiet "$(grep -oE 'cloudflare/proxy-everything:[a-z0-9]+@sha256:[a-f0-9]+' \
        node_modules/miniflare/dist/src/index.js | head -1)"
fi

cp test/*.spec.ts $suite/test/tests/

# Left out, as they are about WebAssembly:
#   panic.spec.ts   Rust panics, and traps that leave the instance unusable
#   signal.spec.ts  the warning a WebAssembly instance gets before it exceeds its CPU time
cd $suite/test
WORKERD_ALL_AUTOGATES=1 NODE_OPTIONS=--experimental-vm-modules exec ../../../node_modules/.bin/vitest run \
    --exclude '**/panic.spec.ts' --exclude '**/signal.spec.ts' "$@"
