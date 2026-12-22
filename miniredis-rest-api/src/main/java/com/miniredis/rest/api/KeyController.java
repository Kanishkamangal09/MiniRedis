package com.miniredis.rest.api;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for keys.
 *
 * <pre>
 *   GET    /api/keys/{key}             200 + JSON, or 404
 *   PUT    /api/keys/{key}             create or replace, 200 + JSON
 *   DELETE /api/keys/{key}             204, or 404
 *   POST   /api/keys/{key}/increment   add one to a counter, 200 + JSON
 * </pre>
 * Why PUT and not POST for storing a value? PUT means "put this exact thing at
 * this exact URL"; doing it twice leaves the same result (it is IDEMPOTENT),
 * which is precisely what SET does. POST means "do something / create
 * something new", which fits increment: calling it twice counts twice.
 */
@RestController
// ^ = @Controller + @ResponseBody: every return value is written to the HTTP
//   response as JSON, rather than being treated as the name of an HTML page.
@RequestMapping("/api/keys")
// ^ Common URL prefix for every method in this class.
public class KeyController {

    private final KeyValueService service;

    public KeyController(KeyValueService service) {
        this.service = service;
    }

    @GetMapping("/{key}")
    public KeyValueResponse get(@PathVariable String key) {
    // ^ @PathVariable copies the {key} part of the URL into the parameter:
    //   GET /api/keys/user:1 gives key = "user:1".
        return service.get(key);
    }

    @PutMapping("/{key}")
    public KeyValueResponse put(@PathVariable String key, @Valid @RequestBody SetValueRequest request) {
    // ^ @RequestBody: build the parameter from the JSON body.
    //   @Valid: check its annotations (@NotNull, @Positive) first.
        return service.put(key, request);
    }

    @DeleteMapping("/{key}")
    public ResponseEntity<Void> delete(@PathVariable String key) {
        service.delete(key);
        return ResponseEntity.noContent().build();
        // ^ ResponseEntity lets us choose the status code. 204 No Content
        //   means "done, and there is nothing to send back".
    }

    @PostMapping("/{key}/increment")
    public CounterResponse increment(@PathVariable String key) {
        return service.increment(key);
    }
}
