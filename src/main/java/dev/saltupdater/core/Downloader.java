package dev.saltupdater.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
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

    public Downloader(Settings settings) {
        this.settings = settings;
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

        String current = asset.url();
        for (int redirect = 0; redirect < 8; redirect++) {
            HttpURLConnection connection = null;
            try {
                connection = open(current);
                connection.setRequestMethod("GET");
                connection.setRequestProperty("User-Agent", USER_AGENT);
                connection.setRequestProperty("Accept", "application/octet-stream");
                connection.setRequestProperty("Accept-Encoding", "identity");
                if (!settings.githubToken.isBlank() && isGitHubApiOrSite(current)) {
                    connection.setRequestProperty("Authorization", "Bearer " + settings.githubToken.trim());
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
                    throw mapHttp(status, body);
                }
                long total = connection.getContentLengthLong();
                if (total <= 0 && asset.size() > 0) {
                    total = asset.size();
                }
                downloadStream(connection, part, total, listener, cancel);
                long actualSize = Files.size(part);
                if (asset.size() > 0 && actualSize != asset.size()) {
                    Files.deleteIfExists(part);
                    throw UpdateError.of("DL-SIZE",
                            "下载文件大小不一致（期望 " + asset.size() + " 字节，实际 " + actualSize + " 字节）",
                            "可能是下载被中断或代理篡改，请重试。");
                }
                String sha256 = sha256(part);
                String expected = normalizeDigest(asset.digest());
                if (!expected.isBlank() && !expected.equalsIgnoreCase(sha256)) {
                    Files.deleteIfExists(part);
                    throw UpdateError.of("DL-HASH",
                            "下载文件校验失败（SHA-256 不匹配）",
                            "文件可能在传输中损坏，或 Release 资产被替换；请重试并核对发布页。\n期望: "
                                    + expected + "\n实际: " + sha256);
                }
                try {
                    Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicFailure) {
                    Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                }
                Log.info("下载完成: " + target + " (" + actualSize + " bytes, sha256=" + sha256 + ")");
                return target;
            } catch (UpdateError error) {
                deleteQuietly(part);
                throw error;
            } catch (IOException failure) {
                deleteQuietly(part);
                throw mapIo(failure);
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        throw UpdateError.of("DL-REDIRECT", "下载跳转次数过多", "打开发布页手动下载。");
    }

    private void downloadStream(HttpURLConnection connection, Path part, long total,
                                ProgressListener listener, CancelToken cancel)
            throws IOException, UpdateError {
        MessageDigest digest = sha256Digest();
        long started = System.nanoTime();
        long lastCallback = 0;
        long done = 0;
        try (InputStream input = new BufferedInputStream(connection.getInputStream());
             OutputStream output = new BufferedOutputStream(Files.newOutputStream(part,
                     StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING))) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                cancel.throwIfCancelled();
                output.write(buffer, 0, count);
                digest.update(buffer, 0, count);
                done += count;
                long now = System.nanoTime();
                if (now - lastCallback >= 100_000_000L) {
                    lastCallback = now;
                    double seconds = Math.max(0.001, (now - started) / 1e9);
                    notify(listener, new Progress(done, total, done / seconds, (now - started) / 1_000_000));
                }
            }
            output.flush();
        }
        long elapsed = (System.nanoTime() - started) / 1_000_000;
        double seconds = Math.max(0.001, elapsed / 1000.0);
        notify(listener, new Progress(done, total <= 0 ? done : total, done / seconds, elapsed));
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

    private UpdateError mapHttp(int status, String body) {
        if (status == 404) {
            return UpdateError.http("DL-404", "下载地址不存在（HTTP 404）",
                    "Release 资产可能已被删除；重新检查更新，或打开发布页手动下载。", status, body);
        }
        if (status == 403 || status == 429) {
            return UpdateError.http("DL-403", "下载被 GitHub 拒绝（HTTP " + status + "）",
                    "如果是私有仓库，请填写 Token；也可能是请求过于频繁，稍后重试。", status, body);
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
        if (failure instanceof UnknownHostException) {
            return UpdateError.of("NET-DNS", "无法解析下载地址", proxyHint, failure);
        }
        if (failure instanceof ConnectException) {
            return UpdateError.of("NET-CONNECT", "无法连接下载服务器", proxyHint, failure);
        }
        if (failure instanceof SocketTimeoutException) {
            return UpdateError.of("NET-TIMEOUT", "下载超时", proxyHint, failure);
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
