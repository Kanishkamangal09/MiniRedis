# MiniRedis

An educational, Redis-inspired in-memory key-value database and TCP server, written in plain Java.

The goal is to understand how a system like Redis works internally by building a simplified but
real implementation: storage engine, command parser, network server, expiration, concurrency,
persistence and the RESP2 protocol.

## Status

All ten phases complete: a concurrent TCP server speaking RESP2, so the official `redis-cli` can
connect. Supports strings, lists, sets and sorted sets, key expiration, and append-only-file
persistence. A separate Spring Boot application exposes it as a REST API. Performance has been
measured and tuned with `redis-benchmark` and Java Flight Recorder.

## Supported commands

30 commands across four data types. Command names are case-insensitive.

**Generic** (any key type)

| Command              | Reply                                      |
|----------------------|--------------------------------------------|
| `PING`               | `PONG`                                     |
| `ECHO message`       | the message                                |
| `DEL key`            | `1` if removed, `0` if missing             |
| `EXISTS key`         | `1` or `0`                                 |
| `EXPIRE key seconds` | `1` if set, `0` if no such key             |
| `PEXPIREAT key ms`   | expire at an absolute Unix time in ms      |
| `TTL key`            | seconds left, `-1` no expiry, `-2` no key  |
| `TYPE key`           | `string`, `list`, `set`, `zset` or `none`  |
| `DBSIZE`             | number of keys                             |
| `QUIT`               | `OK`, then the connection closes           |
| `REWRITEAOF`         | compacts the append-only file, `OK`        |

**Strings**

| Command                      | Reply                                     |
|------------------------------|-------------------------------------------|
| `SET key value [EX seconds]` | `OK`                                      |
| `GET key`                    | the value, or `(nil)`                     |
| `INCR key`                   | the new integer (missing key starts at 0) |

**Lists**

| Command                        | Reply                             |
|--------------------------------|-----------------------------------|
| `LPUSH key value [value ...]`  | new length                        |
| `RPUSH key value [value ...]`  | new length                        |
| `LPOP key` / `RPOP key`        | removed element, or `(nil)`       |
| `LLEN key`                     | length                            |
| `LRANGE key start stop`        | elements, negative indexes count from the end |

**Sets**

| Command                       | Reply                             |
|-------------------------------|-----------------------------------|
| `SADD key member [member ...]`| number of new members             |
| `SREM key member [member ...]`| number removed                    |
| `SISMEMBER key member`        | `1` or `0`                        |
| `SMEMBERS key`                | all members, unordered            |
| `SCARD key`                   | number of members                 |

**Sorted sets**

| Command                                    | Reply                                |
|--------------------------------------------|--------------------------------------|
| `ZADD key score member [score member ...]` | number of new members                |
| `ZREM key member [member ...]`             | number removed                       |
| `ZRANGE key start stop [WITHSCORES]`       | members by ascending score           |
| `ZRANK key member`                         | 0-based position, or `(nil)`         |
| `ZSCORE key member`                        | the score, or `(nil)`                |
| `ZCARD key`                                | number of members                    |

Errors are replied as `ERR <message>`. Using a key as the wrong type (for example `LPUSH` on a
string) replies `WRONGTYPE Operation against a key holding the wrong kind of value`.

## Architecture

```
                        ┌──────────────────────── MiniRedis server (plain Java) ────────────────────────┐
 redis-cli ─┐           │                                                                                │
            ├─ RESP2 ──▶│ RedisServer ─▶ RespReader ─▶ CommandExecutor ─▶ *Commands ─▶ MemoryStore      │
 REST API ──┘   TCP     │ (thread pool)  RespEncoder ◀─ Reply                     │      ▲              │
  (Spring Boot)         │                                     AppendOnlyFile ◀────┘      ExpirationSweeper│
                        └────────────────────────────────────────────────────────────────────────────────┘
```

## Performance

Measured with `redis-benchmark` on an Apple M4 laptop, 50 clients, median of 3 runs, persistence off:

| Workload        | requests/s | p99 latency |
|-----------------|-----------:|------------:|
| plain GET       | 215,750    | 0.22 ms     |
| pipelined GET   | 2,832,861  | 0.26 ms     |
| pipelined SET   | 2,743,484  | 0.24 ms     |

Phase 10 found and fixed a hang with more than 64 clients (now virtual threads, 1,000 clients
tested) and doubled pipelined throughput by batching reply flushes. Methodology, all measurements,
the comparison with Redis and its caveats are in [docs/performance.md](docs/performance.md).

## Spring Boot REST API

[`miniredis-rest-api/`](miniredis-rest-api/README.md) is a separate Spring Boot 4 application that
uses MiniRedis as its data store. It has its own RESP client with a connection pool, REST endpoints
under `/api/keys`, problem-detail error responses, an Actuator health check that pings MiniRedis,
and Micrometer metrics for every command.

## Protocol

MiniRedis speaks **RESP2**, the Redis wire protocol, so standard Redis clients work. Values may
contain spaces, newlines and any UTF-8 text. Pipelining is supported. Plain-text inline commands
(netcat, telnet) are accepted too. Details: [docs/protocol.md](docs/protocol.md).

## Persistence

Every successful write is appended to `data/appendonly.aof`. On startup the file is replayed, then
compacted to the shortest set of commands that recreates the data. Writes survive a crash of the
server process; how much survives a power loss depends on `--fsync`. Details, guarantees and
limitations are in [docs/persistence.md](docs/persistence.md).

## Data structures

| Type        | Backing structure                 | Key operations                           |
|-------------|-----------------------------------|------------------------------------------|
| string      | immutable `String`                | get/set O(1)                             |
| list        | `ArrayDeque`                      | push/pop either end O(1), range O(stop)  |
| set         | `HashSet`                         | add/remove/contains O(1) average         |
| sorted set  | `HashMap` + `TreeSet` (red-black) | add/remove O(log n), score O(1), rank O(n) |

Empty lists, sets and sorted sets are deleted automatically, as in Redis.

## Requirements

- JDK 21 or newer
- Maven 3.9+

## Build and test

```bash
mvn test
```

## Run

```bash
mvn package
java -jar target/miniredis-server-0.1.0-SNAPSHOT.jar                     # port 6379, saves to data/appendonly.aof
java -jar target/miniredis-server-0.1.0-SNAPSHOT.jar --port 6390
java -jar target/miniredis-server-0.1.0-SNAPSHOT.jar --fsync always       # always | everysec (default) | no
java -jar target/miniredis-server-0.1.0-SNAPSHOT.jar --aof /path/my.aof
java -jar target/miniredis-server-0.1.0-SNAPSHOT.jar --no-aof             # memory only
```

Talk to it with the official Redis client (`brew install redis` provides `redis-cli`):

```bash
redis-cli -p 6379
127.0.0.1:6379> SET greeting "hello world"
OK
127.0.0.1:6379> RPUSH jobs email resize
(integer) 2
127.0.0.1:6379> LRANGE jobs 0 -1
1) "email"
2) "resize"
127.0.0.1:6379> GET missing
(nil)
```

Or see the raw protocol with netcat. Replies are RESP: `+` simple string, `$` bulk string, `:` integer:

```bash
nc localhost 6379
SET name alice
+OK
GET name
$5
alice
INCR visits
:1
```

## Project layout

```
src/main/java/com/miniredis/   server source code
src/test/java/com/miniredis/   JUnit 5 tests
docs/                          design notes (protocol, persistence, performance)
scripts/benchmark.sh           reproducible redis-benchmark run (median of N)
miniredis-rest-api/            separate Spring Boot application (own pom.xml)
DEVELOPMENT_LOG.md             progress, decisions, next steps
```

## Roadmap

1. In-memory storage engine (SET, GET, DEL, EXISTS)
2. Command processor
3. TCP server (line protocol, replaced by RESP2 in phase 8)
4. TTL and key expiration
5. Concurrent clients
6. Lists, sets, sorted sets
7. Persistence
8. RESP2 protocol
9. Separate Spring Boot client application
10. Benchmarking and performance work

## Limitations

This is a learning project. It implements a small subset of Redis commands and does not aim for
Redis compatibility or production use.

- Up to 10,000 clients by default (`--max-clients`); one more is refused with an error.
- Expired keys are removed on access and by a background sweep every second, so `DBSIZE` may
  briefly count a key that has just expired.
- `DEL` on an expired-but-unpurged key returns `1`; Redis returns `0`.
- Only `EX` (seconds) is supported on `SET`; no `PX`, `NX` or `XX`.
- `DEL` takes a single key.
- `ZRANK` is O(n): Java's `TreeSet` does not track subtree sizes. Redis uses a skip list that
  gives O(log n).
- RESP2 only: no RESP3/`HELLO`, `AUTH`, `SELECT`, transactions or pub/sub. Values must be valid
  UTF-8 text, so arbitrary binary data is not supported.
- Bulk strings are limited to 64 MB (Redis: 512 MB).
