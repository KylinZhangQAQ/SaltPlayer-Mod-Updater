package dev.saltupdater.core;

/** One downloadable release asset. */
public record AssetInfo(String name, String url, long size, String contentType, String digest) {
    public String displaySize() {
        if (size <= 0) {
            return "大小未知";
        }
        double mb = size / 1024.0 / 1024.0;
        if (mb >= 1) {
            return String.format("%.1f MB", mb);
        }
        return String.format("%.0f KB", size / 1024.0);
    }
}
