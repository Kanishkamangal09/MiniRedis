#!/usr/bin/env bash
# Benchmarks a MiniRedis (or Redis) server with redis-benchmark and prints the
# MEDIAN requests/second of several runs for each test.
#
# Usage:
#   scripts/benchmark.sh <port> [runs]
#
# Start the server yourself first, for example:
#   java -jar target/miniredis-server-0.1.0-SNAPSHOT.jar --port 6401 --no-aof
#   scripts/benchmark.sh 6401
#
# Two workloads:
#   plain      50 clients, one command at a time (latency-bound)
#   pipelined  50 clients, 16 commands per round trip (throughput-bound)
set -euo pipefail

PORT="${1:?usage: scripts/benchmark.sh <port> [runs]}"
RUNS="${2:-3}"
OUT="$(mktemp)"

for run in $(seq 1 "$RUNS"); do
  redis-benchmark -p "$PORT" -c 50 -n 200000 -r 100000 -t set,get,incr,lpush,sadd --csv 2>/dev/null \
    | grep -v '"test"' | sed 's/^"/"plain /' >> "$OUT"
  redis-benchmark -p "$PORT" -c 50 -n 2000000 -r 100000 -P 16 -t set,get --csv 2>/dev/null \
    | grep -v '"test"' | sed 's/^"/"pipelined /' >> "$OUT"
done

# Median requests/second and median p99 latency per test.
echo "test,median_rps,median_p99_ms (of $RUNS runs)"
awk -F'","' '
  { gsub(/"/, "", $1); gsub(/"/, "", $2); gsub(/"/, "", $7);
    rps[$1] = rps[$1] " " $2; p99[$1] = p99[$1] " " $7; if (!($1 in seen)) { order[++n] = $1; seen[$1] = 1 } }
  function median(list,   a, k, i, j, t) {
    k = split(list, a, " ");
    for (i = 1; i <= k; i++) for (j = i + 1; j <= k; j++) if (a[j] + 0 < a[i] + 0) { t = a[i]; a[i] = a[j]; a[j] = t }
    return a[int((k + 1) / 2)]
  }
  END { for (i = 1; i <= n; i++) printf "%s,%.0f,%s\n", order[i], median(rps[order[i]]), median(p99[order[i]]) }
' "$OUT"
rm -f "$OUT"
