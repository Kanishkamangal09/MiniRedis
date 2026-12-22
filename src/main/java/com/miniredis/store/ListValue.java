package com.miniredis.store;

import java.util.ArrayDeque;
import java.util.List;

/**
 * A Redis list: an ordered sequence of strings with fast access at BOTH ends.
 *
 * Backed by {@link ArrayDeque} ("double-ended queue", pronounced "deck"):
 * <pre>
 *   push/pop at the head or tail   O(1)
 *   size                           O(1)
 *   range(start, stop)             O(stop)   walks from the front
 * </pre>
 * Real Redis uses a "quicklist" (a linked list of small arrays) with the same
 * O(1) ends. An ArrayList would be a poor choice: inserting at the front
 * shifts every element, O(n).
 *
 * Thread safety: every method is {@code synchronized}, see the class notes
 * in {@link MemoryStore}.
 */
public final class ListValue implements RedisValue {

    private final ArrayDeque<String> items = new ArrayDeque<>();

    /**
     * Pushes values onto the HEAD one at a time, in the order given.
     * So pushLeft([a, b, c]) gives the list [c, b, a], same as Redis LPUSH.
     *
     * @return the new length of the list
     */
    public synchronized int pushLeft(List<String> values) {
    // ^ "synchronized" on a method means: only ONE thread at a time may run
    //   ANY synchronized method on THIS object. Every Java object has a
    //   built-in lock (its "monitor"). A thread entering a synchronized method
    //   takes the lock; others trying to enter wait until it is released.
    //   ArrayDeque itself is not thread-safe, so without this, a reader doing
    //   range() while a writer does pushLeft() could see a half-updated deque.
        for (String value : values) {
            items.addFirst(value);
        }
        return items.size();
    }

    /**
     * Pushes values onto the TAIL in the order given: pushRight([a, b, c])
     * appends a, then b, then c.
     *
     * @return the new length of the list
     */
    public synchronized int pushRight(List<String> values) {
        for (String value : values) {
            items.addLast(value);
        }
        return items.size();
    }

    /** @return the removed head element, or null if the list is empty */
    public synchronized String popLeft() {
        return items.pollFirst();
        // ^ pollFirst returns null on an empty deque. Its sibling
        //   removeFirst() would throw an exception instead.
    }

    /** @return the removed tail element, or null if the list is empty */
    public synchronized String popRight() {
        return items.pollLast();
    }

    public synchronized int size() {
        return items.size();
    }

    /**
     * Returns a COPY of the elements between start and stop, using Redis index
     * rules (inclusive, negatives count from the end). See {@link IndexRange}.
     */
    public synchronized List<String> range(long start, long stop) {
        return IndexRange.resolve(start, stop, items.size()).slice(items);
        // ^ We return a copy, never the deque itself. If we handed out the
        //   real deque, the caller could read it after we release the lock,
        //   while another thread is changing it.
    }

    @Override
    public String typeName() {
        return "list";
    }

    @Override
    public synchronized boolean isEmpty() {
        return items.isEmpty();
    }
}
