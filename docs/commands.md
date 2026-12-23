# Command reference

MiniRedis implements 30 commands across four data types. Command names are case-insensitive.
Replies follow Redis: the examples show what `redis-cli` prints.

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

Commands not listed here reply `ERR unknown command '<NAME>'`.

## Differences from Redis

- `SET` supports only the `EX seconds` option (no `PX`, `NX`, `XX`, `GET`).
- `DEL` and `EXISTS` take a single key.
- `PING` takes no argument.
- `DEL` on a key that has expired but not yet been swept returns `1`; Redis returns `0`.
- `ZRANK` is O(n) rather than O(log n).
- `REWRITEAOF` is MiniRedis's name for compacting the append-only file (Redis: `BGREWRITEAOF`,
  which runs in the background).
