package dev.saltupdater;

import com.xuncorp.spw.workshop.api.PluginPermission;
import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException;
import com.xuncorp.spw.workshop.api.WorkshopApi;
import com.xuncorp.spw.workshop.api.hook.ComposableHook;
import com.xuncorp.spw.workshop.api.hook.HookHandle;
import dev.saltupdater.core.Json;
import dev.saltupdater.core.Log;

import java.io.File;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Installs a native SPW caption entry into the host titlebar row.
 *
 * <p>Salt Player obfuscates internal Compose UI classes between versions (such
 * as 1.19.3 -> 1.20.x). Instead of relying on hardcoded obfuscated names, this
 * class locates the host JAR at runtime, discovers the caption button
 * Composable and titlebar row structurally via JDK 25's {@link ClassFile} API,
 * and caches the resolved coordinates per host JAR fingerprint.
 */
public final class NativeTitlebar {
    private static final String CACHE_FILE_NAME = "titlebar-hook-cache.json";
    private static final String CACHE_SCHEMA = "v1";
    private static final String ZERO_ARG_COMPOSABLE_DESC = "(Landroidx/compose/runtime/Composer;I)V";
    private static final String CAPTION_METHOD_DESC =
            "(Lkotlin/jvm/functions/Function0;Ljava/lang/String;Landroidx/compose/ui/Modifier;"
                    + "ZLjava/lang/String;FLkotlin/jvm/functions/Function3;"
                    + "Landroidx/compose/runtime/Composer;II)V";

    public record HookTarget(
            String entryClass,
            String entryMethod,
            String entryCaller,
            String captionClass,
            String captionMethod
    ) {
        public String describe() {
            return "caller=" + escapeNonAscii(entryCaller)
                    + ", anchor=" + escapeNonAscii(entryClass) + "#" + escapeNonAscii(entryMethod)
                    + ", caption=" + escapeNonAscii(captionClass) + "#" + escapeNonAscii(captionMethod);
        }
    }

    private NativeTitlebar() {
    }

    public static HookHandle install() {
        return install(null);
    }

    /**
     * Resolves (via fingerprint cache or structural scan) the titlebar Row hook anchor
     * for the currently running Salt Player host JAR.
     */
    public static HookTarget resolveTarget(Path dataDir) {
        try {
            Path hostJar = findHostJar();
            if (hostJar == null) {
                return null;
            }
            String fingerprint = jarFingerprint(hostJar);
            HookTarget target = loadCache(dataDir, fingerprint);
            if (target != null && isLoadable(target)) {
                return target;
            }
            target = discover(hostJar);
            if (target != null) {
                saveCache(dataDir, fingerprint, target);
            }
            return target;
        } catch (Throwable failure) {
            Log.warn("解析宿主标题栏注入锚点失败: " + failure);
            return null;
        }
    }

    public static HookHandle install(Path dataDir) {
        try {
            if (!WorkshopApi.manager().isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) {
                Log.warn("标题栏原生按钮需要 class-transform 权限；未授权时保留快捷键/配置页入口");
                return null;
            }
            long started = System.nanoTime();
            Path hostJar = findHostJar();
            if (hostJar == null) {
                Log.warn("未定位到宿主主 JAR，跳过标题栏原生按钮注册（可通过 Ctrl+Alt+U 或配置页打开）");
                return null;
            }
            String fingerprint = jarFingerprint(hostJar);
            HookTarget target = loadCache(dataDir, fingerprint);
            boolean fromCache = target != null && isLoadable(target);
            if (!fromCache) {
                target = discover(hostJar);
                if (target == null) {
                    Log.warn("未能从宿主 JAR 动态识别标题栏注入点（宿主 UI 结构可能已变化）: " + hostJar.getFileName());
                    return null;
                }
                saveCache(dataDir, fingerprint, target);
            }
            Object created = Class.forName("dev.saltupdater.ui.UpdateTitlebarHook")
                    .getDeclaredConstructor(String.class, String.class)
                    .newInstance(target.captionClass(), target.captionMethod());
            if (!(created instanceof ComposableHook hook)) {
                Log.warn("标题栏原生按钮类类型不正确");
                return null;
            }
            HookHandle handle = WorkshopApi.hookRegistrar().afterComposable(
                    target.entryClass(),
                    target.entryMethod(),
                    target.entryCaller(),
                    List.of(),
                    50,
                    hook
            );
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            Log.info("标题栏原生按钮已注册 (" + (fromCache ? "cache" : "scan") + ", " + elapsedMs + "ms, "
                    + hostJar.getFileName() + "): " + target.describe());
            return handle;
        } catch (PluginPermissionDeniedException denied) {
            Log.warn("标题栏原生按钮权限被拒绝 (" + denied.getPermission() + ")，保留快捷键/配置页入口");
            return null;
        } catch (Throwable failure) {
            Log.warn("标题栏原生按钮不可用（宿主版本可能变化）: " + failure);
            return null;
        }
    }

    /**
     * Structurally discovers the titlebar caption button and row anchor inside a
     * Salt Player host JAR without relying on hardcoded obfuscated names.
     */
    public static HookTarget discover(Path hostJar) throws IOException {
        if (hostJar == null || !Files.isRegularFile(hostJar)) {
            return null;
        }
        try (JarFile jar = new JarFile(hostJar.toFile())) {
            String captionOwner = null;
            String captionName = null;
            List<JarEntry> uiEntries = new ArrayList<>();
            List<JarEntry> fallbackComponentEntries = new ArrayList<>();

            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class")) {
                    continue;
                }
                if (name.startsWith("com/xuncorp/voxzen/ui/component/")) {
                    MethodRef ref = findCaptionMethod(jar, entry);
                    if (ref != null && captionOwner == null) {
                        captionOwner = ref.owner;
                        captionName = ref.name;
                    }
                    uiEntries.add(entry);
                } else if (name.startsWith("androidx/compose/ui/") && name.indexOf('/', 20) < 0) {
                    uiEntries.add(entry);
                } else if (name.startsWith("com/xuncorp/voxzen/ui/")) {
                    uiEntries.add(entry);
                    fallbackComponentEntries.add(entry);
                } else if (name.startsWith("com/xuncorp/")) {
                    fallbackComponentEntries.add(entry);
                }
            }

            if (captionOwner == null) {
                for (JarEntry entry : fallbackComponentEntries) {
                    MethodRef ref = findCaptionMethod(jar, entry);
                    if (ref != null) {
                        captionOwner = ref.owner;
                        captionName = ref.name;
                        break;
                    }
                }
            }
            if (captionOwner == null) {
                Log.warn("标题栏特征扫描未找到按钮 Composable 签名");
                return null;
            }

            Set<String> zeroArgCaptionButtons = new LinkedHashSet<>();
            Map<String, List<MethodRef>> rowCandidates = new LinkedHashMap<>();

            for (JarEntry entry : uiEntries) {
                ClassModel cm = ClassFile.of().parse(jar.getInputStream(entry).readAllBytes());
                String self = cm.thisClass().asInternalName();
                for (MethodModel mm : cm.methods()) {
                    if (!ZERO_ARG_COMPOSABLE_DESC.equals(mm.methodTypeSymbol().descriptorString())) {
                        continue;
                    }
                    if (mm.code().isEmpty()) {
                        continue;
                    }
                    boolean hasCenterVertically = false;
                    boolean callsCaption = false;
                    List<MethodRef> zeroArgChildren = new ArrayList<>();
                    for (CodeElement element : mm.code().get()) {
                        if (element instanceof InvokeInstruction inv) {
                            String owner = inv.owner().asInternalName();
                            String methodName = inv.name().stringValue();
                            String desc = inv.type().stringValue();
                            if (owner.equals(captionOwner) && methodName.equals(captionName)) {
                                callsCaption = true;
                            }
                            if ("androidx/compose/ui/Alignment$Companion".equals(owner)
                                    && "getCenterVertically".equals(methodName)) {
                                hasCenterVertically = true;
                            }
                            if (ZERO_ARG_COMPOSABLE_DESC.equals(desc)
                                    && !owner.equals(self)
                                    && (owner.startsWith("androidx/compose/ui/")
                                    || owner.startsWith("com/xuncorp/voxzen/ui/"))) {
                                zeroArgChildren.add(new MethodRef(owner, methodName));
                            }
                        }
                    }
                    if (callsCaption) {
                        zeroArgCaptionButtons.add(self + "#" + mm.methodName().stringValue());
                    }
                    if (hasCenterVertically && zeroArgChildren.size() >= 4) {
                        rowCandidates.put(self, zeroArgChildren);
                    }
                }
            }

            for (Map.Entry<String, List<MethodRef>> candidate : rowCandidates.entrySet()) {
                List<MethodRef> children = candidate.getValue();
                for (int i = 0; i < children.size(); i++) {
                    MethodRef child = children.get(i);
                    if (zeroArgCaptionButtons.contains(child.key())) {
                        // Prefer the composable right before the first caption button (matches 1.19.3 layout).
                        MethodRef anchor = i > 0 ? children.get(i - 1) : child;
                        if (countOccurrences(children, anchor) != 1) {
                            // Direct Hook API requires a unique call site inside inClass.
                            anchor = child;
                            if (countOccurrences(children, anchor) != 1) {
                                continue;
                            }
                        }
                        return new HookTarget(
                                toBinaryName(anchor.owner),
                                anchor.name,
                                toBinaryName(candidate.getKey()),
                                toBinaryName(captionOwner),
                                captionName
                        );
                    }
                }
            }
            Log.warn("标题栏特征扫描已定位按钮 (" + escapeNonAscii(captionOwner) + "#" + escapeNonAscii(captionName)
                    + ")，但未找到匹配的标题栏 Row (buttons=" + zeroArgCaptionButtons.size()
                    + ", rows=" + rowCandidates.size() + ")");
            return null;
        }
    }

    private static MethodRef findCaptionMethod(JarFile jar, JarEntry entry) throws IOException {
        ClassModel cm = ClassFile.of().parse(jar.getInputStream(entry).readAllBytes());
        for (MethodModel mm : cm.methods()) {
            if (CAPTION_METHOD_DESC.equals(mm.methodTypeSymbol().descriptorString())) {
                return new MethodRef(cm.thisClass().asInternalName(), mm.methodName().stringValue());
            }
        }
        return null;
    }

    private static int countOccurrences(List<MethodRef> list, MethodRef target) {
        int count = 0;
        for (MethodRef item : list) {
            if (item.owner.equals(target.owner) && item.name.equals(target.name)) {
                count++;
            }
        }
        return count;
    }

    private static Path findHostJar() {
        Set<Path> candidates = new LinkedHashSet<>();
        addCodeSourceCandidates(candidates, WorkshopApi.class);
        String classPath = System.getProperty("java.class.path", "");
        if (!classPath.isBlank()) {
            for (String entry : classPath.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
                if (entry == null || entry.isBlank()) {
                    continue;
                }
                try {
                    Path path = Path.of(entry.trim()).toAbsolutePath().normalize();
                    if (Files.isRegularFile(path)) {
                        candidates.add(path);
                    }
                } catch (Exception ignored) {
                    // Ignore malformed classpath entry.
                }
            }
        }
        for (Path candidate : candidates) {
            if (containsHostUiMarker(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static void addCodeSourceCandidates(Set<Path> candidates, Class<?> anchor) {
        try {
            CodeSource source = anchor.getProtectionDomain().getCodeSource();
            URL location = source == null ? null : source.getLocation();
            if (location == null) {
                return;
            }
            Path path = Path.of(URI.create(location.toString())).toAbsolutePath().normalize();
            if (Files.isRegularFile(path)) {
                candidates.add(path);
                Path parent = path.getParent();
                if (parent != null && Files.isDirectory(parent)) {
                    try (var stream = Files.list(parent)) {
                        stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".jar"))
                                .forEach(candidates::add);
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall back to java.class.path.
        }
    }

    private static boolean containsHostUiMarker(Path jarPath) {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.startsWith("com/xuncorp/voxzen/ui/component/") && name.endsWith(".class")) {
                    return true;
                }
            }
        } catch (Exception ignored) {
            return false;
        }
        return false;
    }

    private static boolean isLoadable(HookTarget target) {
        try {
            ClassLoader cl = WorkshopApi.class.getClassLoader();
            Class.forName(target.entryClass(), false, cl);
            Class.forName(target.entryCaller(), false, cl);
            Class.forName(target.captionClass(), false, cl);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String jarFingerprint(Path hostJar) {
        try {
            long size = Files.size(hostJar);
            long mtime = Files.getLastModifiedTime(hostJar).toMillis();
            return CACHE_SCHEMA + "|" + hostJar.toAbsolutePath().normalize() + "|" + size + "|" + mtime;
        } catch (IOException ignored) {
            return CACHE_SCHEMA + "|" + hostJar;
        }
    }

    private static HookTarget loadCache(Path dataDir, String expectedFingerprint) {
        if (dataDir == null || expectedFingerprint == null) {
            return null;
        }
        Path file = dataDir.resolve(CACHE_FILE_NAME);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            Map<String, Object> root = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            if (!expectedFingerprint.equals(Json.string(root.get("fingerprint"), ""))) {
                return null;
            }
            String entryClass = Json.string(root.get("entryClass"), "");
            String entryMethod = Json.string(root.get("entryMethod"), "");
            String entryCaller = Json.string(root.get("entryCaller"), "");
            String captionClass = Json.string(root.get("captionClass"), "");
            String captionMethod = Json.string(root.get("captionMethod"), "");
            if (entryClass.isEmpty() || entryMethod.isEmpty() || entryCaller.isEmpty()
                    || captionClass.isEmpty() || captionMethod.isEmpty()) {
                return null;
            }
            return new HookTarget(entryClass, entryMethod, entryCaller, captionClass, captionMethod);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void saveCache(Path dataDir, String fingerprint, HookTarget target) {
        if (dataDir == null || fingerprint == null || target == null) {
            return;
        }
        try {
            Files.createDirectories(dataDir);
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("fingerprint", fingerprint);
            root.put("entryClass", target.entryClass());
            root.put("entryMethod", target.entryMethod());
            root.put("entryCaller", target.entryCaller());
            root.put("captionClass", target.captionClass());
            root.put("captionMethod", target.captionMethod());
            Files.writeString(dataDir.resolve(CACHE_FILE_NAME), Json.write(root), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            // Cache failure is non-fatal.
        }
    }

    private static String toBinaryName(String internalName) {
        return internalName.replace('/', '.');
    }

    private static String escapeNonAscii(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 0x20 && c < 0x7F) {
                sb.append(c);
            } else {
                sb.append(String.format("\\u%04x", (int) c));
            }
        }
        return sb.toString();
    }

    private record MethodRef(String owner, String name) {
        String key() {
            return owner + "#" + name;
        }
    }
}
