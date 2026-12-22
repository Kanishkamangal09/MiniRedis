# Persistence in MiniRedis

MiniRedis keeps all data in memory. Persistence makes that data survive a restart or a crash by
recording every change in an **append-only file** (AOF), the same approach as Redis's AOF mode.

## How it works

1. **Logging.** After a write command succeeds, it is appended to `data/appendonly.aof`, encoded
   in RESP exactly as a client would send it (the same format as Redis AOF files). Values with
   spaces or newlines are therefore stored safely. Reads (`GET`, `LRANGE`, ...) and failed commands
   are never logged. Files written by phase 7 (one plain-text command per line) still load and are
   converted to RESP by the startup rewrite.
2. **Absolute expiry.** `SET k v EX 10` and `EXPIRE k 10` are logged as `PEXPIREAT k <epoch-ms>`.
   A relative TTL replayed after a restart would wrongly restart the countdown.
3. **Ordering.** Write commands hold one lock across "apply to memory" and "append to file", so the
   file lists writes in exactly the order memory saw them. Reads do not take this lock.
4. **Startup.** The file is loaded and replayed into an empty store before the server accepts
   clients. A replay error stops startup and names the bad command.
5. **Compaction.** At startup, and on the `REWRITEAOF` command, the file is replaced by the shortest
   list of commands that recreates the current data (`INCR x` repeated 1000 times becomes
   `SET x 1000`). The new file is written to a temporary file, fsynced, then atomically renamed
   over the old one, so a crash at any point leaves either the complete old file or the complete
   new file.
6. **Crash repair.** A crash in the middle of a write can only damage the last command. On load, an
   incomplete last command is dropped and the file is truncated back to the end of the last complete
   command. Damage anywhere else is reported as corruption and the server refuses to start.

## Durability guarantees

Every write is handed to the operating system before the client gets its reply. When it reaches
the physical disk depends on the fsync policy (`--fsync`):

| Policy             | MiniRedis process crashes | Machine loses power            | Cost                  |
|--------------------|---------------------------|--------------------------------|-----------------------|
| `always`           | nothing lost              | nothing lost                   | one fsync per write   |
| `everysec` default | nothing lost              | up to about 1 second of writes | one fsync per second  |
| `no`               | nothing lost              | whatever the OS had not flushed| none                  |

The "process crash" column was checked by killing the server with `kill -9` and restarting it.
The "power loss" column follows from how fsync works and has not been tested.

## Known limitations

- **Replay time grows with the file.** The whole file is read into memory and replayed at startup.
  Compaction at every start keeps it close to the size of the data.
- **Writes are serialized** while persistence is on. Reads stay concurrent.
- **Wall-clock expiry.** Expiry times are absolute wall-clock times. If the system clock jumps,
  keys expire early or late. Redis has the same behaviour.
- **Directory fsync is not done** after the rename in a rewrite. On some file systems a power loss
  right after a rewrite could leave the old file in place. The old file is still complete and valid.
- **No snapshot format.** Redis also offers RDB binary snapshots. MiniRedis's rewrite produces a
  compact AOF instead, which serves the same purpose for this project.
- **A failed append is reported, not rolled back.** If the disk is full, the client gets an `ERR`
  reply saying the change was applied in memory but may not survive a restart.
