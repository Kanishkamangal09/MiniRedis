package com.miniredis.rest.api;

import com.miniredis.rest.client.MiniRedisConnectionException;
import com.miniredis.rest.client.MiniRedisServerException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns exceptions into HTTP error responses, in ONE place for the whole API.
 *
 * Without this, every controller method would need its own try/catch. With
 * it, controllers just let exceptions fly, and this class maps each kind to a
 * status code and a JSON body in the standard "problem detail" format
 * (RFC 9457):
 * <pre>
 *   { "title": "Not Found", "status": 404, "detail": "key 'x' does not exist" }
 * </pre>
 * Extending ResponseEntityExceptionHandler adds the same format for Spring's
 * own errors: invalid JSON, failed @Valid checks (400), wrong HTTP method...
 */
@RestControllerAdvice
// ^ "Advice" that applies to every @RestController in the application.
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    // ^ SLF4J logging, the standard in Spring apps. Unlike System.out, log
    //   lines carry a timestamp, level and class name, and can be filtered
    //   or sent to files through configuration.

    @ExceptionHandler(KeyNotFoundException.class)
    public ProblemDetail keyNotFound(KeyNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(MiniRedisServerException.class)
    public ProblemDetail serverError(MiniRedisServerException e) {
        if (e.isWrongType()) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                    "the key holds a list, set or sorted set, not a string value");
            // ^ 409 Conflict: the request is fine, but clashes with the key's
            //   current state.
        }
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "MiniRedis error: " + e.getMessage());
        // ^ 502 Bad Gateway: we are a gateway in front of MiniRedis, and it
        //   answered with something we could not use (e.g. INCR on "hello").
    }

    @ExceptionHandler(MiniRedisConnectionException.class)
    public ProblemDetail unavailable(MiniRedisConnectionException e) {
        log.warn("MiniRedis unavailable: {}", e.getMessage());
        // ^ {} is a placeholder filled with the argument. Logged as a warning
        //   because operators need to know the database is unreachable.
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "the data store is currently unavailable");
        // ^ 503: a temporary problem on OUR side; trying later may work.
        //   The internal details (host, port, error text) stay in the log, not
        //   in the response: callers do not need our network layout.
    }
}
