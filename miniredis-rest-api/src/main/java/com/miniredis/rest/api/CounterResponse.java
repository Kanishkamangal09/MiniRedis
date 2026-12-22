package com.miniredis.rest.api;

/** JSON returned by the increment endpoint: { "key": "page:home", "value": 42 } */
public record CounterResponse(String key, long value) {
}
