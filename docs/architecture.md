# Architecture

MiniRedis is two applications that share only a wire protocol:

- **MiniRedis server** (`src/`): a plain-Java, RESP2-speaking in-memory database.
- **MiniRedis REST API** (`miniredis-rest-api/`): a Spring Boot application that uses the server as
  its data store, through its own RESP client.

## Components

```mermaid
flowchart LR
    cli[redis-cli / any Redis client]
    subgraph api [REST API - Spring Boot]
        ctrl[KeyController] --> svc[KeyValueService] --> client[MiniRedisClient]
        client --> pool[ConnectionPool]
        health[MiniRedisHealthIndicator] --> client
    end
    subgraph server [MiniRedis server - plain Java]
        net[RedisServer<br/>virtual thread per client] --> proto[RespReader / RespEncoder]
        proto --> exec[CommandExecutor]
        exec --> cmds[Generic / String / List /<br/>Set / SortedSet commands]
        cmds --> store[MemoryStore<br/>ConcurrentHashMap]
        exec --> aof[AppendOnlyFile]
        sweeper[ExpirationSweeper] --> store
    end
    http[HTTP client] -->|JSON| ctrl
    cli -->|RESP2 over TCP| net
    pool -->|RESP2 over TCP| net
    aof --> disk[(appendonly.aof)]
```

| Package | Responsibility |
|---------|----------------|
| `server` | Accepts TCP connections, one virtual thread per client, connection limit, reply batching |
| `protocol` | RESP2 parsing and encoding, typed `Reply`, inline-command tokenizer |
| `command` | Command lookup table, argument validation, one class per data type, persistence logging |
| `store` | Keyspace, value types, expiration, atomic operations |
| `persistence` | Append-only file: append, fsync policy, crash repair, atomic rewrite |

## Life of a request

```mermaid
sequenceDiagram
    participant C as Client
    participant S as RedisServer (client thread)
    participant R as RespReader
    participant E as CommandExecutor
    participant M as MemoryStore
    participant F as AppendOnlyFile
    C->>S: *3 $3 SET $4 name $5 alice
    S->>R: readCommand()
    R-->>S: [SET, name, alice]
    S->>E: execute(words)
    E->>E: look up SET, check arguments
    E->>M: set("name", "alice")
    E->>F: append([SET, name, alice])
    E-->>S: Reply.OK
    S->>S: encode +OK, flush if no more input is buffered
    S-->>C: +OK
```

Reads skip the append-only file and the write lock entirely.

## Concurrency model

- **One virtual thread per connection.** Blocking, sequential code per client, while idle clients
  cost a few hundred bytes each. Tested with 1,000 concurrent clients.
- **Thread-safe store.** Single-key operations are atomic through `ConcurrentHashMap`. Compound
  operations (`INCR`, push-then-delete-if-empty) run inside `compute`, so no update is ever lost.
- **Collections lock themselves.** `ListValue`, `SetValue` and `SortedSetValue` use `synchronized`
  methods, so a reader never sees a half-finished change.
- **One write lock with persistence on.** Writes hold a single lock across "apply to memory" and
  "append to file", so the file replays in exactly the order memory saw. Reads never take it.

## Data model

| Type | Backing structure | Notable complexity |
|------|-------------------|--------------------|
| string | `String` (immutable) | get / set O(1) |
| list | `ArrayDeque` | push / pop at either end O(1), range O(stop) |
| set | `HashSet` | add / remove / contains O(1) average |
| sorted set | `HashMap` + `TreeSet` | add / remove O(log n), score O(1), rank O(n) |

Expiry is an absolute timestamp stored next to each value. Expired keys are removed when read
(lazy) and by a background sweep every second (active).

## Design decisions

**Plain Java for the server, Spring Boot only for the API.** The point of the server is to show
sockets, parsing, threading and storage directly. A framework would hide exactly those parts.

**The REST API has its own RESP client.** The two applications share no code, only the protocol,
like Redis and its client libraries. Either side can change internally without breaking the other.

**Typed replies (`Reply`) separate from encoding.** Commands return values such as
`IntegerReply(3)`; only `RespEncoder` knows about bytes. Tests compare reply objects, and the
protocol could change without touching any command.

**A sealed `RedisValue` interface.** The compiler knows every value type, so a `switch` over values
needs no `default` branch and breaks at compile time if a type is added but not handled.

**A command lookup table instead of one large switch.** Each data type registers its commands
with a read/write flag. Adding a type means one new class and one line in the executor. The flag
decides what is logged for persistence.

**An append-only file instead of snapshots.** Appending is the simplest durable write, a crash can
only damage the last command, and replay reuses the normal command path. Compaction rewrites the
file from the current state, which covers what a snapshot would provide.

**Relative expiry is logged as absolute time.** `SET k v EX 10` becomes `PEXPIREAT k <ms>`, so
replaying the log tomorrow does not give the key ten fresh seconds.

**Idempotent-only retries in the REST client.** After a connection failure, `GET` or `SET` is
retried once on a fresh connection. `INCR` is never retried: if the first attempt reached the
server and only the reply was lost, a retry would count twice.

**Virtual threads over a fixed pool.** A fixed pool of 64 platform threads hung with more than 64
connected clients, because each idle client held a thread. Virtual threads keep the simple
blocking style and scale to thousands of connections, at a measured throughput cost (see
[performance.md](performance.md)).

## Further reading

- [protocol.md](protocol.md): RESP2 framing, reply types, limits
- [persistence.md](persistence.md): logging, fsync policies, crash repair, guarantees
- [performance.md](performance.md): benchmarks, profiling, what each optimization did
