# MiniRedis REST API

A Spring Boot 4 application that exposes MiniRedis over HTTP. It is a **separate application**:
it shares no code with the MiniRedis server and talks to it over TCP using RESP2, the same way
`redis-cli` or any Redis client library does.

```
HTTP client ──JSON──▶ KeyController ─▶ KeyValueService ─▶ MiniRedisClient ─▶ ConnectionPool
                                                                               │ RESP2 over TCP
                                                                               ▼
                                                                         MiniRedis server
```

## Run

Start MiniRedis first (from the repository root), then the API:

```bash
./mvnw package -DskipTests && java -jar target/miniredis.jar    # MiniRedis on 6379 (repository root)
./mvnw -f miniredis-rest-api/pom.xml spring-boot:run              # API on 8080, in a second terminal
```

Point it at another MiniRedis with `--miniredis.port=6380`, or the environment variable
`MINIREDIS_PORT=6380`.

## Endpoints

| Method   | Path                          | Body                                     | Success          |
|----------|-------------------------------|------------------------------------------|------------------|
| `GET`    | `/api/keys/{key}`             |                                          | `200` value + TTL |
| `PUT`    | `/api/keys/{key}`             | `{"value": "...", "ttlSeconds": 60}`      | `200`            |
| `DELETE` | `/api/keys/{key}`             |                                          | `204`            |
| `POST`   | `/api/keys/{key}/increment`   |                                          | `200` new value  |
| `GET`    | `/actuator/health`            |                                          | includes a `miniRedis` PING check |
| `GET`    | `/actuator/metrics/miniredis.client.commands` |                          | command timings by command and outcome |

```bash
curl -X PUT localhost:8080/api/keys/user:1 -H 'Content-Type: application/json' -d '{"value":"alice"}'
{"key":"user:1","value":"alice","ttlSeconds":null}
```

Errors use the standard problem-detail JSON format (RFC 9457):

| Situation                                   | Status |
|---------------------------------------------|--------|
| Key does not exist                          | `404`  |
| Invalid body (missing value, ttlSeconds ≤ 0, bad JSON) | `400`  |
| Key holds a list/set/sorted set (`WRONGTYPE`) | `409`  |
| MiniRedis rejected the command (e.g. increment on text) | `502`  |
| MiniRedis unreachable                       | `503`, health reports `DOWN` |

## Configuration

| Property                   | Default     |
|----------------------------|-------------|
| `miniredis.host`           | `localhost` |
| `miniredis.port`           | `6379`      |
| `miniredis.pool-size`      | `8`         |
| `miniredis.connect-timeout`| `2s`        |
| `miniredis.read-timeout`   | `2s`        |
| `miniredis.borrow-timeout` | `2s` (wait for a free pooled connection) |

## Design notes

- **Own RESP client.** `RespConnection` encodes commands and parses replies itself. The protocol is
  the contract between the two applications, not shared Java code.
- **Connection pool.** Up to `pool-size` sockets are reused across requests, avoiding a TCP handshake
  per request. Connections are opened lazily, so the API starts even when MiniRedis is down.
- **Safe retries.** After a connection failure (for example a MiniRedis restart), idempotent commands
  (`GET`, `SET`, `DEL`, `EXISTS`, `TTL`, `PING`) are retried once on a fresh connection. `INCR` is
  never retried, because a lost reply could otherwise cause a double increment.
- **Layers.** Controller (HTTP) → service (application rules) → client (transport). Exceptions are
  mapped to HTTP responses in one `@RestControllerAdvice`.

## Tests

The integration tests start a real MiniRedis server in-process, so install the server jar first:

```bash
./mvnw install -DskipTests                    # repository root: installs the server jar
./mvnw -f miniredis-rest-api/pom.xml test
```

27 tests cover the client without Spring (pooling, retries after a server restart, concurrency,
metrics), every endpoint through MockMvc against a real MiniRedis, and the behaviour when MiniRedis
is unreachable.

## Limitations

- Only string keys and counters are exposed over HTTP; lists, sets and sorted sets are not.
- `GET` issues two commands (`GET` then `TTL`), so the TTL may be reported as absent if the key expires
  between them.
- No authentication or rate limiting; this is a learning project, not an internet-facing service.
