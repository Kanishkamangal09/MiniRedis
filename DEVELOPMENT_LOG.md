# MiniRedis Development Log

## Current phase

Phase 7 (persistence) implemented and tested. Next: Phase 8 (RESP2 protocol).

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

## Pending

- [ ] Commit Phase 7 work
- [ ] Phase 8: RESP2 protocol so `redis-cli` can connect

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
- Multi-value replies are space-separated on one line (text protocol limitation until Phase 8).
- Persistence is an append-only file of normalized write commands (Redis AOF style). No binary snapshot format; compaction rewrites the AOF from a snapshot of the store instead.
- With persistence on, all writes hold one executor-wide lock across "apply + append" so the log order matches memory. Reads stay lock-free. Trade-off documented in docs/persistence.md.
- Default fsync policy is `everysec`, matching Redis. Startup always replays then compacts.
- A replay error refuses to start the server rather than skipping lines.
- Replies are plain Strings for now. A `Reply` type may be introduced in Phase 8 when RESP2 needs typed replies (integer vs bulk string).

## Known bugs

None yet.

## Test status

173 tests (161 unit/concurrency/persistence + 12 socket integration), all passing (mvn clean test, 2026-12-22).

## Next recommended task

Commit, then start Phase 8: RESP2, the real Redis wire protocol.
