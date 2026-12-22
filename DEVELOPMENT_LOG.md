# MiniRedis Development Log

## Current phase

Phase 4 (TTL and expiration) implemented and tested. Next: Phase 5 (concurrency).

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

## Pending

- [ ] Commit Phase 3 and Phase 4 work
- [ ] Phase 5: thread pool for clients, ConcurrentHashMap, schedule `purgeExpired()` periodically, concurrency tests

## Concepts learned

- What an in-memory key-value store is and how it differs from MySQL/MongoDB
- Request/response flow from client to database server over TCP
- Map interface, HashMap, generics, encapsulation (Phase 1 lesson)
- Records, static utility classes, String.split with regex, switch expressions, custom exceptions, try/catch, manual dependency injection (Phase 2 lesson)
- TCP, ports, ServerSocket/Socket, InputStream/OutputStream, Reader/Writer layering, try-with-resources, checked exceptions, flush, a first background Thread, shutdown hooks (Phase 3 lesson)
- Absolute expiry timestamps vs relative TTL, lazy vs active expiration, java.time.Clock injection and test doubles, constructor chaining, nested records, Iterator.remove, Long.parseLong and NumberFormatException, integer rounding (Phase 4 lesson)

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
- `purgeExpired()` exists but is not scheduled yet; scheduling needs a thread-safe map, so it belongs to Phase 5.
- Replies are plain Strings for now. A `Reply` type may be introduced in Phase 8 when RESP2 needs typed replies (integer vs bulk string).

## Known bugs

None yet.

## Test status

66 tests (57 unit + 9 socket integration), all passing (mvn clean test, 2026-12-22).

## Next recommended task

Commit, then start Phase 5: serve clients concurrently and make the store thread-safe.
