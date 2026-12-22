package com.miniredis.store;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Converts Redis-style start/stop indexes into a safe range of positions.
 *
 * Redis index rules, used by LRANGE and ZRANGE:
 * <ul>
 *   <li>Indexes start at 0. Both start and stop are INCLUSIVE.</li>
 *   <li>Negative indexes count from the end: -1 is the last element,
 *       -2 the one before it. So {@code 0 -1} means "everything".</li>
 *   <li>Out-of-range indexes are clamped, never an error:
 *       {@code LRANGE list 0 1000} on a 3-element list returns 3 elements.</li>
 * </ul>
 *
 * Shared by lists and sorted sets so these rules are written once.
 *
 * @param from first position to include (0-based)
 * @param to   last position to include; from > to means "empty"
 */
record IndexRange(int from, int to) {
// ^ No "public": package-private. Only classes in com.miniredis.store use it.

    /**
     * @param start Redis start index, may be negative
     * @param stop  Redis stop index, may be negative
     * @param size  number of elements in the collection
     */
    static IndexRange resolve(long start, long stop, int size) {
        if (start < 0) {
            start = size + start;
            // ^ -1 on a size-5 list becomes 4, the last position.
        }
        if (stop < 0) {
            stop = size + stop;
        }
        if (start < 0) {
            start = 0;
            // ^ Still negative, e.g. -100 on a short list: clamp to the front.
        }
        if (stop >= size) {
            stop = size - 1;
            // ^ Past the end: clamp to the last element.
        }
        if (start > stop) {
            return new IndexRange(0, -1);
            // ^ Covers start beyond the end and an empty collection
            //   (size 0 makes stop -1). Using 0..-1 for "empty" keeps the
            //   from/to values small and harmless.
        }
        return new IndexRange((int) start, (int) stop);
        // ^ (int) is a CAST: converting long to int. Safe here because both
        //   values are now between 0 and size-1, and size is an int.
    }

    boolean isEmpty() {
        return from > to;
    }

    /**
     * Copies the elements at positions from..to out of a collection.
     *
     * Works for any collection we can iterate in order (ArrayDeque, TreeSet),
     * so lists and sorted sets share it. Cost: O(to), because we walk from the
     * front and skip the first "from" elements.
     */
    <T> List<T> slice(Iterable<T> items) {
    // ^ <T> before the return type makes this a GENERIC METHOD: it works for
    //   any element type T. Called with an ArrayDeque<String>, T is String.
        List<T> result = new ArrayList<>();
        if (isEmpty()) {
            return result;
        }
        Iterator<T> it = items.iterator();
        for (int i = 0; i <= to; i++) {
            T item = it.next();
            if (i >= from) {
                result.add(item);
            }
        }
        return result;
    }
}
