# MiniRedis Development Log

## Current phase

Complete: version 1.0.0. All ten roadmap phases and the release polish are done.

## Environment (verified 2026-11-19)

- macOS, Apple Silicon (M4)
- JDK 27 (Homebrew), compiling with `--release 21`
- Maven 3.10.1 installed via Homebrew
- VS Code with Extension Pack for Java + GitLens

## Completed

- [x] Project scaffolding: pom.xml, .gitignore, README, docs/, src layout
- [x] Verified javac compiles and runs a Java file
- [x] Maven installed, `mvn test` works
- [x] MiniRedis is its own git repository
- [x] Phase 1: `MemoryStore` with set/get/delete/exists/size and input validation
- [x] Phase 1: `MemoryStoreTest`, 15 tests (verified 2026-11-26)
- [x] Phase 2: `Command` record, `CommandParser`, `CommandExecutor`, `CommandException`
- [x] Phase 2: 19 tests for parser and executor (verified 2026-11-26)
- [x] Phase 2: DBSIZE command
- [x] Phase 3: `RedisServer` (ServerSocket, line protocol, QUIT), `Main` entry point, runnable jar
- [x] Phase 3: 9 socket integration tests; manual check with netcat (verified 2026-11-26)
- [x] Phase 4: `MemoryStore` with injectable `Clock`, lazy expiration on read, `purgeExpired()` for active expiration
- [x] Phase 4: `SET key value EX seconds`, `EXPIRE`, `TTL`; `FakeClock` test double; 21 new tests, netcat check with real 2 s wait (verified 2026-12-22)
- [x] Server now survives unexpected RuntimeExceptions from a client (found when a stale class killed the acceptor thread)
- [x] Phase 5: `MemoryStore` on `ConcurrentHashMap`; compound operations made atomic with `compute`, `computeIfPresent` and conditional `remove(key, value)`
- [x] Phase 5: `INCR` command (atomic read-modify-write)
- [x] Phase 5: `RedisServer` serves clients on a fixed thread pool (default 64), tracks open sockets, `stop()` disconnects all clients
- [x] Phase 5: `ExpirationSweeper` runs `purgeExpired()` every second on a daemon scheduled thread
- [x] Phase 5: 13 new tests incl. 10 threads x 1000 INCR on the store and 20 socket clients x 200 INCR over TCP; suite run 6 times, all green (verified 2026-12-22)
- [x] Demonstrated the race: a get-then-set INCR under the same test ended at 1364 instead of 10000
- [x] Phase 6: sealed `RedisValue` with `StringValue`, `ListValue` (ArrayDeque), `SetValue` (HashSet), `SortedSetValue` (HashMap + TreeSet); shared `IndexRange`
- [x] Phase 6: store type checks (`WrongTypeException`), `type`, generic `read` / `modify`; empty collections deleted automatically
- [x] Phase 6: command layer split into `GenericCommands`, `StringCommands`, `ListCommands`, `SetCommands`, `SortedSetCommands` behind a `CommandHandler` lookup table; shared `Args` and `Replies`
- [x] Phase 6: 16 new commands (LPUSH RPUSH LPOP RPOP LLEN LRANGE SADD SREM SISMEMBER SMEMBERS SCARD ZADD ZREM ZRANGE ZRANK ZSCORE ZCARD, TYPE); 27 total
- [x] Phase 6: 58 new tests; all 79 earlier tests passed unchanged after the refactor; suite run 6 times green; netcat demo of every type (verified 2026-12-22)
- [x] Demonstrated the lost-write race: doing the change outside `compute()` made 105-351 pops find an empty list
- [x] Phase 7: `AppendOnlyFile` (append, load with crash repair, atomic rewrite via temp file + rename) and `FsyncPolicy` (always / everysec / no)
- [x] Phase 7: commands flagged read/write via `CommandSpec`; executor logs successful writes under a write lock; relative expiry logged as `PEXPIREAT`
- [x] Phase 7: `replay` on startup, `SnapshotSerializer` + `REWRITEAOF` for compaction (also run at every startup), `PEXPIREAT` command
- [x] Phase 7: `ServerConfig` with `--port`, `--aof`, `--no-aof`, `--fsync`; shutdown hook flushes and fsyncs the file
- [x] Phase 7: 36 new tests; suite run 6 times green; removing the write lock made the replay-order test fail 3/3 (verified 2026-12-22)
- [x] Phase 7: manual check: clean stop + restart, then `kill -9` + restart, all data recovered including TTL countdown
- [x] Phase 8: `protocol` package: sealed `Reply` (5 RESP2 types), `RespReader` (commands + replies, inline + array, size limits), `RespEncoder` (byte-length bulk strings, CRLF sanitising), `InlineParser` (quotes, escapes)
- [x] Phase 8: handlers return typed `Reply`; executor takes word lists; server reads/writes RESP with pipelining; QUIT replies +OK; protocol errors close the connection
- [x] Phase 8: append-only file stored as RESP (values with spaces/newlines safe); Phase 7 text files still load and are converted on startup
- [x] Phase 8: `ECHO` command; parser upper-cases with `Locale.ROOT`
- [x] Phase 8: 42 new tests; suite run 6 times green (verified 2026-12-22)
- [x] Phase 8: verified with redis-cli 8.12.2 (installed via `brew install redis`): all types, spaces, unicode, newlines, errors, interactive mode (driven with expect), and restart with tricky values
- [x] Phase 9: separate project `miniredis-rest-api/` on Spring Boot 4.2.1 (own pom, no shared main code)
- [x] Phase 9: plain-Java client: `RespConnection` (own RESP encoder/decoder, timeouts, TCP_NODELAY), `ConnectionPool` (semaphore-bounded, lazy, discards broken connections), `MiniRedisClient` (typed methods, retry-once for idempotent commands only, Micrometer timer per command/outcome)
- [x] Phase 9: Spring layer: `@ConfigurationProperties` record with validation, `@Bean` client with destroy method, `KeyValueService`, `KeyController` (GET/PUT/DELETE/increment), `GlobalExceptionHandler` (ProblemDetail: 404/400/409/502/503), `MiniRedisHealthIndicator`
- [x] Phase 9: 27 tests against a real in-process MiniRedis (client, MockMvc API, server-down); retry test verified to fail with retries disabled; suite run 4 times green (verified 2026-12-22)
- [x] Phase 9: manual check with both apps as separate processes: curl CRUD, redis-cli cross-check, MiniRedis killed (503 + health DOWN) and restarted (automatic recovery, data reloaded from AOF)
- [x] Phase 10: baseline with redis-benchmark vs Redis 8.12.2; found hang with >64 clients
- [x] Phase 10: virtual thread per client + `--max-clients` (default 10,000, refusal error); 1,000 clients verified
- [x] Phase 10: JFR profiling; RespReader own buffer + allocation-free parsing; encoder writes directly to the socket buffer (no throughput gain, ~40% fewer allocations, fewer GC pauses)
- [x] Phase 10: flush replies only when no input is buffered: pipelined throughput 2.2x, p99 0.8 -> 0.25 ms
- [x] Phase 10: measured AOF everysec/always costs; `scripts/benchmark.sh`; `docs/performance.md` with every measured number (2026-12-22)

## Pending

- [x] Release polish (2026-12-23): version 1.0.0, short jar names (`target/miniredis.jar`), MIT license, Maven Wrapper, GitHub Actions CI for both projects, professional README, `docs/architecture.md` (Mermaid diagrams + design decisions), `docs/commands.md`, phase references removed from code comments
- [x] Pushed to github.com/Kanishkamangal09/MiniRedis, tagged v1.0.0, release published with `miniredis.jar` (2026-12-23)
- [x] CI green on JDK 21 (GitHub Actions). Fresh clone verified: 98 files, nothing private, all Markdown links resolve, 218 + 27 tests pass, released jar runs (2026-12-23)
- [x] CI actions upgraded to checkout@v7 / setup-java@v6 after the first run warned that the v4 actions target deprecated Node.js 20

## Concepts learned

- What an in-memory key-value store is and how it differs from MySQL/MongoDB
- Request/response flow from client to database server over TCP
- Map interface, HashMap, generics, encapsulation (Phase 1 lesson)
- Records, static utility classes, String.split with regex, switch expressions, custom exceptions, try/catch, manual dependency injection (Phase 2 lesson)
- TCP, ports, ServerSocket/Socket, InputStream/OutputStream, Reader/Writer layering, try-with-resources, checked exceptions, flush, a first background Thread, shutdown hooks (Phase 3 lesson)
- Absolute expiry timestamps vs relative TTL, lazy vs active expiration, java.time.Clock injection and test doubles, constructor chaining, nested records, Iterator.remove, Long.parseLong and NumberFormatException, integer rounding (Phase 4 lesson)
- Threads vs thread pools, ExecutorService, ScheduledExecutorService, daemon threads, race conditions and lost updates, ConcurrentHashMap and its atomic compute methods, conditional remove, AtomicInteger, CountDownLatch and Future in tests, shutting down threads blocked on socket reads (Phase 5 lesson)
- Sealed interfaces, ArrayDeque vs ArrayList, HashSet, TreeSet and Comparator chains, red-black tree complexity, generic methods with Class<T> tokens, Supplier/Function functional interfaces, synchronized methods and object monitors, two-level locking, replacing a switch with a handler map, generic type inference errors, validate-everything-first for all-or-nothing commands (Phase 6 lesson)
- Page cache vs disk, fsync and FileChannel.force, append-only logs, replay, crash repair of a torn last line, atomic rename for safe file replacement, absolute vs relative time in logs, synchronized blocks and a dedicated lock object, enums, pattern-matching switch over a sealed interface, @TempDir tests (Phase 7 lesson)
- RESP2 framing (length-prefixed bulk strings), bytes vs characters and UTF-8 lengths, byte streams vs Readers, recursion for nested arrays, inline vs array requests, pipelining, untrusted length limits, CRLF injection, default interface methods, Locale.ROOT, round-trip tests, debugging a terminal emulation problem with expect (Phase 8 lesson)
- Spring Boot auto-configuration and component scanning, beans and @Bean factory methods, constructor injection, @ConfigurationProperties records with validation, controller/service/client layering, @RestControllerAdvice and ProblemDetail, HTTP semantics (PUT vs POST, 404/409/502/503), Actuator health indicators, Micrometer timers, connection pooling with a Semaphore, idempotency and safe retries, volatile, @SpringBootTest + MockMvc + @DynamicPropertySource (Phase 9 lesson)
- Throughput vs latency, pipelining, measuring with medians, Little's Law, platform vs virtual threads, slowloris-style resource exhaustion, Java Flight Recorder (hot methods, allocations, GC pauses), why CPU profiles miss I/O waits, system-call batching, fsync cost, comparing fairly with caveats (Phase 10 lesson)

## Architectural decisions

- Core server in plain Java (no Spring) so that sockets, parsing and threads are visible.
- Maven for builds, JUnit 5 for tests, no other dependencies.
- Package root: `com.miniredis`. Storage engine lives in `com.miniredis.store`.
- Java 21 language level, even though a newer JDK is installed.
- Parsing (`CommandParser`) is separate from execution (`CommandExecutor`) so RESP2 can replace the parser later without touching execution.
- Client errors are a dedicated `CommandException` and become `ERR ...` replies; any other exception is treated as a bug.
- Server uses a line-based text protocol: one command per line, one reply per line. QUIT is handled by the server, not the executor, because it concerns the connection.
- `start()` binds synchronously and runs the accept loop on one background thread, so tests can bind to port 0 and connect immediately. Clients are served sequentially until Phase 5.
- Expiry is stored as an absolute epoch-millisecond timestamp inside a private `Entry` record. All reads go through one `liveEntry` method that applies lazy expiration.
- The store takes a `java.time.Clock` so expiry tests advance a `FakeClock` instead of sleeping. Time conversion (seconds on the wire, millis in the store) happens in the executor.
- Concurrency model: one acceptor thread plus a fixed worker pool, all sharing one executor and one store. Thread safety lives in the store, not in the server.
- Every compound store operation is a single atomic map call (`compute`, `computeIfPresent`, `remove(key, value)`), so no explicit locks are needed yet. Revisit if a command must touch several keys atomically.
- Active expiration runs in `ExpirationSweeper`, separate from both server and store, every 1 s.
- Server shutdown closes client sockets explicitly, because threads blocked in `readLine()` ignore interruption.
- Each key holds one `RedisValue` (sealed: string, list, set, zset). Type checks happen in exactly one place, `MemoryStore.as()`.
- Collection changes go through `MemoryStore.modify`, which runs the change inside `ConcurrentHashMap.compute` so create-if-missing, change, and delete-if-empty are one atomic step. Collection classes also use `synchronized` methods so readers never see a half-made change.
- Missing keys are handled by running the operation on a fresh empty value, which gives Redis's "missing key = empty collection" answers without special cases.
- Commands are grouped per data type and registered in a name-to-handler map; duplicate names fail at startup. All reply formatting lives in `Replies` to prepare for RESP2.
- Wire protocol is RESP2 (both array and inline requests); replies are typed `Reply` objects encoded by `RespEncoder`. The executor never sees bytes.
- The append-only file uses the same RESP encoding as the network, like Redis.
- `CommandExecutor.execute(String)` is kept as a test/human convenience returning a display string; the server uses `execute(List<String>)`.
- Server uses one virtual thread per client (Phase 10; was a fixed pool of 64 platform threads, which hung with more than 64 connected clients). Connection limit `--max-clients`, default 10,000.
- Replies are flushed only when the reader has no buffered input (Phase 10), so pipelines get one write per batch.
- The Spring Boot app is a separate Maven project in `miniredis-rest-api/`. It depends on the server artifact only in test scope, to start a real server in integration tests. Run `mvn install` at the root before testing it.
- The REST client implements RESP itself rather than sharing server code: the protocol is the contract.
- Only idempotent commands are retried after connection failures; INCR is never retried.
- Persistence is an append-only file of normalized write commands (Redis AOF style). No binary snapshot format; compaction rewrites the AOF from a snapshot of the store instead.
- With persistence on, all writes hold one executor-wide lock across "apply + append" so the log order matches memory. Reads stay lock-free. Trade-off documented in docs/persistence.md.
- Default fsync policy is `everysec`, matching Redis. Startup always replays then compacts.
- A replay error refuses to start the server rather than skipping lines.
- Replies are plain Strings for now. A `Reply` type may be introduced in Phase 8 when RESP2 needs typed replies (integer vs bulk string).

## Known bugs

None yet.

## Test status

Server: 218 tests (198 unit/concurrency/persistence/protocol + 20 socket integration), all passing (mvn clean test, 2026-12-22).
REST API: 27 tests, all passing (mvn test in miniredis-rest-api/, 2026-12-22).
Both suites re-run through the Maven Wrapper from a clean build after the release polish: 218 + 27 passing (2026-12-23).

## Next recommended task

Pick items from "Further work" in the README, or from the improvement list in the portfolio kit.
