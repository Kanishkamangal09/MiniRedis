package com.miniredis.persistence;

/**
 * How often the append-only file is forced from the operating system's
 * memory onto the physical disk. Same three choices as Redis's "appendfsync".
 *
 * Background: when Java writes to a file, the bytes first go to the OS's page
 * cache (RAM). The OS writes them to disk later, maybe 30 seconds later.
 * If the MiniRedis PROCESS crashes, data in the page cache is safe: the OS
 * still has it. If the whole MACHINE loses power, the page cache is gone.
 * "fsync" (FileChannel.force in Java) asks the OS to write to disk NOW and
 * waits until it has. It is slow, often milliseconds, so it is a trade-off.
 *
 * <pre>
 *   policy        process crash   power loss            speed
 *   ALWAYS        nothing lost    nothing lost          slowest: fsync per write
 *   EVERY_SECOND  nothing lost    up to ~1 s of writes  fast (Redis default)
 *   NO            nothing lost    whatever the OS had   fastest
 *                                 not written yet
 * </pre>
 */
public enum FsyncPolicy {
// ^ An ENUM is a type with a fixed list of named values. A variable of type
//   FsyncPolicy can only ever be ALWAYS, EVERY_SECOND or NO, never a typo
//   like "evrysec". Much safer than passing strings around.
    ALWAYS,
    EVERY_SECOND,
    NO;

    /**
     * Parses the Redis spelling: "always", "everysec" or "no".
     *
     * @throws IllegalArgumentException for anything else
     */
    public static FsyncPolicy parse(String text) {
        return switch (text.toLowerCase()) {
            case "always" -> ALWAYS;
            case "everysec" -> EVERY_SECOND;
            case "no" -> NO;
            default -> throw new IllegalArgumentException(
                    "fsync policy must be always, everysec or no, got: " + text);
        };
    }
}
