package dev.saltupdater.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;

/**
 * Reads public Steam Workshop metadata.  It intentionally never downloads
 * Workshop files: Steam owns subscription, entitlement and content delivery.
 */
public final class SteamWorkshopClient {
    private static final String BROWSE = "https://steamcommunity.com/workshop/browse/";
    private static final String DETAILS = "https://api.steampowered.com/ISteamRemoteStorage/GetPublishedFileDetails/v1/";
    private static final String APP_ID = "3009140";
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36";
    private static final Pattern ITEM_LINK = Pattern.compile(
            "sharedfiles/filedetails/\\?id=(\\d+)", Pattern.CASE_INSENSITIVE);

    private final Settings settings;

    public SteamWorkshopClient(Settings settings) {
        this.settings = settings;
    }

    public List<SteamItem> search(String query, int page) throws UpdateError {
        int firstPage = Math.max(1, page);
        Set<String> ids = new LinkedHashSet<>();
        // Steam shows 30 entries per browse page.  The public Workshop page
        // usually has 50+ recent items, so fetch up to three pages instead of
        // silently truncating at 30.
        for (int currentPage = firstPage; currentPage < firstPage + 3; currentPage++) {
            String url = BROWSE + "?appid=" + APP_ID
                    + "&browsesort=trend&section=readytouseitems"
                    + "&p=" + currentPage
                    + "&num_per_page=30&days=30";
            if (query != null && !query.isBlank()) {
                url += "&searchtext=" + URLEncoder.encode(query.trim(), StandardCharsets.UTF_8);
            }
            String html = request(url, null, "text/html");
            int before = ids.size();
            Matcher matcher = ITEM_LINK.matcher(html);
            while (matcher.find()) {
                ids.add(matcher.group(1));
            }
            if (ids.size() == before) {
                break;
            }
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        return details(new ArrayList<>(ids));
    }

    public List<SteamItem> details(List<String> ids) throws UpdateError {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<SteamItem> result = new ArrayList<>();
        for (int start = 0; start < ids.size(); start += 100) {
            List<String> chunk = ids.subList(start, Math.min(ids.size(), start + 100));
            StringBuilder body = new StringBuilder("itemcount=").append(chunk.size());
            for (int i = 0; i < chunk.size(); i++) {
                body.append("&publishedfileids[").append(i).append("]=").append(chunk.get(i));
            }
            String json = request(DETAILS, body.toString(), "application/json");
            List<SteamItem> parsed = parseDetails(json);
            result.addAll(parsed);
            Set<String> received = new LinkedHashSet<>();
            for (SteamItem item : parsed) {
                received.add(item.id());
            }
            // Some public browse entries do not return metadata through the
            // details endpoint (hidden/deleted/region-limited).  Keep the
            // browse entry visible instead of silently shrinking the list.
            for (String id : chunk) {
                if (!received.contains(id)) {
                    result.add(new SteamItem(
                            id,
                            "Steam 创意工坊条目 " + id,
                            "Steam 暂未返回该条目的公开详情，可点击在 Steam 打开查看。",
                            "", 0, 0, 0, 0,
                            "https://steamcommunity.com/sharedfiles/filedetails/?id=" + id
                    ));
                }
            }
        }
        return result;
    }

    private List<SteamItem> parseDetails(String json) throws UpdateError {
        try {
            Map<String, Object> root = Json.parseObject(json);
            Map<String, Object> response = Json.map(root.get("response"));
            List<SteamItem> items = new ArrayList<>();
            for (Object entry : Json.list(response.get("publishedfiledetails"))) {
                Map<String, Object> map = Json.map(entry);
                if (Json.number(map.get("result"), 0) != 1) {
                    continue;
                }
                String id = Json.string(map.get("publishedfileid"), "");
                if (id.isBlank()) {
                    continue;
                }
                String description = cleanBbcode(Json.string(map.get("description"), ""));
                items.add(new SteamItem(
                        id,
                        Json.string(map.get("title"), "Steam 创意工坊物品 " + id),
                        description,
                        Json.string(map.get("preview_url"), ""),
                        Json.number(map.get("file_size"), 0),
                        Json.number(map.get("subscriptions"), 0),
                        Json.number(map.get("views"), 0),
                        Json.number(map.get("time_updated"), 0),
                        "https://steamcommunity.com/sharedfiles/filedetails/?id=" + id
                ));
            }
            return items;
        } catch (RuntimeException failure) {
            throw UpdateError.of("STEAM-JSON", "Steam 返回的数据无法解析",
                    "稍后重试，或直接在浏览器打开 Steam 创意工坊。", failure);
        }
    }

    private String request(String url, String form, String accept) throws UpdateError {
        String current = url;
        for (int redirect = 0; redirect < 6; redirect++) {
            HttpURLConnection connection = null;
            try {
                Proxy proxy = ProxySupport.resolve(settings.proxy);
                URLConnection opened = proxy == null
                        ? URI.create(current).toURL().openConnection()
                        : URI.create(current).toURL().openConnection(proxy);
                if (!(opened instanceof HttpURLConnection http)) {
                    throw new IOException("unsupported URL");
                }
                connection = http;
                connection.setConnectTimeout(15_000);
                connection.setReadTimeout(30_000);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", USER_AGENT);
                connection.setRequestProperty("Accept", accept);
                connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.7");
                connection.setRequestProperty("Accept-Encoding", "identity");
                if (form != null) {
                    connection.setRequestMethod("POST");
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                    try (OutputStream output = connection.getOutputStream()) {
                        output.write(form.getBytes(StandardCharsets.UTF_8));
                    }
                }
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.isBlank()) {
                        throw UpdateError.http("STEAM-REDIRECT", "Steam 返回了缺少地址的跳转",
                                "稍后重试，或直接在浏览器打开工坊。", status, "");
                    }
                    current = URI.create(current).resolve(location).toString();
                    continue;
                }
                String body = readBody(connection, status);
                if (status >= 200 && status < 300) {
                    return body;
                }
                throw mapHttp(status, body);
            } catch (UpdateError error) {
                throw error;
            } catch (IOException failure) {
                throw mapIo(failure);
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        throw UpdateError.of("STEAM-REDIRECT", "Steam 跳转次数过多", "稍后重试。");
    }

    private String readBody(HttpURLConnection connection, int status) throws IOException {
        InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        if (input == null) {
            return "";
        }
        try (InputStream stream = input) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = stream.read(buffer)) >= 0) {
                if (output.size() + count > 6 * 1024 * 1024) {
                    throw new IOException("Steam response too large");
                }
                output.write(buffer, 0, count);
            }
            return output.toString(StandardCharsets.UTF_8);
        }
    }

    private UpdateError mapHttp(int status, String body) {
        if (status == 403 || status == 429) {
            return UpdateError.http("STEAM-403", "Steam 暂时拒绝了请求（HTTP " + status + "）",
                    "稍后重试，或直接在浏览器打开 Steam 创意工坊。", status, body);
        }
        if (status == 404) {
            return UpdateError.http("STEAM-404", "Steam 创意工坊页面不存在",
                    "检查链接或稍后重试。", status, body);
        }
        return UpdateError.http("STEAM-HTTP", "Steam 返回 HTTP " + status,
                "稍后重试，或直接在浏览器打开 Steam 创意工坊。", status, body);
    }

    private UpdateError mapIo(IOException failure) {
        String hint = settings.proxy == null || settings.proxy.isBlank()
                ? "检查网络；如果 Steam 社区访问不稳定，可在设置里填写代理。"
                : "检查代理 " + settings.proxy + " 是否可用。";
        if (failure instanceof UnknownHostException) {
            return UpdateError.of("NET-DNS", "无法解析 Steam 域名", hint, failure);
        }
        if (failure instanceof ConnectException) {
            return UpdateError.of("NET-CONNECT", "无法连接 Steam", hint, failure);
        }
        if (failure instanceof SocketTimeoutException) {
            return UpdateError.of("NET-TIMEOUT", "连接 Steam 超时", hint, failure);
        }
        if (failure instanceof SSLException) {
            return UpdateError.of("NET-TLS", "与 Steam 建立安全连接失败", hint, failure);
        }
        return UpdateError.of("STEAM-IO", "读取 Steam 创意工坊失败: " + failure.getMessage(), hint, failure);
    }

    /** Minimal BBCode-to-text conversion for the description preview. */
    public static String cleanBbcode(String value) {
        if (value == null) {
            return "";
        }
        String text = value.replace("\r\n", "\n").replace('\r', '\n');
        text = text.replaceAll("(?is)\\[img\\](.*?)\\[/img\\]", "<img src=\"$1\">");
        text = text.replaceAll("(?is)\\[url=([^]]+)](.*?)\\[/url\\]",
                "<a href=\"$1\">$2</a>");
        text = text.replaceAll("\\[url=([^]]+)]", "<a href=\"$1\">$1</a>");
        text = text.replace("[/url]", "");
        text = text.replaceAll("\\[/?(?:b)]", "");
        text = text.replaceAll("\\[b\\]", "<b>").replace("[/b]", "</b>");
        text = text.replaceAll("\\[i\\]", "<i>").replace("[/i]", "</i>");
        text = text.replaceAll("\\[u\\]", "<u>").replace("[/u]", "</u>");
        text = text.replaceAll("\\[/?(?:h[1-6]|list|olist|quote|code|table|tr|td|th|noparse)]", "");
        text = text.replaceAll("\\[\\*]", "• ");
        text = text.replace("[hr]", "<hr>");
        text = text.replaceAll("\\[/?(?:color|size|font)(?:=[^]]+)?]", "");
        text = text.replaceAll("\\[.*?]", "");
        text = text.replaceAll("[ \\t]+\\n", "\n");
        text = text.replaceAll("\\n{3,}", "\n\n");
        return text.trim();
    }
}
