package dev.saltupdater.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.Locale;
import java.util.jar.Manifest;
import java.util.function.BiConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Validates a .spmod before it is allowed anywhere near the plugins directory. */
public final class PackageValidator {
    public record PackageInfo(String id, String version, String name) {
    }

    private static final long MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024;
    private static final int MAX_ENTRIES = 50_000;

    private record Layout(String prefix, ZipEntry manifest) {
    }

    /** Finds a plugin manifest at the archive root or inside one top-level folder. */
    private static Layout findLayout(ZipFile zip) throws UpdateError {
        ZipEntry rootClasses = zip.getEntry("classes/META-INF/MANIFEST.MF");
        if (rootClasses != null) {
            return new Layout("", rootClasses);
        }
        ZipEntry rootMeta = zip.getEntry("META-INF/MANIFEST.MF");
        if (rootMeta != null) {
            return new Layout("", rootMeta);
        }
        Layout found = null;
        java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String name = entry.getName().replace('\\', '/');
            if (name.matches("^[^/]+/classes/META-INF/MANIFEST\\.MF$")
                    || name.matches("^[^/]+/META-INF/MANIFEST\\.MF$")) {
                String prefix = name.substring(0, name.indexOf('/') + 1);
                if (found == null || name.contains("/classes/")) {
                    found = new Layout(prefix, entry);
                }
            }
        }
        if (found == null) {
            throw UpdateError.of("PKG-MANIFEST", "安装包里没有 META-INF/MANIFEST.MF",
                    "这不是有效的 SPW 插件包；ZIP 必须包含插件清单和 classes/ 目录。");
        }
        return found;
    }

    private static boolean hasClasses(ZipFile zip, String prefix) {
        String classPrefix = prefix + "classes/";
        return zip.stream().anyMatch(entry -> !entry.isDirectory()
                && entry.getName().replace('\\', '/').startsWith(classPrefix)
                && entry.getName().toLowerCase(Locale.ROOT).endsWith(".class"));
    }

    public PackageInfo validate(Path packageFile, ModInfo mod, ReleaseInfo release) throws UpdateError {
        if (packageFile == null || !Files.isRegularFile(packageFile)) {
            throw UpdateError.of("PKG-MISSING", "安装包不存在: " + packageFile,
                    "重新下载后再安装。");
        }
        long size;
        try {
            size = Files.size(packageFile);
        } catch (IOException failure) {
            throw UpdateError.of("PKG-READ", "无法读取安装包大小", "检查文件权限。", failure);
        }
        if (size < 128) {
            throw UpdateError.of("PKG-EMPTY", "安装包为空或下载不完整（" + size + " 字节）",
                    "删除后重新下载。");
        }
        try (ZipFile zip = new ZipFile(packageFile.toFile())) {
            validateEntries(zip, packageFile);
            Layout layout = findLayout(zip);
            Manifest manifest;
            try (InputStream input = zip.getInputStream(layout.manifest())) {
                manifest = new Manifest(input);
            }
            String id = ModScanner.value(manifest, "Plugin-Id");
            String version = ModScanner.value(manifest, "Plugin-Version");
            String name = ModScanner.value(manifest, "Plugin-Name");
            if (id == null || id.isBlank()) {
                throw UpdateError.of("PKG-ID", "安装包清单缺少 Plugin-Id",
                        "这不是有效的 SPW 插件包。");
            }
            if (!id.equals(mod.id)) {
                throw UpdateError.of("PKG-ID-MISMATCH",
                        "安装包的插件 ID 与当前模组不一致（包内 " + id + "，当前 " + mod.id + "）",
                        "可能是 Release 资产选错了。请到发布页确认该版本对应的 .spmod。");
            }
            if (version == null || version.isBlank()) {
                throw UpdateError.of("PKG-VERSION", "安装包清单缺少 Plugin-Version",
                        "这不是有效的 SPW 插件包。");
            }
            if (release != null && release.version() != null) {
                Version packageVersion = Version.parse(version);
                if (packageVersion == null || packageVersion.compareTo(release.version()) != 0) {
                    throw UpdateError.of("PKG-VERSION-MISMATCH",
                            "安装包版本与 Release 不一致（包内 " + version + "，Release "
                                    + release.displayVersion() + "）",
                            "Release 资产可能还是旧版本；请稍后重试或联系作者。");
                }
            }
            if (!hasClasses(zip, layout.prefix())) {
                throw UpdateError.of("PKG-CLASSES", "安装包里没有 classes/ 下的插件类",
                        "这不是有效的插件包；请让作者重新打包。");
            }
            return new PackageInfo(id, version, name == null ? "" : name);
        } catch (UpdateError error) {
            throw error;
        } catch (IOException failure) {
            throw UpdateError.of("PKG-ZIP", "无法读取安装包（ZIP 损坏或不完整）",
                    "删除后重新下载；如果反复失败，检查代理或磁盘。", failure);
        }
    }

    /** Reads a package without comparing it to an already-installed plugin. */
    public PackageInfo inspectNew(Path packageFile, ReleaseInfo release) throws UpdateError {
        if (packageFile == null || !Files.isRegularFile(packageFile)) {
            throw UpdateError.of("PKG-MISSING", "安装包不存在: " + packageFile, "重新下载后再安装。");
        }
        try (ZipFile zip = new ZipFile(packageFile.toFile())) {
            validateEntries(zip, packageFile);
            Layout layout = findLayout(zip);
            Manifest manifest;
            try (InputStream input = zip.getInputStream(layout.manifest())) {
                manifest = new Manifest(input);
            }
            String id = ModScanner.value(manifest, "Plugin-Id");
            String version = ModScanner.value(manifest, "Plugin-Version");
            String name = ModScanner.value(manifest, "Plugin-Name");
            if (id == null || id.isBlank() || version == null || version.isBlank()) {
                throw UpdateError.of("PKG-ID", "安装包清单缺少 Plugin-Id 或 Plugin-Version",
                        "这不是有效的 SPW 插件包。");
            }
            if (release != null && release.version() != null) {
                Version packageVersion = Version.parse(version);
                if (packageVersion == null || packageVersion.compareTo(release.version()) != 0) {
                    throw UpdateError.of("PKG-VERSION-MISMATCH",
                            "安装包版本与 Release 不一致（包内 " + version + "，Release "
                                    + release.displayVersion() + "）",
                            "Release 资产可能还是旧版本；请稍后重试或联系作者。");
                }
            }
            if (!hasClasses(zip, layout.prefix())) {
                throw UpdateError.of("PKG-CLASSES", "安装包里没有 classes/ 下的插件类",
                        "这不是有效的插件包；请让作者重新打包。");
            }
            return new PackageInfo(id, version, name == null ? "" : name);
        } catch (UpdateError error) {
            throw error;
        } catch (IOException failure) {
            throw UpdateError.of("PKG-ZIP", "无法读取安装包（ZIP 损坏或不完整）",
                    "删除后重新下载；如果反复失败，检查代理或磁盘。", failure);
        }
    }

    private void validateEntries(ZipFile zip, Path packageFile) throws UpdateError {
        int count = 0;
        long total = 0;
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            count++;
            if (count > MAX_ENTRIES) {
                throw UpdateError.of("PKG-TOO-MANY", "安装包条目过多，已拒绝解压",
                        "这可能不是正常的插件包。");
            }
            String name = entry.getName();
            if (name.indexOf('\0') >= 0 || name.startsWith("/") || name.startsWith("\\")
                    || name.matches("^[A-Za-z]:.*")) {
                throw UpdateError.of("PKG-PATH", "安装包包含非法绝对路径: " + name,
                        "拒绝安装来源不明的包。");
            }
            String normalized = name.replace('\\', '/');
            for (String part : normalized.split("/")) {
                if (part.equals("..")) {
                    throw UpdateError.of("PKG-PATH", "安装包包含路径穿越条目: " + name,
                            "拒绝安装来源不明的包。");
                }
            }
            total += Math.max(0, entry.getSize());
            if (total > MAX_TOTAL_BYTES) {
                throw UpdateError.of("PKG-TOO-LARGE", "安装包解压后超过 2 GB，已拒绝",
                        "检查下载地址是否指向了正确的 .spmod。");
            }
        }
        if (count == 0) {
            throw UpdateError.of("PKG-EMPTY", "安装包是空的", "删除后重新下载。");
        }
    }

    public void extract(Path packageFile, Path targetDir) throws UpdateError {
        extract(packageFile, targetDir, null);
    }

    public void extract(Path packageFile, Path targetDir, BiConsumer<Integer, Integer> progress) throws UpdateError {
        try {
            Files.createDirectories(targetDir);
        } catch (IOException failure) {
            throw UpdateError.of("PKG-DIR", "无法创建安装目录: " + targetDir,
                    "检查磁盘权限或关闭占用该目录的程序。", failure);
        }
        Path root = targetDir.toAbsolutePath().normalize();
        try (ZipFile zip = new ZipFile(packageFile.toFile())) {
            validateEntries(zip, packageFile);
            Layout layout = findLayout(zip);
            String prefix = layout.prefix();
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int total = zip.size();
            int copied = 0;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String entryName = entry.getName().replace('\\', '/');
                if (!prefix.isEmpty()) {
                    if (!entryName.startsWith(prefix) || entryName.equals(prefix)) {
                        continue;
                    }
                    entryName = entryName.substring(prefix.length());
                }
                Path target = root.resolve(entryName).normalize();
                if (!target.startsWith(root)) {
                    throw UpdateError.of("PKG-PATH", "安装包条目越界: " + entryName,
                            "拒绝安装来源不明的包。");
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                    continue;
                }
                Files.createDirectories(target.getParent());
                try (InputStream input = zip.getInputStream(entry);
                     OutputStream output = Files.newOutputStream(target,
                             java.nio.file.StandardOpenOption.CREATE,
                             java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
                    input.transferTo(output);
                }
                copied++;
                if (progress != null) {
                    progress.accept(copied, total);
                }
            }
        } catch (UpdateError error) {
            throw error;
        } catch (IOException failure) {
            throw UpdateError.of("PKG-EXTRACT", "解压安装包失败: " + failure.getMessage(),
                    "检查磁盘空间和文件权限。", failure);
        }
    }
}
