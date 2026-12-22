package com.miniredis.store;

/**
 * A value stored under a key. Every key holds exactly one of these types.
 *
 * <pre>
 *   StringValue     "alice"                 SET / GET / INCR
 *   ListValue       [c, b, a]               LPUSH / RPOP / LRANGE ...
 *   SetValue        {red, blue}             SADD / SISMEMBER ...
 *   SortedSetValue  {bob:10, amy:25}        ZADD / ZRANGE / ZRANK ...
 * </pre>
 */
public sealed interface RedisValue permits StringValue, ListValue, SetValue, SortedSetValue {
// ^ An INTERFACE lists methods that every implementing class must provide,
//   without saying how. Code that holds a RedisValue can call typeName() and
//   isEmpty() without knowing which of the four kinds it has.
//
//   "sealed ... permits" (Java 17) closes the list: ONLY these four classes
//   may implement RedisValue. Nobody can add a fifth by accident. The
//   compiler then knows every possible type, which is exactly right for a
//   database with a fixed set of data types.

    /**
     * @return the name the TYPE command reports: string, list, set or zset
     */
    String typeName();

    /**
     * Redis deletes a collection key the moment its last element is removed,
     * so an empty list/set/zset never exists. The store uses this method to
     * enforce that rule after every change.
     *
     * @return true if this value holds no elements
     */
    boolean isEmpty();
}
