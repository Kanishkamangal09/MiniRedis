# MiniRedis

An educational, Redis-inspired in-memory key-value database and TCP server, written in plain Java.

The goal is to understand how a system like Redis works internally by building a simplified but
real implementation: storage engine, command parser, network server, expiration, concurrency,
persistence and the RESP2 protocol.

## Status

Phase 7 complete: concurrent TCP server with strings, lists, sets and sorted sets, key expiration, and append-only-file persistence.

## Supported commands

29 commands across four data types. Command names are case-insensitive.

**Generic** (any key type)

| Command              | Reply                                      |
|----------------------|--------------------------------------------|
| `PING`               | `PONG`                                     |
| `DEL key`            | `1` if removed, `0` if missing             |
| `EXISTS key`         | `1` or `0`                                 |
| `EXPIRE key seconds` | `1` if set, `0` if no such key             |
| `PEXPIREAT key ms`   | expire at an absolute Unix time in ms      |
| `TTL key`            | seconds left, `-1` no expiry, `-2` no key  |
| `TYPE key`           | `string`, `list`, `set`, `zset` or `none`  |
| `DBSIZE`             | number of keys                             |
| `QUIT`               | `BYE`, then the connection closes          |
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
string) replies `WRONGTYPE Operation against a key holding the wrong kind of value`. Multi-value
replies are printed on one line separated by spaces; an empty result is `(empty array)`.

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
- `DEL` takes a single key.
- `ZRANK` is O(n): Java's `TreeSet` does not track subtree sizes. Redis uses a skip list that
  gives O(log n).
- Values cannot contain spaces in the text protocol, and `(nil)` / `(empty array)` replies are
  indistinguishable from values with that exact text. RESP2 (Phase 8) removes both limits.
