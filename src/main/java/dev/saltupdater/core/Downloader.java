package dev.saltupdater.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLException;

/** Streaming downloader with progress, cancellation, size and SHA-256 checks. */
public final class Downloader {
    private static final String USER_AGENT = "SaltPlayer-ModUpdater/1.0";
    private static final int CONNECT_TIMEOUT_MS = 20_000;
    private static final int READ_TIMEOUT_MS = 60_000;
    public static final int MAX_TRANSIENT_RETRIES = 2;
    private static final long[] RETRY_BACKOFF_MS = {400L, 900L};

    /** Marker wrapper distinguishing local filesystem write errors from network I/O errors. */
    private static final class LocalFileIoException extends IOException {
        LocalFileIoException(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    public record Progress(long done, long total, double bytesPerSecond, long elapsedMillis) {
        public int percent() {
            if (total <= 0) {
                return -1;
            }
            return (int) Math.max(0, Math.min(100, done * 100 / total));
        }

        public String humanBytes() {
            return human(done);
        }

        public String humanTotal() {
            return total <= 0 ? "未知" : human(total);
        }

        public String humanSpeed() {
            if (bytesPerSecond <= 0) {
                return "";
            }
            return human((long) bytesPerSecond) + "/s";
        }

        private static String human(long bytes) {
            if (bytes < 1024) {
                return bytes + " B";
            }
            double kb = bytes / 1024.0;
            if (kb < 1024) {
                return String.format("%.0f KB", kb);
            }
            double mb = kb / 1024.0;
            if (mb < 1024) {
                return String.format(mb >= 10 ? "%.0f MB" : "%.1f MB", mb);
            }
            return String.format("%.2f GB", mb / 1024.0);
        }
    }

    public interface ProgressListener {
        void onProgress(Progress progress);
    }

    public static final class CancelToken {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);

        public void cancel() {
            cancelled.set(true);
        }

        public boolean isCancelled() {
            return cancelled.get();
        }

        public void throwIfCancelled() throws UpdateError {
            if (cancelled.get()) {
                throw UpdateError.of("DL-CANCELLED", "下载已取消", "可以重新点击下载。");
            }
        }
    }

    private final Settings settings;
    private final GitHubTokenStateManager tokenStateManager;

    public Downloader(Settings settings) {
        this(settings, null);
    }

    public Downloader(Settings settings, GitHubTokenStateManager tokenStateManager) {
        this.settings = settings;
        this.tokenStateManager = tokenStateManager;
    }

    public Path download(AssetInfo asset, Path target, ProgressListener listener, CancelToken cancel)
            throws UpdateError {
        if (asset == null) {
            throw UpdateError.of("DL-NO-ASSET", "没有可下载的安装包", "请重新检查更新。");
        }
        if (asset.url() == null || asset.url().isBlank()) {
            throw UpdateError.of("DL-NO-URL", "Release 资产缺少下载地址",
                    "打开发布页手动下载，或联系插件作者重新发布。");
        }
        try {
            Files.createDirectories(target.toAbsolutePath().getParent());
        } catch (IOException failure) {
            throw UpdateError.of("DL-DIR", "无法创建下载目录: " + target.getParent(),
                    "检查磁盘权限或剩余空间。", failure);
        }
        checkDiskSpace(target, asset.size());

        Path part = target.resolveSibling(target.getFileName() + ".part");
        try {
            Files.deleteIfExists(part);
        } catch (IOException failure) {
            throw UpdateError.of("DL-PART", "无法清理旧的临时文件: " + part,
                    "关闭占用该文件的程序，或删除 updates/downloads 下的 .part 文件。", failure);
        }

        int maxAttempts = MAX_TRANSIENT_RETRIES + 1;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            cancel.throwIfCancelled();
            long[] lastDataNanosRef = {System.nanoTime()};
            try {
                return downloadAttempt(asset, target, part, listener, cancel, lastDataNanosRef);
            } catch (IOException failure) {
                deleteQuietly(part);
                long lastDataAgoMs = Math.max(0L, (System.nanoTime() - lastDataNanosRef[0]) / 1_000_000L);
                if (cancel.isCancelled()) {
                    throw UpdateError.of("DL-CANCELLED", "下载已取消", "可以重新点击下载。");
                }
                boolean retryable = isRetryableNetworkIo(failure);
                if (retryable && attempt < maxAttempts) {
                    long backoff = RETRY_BACKOFF_MS[Math.min(attempt - 1, RETRY_BACKOFF_MS.length - 1)];
                    Log.warn("[DL] transient network error attempt=" + attempt + "/" + maxAttempts
                            + " target=" + target.getFileName()
                            + " exception=" + failure.getClass().getSimpleName()
                            + " msg=" + safeMsg(failure)
                            + " lastDataAgoMs=" + lastDataAgoMs
                            + " -> clearing proxy cache & retrying in " + backoff + "ms");
                    ProxySupport.clearCache();
                    // Reset UI speed/progress cleanly for fresh retry attempt
                    notify(listener, new Progress(0L, asset.size(), 0.0, 0L));
                    sleepInterruptibly(backoff, cancel);
                    continue;
                }
                Log.warn("[DL] download failed attempt=" + attempt + "/" + maxAttempts
                        + " target=" + target.getFileName()
                        + " retryable=" + retryable
                        + " exception=" + failure.getClass().getSimpleName()
                        + " msg=" + safeMsg(failure)
                        + " lastDataAgoMs=" + lastDataAgoMs);
                throw mapIo(failure);
            } catch (UpdateError error) {
                deleteQuietly(part);
                throw error;
            }
        }
        throw UpdateError.of("DL-RETRY", "下载重试次数已耗尽", "请检查网络连接后重试。");
    }

    private Path downloadAttempt(AssetInfo asset, Path target, Path part,
                                 ProgressListener listener, CancelToken cancel,
                                 long[] lastDataNanosRef) throws IOException, UpdateError {
        String current = asset.url();
        long reqGen = tokenStateManager != null ? tokenStateManager.generation() : 0L;
        for (int redirect = 0; redirect < 8; redirect++) {
            cancel.throwIfCancelled();
            HttpURLConnection connection = null;
            boolean sentToken = false;
            try {
                connection = open(current);
                connection.setRequestMethod("GET");
                connection.setRequestProperty("User-Agent", USER_AGENT);
                connection.setRequestProperty("Accept", "application/octet-stream");
                connection.setRequestProperty("Accept-Encoding", "identity");
                String tokenVal = settings != null && settings.githubToken != null ? settings.githubToken.trim() : "";
                if (!tokenVal.isEmpty() && isGitHubApiOrSite(current)) {
                    connection.setRequestProperty("Authorization", "Bearer " + tokenVal);
                    sentToken = true;
                }
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.isBlank()) {
                        throw UpdateError.http("DL-REDIRECT", "下载地址跳转失败",
                                "打开发布页手动下载。", status, "");
                    }
                    current = URI.create(current).resolve(location).toString();
                    continue;
                }
                if (status != 200) {
                    String body = readSmall(connection.getErrorStream());
                    throw mapHttp(status, body, connection, sentToken, reqGen);
                }
                long total = connection.getContentLengthLong();
                if (total <= 0 && asset.size() > 0) {
                    total = asset.size();
                }
                downloadStream(connection, part, total, listener, cancel, lastDataNanosRef);
                long actualSize;
                try {
                    actualSize = Files.size(part);
                } catch (IOException fsErr) {
                    throw new LocalFileIoException(fsErr);
                }
                if (asset.size() > 0 && actualSize != asset.size()) {
                    deleteQuietly(part);
                    throw UpdateError.of("DL-SIZE",
                            "下载文件大小不一致（期望 " + asset.size() + " 字节，实际 " + actualSize + " 字节）",
                            "可能是下载被中断或代理篡改，请重试。");
                }
                String sha256;
                try {
                    sha256 = sha256(part);
                } catch (IOException fsErr) {
                    throw new LocalFileIoException(fsErr);
                }
                String expected = normalizeDigest(asset.digest());
                if (!expected.isBlank() && !expected.equalsIgnoreCase(sha256)) {
                    deleteQuietly(part);
                    throw UpdateError.of("DL-HASH",
                            "下载文件校验失败（SHA-256 不匹配）",
                            "文件可能在传输中损坏，或 Release 资产被替换；请重试并核对发布页。\n期望: "
                                    + expected + "\n实际: " + sha256);
                }
                try {
                    try {
                        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (IOException atomicFailure) {
                        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException fsErr) {
                    throw new LocalFileIoException(fsErr);
                }
                Log.info("下载完成: " + target + " (" + actualSize + " bytes, sha256=" + sha256 + ")");
                return target;
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        throw UpdateError.of("DL-REDIRECT", "下载跳转次数过多", "打开发布页手动下载。");
    }

    private void downloadStream(HttpURLConnection connection, Path part, long total,
                                ProgressListener listener, CancelToken cancel,
                                long[] lastDataNanosRef)
            throws IOException, UpdateError {
        MessageDigest digest = sha256Digest();
        long started = System.nanoTime();
        lastDataNanosRef[0] = started;
        long lastCallback = 0L;
        long done = 0L;
        DownloadSpeedTracker speedTracker = new DownloadSpeedTracker(System::nanoTime);
        speedTracker.recordBytes(0L, started);
        OutputStream rawOut;
        try {
            rawOut = new BufferedOutputStream(Files.newOutputStream(part,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING));
        } catch (IOException fsErr) {
            throw new LocalFileIoException(fsErr);
        }
        try (InputStream input = new BufferedInputStream(connection.getInputStream());
             OutputStream output = rawOut) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                cancel.throwIfCancelled();
                try {
                    output.write(buffer, 0, count);
                } catch (IOException fsErr) {
                    throw new LocalFileIoException(fsErr);
                }
                digest.update(buffer, 0, count);
                done += count;
                long now = System.nanoTime();
                lastDataNanosRef[0] = now;
                double speed = speedTracker.recordBytes(done, now);
                if (now - lastCallback >= 100_000_000L) {
                    lastCallback = now;
                    double reportedSpeed = speed >= 0.0 ? speed : 0.0;
                    notify(listener, new Progress(done, total, reportedSpeed, (now - started) / 1_000_000L));
                }
            }
            try {
                output.flush();
            } catch (IOException fsErr) {
                throw new LocalFileIoException(fsErr);
            }
        }
        if (total > 0L && done < total) {
            throw new EOFException("下载连接提前结束（已接收 " + done + " / " + total + " 字节）");
        }
        long finished = System.nanoTime();
        long elapsed = (finished - started) / 1_000_000L;
        double finalSpeed = speedTracker.recordBytes(done, finished);
        if (finalSpeed < 0.0 && done > 0L) {
            double seconds = Math.max(0.001, (finished - started) / 1e9);
            finalSpeed = done / seconds;
        }
        notify(listener, new Progress(done, total <= 0 ? done : total, Math.max(0.0, finalSpeed), elapsed));
    }

    static boolean isRetryableNetworkIo(IOException failure) {
        if (failure == null || failure instanceof LocalFileIoException) {
            return false;
        }
        return failure instanceof SocketException
                || failure instanceof SocketTimeoutException
                || failure instanceof EOFException
                || failure instanceof ConnectException
                || failure instanceof UnknownHostException
                || failure instanceof SSLException
                || failure instanceof InterruptedIOException
                || isPrematureEofOrReset(failure);
    }

    private static boolean isPrematureEofOrReset(IOException failure) {
        String msg = failure.getMessage();
        if (msg == null) return false;
        String lower = msg.toLowerCase(Locale.ROOT);
        return lower.contains("premature eof")
                || lower.contains("unexpected end of file")
                || lower.contains("connection reset")
                || lower.contains("broken pipe")
                || lower.contains("forcibly closed");
    }

    private static void sleepInterruptibly(long millis, CancelToken cancel) throws UpdateError {
        long deadline = System.nanoTime() + millis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            cancel.throwIfCancelled();
            long remainMs = Math.max(1L, Math.min(50L, (deadline - System.nanoTime()) / 1_000_000L));
            try {
                Thread.sleep(remainMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw UpdateError.of("DL-CANCELLED", "下载已取消", "可以重新点击下载。");
            }
        }
        cancel.throwIfCancelled();
    }

    private static String safeMsg(Throwable t) {
        return t == null || t.getMessage() == null ? "" : t.getMessage();
    }

    private void checkDiskSpace(Path target, long expectedSize) throws UpdateError {
        if (expectedSize <= 0) {
            return;
        }
        try {
            FileStore store = Files.getFileStore(target.toAbsolutePath().getParent());
            long usable = store.getUsableSpace();
            long needed = expectedSize + 16L * 1024 * 1024;
            if (usable < needed) {
                throw UpdateError.of("DL-DISK",
                        "磁盘剩余空间不足（需要约 " + (needed / 1024 / 1024) + " MB，可用 "
                                + (usable / 1024 / 1024) + " MB）",
                        "清理磁盘空间后重试。");
            }
        } catch (UpdateError error) {
            throw error;
        } catch (Exception ignored) {
            // File store may not support usable space; let the write attempt decide.
        }
    }

    private HttpURLConnection open(String url) throws IOException, UpdateError {
        URL target = URI.create(url).toURL();
        Proxy proxy = proxy();
        URLConnection connection = proxy == null ? target.openConnection() : target.openConnection(proxy);
        if (!(connection instanceof HttpURLConnection http)) {
            throw new IOException("Unsupported URL: " + url);
        }
        http.setConnectTimeout(CONNECT_TIMEOUT_MS);
        http.setReadTimeout(READ_TIMEOUT_MS);
        http.setInstanceFollowRedirects(false);
        http.setUseCaches(false);
        return http;
    }

    private Proxy proxy() throws UpdateError {
        return ProxySupport.resolve(settings.proxy);
    }

    private UpdateError mapHttp(int status, String body, HttpURLConnection connection,
                                boolean sentToken, long reqGen) {
        GitHubApiErrorClassifier.Classification c = GitHubApiErrorClassifier.classify(
                status,
                body,
                connection != null ? connection.getHeaderField("X-RateLimit-Limit") : null,
                connection != null ? connection.getHeaderField("X-RateLimit-Remaining") : null,
                connection != null ? connection.getHeaderField("X-RateLimit-Reset") : null,
                connection != null ? connection.getHeaderField("Retry-After") : null,
                sentToken,
                null);
        if (tokenStateManager != null) {
            if (c.isAuthFailure()) {
                tokenStateManager.reportAuthFailure(reqGen, sentToken, "Downloader");
            } else if (c.isRateLimit()) {
                tokenStateManager.reportRateLimited(reqGen, sentToken, c.rateLimit(), c.rateRemaining(),
                        c.rateResetEpochSec(), c.retryAfterSec(), "Downloader");
            }
        }
        if (status == 401 || c.isRateLimit() || c.category() == GitHubApiErrorClassifier.ErrorCategory.ORG_SSO_REQUIRED) {
            return c.toUpdateError(body, null);
        }
        if (status == 404) {
            return UpdateError.http("DL-404", "下载地址不存在（HTTP 404）",
                    "Release 资产可能已被删除；重新检查更新，或打开发布页手动下载。", status, body);
        }
        if (status == 403) {
            return UpdateError.http("DL-403", "下载被 GitHub 拒绝（HTTP 403）",
                    "如果是私有仓库，请填写有权限的 Token；也可能是请求受限，稍后重试。", status, body);
        }
        if (status >= 500) {
            return UpdateError.http("DL-5XX", "GitHub 下载服务器暂时不可用（HTTP " + status + "）",
                    "稍后重试。", status, body);
        }
        return UpdateError.http("DL-HTTP", "下载失败（HTTP " + status + "）",
                "稍后重试，或打开发布页手动下载。", status, body);
    }

    private UpdateError mapIo(IOException failure) {
        String proxyHint = settings.proxy == null || settings.proxy.isBlank()
                ? "检查网络；如果 GitHub 被屏蔽，可在设置里填写代理。"
                : "检查代理 " + settings.proxy + " 是否可用。";
        if (failure instanceof LocalFileIoException localErr) {
            Throwable raw = localErr.getCause() != null ? localErr.getCause() : localErr;
            return UpdateError.of("DL-IO", "写入下载文件失败: " + raw.getMessage(),
                    "检查磁盘空间、文件权限，或关闭占用下载文件的程序。", raw);
        }
        if (failure instanceof UnknownHostException) {
            return UpdateError.of("NET-DNS", "无法解析下载地址", proxyHint, failure);
        }
        if (failure instanceof ConnectException) {
            return UpdateError.of("NET-CONNECT", "无法连接下载服务器", proxyHint, failure);
        }
        if (failure instanceof SocketTimeoutException) {
            return UpdateError.of("NET-TIMEOUT", "下载超时（网络或系统休眠中断）", proxyHint, failure);
        }
        if (failure instanceof SocketException || failure instanceof EOFException || isPrematureEofOrReset(failure)) {
            return UpdateError.of("NET-RESET", "下载连接被中断（可能因系统休眠或网络波动）",
                    "网络恢复后请重新点击下载；" + proxyHint, failure);
        }
        if (failure instanceof InterruptedIOException) {
            return UpdateError.of("NET-INTERRUPTED", "下载连接被中断", proxyHint, failure);
        }
        if (failure instanceof SSLException) {
            return UpdateError.of("NET-TLS", "下载安全连接失败", "检查系统时间、代理 HTTPS 支持或证书替换软件。", failure);
        }
        return UpdateError.of("DL-IO", "写入下载文件失败: " + failure.getMessage(),
                "检查磁盘空间、文件权限，或关闭占用下载文件的程序。", failure);
    }

    private static void notify(ProgressListener listener, Progress progress) {
        if (listener == null) {
            return;
        }
        try {
            listener.onProgress(progress);
        } catch (RuntimeException ignored) {
            // A UI callback must not abort the download.
        }
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public static String sha256(Path file) throws IOException {
        MessageDigest digest = sha256Digest();
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                digest.update(buffer, 0, count);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String normalizeDigest(String digest) {
        if (digest == null) {
            return "";
        }
        String value = digest.trim();
        if (value.toLowerCase(Locale.ROOT).startsWith("sha256:")) {
            value = value.substring("sha256:".length());
        }
        return value.replaceAll("[^0-9a-fA-F]", "");
    }

    private static String readSmall(InputStream input) {
        if (input == null) {
            return "";
        }
        try (InputStream stream = input) {
            byte[] bytes = stream.readNBytes(2000);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return "";
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Ignore.
        }
    }

    private static boolean isGitHubApiOrSite(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null && (host.equals("api.github.com") || host.equals("github.com") || host.endsWith(".github.com"));
        } catch (Exception ignored) {
            return false;
        }
    }
}
