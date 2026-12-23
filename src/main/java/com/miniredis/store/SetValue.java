package com.miniredis.store;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A Redis set: an UNORDERED collection of unique strings.
 *
 * Backed by {@link HashSet}, which is a HashMap that only uses the keys:
 * <pre>
 *   add / remove / contains   O(1) average, same hashing as HashMap
 *   members                   O(n)
 * </pre>
 * Adding a member that is already present does nothing, which is what
 * "unique" means.
 */
public final class SetValue implements RedisValue {

    private final Set<String> members = new HashSet<>();

    /** @return how many of the given members were NEW (not already present) */
    public synchronized int add(List<String> values) {
        int added = 0;
        for (String value : values) {
            if (members.add(value)) {
            // ^ Set.add returns true only if the element was not there yet.
            //   We use that to count genuinely new members, as SADD reports.
                added++;
            }
        }
        return added;
    }

    /** @return how many of the given members were present and removed */
    public synchronized int remove(List<String> values) {
        int removed = 0;
        for (String value : values) {
            if (members.remove(value)) {
                removed++;
            }
        }
        return removed;
    }

    public synchronized boolean contains(String value) {
        return members.contains(value);
    }

    /**
     * @return a copy of all members, in no particular order. Sets have no order:
     *         do not rely on the order of this list.
     */
    public synchronized List<String> members() {
        return new ArrayList<>(members);
    }

    public synchronized int size() {
        return members.size();
    }

    @Override
    public String typeName() {
        return "set";
    }

    @Override
    public synchronized boolean isEmpty() {
        return members.isEmpty();
    }
}
