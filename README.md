<h1 align="center">MiniRedis</h1>

<p align="center">
  A Redis-compatible in-memory database built from scratch in Java 21,
  plus a Spring Boot REST API that uses it.
</p>

<p align="center">
  <a href="https://github.com/Kanishkamangal09/MiniRedis/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/Kanishkamangal09/MiniRedis/actions/workflows/ci.yml/badge.svg"></a>
  <img alt="Java 21" src="https://img.shields.io/badge/Java-21-orange">
  <img alt="Spring Boot 4" src="https://img.shields.io/badge/Spring%20Boot-4.2-6db33f">
  <img alt="Tests" src="https://img.shields.io/badge/tests-245%20passing-brightgreen">
  <a href="LICENSE"><img alt="License: MIT" src="https://img.shields.io/badge/license-MIT-blue"></a>
</p>

MiniRedis speaks **RESP2**, the Redis wire protocol, so the official `redis-cli` connects to it
unchanged. It implements strings, lists, sets and sorted sets, key expiration, concurrent clients
on virtual threads, and crash-safe append-only-file persistence, with no frameworks and no
dependencies beyond the JDK.

- **Real protocol.** RESP2 parsing and encoding, pipelining, binary-safe lengths, inline commands.
- **Concurrent.** One virtual thread per client; lock-free single-key operations; atomic compound
  operations; tested with 1,000 simultaneous clients.
- **Durable.** Append-only file with three fsync policies, crash repair of a torn last write, and
  atomic compaction.
- **Measured.** About 2.8 million pipelined requests/s on a laptop, benchmarked with
  `redis-benchmark` and profiled with Java Flight Recorder ([details](docs/performance.md)).
- **Tested.** 245 JUnit tests, including concurrency, crash recovery, protocol edge cases and
  end-to-end tests against a real server.

## Demo

```console
$ java -jar target/miniredis.jar
Loaded data/appendonly.aof: replayed 0 commands, 0 keys, compacted to 0 commands in 18 ms (fsync: EVERY_SECOND)
MiniRedis listening on port 6379 (max 10000 clients)
```

```console
$ redis-cli
127.0.0.1:6379> SET greeting "hello world, café ☕"
OK
127.0.0.1:6379> ZADD leaderboard 120 amy 95 bob 140 cat
(integer) 3
127.0.0.1:6379> ZRANGE leaderboard 0 -1 WITHSCORES
1) "bob"
2) "95"
3) "amy"
4) "120"
5) "cat"
6) "140"
127.0.0.1:6379> SET session token EX 100
OK
127.0.0.1:6379> TTL session
(integer) 100
127.0.0.1:6379> LPUSH greeting x
(error) WRONGTYPE Operation against a key holding the wrong kind of value
```

The same data through the Spring Boot REST API:

```console
$ curl -X PUT localhost:8080/api/keys/user:1 -H 'Content-Type: application/json' -d '{"value":"alice smith"}'
{"key":"user:1","value":"alice smith","ttlSeconds":null}
$ curl -X POST localhost:8080/api/keys/page:home/increment
{"key":"page:home","value":1}
$ curl localhost:8080/api/keys/missing
{"detail":"key 'missing' does not exist","status":404,"title":"Not Found"}
```

## Quick start

Requires **JDK 21 or newer**. Maven is not needed: the included wrapper downloads it.

```bash
git clone https://github.com/Kanishkamangal09/MiniRedis.git
cd MiniRedis
./mvnw package                  # build and run the server's 218 tests
java -jar target/miniredis.jar  # start on port 6379
```

Connect with `redis-cli` (on macOS: `brew install redis`), any Redis client library, or netcat.

| Option | Default | Meaning |
|--------|---------|---------|
| `--port N` | `6379` | TCP port |
| `--aof PATH` | `data/appendonly.aof` | append-only file location |
| `--no-aof` | | keep data in memory only |
| `--fsync always\|everysec\|no` | `everysec` | when writes are forced to disk |
| `--max-clients N` | `10000` | connection limit |

To run the REST API as well, see [miniredis-rest-api/README.md](miniredis-rest-api/README.md).

## Commands

| Type | Commands |
|------|----------|
| Strings | `SET` (with `EX`), `GET`, `INCR` |
| Lists | `LPUSH`, `RPUSH`, `LPOP`, `RPOP`, `LLEN`, `LRANGE` |
| Sets | `SADD`, `SREM`, `SISMEMBER`, `SMEMBERS`, `SCARD` |
| Sorted sets | `ZADD`, `ZREM`, `ZRANGE` (with `WITHSCORES`), `ZRANK`, `ZSCORE`, `ZCARD` |
| Keys | `DEL`, `EXISTS`, `EXPIRE`, `PEXPIREAT`, `TTL`, `TYPE`, `DBSIZE` |
| Server | `PING`, `ECHO`, `QUIT`, `REWRITEAOF` |

Replies, errors and differences from Redis: [docs/commands.md](docs/commands.md).

## Architecture

```mermaid
flowchart LR
    cli[redis-cli] -->|RESP2| net
    rest[Spring Boot REST API<br/>own RESP client + pool] -->|RESP2| net
    subgraph MiniRedis server
        net[RedisServer<br/>virtual thread per client] --> proto[RESP reader / encoder]
        proto --> exec[CommandExecutor] --> store[MemoryStore]
        exec --> aof[AppendOnlyFile]
        sweeper[ExpirationSweeper] --> store
    end
    aof --> disk[(appendonly.aof)]
```

| Package | Responsibility |
|---------|----------------|
| `server` | TCP connections, virtual threads, connection limit, reply batching |
| `protocol` | RESP2 reader and encoder, typed replies |
| `command` | Command table, argument validation, one class per data type |
| `store` | Keyspace, value types, expiration, atomic operations |
| `persistence` | Append-only file, fsync policies, crash repair, compaction |

Diagrams, the request lifecycle, the concurrency model and the reasoning behind each design choice
are in [docs/architecture.md](docs/architecture.md).

## Performance

`redis-benchmark`, 50 clients, median of 3 runs, persistence off, Apple M4 laptop:

| Workload | requests/s | p99 latency |
|----------|-----------:|------------:|
| GET, one command per round trip | 215,750 | 0.22 ms |
| GET, pipelined 16 deep | 2,832,861 | 0.26 ms |
| SET, pipelined 16 deep | 2,743,484 | 0.24 ms |

Profiling-driven work found a hang with more than 64 clients (fixed with virtual threads) and
doubled pipelined throughput by batching socket writes. A parser optimization that the profiler
suggested did not raise throughput, and the write-up explains why. Full methodology, every
measurement, persistence costs and an honest comparison with Redis:
[docs/performance.md](docs/performance.md).

## Persistence

Every successful write is appended to the append-only file in RESP format, the same format Redis
uses. On startup the file is replayed, then atomically rewritten to the shortest set of commands
that recreates the data. An acknowledged write is never lost when the server process crashes; on
power loss up to one second of writes may be lost with the default policy. See [docs/persistence.md](docs/persistence.md).

## REST API

[`miniredis-rest-api/`](miniredis-rest-api/README.md) is a separate Spring Boot 4 application that
stores its data in MiniRedis. It shares no code with the server: it has its own RESP client, a
bounded connection pool, idempotency-aware retries, RFC 9457 problem-detail errors, an Actuator
health check that pings MiniRedis, and Micrometer timers for every command.

## Testing

```bash
./mvnw test                                                # server: 218 tests
./mvnw install -DskipTests                                 # make the server available to the API tests
./mvnw -f miniredis-rest-api/pom.xml test                  # REST API: 27 tests
```

Highlights:

- Concurrency tests that hammer the store and the server from many threads. The key ones were
  verified to fail when the protection they check (atomic `compute`, the persistence write lock)
  is removed.
- Expiration logic tested with a fake clock that tests move forward, instead of waiting.
- Crash-recovery tests for torn writes, including a write cut inside a multi-byte UTF-8 character.
- Protocol tests for malformed input, oversized lengths and CRLF injection.
- REST API tests against a real MiniRedis started in-process, including server restarts and outages.

GitHub Actions runs both suites on every push.

## Project structure

```
src/main/java/com/miniredis/
├── Main.java, ServerConfig.java    startup and command-line options
├── server/                         RedisServer
├── protocol/                       RespReader, RespEncoder, Reply, InlineParser
├── command/                        CommandExecutor, *Commands, Args, CommandParser
├── store/                          MemoryStore, value types, ExpirationSweeper
└── persistence/                    AppendOnlyFile, FsyncPolicy
miniredis-rest-api/                 Spring Boot application (separate Maven project)
docs/                               architecture, commands, protocol, persistence, performance
scripts/benchmark.sh                reproducible benchmark (median of N runs)
```

## Limitations

MiniRedis implements a focused subset of Redis to demonstrate how a database server works. It is
not intended for production use.

- No hashes, streams, pub/sub, transactions, Lua scripting, replication or clustering.
- RESP2 only (no RESP3), no `AUTH`, a single database.
- Values must be valid UTF-8; arbitrary binary values are not supported.
- With persistence on, writes are serialized by one lock; reads stay concurrent.
- `ZRANK` is O(n) because Java's `TreeSet` does not track subtree sizes.

## Further work

- Hashes (`HSET`, `HGET`, ...) and multi-key `DEL` / `MGET`
- Group commit, so `--fsync always` shares one fsync across concurrent writes
- A skip list for O(log n) `ZRANK`
- `AUTH` and TLS
- An event-loop server on Java NIO, to compare against virtual threads

## License

[MIT](LICENSE)

Built by Kanishka Mangal as a deep dive into database internals. Development notes and the
decision log are in [DEVELOPMENT_LOG.md](DEVELOPMENT_LOG.md).
