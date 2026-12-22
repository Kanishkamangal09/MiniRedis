# MiniRedis

An educational, Redis-inspired in-memory key-value database and TCP server, written in plain Java.

The goal is to understand how a system like Redis works internally by building a simplified but
real implementation: storage engine, command parser, network server, expiration, concurrency,
persistence and the RESP2 protocol.

## Status

Phase 5 complete: concurrent TCP server (thread pool, thread-safe store) with key expiration and background cleanup.

## Supported commands

| Command           | Reply                              |
|-------------------|------------------------------------|
| `PING`            | `PONG`                             |
| `SET key value [EX seconds]` | `OK`                    |
| `GET key`         | the value, or `(nil)`              |
| `DEL key`         | `1` if removed, `0` if missing     |
| `EXISTS key`      | `1` or `0`                         |
| `EXPIRE key seconds` | `1` if set, `0` if no such key  |
| `TTL key`         | seconds left, `-1` no expiry, `-2` no key |
| `INCR key`        | the new integer (missing key starts at 0) |
| `DBSIZE`          | number of keys                     |
| `QUIT`            | `BYE`, then the connection closes  |

Command names are case-insensitive. Errors are replied as `ERR <message>`.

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
java -jar target/miniredis-server-0.1.0-SNAPSHOT.jar        # listens on 6379
java -jar target/miniredis-server-0.1.0-SNAPSHOT.jar 6390   # or any port
```

Talk to it from another terminal with netcat. One command per line, `QUIT` to leave:

```bash
nc localhost 6379
PING
PONG
SET name alice
OK
GET name
alice
QUIT
BYE
```

The protocol is plain text, not RESP, so standard Redis clients will not work yet.

## Project layout

```
src/main/java/com/miniredis/   server source code
src/test/java/com/miniredis/   JUnit 5 tests
docs/                          design notes and diagrams
DEVELOPMENT_LOG.md             progress, decisions, next steps
```

## Roadmap

1. In-memory storage engine (SET, GET, DEL, EXISTS)
2. Command processor
3. TCP server with a simple text protocol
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

- Up to 64 clients are served at once; further clients wait until a worker thread frees up.
- Expired keys are removed on access and by a background sweep every second, so `DBSIZE` may
  briefly count a key that has just expired.
- `DEL` on an expired-but-unpurged key returns `1`; Redis returns `0`.
- Only `EX` (seconds) is supported on `SET`; no `PX`, `NX` or `XX`.
