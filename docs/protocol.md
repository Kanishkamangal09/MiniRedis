# Wire protocol (RESP2)

MiniRedis speaks RESP2, the protocol used by Redis 2 to 6 and still the default in Redis 7 and 8.
Any RESP2 client can connect, including the official `redis-cli`. Only the commands listed in the
README are implemented, so this is protocol compatibility, not full Redis compatibility.

## Requests

A client sends each command as an **array of bulk strings**. `SET name alice` arrives as:

```
*3\r\n
$3\r\nSET\r\n
$4\r\nname\r\n
$5\r\nalice\r\n
```

Every value is preceded by its length **in bytes**, so values may contain spaces, newlines or any
UTF-8 text. The server reads exactly that many bytes and never searches inside a value.

**Inline commands** are also accepted, as in Redis: a line that does not start with `*` is split on
whitespace, with double quotes grouping words (`SET k "hello world"`). This is what you type in
netcat or telnet. Blank inline lines are ignored without a reply.

## Replies

| Type          | Example              | Bytes on the wire          | Used for                  |
|---------------|----------------------|----------------------------|---------------------------|
| Simple string | `OK`                 | `+OK\r\n`                  | status (`OK`, `PONG`, `TYPE`) |
| Error         | `ERR ...`            | `-ERR ...\r\n`             | `ERR` and `WRONGTYPE` errors |
| Integer       | `3`                  | `:3\r\n`                   | counts, lengths, 1/0 answers |
| Bulk string   | `alice`              | `$5\r\nalice\r\n`          | stored values, scores     |
| Null bulk     | (nil)                | `$-1\r\n`                  | missing value             |
| Array         | `[a, b]`             | `*2\r\n$1\r\na\r\n$1\r\nb\r\n` | `LRANGE`, `SMEMBERS`, `ZRANGE` |

Replies are always RESP, whichever request format was used.

## Connection behaviour

- **Pipelining** works: a client may send many commands before reading replies. Replies come back in
  request order.
- **QUIT** replies `+OK` and closes the connection.
- **Protocol errors** (for example an array element that is not a bulk string) reply
  `-ERR Protocol error: ...` and close the connection, because the server can no longer find the
  start of the next command.
- **Limits**: bulk strings up to 64 MB (Redis allows 512 MB), arrays up to 1,048,576 elements, and
  lines up to 64 KB. Larger lengths are rejected before any memory is allocated.

## Not supported

RESP3 and the `HELLO` command, `AUTH`, `SELECT` (there is one database), `CLIENT`, `COMMAND`,
transactions (`MULTI`/`EXEC`), pub/sub, and binary values that are not valid UTF-8.
