#!/usr/bin/env bash
# Run identical core wire cases against the private helper and an isolated X.Org server.
set -euo pipefail
cd "$(dirname "$0")/.."
state=$(mktemp -d)
server=
cleanup() {
  if [[ -n $server ]]; then kill "$server" 2>/dev/null || true; wait "$server" 2>/dev/null || true; fi
  rm -r "$state"
}
trap cleanup EXIT
Xvfb -displayfd 3 -screen 0 640x480x24 -nolisten tcp -noreset -ac \
  3>"$state/number" >"$state/xvfb.log" 2>&1 &
server=$!
for ((i=0;i<60;i++)); do
  if [[ -s $state/number ]]; then break; fi
  if ! kill -0 "$server" 2>/dev/null; then cat "$state/xvfb.log" >&2; exit 1; fi
  sleep .1
done
read -r number <"$state/number"
test -S "/tmp/.X11-unix/X$number"
./mvnw -B -ntp -Dx11.reference.socket="/tmp/.X11-unix/X$number" "$@" clean verify
