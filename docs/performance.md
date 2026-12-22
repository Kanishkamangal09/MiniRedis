# Performance

All numbers on this page were measured on one machine on 2026-12-22. They show relative effects of
changes, not production capacity. Every figure comes from a real run; nothing is estimated.

## Setup

| Item            | Value                                                                 |
|-----------------|-----------------------------------------------------------------------|
| Machine         | Apple M4 MacBook Air, 10 cores (4 performance + 6 efficiency), 16 GB  |
| OS / JDK        | macOS 26.6.2, OpenJDK 27.0.1.1 (code compiled for Java 21)            |
| Load generator  | `redis-benchmark` 8.12.2 on the same machine, over loopback           |
| Comparison      | Redis 8.12.2, `--save '' --appendonly no`                             |
| Background load | load average about 1.8 before testing (browser and IDE open)          |

Workloads, via [`scripts/benchmark.sh`](../scripts/benchmark.sh), median of 3 runs:

- **plain**: 50 clients, one command per round trip, 200,000 requests, 100,000 random keys.
- **pipelined**: 50 clients, 16 commands per round trip (`-P 16`), 2,000,000 requests.

Persistence is off (`--no-aof`) unless stated.

## Summary

| Workload (requests/s, median of 3) | Phase 9 MiniRedis | Phase 10 MiniRedis | Redis 8.12.2 |
|------------------------------------|------------------:|-------------------:|-------------:|
| plain SET                          | 225,479           | 219,780            | 245,700      |
| plain GET                          | 232,019           | 215,750            | 250,941      |
| pipelined SET                      | 1,516,300         | 2,743,484          | 1,651,528    |
| pipelined GET                      | 1,562,500         | 2,832,861          | 2,227,172    |
| pipelined SET p99 latency          | 0.775 ms          | 0.239 ms           | 0.615 ms     |
| 100 clients connected              | **hangs**         | works              | works        |

**Read the Redis column with care.** MiniRedis runs one thread per client across all 10 cores. Redis
executes commands on a single thread by design. MiniRedis's higher pipelined number therefore does
not mean it is more efficient; CPU usage was not measured. Plain (non-pipelined) throughput is
limited by network round trips, and there Redis is about 10% ahead.

## What was changed, and what each change did

Each step was measured on its own (median of 3 runs, requests/s):

| Version | Change                                   | plain SET | plain GET | pipelined SET | pipelined GET |
|---------|------------------------------------------|----------:|----------:|--------------:|--------------:|
| v0      | Phase 9: fixed pool of 64 platform threads | 225,479 | 232,019   | 1,516,300     | 1,562,500     |
| v1      | virtual thread per client                | 210,970   | 216,450   | 1,262,626     | 1,271,456     |
| v2      | own read buffer, allocation-free parsing, direct reply encoding | 202,224 | 217,391 | 1,230,769 | 1,243,008 |
| v3      | flush replies only when no input is queued | 219,780 | 215,750   | 2,743,484     | 2,832,861     |

### 1. Virtual threads: fixed a hang, cost some throughput

Benchmarking with 100 clients made the Phase 9 server hang. Each client held one of the 64 pool
threads for as long as it stayed connected, even while idle, so clients 65 to 100 waited forever.
The same flaw let anyone lock the server with 64 idle connections.

Each client now gets a Java 21 virtual thread, and the limit is a `--max-clients` setting (default
10,000, like Redis). A client over the limit is refused with `ERR max number of clients reached`
instead of hanging.

| Clients (single run) | v0          | v1 plain SET / GET  | v3 plain SET / GET  | v3 pipelined SET / GET |
|----------------------|-------------|---------------------|---------------------|------------------------|
| 100                  | did not finish in 20 s | 213,904 / 221,729 |              |                        |
| 1,000                | not tested  | 200,602 / 201,816   | 183,486 / 189,274   | 2,375,297 / 2,597,403  |

At 1,000 clients the median latency is about 2.5 ms. That follows from Little's Law: with 1,000
requests always in flight at about 200,000 requests/s, each waits about 1,000 / 200,000 = 5 ms
round trip in the queue.

The cost: at 50 clients, pipelined throughput fell about 17%. A blocked virtual thread is parked
and woken through the JVM's I/O poller, an extra hand-off compared with a platform thread blocking
directly in the kernel. Correctness and scalability were judged worth more than peak throughput.

### 2. Faster parser: no throughput gain, less garbage

A Java Flight Recorder (JFR) profile of v1 under pipelined load showed `RespReader.readLine`, the
per-byte locked `BufferedInputStream.read()` and per-line `ByteArrayOutputStream` objects near the
top: the last were 27% of sampled allocations. v2 gives the reader its own 16 KB buffer, parses
length lines directly from bytes, and encodes replies straight into the socket buffer.

Throughput did not improve. The lesson: a sampling profiler shows where Java code spends CPU, but
not time spent waiting in system calls, and the real limit was I/O. The change still reduced GC
work (JFR, 10 million pipelined SETs each):

|                     | v0       | v3       |
|---------------------|---------:|---------:|
| GC pauses           | 35       | 21       |
| Total pause time    | 104 ms   | 66.3 ms  |
| Median / max pause  | 3.18 / 6.16 ms | 3.39 / 5.60 ms |
| Allocation samples  | 2,026    | 1,182    |

### 3. Batched flushes: the big win

Every reply used to be flushed on its own, so a pipeline of 16 commands cost 16 socket writes.
Now replies accumulate while more commands are already buffered, and are flushed together when
the input runs dry. Pipelined throughput rose 2.2x and p99 latency fell from about 0.8 ms to
0.25 ms. Plain throughput is unchanged, as expected: one command per round trip means one reply
per flush either way.

## Cost of persistence (v3, single runs)

| Mode                | Workload                    | requests/s | latency              |
|---------------------|-----------------------------|-----------:|----------------------|
| no AOF              | plain SET (median, above)   | 219,780    | p99 0.23 ms          |
| AOF `everysec`      | plain SET                   | 102,512    | p99 2.16 ms          |
| AOF `everysec`      | plain INCR                  | 106,045    | p99 1.70 ms          |
| AOF `everysec`      | pipelined SET               | 383,583    | p99 6.88 ms          |
| AOF `always`        | SET, 1 client               | 259        | p50 3.96 ms          |
| AOF `always`        | SET, 50 clients             | 272        | p50 184 ms           |

- With `everysec`, every write takes the executor-wide write lock and makes one `write()` system
  call, so writes no longer run in parallel. Reads are unaffected.
- With `always`, each write waits about 4 ms for the SSD to confirm the fsync. With 50 clients they
  queue behind the write lock, so each waits for everyone ahead of it.

## Why no JMH

JMH measures small pieces of code in isolation. Every bottleneck found here was in I/O and
threading, which only an end-to-end tool like `redis-benchmark` exercises. A JMH benchmark of
`RespReader` would have shown v2 as a large win while the real server got no faster.

## Ideas not implemented

- **Group commit for `always`.** Let writes that arrive during one fsync share the next fsync
  instead of each paying 4 ms. Redis does this by fsyncing once per event-loop iteration.
- **Batch AOF appends.** Write all log entries queued during one flush cycle with one system call,
  keeping the "nothing lost on process crash" guarantee.
- **Finer write locking.** Per-key lock striping could let writes to different keys log in parallel,
  but ordering across keys would need care.
- **Event loop with NIO.** One thread multiplexing all sockets, like Redis, instead of a thread per
  client.

## Reproduce

```bash
mvn package -DskipTests
java -jar target/miniredis-server-0.1.0-SNAPSHOT.jar --port 6401 --no-aof    # terminal 1
scripts/benchmark.sh 6401 3                                                  # terminal 2
```

Profile with Java Flight Recorder, then inspect the recording:

```bash
java -XX:StartFlightRecording=filename=miniredis.jfr,settings=profile \
     -jar target/miniredis-server-0.1.0-SNAPSHOT.jar --port 6401 --no-aof
jfr view hot-methods miniredis.jfr
jfr view allocation-by-site miniredis.jfr
jfr view gc-pauses miniredis.jfr
```

Results vary between runs and machines. Close other applications and compare medians, not single
runs.
