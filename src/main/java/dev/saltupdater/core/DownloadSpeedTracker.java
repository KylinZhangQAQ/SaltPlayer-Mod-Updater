package dev.saltupdater.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Per-task real-time download speed calculator backed by a monotonic clock
 * ({@link System#nanoTime()} by default).
 *
 * <p>Uses a sliding time window (~1.5s) to compute responsive instantaneous
 * throughput from actual received bytes, smoothly decays to {@code 0 B/s}
 * during network stalls without spawning extra threads/timers, and formats
 * human-readable byte and speed strings consistent with v1.8.1 Swing.</p>
 */
public final class DownloadSpeedTracker {
    public static final long WINDOW_NANOS = 1_500_000_000L;
    public static final long MIN_SAMPLE_NANOS = 100_000_000L;
    public static final long STALL_DECAY_START_NANOS = 1_000_000_000L;
    public static final long STALL_ZERO_NANOS = 2_000_000_000L;

    private record Sample(long nanos, long bytes) {
    }

    private final LongSupplier nanoClock;
    private final Deque<Sample> samples = new ArrayDeque<>();
    private long firstSampleNanos = -1L;
    private long lastAdvanceNanos = -1L;
    private long lastDoneBytes = -1L;
    private double lastComputedSpeed = -1.0;

    public DownloadSpeedTracker() {
        this(System::nanoTime);
    }

    public DownloadSpeedTracker(LongSupplier nanoClock) {
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    }

    /** Records the latest cumulative downloaded byte count at the current monotonic time. */
    public synchronized double recordBytes(long totalDoneBytes) {
        return recordBytes(totalDoneBytes, nanoClock.getAsLong());
    }

    /** Records the latest cumulative downloaded byte count at {@code nowNanos}. */
    public synchronized double recordBytes(long totalDoneBytes, long nowNanos) {
        long clampedDone = Math.max(0L, totalDoneBytes);
        if (lastDoneBytes >= 0L && clampedDone < lastDoneBytes) {
            // New download attempt or reset detected
            reset();
        }
        if (firstSampleNanos < 0L) {
            firstSampleNanos = nowNanos;
            lastAdvanceNanos = nowNanos;
            lastDoneBytes = clampedDone;
            samples.addLast(new Sample(nowNanos, clampedDone));
            if (clampedDone == 0L) {
                return -1.0;
            }
            return -1.0;
        }

        if (clampedDone > lastDoneBytes) {
            lastDoneBytes = clampedDone;
            lastAdvanceNanos = nowNanos;
            samples.addLast(new Sample(nowNanos, clampedDone));
            pruneOldSamples(nowNanos);

            Sample oldest = samples.peekFirst();
            if (oldest != null) {
                long spanNanos = nowNanos - oldest.nanos();
                long deltaBytes = clampedDone - oldest.bytes();
                if (spanNanos >= MIN_SAMPLE_NANOS && deltaBytes > 0L) {
                    lastComputedSpeed = deltaBytes / (spanNanos / 1e9);
                } else if (clampedDone > 0L && (nowNanos - firstSampleNanos) >= MIN_SAMPLE_NANOS) {
                    lastComputedSpeed = clampedDone / ((nowNanos - firstSampleNanos) / 1e9);
                }
            }
        }
        return currentBytesPerSecond(nowNanos);
    }

    /**
     * Returns the current real-time speed in bytes/sec at the current monotonic time.
     * Returns {@code -1.0} if no valid speed sample has been formed yet, {@code 0.0}
     * if the stream has stalled for at least {@link #STALL_ZERO_NANOS}.
     */
    public synchronized double currentBytesPerSecond() {
        return currentBytesPerSecond(nanoClock.getAsLong());
    }

    /**
     * Returns the current real-time speed in bytes/sec at {@code nowNanos},
     * applying smooth stall decay when no new bytes have arrived recently.
     */
    public synchronized double currentBytesPerSecond(long nowNanos) {
        if (firstSampleNanos < 0L) {
            return -1.0;
        }
        long idleNanos = Math.max(0L, nowNanos - lastAdvanceNanos);
        if (lastComputedSpeed < 0.0) {
            // Fast small download or stalled before second sample
            if (lastDoneBytes > 0L && idleNanos >= STALL_ZERO_NANOS) {
                return 0.0;
            }
            return -1.0;
        }
        if (idleNanos >= STALL_ZERO_NANOS) {
            return 0.0;
        }
        if (idleNanos > STALL_DECAY_START_NANOS) {
            double remaining = (double) (STALL_ZERO_NANOS - idleNanos)
                    / (double) (STALL_ZERO_NANOS - STALL_DECAY_START_NANOS);
            return Math.max(0.0, lastComputedSpeed * remaining);
        }
        return Math.max(0.0, lastComputedSpeed);
    }

    /** Returns true once at least one byte sample has been recorded for the active download. */
    public synchronized boolean hasSamples() {
        return firstSampleNanos >= 0L;
    }

    /** Clears all sampling state (called on completion, cancel, failure, or retry). */
    public synchronized void reset() {
        samples.clear();
        firstSampleNanos = -1L;
        lastAdvanceNanos = -1L;
        lastDoneBytes = -1L;
        lastComputedSpeed = -1.0;
    }

    private void pruneOldSamples(long nowNanos) {
        while (samples.size() > 2) {
            Sample first = samples.peekFirst();
            if (first == null || (nowNanos - first.nanos()) <= WINDOW_NANOS) {
                break;
            }
            samples.pollFirst();
        }
    }

    /** Human-readable byte size consistent with v1.8.1 Swing Downloader.Progress. */
    public static String formatBytes(long bytes) {
        long safe = Math.max(0L, bytes);
        if (safe < 1024L) {
            return safe + " B";
        }
        double kb = safe / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.ROOT, "%.0f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(Locale.ROOT, mb >= 10.0 ? "%.0f MB" : "%.1f MB", mb);
        }
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }

    /**
     * Human-readable transfer speed (B/s, KB/s, MB/s, GB/s).
     * Negative values indicate "not yet sampled" and return empty string.
     * Zero returns {@code "0 B/s"}.
     */
    public static String formatSpeed(double bytesPerSecond) {
        if (Double.isNaN(bytesPerSecond) || Double.isInfinite(bytesPerSecond) || bytesPerSecond < 0.0) {
            return "";
        }
        if (bytesPerSecond < 0.5) {
            return "0 B/s";
        }
        if (bytesPerSecond < 1024.0) {
            return Math.round(bytesPerSecond) + " B/s";
        }
        double kb = bytesPerSecond / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.ROOT, kb < 10.0 ? "%.1f KB/s" : "%.0f KB/s", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(Locale.ROOT, mb >= 10.0 ? "%.1f MB/s" : "%.2f MB/s", mb);
        }
        return String.format(Locale.ROOT, "%.2f GB/s", mb / 1024.0);
    }

    /**
     * Formats the user-visible download progress detail string, preserving
     * v1.8.1's {@code "<done> / <total> | <speed>"} convention while also
     * supporting unknown Content-Length ({@code totalBytes <= 0}) and initial
     * sampling state.
     */
    public static String formatProgressDetail(
            long doneBytes,
            long totalBytes,
            double bytesPerSecond,
            boolean speedReady) {
        long safeDone = Math.max(0L, doneBytes);
        String speedPart = speedReady
                ? formatSpeed(Math.max(0.0, bytesPerSecond))
                : "计算中...";
        if (totalBytes > 0L) {
            String base = formatBytes(safeDone) + " / " + formatBytes(totalBytes);
            return speedPart.isEmpty() ? base : base + " | " + speedPart;
        }
        if (safeDone > 0L) {
            String base = "已下载 " + formatBytes(safeDone);
            return speedPart.isEmpty() ? base : base + " | " + speedPart;
        }
        return "正在连接...";
    }
}
