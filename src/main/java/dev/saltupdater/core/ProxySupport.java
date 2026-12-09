package dev.saltupdater.core;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.Charset;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Resolves the proxy from the plugin setting, then falls back to the Windows
 * system proxy (Internet Settings).  The system proxy is only used when its
 * port is actually reachable, so a stale setting cannot break downloads.
 */
public final class ProxySupport {
    private static volatile boolean detected;
    private static volatile Proxy cached;
    private static volatile long detectedAt;
    private static final long CACHE_MS = 30_000L;

    private ProxySupport() {
    }

    public static Proxy resolve(String configured) throws UpdateError {
        String raw = configured == null ? "" : configured.trim();
        if (!raw.isEmpty()) {
            if (raw.equalsIgnoreCase("direct") || raw.equalsIgnoreCase("none")) {
                return null;
            }
            return parse(raw);
        }
        long now = System.currentTimeMillis();
        if (!detected || now - detectedAt > CACHE_MS) {
            synchronized (ProxySupport.class) {
                if (!detected || System.currentTimeMillis() - detectedAt > CACHE_MS) {
                    cached = detectSystemProxy();
                    detected = true;
                    detectedAt = System.currentTimeMillis();
                }
            }
        }
        return cached;
    }

    public static void clearCache() {
        detected = false;
        cached = null;
        detectedAt = 0L;
    }

    private static Proxy parse(String raw) throws UpdateError {
        try {
            String value = raw;
            if (!value.contains("://")) {
                value = "http://" + value;
            }
            URI uri = URI.create(value);
            String scheme = uri.getScheme() == null ? "http" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            int port = uri.getPort();
            if (host == null || host.isBlank()) {
                throw new IllegalArgumentException("host missing");
            }
            if (port <= 0) {
                port = switch (scheme) {
                    case "socks", "socks5", "socks5h" -> 1080;
                    case "https" -> 443;
                    default -> 8080;
                };
            }
            Proxy.Type type = scheme.startsWith("socks") ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
            return new Proxy(type, new InetSocketAddress(host, port));
        } catch (RuntimeException failure) {
            throw UpdateError.of("CFG-PROXY", "代理地址格式不正确: " + raw,
                    "使用 http://127.0.0.1:7890、socks5://127.0.0.1:7890，或填 direct 强制直连。", failure);
        }
    }

    private static Proxy detectSystemProxy() {
        String env = firstNonBlank(System.getenv("HTTPS_PROXY"), System.getenv("https_proxy"),
                System.getenv("HTTP_PROXY"), System.getenv("http_proxy"));
        if (!env.isBlank()) {
            try {
                return parse(env);
            } catch (UpdateError ignored) {
                // Fall through to the Windows registry.
            }
        }
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            return null;
        }
        String server = readWindowsProxyServer();
        if (server.isBlank()) {
            return null;
        }
        try {
            Proxy proxy = parse(server);
            InetSocketAddress address = (InetSocketAddress) proxy.address();
            try (Socket socket = new Socket()) {
                socket.connect(address, 350);
            }
            Log.info("使用 Windows 系统代理: " + address);
            return proxy;
        } catch (Exception failure) {
            Log.warn("系统代理不可用，改为直连: " + failure.getMessage());
            return null;
        }
    }

    private static String readWindowsProxyServer() {
        try {
            Process process = new ProcessBuilder("reg", "query",
                    "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings")
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "";
            }
            boolean enabled = false;
            String server = "";
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), Charset.defaultCharset()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("ProxyEnable")) {
                        String lower = trimmed.toLowerCase(Locale.ROOT);
                        enabled = lower.contains("0x1") || lower.endsWith(" 1");
                    } else if (trimmed.startsWith("ProxyServer")) {
                        int index = trimmed.indexOf("REG_SZ");
                        if (index >= 0) {
                            server = trimmed.substring(index + "REG_SZ".length()).trim();
                        }
                    }
                }
            }
            if (!enabled || server.isBlank()) {
                return "";
            }
            if (server.contains("=")) {
                String http = "";
                String https = "";
                for (String part : server.split(";")) {
                    int index = part.indexOf('=');
                    if (index <= 0) {
                        continue;
                    }
                    String key = part.substring(0, index).trim().toLowerCase(Locale.ROOT);
                    String value = part.substring(index + 1).trim();
                    if (key.equals("https")) {
                        https = value;
                    } else if (key.equals("http")) {
                        http = value;
                    }
                }
                server = !https.isBlank() ? https : http;
            }
            return server;
        } catch (Exception failure) {
            return "";
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }
}
