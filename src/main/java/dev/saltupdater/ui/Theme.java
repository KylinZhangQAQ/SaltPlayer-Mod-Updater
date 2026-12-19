package dev.saltupdater.ui;

import java.awt.Color;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Colors and fonts for the standalone update center. */
public final class Theme {
    public final boolean dark;
    public final Color background;
    public final Color surface;
    public final Color surfaceAlt;
    public final Color border;
    public final Color text;
    public final Color muted;
    public final Color accent;
    public final Color accentSoft;
    public final Color success;
    public final Color warning;
    public final Color danger;
    public final Color selection;
    public final Color track;
    public final Color bgTop;
    public final Color bgMid;
    public final Color bgBottom;
    public final Color blobBlue;
    public final Color blobViolet;
    public final Color blobPink;
    public final Color surfaceStrong;
    public final Color divider;
    public final Color textBody;
    public final Color textFaint;
    public final Color accentBlue;
    public final Color accentViolet;
    public final Color primaryFrom;
    public final Color primaryTo;
    public final Color chipFrom;
    public final Color chipTo;
    public final Color chipIdle;
    public final Color chipText;
    public final Color selectedBg;
    public final Color selectedBorder;
    public final Color successBg;
    public final Color successBorder;
    public final Color mintBg;
    public final Color mintText;
    public final Color pink;
    public final Color logInner;
    public final Color scroll;
    public final Color pillFill;
    public final Color pillFillHover;
    public final Color rowHover;
    public final Color stripFill;
    public final Color stripBorder;
    public final Color tabActiveFill;
    public final Color shadow;

    public Font body;
    public Font bodyBold;
    public Font small;
    public Font smallBold;
    public Font title;
    public Font subtitle;
    public Font mono;
    public Font heroTitle;
    public Font detailTitle;
    public Font rowTitle;
    public Font button;
    public Font subtitle16;
    public Font status15;
    public Font body14;
    public Font meta13;
    public Font windowTitle;
    public Font badge11;

    public Theme() {
        this("");
    }

    public int fontScale;
    public String fontFamily;
    private Font baseFont;

    public Theme(String preferredFont) {
        this(preferredFont, 100);
    }

    public Theme(String preferredFont, int scale) {
        this.dark = detectDark();
        if (dark) {
            background = new Color(0x16, 0x17, 0x1B);
            surface = new Color(0x20, 0x21, 0x27);
            surfaceAlt = new Color(0x28, 0x2A, 0x31);
            border = new Color(0x35, 0x38, 0x40);
            text = new Color(0xEC, 0xED, 0xF0);
            muted = new Color(0x9A, 0x9F, 0xAB);
            accent = new Color(0x6D, 0xA8, 0xFF);
            accentSoft = new Color(0x2A, 0x3B, 0x58);
            success = new Color(0x5C, 0xD6, 0x8A);
            warning = new Color(0xF2, 0xB8, 0x4B);
            danger = new Color(0xFF, 0x7A, 0x7A);
            selection = new Color(0x2B, 0x36, 0x49);
            track = new Color(0x33, 0x36, 0x3E);
            bgTop = new Color(0x14, 0x12, 0x21); bgMid = new Color(0x1A, 0x17, 0x29); bgBottom = new Color(0x1A, 0x17, 0x29);
            blobBlue = new Color(0xA9, 0xC6, 0xFF, 56); blobViolet = new Color(0xC9, 0xA7, 0xFF, 50); blobPink = new Color(0xFF, 0xC2, 0xDE, 36);
            surfaceStrong = new Color(0x20, 0x1C, 0x2E); divider = new Color(0x32, 0x2C, 0x46);
            textBody = new Color(0xF2, 0xEF, 0xFA); textFaint = new Color(0xA8, 0xA3, 0xBF);
            accentBlue = new Color(0x8A, 0xA8, 0xFF); accentViolet = new Color(0xC4, 0xA0, 0xFF);
            primaryFrom = new Color(0x77, 0x8C, 0xFF); primaryTo = new Color(0xBE, 0x8A, 0xFF);
            chipFrom = new Color(0x77, 0x8C, 0xFF); chipTo = new Color(0xC0, 0x82, 0xFF);
            chipIdle = new Color(0x2A, 0x24, 0x39); chipText = new Color(0xC5, 0xC0, 0xD8);
            selectedBg = new Color(0x2B, 0x27, 0x48); selectedBorder = new Color(0x5C, 0x64, 0x9E);
            successBg = new Color(0x12, 0x28, 0x1F); successBorder = new Color(0x25, 0x4A, 0x3B);
            mintBg = new Color(0x1C, 0x3A, 0x30); mintText = new Color(0x8F, 0xD6, 0xBB);
            pink = new Color(0xFF, 0x7F, 0xA8); logInner = new Color(0x26, 0x21, 0x38); scroll = new Color(0x4A, 0x45, 0x60);
            pillFill = new Color(0x2A, 0x26, 0x38, 232); pillFillHover = new Color(0x33, 0x2E, 0x44, 245);
            rowHover = new Color(0x24, 0x20, 0x33);
            stripFill = new Color(0x22, 0x1E, 0x2E, 232); stripBorder = new Color(0x33, 0x2D, 0x46);
            tabActiveFill = new Color(0x2E, 0x29, 0x40); shadow = new Color(0, 0, 0, 70);
        } else {
            background = new Color(0xF2, 0xEF, 0xFD);
            surface = new Color(0xFC, 0xFC, 0xFE);
            surfaceAlt = new Color(0xF4, 0xF4, 0xFD);
            border = new Color(0xEC, 0xEC, 0xF8);
            text = new Color(0x26, 0x2B, 0x45);
            muted = new Color(0x6F, 0x75, 0x90);
            accent = new Color(0x4F, 0x7D, 0xFB);
            accentSoft = new Color(0xEE, 0xF1, 0xFF);
            success = new Color(0x0A, 0xB5, 0x53);
            warning = new Color(0xB4, 0x6A, 0x00);
            danger = new Color(0xE5, 0x48, 0x4D);
            selection = new Color(0xF0, 0xF2, 0xFE);
            track = new Color(0xEA, 0xE5, 0xFA);
            bgTop = new Color(0xDF, 0xE9, 0xFD); bgMid = new Color(0xF2, 0xEF, 0xFD); bgBottom = new Color(0xF8, 0xF7, 0xFE);
            blobBlue = new Color(0xA9, 0xC6, 0xFF, 56); blobViolet = new Color(0xC9, 0xA7, 0xFF, 51); blobPink = new Color(0xFF, 0xC2, 0xDE, 36);
            surfaceStrong = new Color(0xFE, 0xFD, 0xFE); divider = new Color(0xF2, 0xF2, 0xFB);
            textBody = new Color(0x3C, 0x42, 0x5F); textFaint = new Color(0x9A, 0xA0, 0xB8);
            accentBlue = new Color(0x4F, 0x7D, 0xFB); accentViolet = new Color(0xA2, 0x77, 0xFC);
            primaryFrom = new Color(0x5C, 0x7C, 0xFD); primaryTo = new Color(0xA2, 0x77, 0xFC);
            chipFrom = new Color(0x6D, 0x7E, 0xFD); chipTo = new Color(0xA9, 0x6B, 0xF8);
            chipIdle = new Color(0xED, 0xED, 0xF9); chipText = new Color(0x5A, 0x61, 0x80);
            selectedBg = new Color(0xF0, 0xF2, 0xFE); selectedBorder = new Color(0xB9, 0xC7, 0xFF);
            successBg = new Color(0xF0, 0xFA, 0xF6); successBorder = new Color(0xDF, 0xF0, 0xEA);
            mintBg = new Color(0xD6, 0xEF, 0xE9); mintText = new Color(0x2E, 0x9C, 0x77);
            pink = new Color(0xFF, 0x7F, 0xA8); logInner = new Color(0xF4, 0xF4, 0xFD); scroll = new Color(0xD9, 0xDC, 0xF0);
            pillFill = new Color(255, 255, 255, 205); pillFillHover = new Color(255, 255, 255, 240);
            rowHover = new Color(0xF8, 0xF8, 0xFE);
            stripFill = new Color(255, 255, 255, 208); stripBorder = new Color(0xF1, 0xF1, 0xFA);
            tabActiveFill = Color.WHITE; shadow = new Color(124, 92, 246, 30);
        }
        this.fontFamily = preferredFont == null ? "" : preferredFont;
        this.baseFont = loadBaseFont(preferredFont);
        this.fontScale = Math.max(85, Math.min(125, scale));
        buildFonts();
    }

    /** Rebuilds every font from the same base while preserving the size hierarchy. */
    private void buildFonts() {
        body = baseFont.deriveFont(Font.BOLD, scaled(14f));
        bodyBold = baseFont.deriveFont(Font.BOLD, scaled(14f));
        small = baseFont.deriveFont(Font.PLAIN, scaled(13f));
        smallBold = baseFont.deriveFont(Font.BOLD, scaled(13f));
        title = baseFont.deriveFont(Font.BOLD, scaled(24f));
        subtitle = baseFont.deriveFont(Font.BOLD, scaled(15f));
        mono = baseFont.deriveFont(Font.PLAIN, scaled(12f));
        heroTitle = baseFont.deriveFont(Font.BOLD, scaled(40f));
        detailTitle = baseFont.deriveFont(Font.BOLD, scaled(28f));
        rowTitle = baseFont.deriveFont(Font.BOLD, scaled(20f));
        button = baseFont.deriveFont(Font.BOLD, scaled(17f));
        subtitle16 = baseFont.deriveFont(Font.BOLD, scaled(16f));
        status15 = baseFont.deriveFont(Font.BOLD, scaled(15f));
        body14 = baseFont.deriveFont(Font.BOLD, scaled(14f));
        meta13 = baseFont.deriveFont(Font.PLAIN, scaled(13f));
        windowTitle = baseFont.deriveFont(Font.PLAIN, scaled(13f));
        badge11 = baseFont.deriveFont(Font.BOLD, scaled(11f));
    }

    public float scaled(float size) {
        return size * fontScale / 100f;
    }

    public int scaled(int size) {
        return Math.max(1, Math.round(size * fontScale / 100f));
    }

    public java.awt.Font sized(java.awt.Font base, float size) {
        return base.deriveFont(scaled(size));
    }

    public void setFontFamily(String preferredFont) {
        String next = preferredFont == null ? "" : preferredFont;
        if (next.equals(fontFamily)) {
            return;
        }
        fontFamily = next;
        baseFont = loadBaseFont(next);
        buildFonts();
    }

    public void setFontScale(int scale) {
        int next = Math.max(85, Math.min(125, scale));
        if (next == fontScale) {
            return;
        }
        fontScale = next;
        buildFonts();
    }

    /** Scales existing component fonts in place, preserving their relative sizes. */
    public static void scaleComponentFonts(java.awt.Component component, double ratio) {
        applyFontTree(component, null, ratio);
    }

    /** Applies a new family and/or size ratio to an already built component tree. */
    public static void applyFontTree(java.awt.Component component, String family, double ratio) {
        if (component == null) {
            return;
        }
        java.awt.Font current = component.getFont();
        if (current != null) {
            String nextFamily = family == null || family.isBlank() ? current.getFamily() : family;
            component.setFont(new Font(nextFamily, current.getStyle(),
                    (int) Math.max(1, Math.round(current.getSize2D() * ratio))));
        }
        if (component instanceof RichTextPane richText) {
            richText.refreshDocument();
        }
        if (component instanceof ReleaseNotesView releaseNotes) {
            releaseNotes.refreshTheme();
        }
        if (component instanceof MarkdownView markdownView) {
            markdownView.rebuildForTheme();
        }
        component.invalidate();
        if (component instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                applyFontTree(child, family, ratio);
            }
        }
        if (component instanceof java.awt.Window window) {
            window.validate();
            window.repaint();
        }
    }

    /** Applies one font family to every Swing default used by this plugin. */
    public void applyGlobalDefaults() {
        String family = body.getFamily();
        javax.swing.UIManager.put("defaultFont", loadBaseFont("").deriveFont(Font.PLAIN, 14f));
        for (String key : new String[]{
                "Label.font", "Button.font", "ToggleButton.font", "RadioButton.font",
                "CheckBox.font", "ComboBox.font", "TextField.font", "TextArea.font",
                "TextPane.font", "EditorPane.font", "List.font", "Table.font",
                "TableHeader.font", "TitledBorder.font", "OptionPane.messageFont",
                "OptionPane.buttonFont", "ToolTip.font", "Menu.font", "MenuItem.font",
                "PopupMenu.font", "CheckBoxMenuItem.font", "RadioButtonMenuItem.font"}) {
            javax.swing.UIManager.put(key, loadBaseFont("").deriveFont(Font.PLAIN, 14f));
        }
        javax.swing.UIManager.put("Label.font", body);
    }

    /** Recursively forces the chosen family on an already built component tree. */
    public void enforceFont(java.awt.Component component) {
        if (component == null) {
            return;
        }
        java.awt.Font current = component.getFont();
        if (current != null) {
            component.setFont(new Font(body.getFamily(), current.getStyle(), current.getSize()));
        }
        if (component instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                enforceFont(child);
            }
        }
    }

    public Color alpha(Color color, int alpha) {
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), alpha);
    }

    public Color mix(Color first, Color second, double ratio) {
        double clamped = Math.max(0, Math.min(1, ratio));
        return new Color(
                (int) Math.round(first.getRed() * (1 - clamped) + second.getRed() * clamped),
                (int) Math.round(first.getGreen() * (1 - clamped) + second.getGreen() * clamped),
                (int) Math.round(first.getBlue() * (1 - clamped) + second.getBlue() * clamped)
        );
    }

    public Color statusColor(String status) {
        return switch (status) {
            case "可更新" -> accent;
            case "已是最新", "已安装" -> success;
            case "失败" -> danger;
            case "下载中", "检查中", "安装中" -> warning;
            case "已排队", "等待安装", "已取消" -> warning;
            case "未设置仓库" -> muted;
            default -> muted;
        };
    }

    private static Font bundledBase;

    private static Font loadBaseFont(String preferred) {
        FontCatalog.registerUserFonts();
        if (preferred != null && !preferred.isBlank()) {
            if (bundledBase != null && preferred.equals(bundledBase.getFamily())) {
                return bundledBase;
            }
            java.util.Set<String> families = new java.util.HashSet<>(java.util.Arrays.asList(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            if (families.contains(preferred) || preferred.equals("思源黑体 VF")) {
                return new Font(preferred, Font.PLAIN, 14);
            }
        }
        java.util.Set<String> available = new java.util.HashSet<>(java.util.Arrays.asList(
                GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
        if (available.contains("MiSans")) {
            bundledBase = new Font("MiSans", Font.PLAIN, 14);
            return bundledBase;
        }
        if (bundledBase != null) {
            return bundledBase;
        }
        try (java.io.InputStream input = Theme.class.getResourceAsStream(
                "/dev/saltupdater/fonts/SourceHanSansSC.ttf")) {
            if (input != null) {
                Font font = Font.createFont(Font.TRUETYPE_FONT, input);
                GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(font);
                bundledBase = font.deriveFont(Font.PLAIN, 14f);
                return bundledBase;
            }
        } catch (Throwable ignored) {
            // Fall through to a system font.
        }
        bundledBase = new Font(chooseFamily(), Font.PLAIN, 14);
        return bundledBase;
    }

    private static String chooseFamily() {
        FontCatalog.registerUserFonts();
        Set<String> fonts = new HashSet<>(Arrays.asList(
                GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
        String forced = System.getProperty("spw.updater.font", "").trim();
        if (!forced.isEmpty() && fonts.contains(forced)) {
            return forced;
        }
        java.awt.Font labelFont = javax.swing.UIManager.getFont("Label.font");
        java.awt.Font defaultFont = javax.swing.UIManager.getFont("defaultFont");
        java.awt.Font swingFont = new javax.swing.JLabel().getFont();
        for (java.awt.Font hostFont : new java.awt.Font[]{labelFont, defaultFont, swingFont}) {
            if (hostFont != null && fonts.contains(hostFont.getFamily())) {
                return hostFont.getFamily();
            }
        }
        for (String candidate : new String[]{"Microsoft YaHei UI", "Microsoft YaHei", "MiSans", "HarmonyOS Sans SC", "Source Han Sans SC", "PingFang SC", "Segoe UI", "Dialog"}) {
            if (fonts.contains(candidate)) {
                return candidate;
            }
        }
        return Font.SANS_SERIF;
    }

    private static String chooseMono() {
        Set<String> fonts = new HashSet<>(Arrays.asList(
                GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
        for (String candidate : new String[]{"Cascadia Mono", "Consolas", "JetBrains Mono", "Monospaced"}) {
            if (fonts.contains(candidate)) {
                return candidate;
            }
        }
        return Font.MONOSPACED;
    }

    private static boolean detectDark() {
        String forced = System.getProperty("spw.updater.theme", "").trim().toLowerCase();
        if ("dark".equals(forced)) {
            return true;
        }
        if ("light".equals(forced)) {
            return false;
        }
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            return false;
        }
        try {
            Process process = new ProcessBuilder("reg", "query",
                    "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                    "/v", "AppsUseLightTheme")
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), Charset.defaultCharset()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String lower = line.toLowerCase();
                    if (lower.contains("appsuselighttheme")) {
                        return lower.contains("0x0");
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall back to light.
        }
        return false;
    }
}
