package dev.saltupdater.ui;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.LinearGradientPaint;
import java.awt.Paint;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BaseMultiResolutionImage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java SVG renderer for GitHub README icons and shields.io badges.
 *
 * <p>Supports {@code <rect>}, {@code <circle>}, {@code <ellipse>}, {@code <line>},
 * {@code <polyline>}, {@code <polygon>}, {@code <path d="...">} (full SVG 1.1
 * path commands including elliptical arcs {@code A/a}), {@code <text>},
 * {@code <g>} style inheritance, fill &amp; stroke attributes, {@code scale}/
 * {@code translate} transforms, and HiDPI 1x/2x {@link BaseMultiResolutionImage}
 * rasterization so badges and icons stay sharp on Windows DPI scaling.
 */
public final class SvgRenderer {
    private static final Pattern SCALE = Pattern.compile(
            "scale\\(\\s*([-+]?[0-9]*\\.?[0-9]+)(?:\\s*,\\s*([-+]?[0-9]*\\.?[0-9]+))?\\s*\\)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TRANSLATE = Pattern.compile(
            "translate\\(\\s*([-+]?[0-9]*\\.?[0-9]+)(?:[\\s,]+([-+]?[0-9]*\\.?[0-9]+))?\\s*\\)",
            Pattern.CASE_INSENSITIVE);

    private record StyleState(
            Color fill,
            String fillGradientId,
            float fillOpacity,
            Color stroke,
            float strokeOpacity,
            double strokeWidth,
            int lineCap,
            int lineJoin,
            int fillRule,
            String textAnchor,
            String fontFamily,
            double fontSize,
            boolean bold,
            double offsetX,
            double offsetY,
            double scaleX,
            double scaleY
    ) {
        static StyleState root() {
            return new StyleState(
                    Color.BLACK, null, 1f,
                    null, 1f, 1.0, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                    Path2D.WIND_NON_ZERO,
                    "start", "SansSerif", 11.0, false,
                    0, 0, 1.0, 1.0);
        }

        StyleState derive(Element el) {
            Color nextFill = fill;
            String nextFillGrad = fillGradientId;
            String fillAttr = el.getAttribute("fill");
            if (fillAttr != null && !fillAttr.isBlank()) {
                String t = fillAttr.trim();
                if ("none".equalsIgnoreCase(t) || "transparent".equalsIgnoreCase(t)) {
                    nextFill = null;
                    nextFillGrad = null;
                } else if (t.toLowerCase(Locale.ROOT).startsWith("url(#") && t.endsWith(")")) {
                    nextFill = null;
                    nextFillGrad = t.substring(5, t.length() - 1).trim();
                } else {
                    Color parsed = color(t);
                    if (parsed != null) {
                        nextFill = parsed;
                        nextFillGrad = null;
                    }
                }
            }
            float baseOp = 1f;
            String opAttr = el.getAttribute("opacity");
            if (opAttr != null && !opAttr.isBlank()) {
                double p = parseDouble(opAttr, -1);
                if (p >= 0 && p <= 1.0) {
                    baseOp = (float) p;
                }
            }
            float nextFillOp = fillOpacity * baseOp;
            String fOpAttr = el.getAttribute("fill-opacity");
            if (fOpAttr != null && !fOpAttr.isBlank()) {
                double p = parseDouble(fOpAttr, -1);
                if (p >= 0 && p <= 1.0) {
                    nextFillOp = (float) (nextFillOp * p);
                }
            }

            Color nextStroke = stroke;
            String strokeAttr = el.getAttribute("stroke");
            if (strokeAttr != null && !strokeAttr.isBlank()) {
                String t = strokeAttr.trim();
                if ("none".equalsIgnoreCase(t) || "transparent".equalsIgnoreCase(t)) {
                    nextStroke = null;
                } else {
                    Color parsed = color(t);
                    if (parsed != null) {
                        nextStroke = parsed;
                    }
                }
            }
            float nextStrokeOp = strokeOpacity * baseOp;
            String sOpAttr = el.getAttribute("stroke-opacity");
            if (sOpAttr != null && !sOpAttr.isBlank()) {
                double p = parseDouble(sOpAttr, -1);
                if (p >= 0 && p <= 1.0) {
                    nextStrokeOp = (float) (nextStrokeOp * p);
                }
            }
            double nextStrokeW = strokeWidth;
            String swAttr = el.getAttribute("stroke-width");
            if (swAttr != null && !swAttr.isBlank()) {
                double p = parseDouble(swAttr, -1);
                if (p >= 0) {
                    nextStrokeW = p;
                }
            }
            int nextCap = lineCap;
            String capAttr = el.getAttribute("stroke-linecap");
            if (capAttr != null && !capAttr.isBlank()) {
                nextCap = switch (capAttr.trim().toLowerCase(Locale.ROOT)) {
                    case "round" -> BasicStroke.CAP_ROUND;
                    case "square" -> BasicStroke.CAP_SQUARE;
                    default -> BasicStroke.CAP_BUTT;
                };
            }
            int nextJoin = lineJoin;
            String joinAttr = el.getAttribute("stroke-linejoin");
            if (joinAttr != null && !joinAttr.isBlank()) {
                nextJoin = switch (joinAttr.trim().toLowerCase(Locale.ROOT)) {
                    case "round" -> BasicStroke.JOIN_ROUND;
                    case "bevel" -> BasicStroke.JOIN_BEVEL;
                    default -> BasicStroke.JOIN_MITER;
                };
            }
            int nextFillRule = fillRule;
            String ruleAttr = el.getAttribute("fill-rule");
            if (ruleAttr != null && !ruleAttr.isBlank()) {
                nextFillRule = "evenodd".equalsIgnoreCase(ruleAttr.trim())
                        ? Path2D.WIND_EVEN_ODD : Path2D.WIND_NON_ZERO;
            }

            String nextAnchor = el.getAttribute("text-anchor");
            if (nextAnchor == null || nextAnchor.isBlank()) {
                nextAnchor = textAnchor;
            }
            String nextFamily = el.getAttribute("font-family");
            if (nextFamily == null || nextFamily.isBlank()) {
                nextFamily = fontFamily;
            }
            double nextSize = fontSize;
            String sizeAttr = el.getAttribute("font-size");
            if (sizeAttr != null && !sizeAttr.isBlank()) {
                double parsed = parseDouble(sizeAttr, -1);
                if (parsed > 0) {
                    nextSize = parsed;
                }
            }
            boolean nextBold = bold;
            String weight = el.getAttribute("font-weight");
            if (weight != null && !weight.isBlank()) {
                nextBold = "bold".equalsIgnoreCase(weight.trim()) || parseDouble(weight, 400) >= 600;
            }

            double tx = offsetX;
            double ty = offsetY;
            double sx = scaleX;
            double sy = scaleY;
            String transform = el.getAttribute("transform");
            if (transform != null && !transform.isBlank()) {
                Matcher tr = TRANSLATE.matcher(transform);
                if (tr.find()) {
                    tx += parseDouble(tr.group(1), 0) * sx;
                    ty += parseDouble(tr.group(2), 0) * sy;
                }
                Matcher sc = SCALE.matcher(transform);
                if (sc.find()) {
                    double mx = parseDouble(sc.group(1), 1.0);
                    double my = sc.group(2) != null ? parseDouble(sc.group(2), mx) : mx;
                    sx *= mx;
                    sy *= my;
                }
            }
            return new StyleState(
                    nextFill, nextFillGrad, nextFillOp,
                    nextStroke, nextStrokeOp, nextStrokeW, nextCap, nextJoin, nextFillRule,
                    nextAnchor, nextFamily, nextSize, nextBold,
                    tx, ty, sx, sy);
        }
    }

    private SvgRenderer() {
    }

    public static BufferedImage render(byte[] svg, int fallbackWidth) {
        return renderScaled(svg, fallbackWidth, 1.0);
    }

    /** Returns the logical SVG dimensions (width x height) without rasterizing. */
    public static java.awt.Dimension naturalSize(byte[] svg, int fallbackWidth) {
        try {
            Document document = parseXml(svg);
            Element root = document.getDocumentElement();
            if (root == null || !"svg".equalsIgnoreCase(root.getTagName())) {
                return null;
            }
            double[] vb = parseViewBox(root);
            int w = (int) Math.round(parseDouble(root.getAttribute("width"), vb[2] > 0 ? vb[2] : fallbackWidth));
            int h = (int) Math.round(parseDouble(root.getAttribute("height"), vb[3] > 0 ? vb[3] : 20));
            if (w <= 0 || h <= 0 || w > 4096 || h > 4096) {
                return null;
            }
            return new java.awt.Dimension(w, h);
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * Rasterizes the SVG directly at the exact target physical pixel dimensions
     * {@code pixelW x pixelH} so HiDPI displays (100%, 125%, 150%, 200%, etc.)
     * paint 1:1 device pixels with zero nearest-neighbor resampling.
     */
    private record LinearGradDef(double x1, double y1, double x2, double y2,
                                 float[] fractions, Color[] colors) {
        Paint toPaint(Rectangle2D bounds) {
            float sx = (float) (bounds.getX() + bounds.getWidth() * x1);
            float sy = (float) (bounds.getY() + bounds.getHeight() * y1);
            float ex = (float) (bounds.getX() + bounds.getWidth() * x2);
            float ey = (float) (bounds.getY() + bounds.getHeight() * y2);
            if (Math.hypot(ex - sx, ey - sy) < 0.01f) {
                ey = sy + 1f;
            }
            return new LinearGradientPaint(sx, sy, ex, ey, fractions, colors);
        }
    }

    private record RenderContext(Map<String, Shape> clipPaths,
                                 Map<String, LinearGradDef> gradients,
                                 int canvasW,
                                 int canvasH) {
    }

    public static BufferedImage renderToSize(byte[] svg, int pixelW, int pixelH) {
        if (pixelW <= 0 || pixelH <= 0 || pixelW > 4096 || pixelH > 4096) {
            return null;
        }
        try {
            Document document = parseXml(svg);
            Element root = document.getDocumentElement();
            if (root == null || !"svg".equalsIgnoreCase(root.getTagName())) {
                return null;
            }
            double[] vb = parseViewBox(root);
            double logicalW = parseDouble(root.getAttribute("width"), vb[2] > 0 ? vb[2] : pixelW);
            double logicalH = parseDouble(root.getAttribute("height"), vb[3] > 0 ? vb[3] : pixelH);
            if (logicalW <= 0 || logicalH <= 0) {
                return null;
            }
            RenderContext ctx = new RenderContext(
                    collectClipPaths(root), collectGradients(root), pixelW, pixelH);
            BufferedImage image = new BufferedImage(pixelW, pixelH, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = image.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.scale(pixelW / logicalW, pixelH / logicalH);

                StyleState base = StyleState.root().derive(root);
                if (vb[2] > 0 && vb[3] > 0) {
                    double sx = logicalW / vb[2];
                    double sy = logicalH / vb[3];
                    base = new StyleState(
                            base.fill, base.fillGradientId, base.fillOpacity,
                            base.stroke, base.strokeOpacity, base.strokeWidth, base.lineCap, base.lineJoin, base.fillRule,
                            base.textAnchor, base.fontFamily, base.fontSize, base.bold,
                            base.offsetX - vb[0] * sx, base.offsetY - vb[1] * sy,
                            base.scaleX * sx, base.scaleY * sy);
                }
                drawChildren(g, root, base, ctx);
            } finally {
                g.dispose();
            }
            return image;
        } catch (Exception ignored) {
            return null;
        }
    }

    public static Image renderMultiResolution(byte[] svg, int fallbackWidth) {
        BufferedImage img1x = renderScaled(svg, fallbackWidth, 1.0);
        if (img1x == null) {
            return null;
        }
        BufferedImage img2x = renderScaled(svg, fallbackWidth, 2.0);
        if (img2x == null) {
            return img1x;
        }
        return new BaseMultiResolutionImage(img1x, img2x);
    }

    private static BufferedImage renderScaled(byte[] svg, int fallbackWidth, double dpiScale) {
        java.awt.Dimension size = naturalSize(svg, fallbackWidth);
        if (size == null) {
            return null;
        }
        int pixelW = Math.max(1, (int) Math.round(size.width * dpiScale));
        int pixelH = Math.max(1, (int) Math.round(size.height * dpiScale));
        return renderToSize(svg, pixelW, pixelH);
    }

    private static Document parseXml(byte[] svg) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(svg));
    }

    private static double[] parseViewBox(Element root) {
        double[] vb = {0, 0, 0, 0};
        String viewBox = root.getAttribute("viewBox");
        if (viewBox != null && !viewBox.isBlank()) {
            String[] parts = viewBox.trim().split("[\\s,]+");
            if (parts.length == 4) {
                vb[0] = parseDouble(parts[0], 0);
                vb[1] = parseDouble(parts[1], 0);
                vb[2] = parseDouble(parts[2], 0);
                vb[3] = parseDouble(parts[3], 0);
            }
        }
        return vb;
    }

    private static Map<String, Shape> collectClipPaths(Element root) {
        Map<String, Shape> map = new HashMap<>();
        NodeList nodes = root.getElementsByTagName("clipPath");
        for (int i = 0; i < nodes.getLength(); i++) {
            if (!(nodes.item(i) instanceof Element cp)) {
                continue;
            }
            String id = cp.getAttribute("id");
            if (id == null || id.isBlank()) {
                continue;
            }
            NodeList children = cp.getChildNodes();
            for (int j = 0; j < children.getLength(); j++) {
                if (children.item(j) instanceof Element child && "rect".equalsIgnoreCase(child.getTagName())) {
                    double x = parseDouble(child.getAttribute("x"), 0);
                    double y = parseDouble(child.getAttribute("y"), 0);
                    double w = parseDouble(child.getAttribute("width"), 0);
                    double h = parseDouble(child.getAttribute("height"), 0);
                    double rx = parseDouble(child.getAttribute("rx"), 0);
                    double ry = parseDouble(child.getAttribute("ry"), rx);
                    if (w > 0 && h > 0) {
                        map.put(id.trim(), (rx > 0 || ry > 0)
                                ? new RoundRectangle2D.Double(x, y, w, h, rx * 2, ry * 2)
                                : new java.awt.geom.Rectangle2D.Double(x, y, w, h));
                        break;
                    }
                }
            }
        }
        return map;
    }

    private static Map<String, LinearGradDef> collectGradients(Element root) {
        Map<String, LinearGradDef> map = new HashMap<>();
        NodeList nodes = root.getElementsByTagName("linearGradient");
        for (int i = 0; i < nodes.getLength(); i++) {
            if (!(nodes.item(i) instanceof Element lg)) {
                continue;
            }
            String id = lg.getAttribute("id");
            if (id == null || id.isBlank()) {
                continue;
            }
            double x1 = parsePercent(lg.getAttribute("x1"), 0.0);
            double y1 = parsePercent(lg.getAttribute("y1"), 0.0);
            double x2 = parsePercent(lg.getAttribute("x2"), 1.0);
            double y2 = parsePercent(lg.getAttribute("y2"), 0.0);
            List<Float> offsets = new ArrayList<>();
            List<Color> colors = new ArrayList<>();
            NodeList stops = lg.getElementsByTagName("stop");
            for (int j = 0; j < stops.getLength(); j++) {
                if (!(stops.item(j) instanceof Element st)) {
                    continue;
                }
                float off = (float) Math.max(0.0, Math.min(1.0, parsePercent(st.getAttribute("offset"), j == 0 ? 0.0 : 1.0)));
                Color baseColor = color(st.getAttribute("stop-color"));
                if (baseColor == null) {
                    baseColor = Color.BLACK;
                }
                double stopOp = parseDouble(st.getAttribute("stop-opacity"), 1.0);
                int alpha = (int) Math.round(baseColor.getAlpha() * Math.max(0.0, Math.min(1.0, stopOp)));
                Color c = new Color(baseColor.getRed(), baseColor.getGreen(), baseColor.getBlue(), alpha);
                if (!offsets.isEmpty() && off <= offsets.get(offsets.size() - 1)) {
                    off = Math.min(1.0f, offsets.get(offsets.size() - 1) + 0.001f);
                }
                offsets.add(off);
                colors.add(c);
            }
            if (offsets.size() >= 2) {
                float[] fracs = new float[offsets.size()];
                for (int k = 0; k < offsets.size(); k++) {
                    fracs[k] = offsets.get(k);
                }
                map.put(id.trim(), new LinearGradDef(x1, y1, x2, y2, fracs, colors.toArray(new Color[0])));
            }
        }
        return map;
    }

    private static double parsePercent(String raw, double fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String t = raw.trim();
        if (t.endsWith("%")) {
            return parseDouble(t.substring(0, t.length() - 1), fallback * 100.0) / 100.0;
        }
        return parseDouble(t, fallback);
    }

    private static void drawChildren(Graphics2D g, Element parent, StyleState state, RenderContext ctx) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node instanceof Element child) {
                draw(g, child, state, ctx);
            }
        }
    }

    private static void draw(Graphics2D g, Element element, StyleState parentState, RenderContext ctx) {
        String name = element.getTagName().toLowerCase(Locale.ROOT);
        if (name.equals("defs") || name.equals("title") || name.equals("desc")
                || name.equals("lineargradient") || name.equals("radialgradient")
                || name.equals("clippath") || name.equals("mask") || name.equals("style")
                || name.equals("filter")) {
            return;
        }
        StyleState state = parentState.derive(element);
        if (state.fillOpacity <= 0.01f && state.strokeOpacity <= 0.01f) {
            return;
        }
        // Anti-aliased clipPath masking (e.g. shields.io rx="3" rounded corners).
        String clipAttr = element.getAttribute("clip-path");
        if (clipAttr != null && clipAttr.startsWith("url(#") && clipAttr.endsWith(")")) {
            String clipId = clipAttr.substring(5, clipAttr.length() - 1).trim();
            Shape clipShape = ctx.clipPaths().get(clipId);
            if (clipShape != null && ctx.canvasW() > 0 && ctx.canvasH() > 0) {
                BufferedImage layer = new BufferedImage(ctx.canvasW(), ctx.canvasH(), BufferedImage.TYPE_INT_ARGB);
                BufferedImage mask = new BufferedImage(ctx.canvasW(), ctx.canvasH(), BufferedImage.TYPE_INT_ARGB);
                Graphics2D lg = layer.createGraphics();
                Graphics2D mg = mask.createGraphics();
                try {
                    lg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    lg.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                    lg.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                    lg.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                    lg.setTransform(g.getTransform());
                    drawElementUnclipped(lg, name, element, state, ctx);

                    mg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    mg.setTransform(g.getTransform());
                    mg.setColor(Color.WHITE);
                    mg.fill(clipShape);

                    lg.setTransform(new AffineTransform());
                    lg.setComposite(AlphaComposite.DstIn);
                    lg.drawImage(mask, 0, 0, null);
                } finally {
                    mg.dispose();
                    lg.dispose();
                }
                AffineTransform saved = g.getTransform();
                try {
                    g.setTransform(new AffineTransform());
                    g.setComposite(AlphaComposite.SrcOver);
                    g.drawImage(layer, 0, 0, null);
                } finally {
                    g.setTransform(saved);
                }
                return;
            }
        }
        drawElementUnclipped(g, name, element, state, ctx);
    }

    private static void drawElementUnclipped(Graphics2D g, String name, Element element,
                                             StyleState state, RenderContext ctx) {
        switch (name) {
            case "rect" -> {
                double x = parseDouble(element.getAttribute("x"), 0);
                double y = parseDouble(element.getAttribute("y"), 0);
                double w = parseDouble(element.getAttribute("width"), 0);
                double h = parseDouble(element.getAttribute("height"), 0);
                double rx = parseDouble(element.getAttribute("rx"), 0);
                double ry = parseDouble(element.getAttribute("ry"), rx);
                if (w <= 0 || h <= 0) {
                    return;
                }
                Shape shape = (rx > 0 || ry > 0)
                        ? new RoundRectangle2D.Double(x, y, w, h, rx * 2, ry * 2)
                        : new Rectangle2D.Double(x, y, w, h);
                paintShape(g, shape, state, ctx);
            }
            case "image" -> drawEmbeddedImage(g, element, state);
            case "circle" -> {
                double cx = parseDouble(element.getAttribute("cx"), parseDouble(element.getAttribute("x"), 0));
                double cy = parseDouble(element.getAttribute("cy"), parseDouble(element.getAttribute("y"), 0));
                double r = parseDouble(element.getAttribute("r"), 0);
                if (r > 0) {
                    paintShape(g, new Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2), state, ctx);
                }
            }
            case "ellipse" -> {
                double cx = parseDouble(element.getAttribute("cx"), 0);
                double cy = parseDouble(element.getAttribute("cy"), 0);
                double rx = parseDouble(element.getAttribute("rx"), 0);
                double ry = parseDouble(element.getAttribute("ry"), 0);
                if (rx > 0 && ry > 0) {
                    paintShape(g, new Ellipse2D.Double(cx - rx, cy - ry, rx * 2, ry * 2), state, ctx);
                }
            }
            case "line" -> {
                double x1 = parseDouble(element.getAttribute("x1"), 0);
                double y1 = parseDouble(element.getAttribute("y1"), 0);
                double x2 = parseDouble(element.getAttribute("x2"), 0);
                double y2 = parseDouble(element.getAttribute("y2"), 0);
                paintShape(g, new Line2D.Double(x1, y1, x2, y2), state, ctx);
            }
            case "polyline", "polygon" -> {
                Path2D path = parsePoints(element.getAttribute("points"), "polygon".equals(name), state.fillRule);
                if (path != null) {
                    paintShape(g, path, state, ctx);
                }
            }
            case "path" -> {
                String d = element.getAttribute("d");
                if (d != null && !d.isBlank()) {
                    Path2D path = parseSvgPath(d, state.fillRule);
                    if (path != null) {
                        paintShape(g, path, state, ctx);
                    }
                }
            }
            case "text" -> {
                // Skip unblurred filter="url(#blur)" shadow duplicates, while keeping clean 0.3 drop shadows.
                String filter = element.getAttribute("filter");
                if (filter != null && !filter.isBlank()) {
                    return;
                }
                double parentX = parseDouble(element.getAttribute("x"), 0);
                double parentY = parseDouble(element.getAttribute("y"), 0);
                boolean parentBaseline = element.hasAttribute("dominant-baseline");
                List<Element> tspans = new ArrayList<>();
                NodeList children = element.getChildNodes();
                for (int i = 0; i < children.getLength(); i++) {
                    if (children.item(i) instanceof Element child
                            && "tspan".equalsIgnoreCase(child.getTagName())) {
                        tspans.add(child);
                    }
                }
                if (!tspans.isEmpty()) {
                    for (Element tspan : tspans) {
                        StyleState spanState = state.derive(tspan);
                        double rawX = tspan.hasAttribute("x") ? parseDouble(tspan.getAttribute("x"), parentX) : parentX;
                        double rawY = tspan.hasAttribute("y") ? parseDouble(tspan.getAttribute("y"), parentY) : parentY;
                        boolean baseline = tspan.hasAttribute("dominant-baseline") || parentBaseline;
                        drawTextRun(g, tspan.getTextContent(), rawX, rawY, baseline, spanState);
                    }
                } else {
                    drawTextRun(g, element.getTextContent(), parentX, parentY, parentBaseline, state);
                }
            }
            case "g", "svg", "a" -> drawChildren(g, element, state, ctx);
            default -> {
                // Unsupported primitives are safely skipped.
            }
        }
    }

    /** Renders embedded data-URI SVG/PNG &lt;image&gt; elements (e.g. shields.io ?logo=steam). */
    private static void drawEmbeddedImage(Graphics2D g, Element element, StyleState state) {
        String href = element.getAttribute("href");
        if (href == null || href.isBlank()) {
            href = element.getAttribute("xlink:href");
        }
        if (href == null || !href.startsWith("data:")) {
            return;
        }
        int comma = href.indexOf(',');
        if (comma < 0) {
            return;
        }
        String meta = href.substring(5, comma).toLowerCase(Locale.ROOT);
        String payload = href.substring(comma + 1).trim();
        byte[] decoded;
        try {
            if (meta.contains(";base64")) {
                decoded = Base64.getDecoder().decode(payload.replaceAll("\\s+", ""));
            } else {
                decoded = java.net.URLDecoder.decode(payload, java.nio.charset.StandardCharsets.UTF_8)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
            return;
        }
        double x = state.offsetX + parseDouble(element.getAttribute("x"), 0) * state.scaleX;
        double y = state.offsetY + parseDouble(element.getAttribute("y"), 0) * state.scaleY;
        double w = parseDouble(element.getAttribute("width"), 14) * state.scaleX;
        double h = parseDouble(element.getAttribute("height"), 14) * state.scaleY;
        if (w <= 0 || h <= 0) {
            return;
        }
        AffineTransform tx = g.getTransform();
        double devScaleX = Math.max(1.0, Math.hypot(tx.getScaleX(), tx.getShearY()));
        double devScaleY = Math.max(1.0, Math.hypot(tx.getShearX(), tx.getScaleY()));
        int physW = Math.max(1, (int) Math.round(w * devScaleX));
        int physH = Math.max(1, (int) Math.round(h * devScaleY));

        BufferedImage embedded = null;
        if (meta.contains("image/svg+xml")) {
            embedded = renderToSize(decoded, physW, physH);
        } else {
            try {
                embedded = ImageIO.read(new ByteArrayInputStream(decoded));
            } catch (Exception ignored) {
                embedded = null;
            }
        }
        if (embedded != null) {
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER,
                    Math.max(0f, Math.min(1f, state.fillOpacity))));
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(embedded, (int) Math.round(x), (int) Math.round(y),
                    (int) Math.round(w), (int) Math.round(h), null);
        }
    }

    private static void drawTextRun(Graphics2D g, String text, double rawX, double rawY,
                                    boolean dominantBaseline, StyleState state) {
        if (text == null || text.isBlank() || state.fill == null || state.fillOpacity <= 0.01f) {
            return;
        }
        double x = state.offsetX + rawX * state.scaleX;
        double y = state.offsetY + rawY * state.scaleY;
        float fontSize = (float) Math.max(7.0, state.fontSize * state.scaleY);
        String primaryFamily = firstFontFamily(state.fontFamily);
        int fontStyle = state.bold ? Font.BOLD : Font.PLAIN;
        Font font = new Font(primaryFamily, fontStyle, 12).deriveFont(fontSize);
        if (font.canDisplayUpTo(text) >= 0) {
            Font yahei = new Font("Microsoft YaHei", fontStyle, 12).deriveFont(fontSize);
            font = yahei.canDisplayUpTo(text) < 0
                    ? yahei
                    : new Font(Font.SANS_SERIF, fontStyle, 12).deriveFont(fontSize);
        }
        g.setFont(font);
        applyPaint(g, state.fill, state.fillOpacity);
        FontMetrics metrics = g.getFontMetrics();
        double drawX = x;
        if ("middle".equalsIgnoreCase(state.textAnchor)) {
            drawX = x - metrics.stringWidth(text) / 2.0;
        } else if ("end".equalsIgnoreCase(state.textAnchor)) {
            drawX = x - metrics.stringWidth(text);
        }
        double drawY = y;
        if (dominantBaseline) {
            drawY = y + metrics.getAscent() / 2.0;
        }
        g.drawString(text, (float) drawX, (float) drawY);
    }

    private static void paintShape(Graphics2D g, Shape shape, StyleState state, RenderContext ctx) {
        AffineTransform saved = g.getTransform();
        try {
            if (state.offsetX != 0 || state.offsetY != 0) {
                g.translate(state.offsetX, state.offsetY);
            }
            if (state.scaleX != 1.0 || state.scaleY != 1.0) {
                g.scale(state.scaleX, state.scaleY);
            }
            if (state.fillOpacity > 0.01f && !(shape instanceof Line2D)) {
                if (state.fillGradientId != null) {
                    LinearGradDef grad = ctx.gradients().get(state.fillGradientId);
                    if (grad != null) {
                        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER,
                                Math.max(0f, Math.min(1f, state.fillOpacity))));
                        g.setPaint(grad.toPaint(shape.getBounds2D()));
                        g.fill(shape);
                    }
                } else if (state.fill != null) {
                    applyPaint(g, state.fill, state.fillOpacity);
                    g.fill(shape);
                }
            }
            if (state.stroke != null && state.strokeOpacity > 0.01f && state.strokeWidth > 0) {
                applyPaint(g, state.stroke, state.strokeOpacity);
                g.setStroke(new BasicStroke((float) state.strokeWidth, state.lineCap, state.lineJoin));
                g.draw(shape);
            }
        } finally {
            g.setTransform(saved);
        }
    }

    private static Path2D parsePoints(String raw, boolean close, int fillRule) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] tokens = raw.trim().split("[\\s,]+");
        if (tokens.length < 4) {
            return null;
        }
        Path2D.Double path = new Path2D.Double(fillRule);
        for (int i = 0; i + 1 < tokens.length; i += 2) {
            double x = parseDouble(tokens[i], 0);
            double y = parseDouble(tokens[i + 1], 0);
            if (i == 0) {
                path.moveTo(x, y);
            } else {
                path.lineTo(x, y);
            }
        }
        if (close) {
            path.closePath();
        }
        return path;
    }

    /** Full SVG 1.1 path data parser supporting M/L/H/V/C/S/Q/T/A/Z (absolute & relative). */
    private static Path2D parseSvgPath(String d, int fillRule) {
        Path2D.Double path = new Path2D.Double(fillRule);
        PathScanner sc = new PathScanner(d);
        double curX = 0, curY = 0;
        double startX = 0, startY = 0;
        double lastCtrlX = 0, lastCtrlY = 0;
        char lastCmd = 0;
        char cmd = 0;

        while (sc.hasNext()) {
            if (sc.isCommand()) {
                cmd = sc.nextCommand();
            } else if (cmd == 0) {
                break;
            }
            switch (cmd) {
                case 'M', 'm' -> {
                    double x = sc.nextNumber();
                    double y = sc.nextNumber();
                    if (cmd == 'm') {
                        x += curX;
                        y += curY;
                    }
                    path.moveTo(x, y);
                    curX = startX = x;
                    curY = startY = y;
                    lastCtrlX = curX;
                    lastCtrlY = curY;
                    lastCmd = cmd;
                    // Subsequent coordinate pairs after M/m are treated as L/l.
                    cmd = (cmd == 'M') ? 'L' : 'l';
                }
                case 'L', 'l' -> {
                    double x = sc.nextNumber();
                    double y = sc.nextNumber();
                    if (cmd == 'l') {
                        x += curX;
                        y += curY;
                    }
                    path.lineTo(x, y);
                    curX = x;
                    curY = y;
                    lastCtrlX = curX;
                    lastCtrlY = curY;
                    lastCmd = cmd;
                }
                case 'H', 'h' -> {
                    double x = sc.nextNumber();
                    if (cmd == 'h') {
                        x += curX;
                    }
                    path.lineTo(x, curY);
                    curX = x;
                    lastCtrlX = curX;
                    lastCtrlY = curY;
                    lastCmd = cmd;
                }
                case 'V', 'v' -> {
                    double y = sc.nextNumber();
                    if (cmd == 'v') {
                        y += curY;
                    }
                    path.lineTo(curX, y);
                    curY = y;
                    lastCtrlX = curX;
                    lastCtrlY = curY;
                    lastCmd = cmd;
                }
                case 'C', 'c' -> {
                    double x1 = sc.nextNumber(), y1 = sc.nextNumber();
                    double x2 = sc.nextNumber(), y2 = sc.nextNumber();
                    double x = sc.nextNumber(), y = sc.nextNumber();
                    if (cmd == 'c') {
                        x1 += curX; y1 += curY;
                        x2 += curX; y2 += curY;
                        x += curX; y += curY;
                    }
                    path.curveTo(x1, y1, x2, y2, x, y);
                    lastCtrlX = x2;
                    lastCtrlY = y2;
                    curX = x;
                    curY = y;
                    lastCmd = cmd;
                }
                case 'S', 's' -> {
                    double x1 = (lastCmd == 'C' || lastCmd == 'c' || lastCmd == 'S' || lastCmd == 's')
                            ? 2 * curX - lastCtrlX : curX;
                    double y1 = (lastCmd == 'C' || lastCmd == 'c' || lastCmd == 'S' || lastCmd == 's')
                            ? 2 * curY - lastCtrlY : curY;
                    double x2 = sc.nextNumber(), y2 = sc.nextNumber();
                    double x = sc.nextNumber(), y = sc.nextNumber();
                    if (cmd == 's') {
                        x2 += curX; y2 += curY;
                        x += curX; y += curY;
                    }
                    path.curveTo(x1, y1, x2, y2, x, y);
                    lastCtrlX = x2;
                    lastCtrlY = y2;
                    curX = x;
                    curY = y;
                    lastCmd = cmd;
                }
                case 'Q', 'q' -> {
                    double x1 = sc.nextNumber(), y1 = sc.nextNumber();
                    double x = sc.nextNumber(), y = sc.nextNumber();
                    if (cmd == 'q') {
                        x1 += curX; y1 += curY;
                        x += curX; y += curY;
                    }
                    path.quadTo(x1, y1, x, y);
                    lastCtrlX = x1;
                    lastCtrlY = y1;
                    curX = x;
                    curY = y;
                    lastCmd = cmd;
                }
                case 'T', 't' -> {
                    double x1 = (lastCmd == 'Q' || lastCmd == 'q' || lastCmd == 'T' || lastCmd == 't')
                            ? 2 * curX - lastCtrlX : curX;
                    double y1 = (lastCmd == 'Q' || lastCmd == 'q' || lastCmd == 'T' || lastCmd == 't')
                            ? 2 * curY - lastCtrlY : curY;
                    double x = sc.nextNumber(), y = sc.nextNumber();
                    if (cmd == 't') {
                        x += curX; y += curY;
                    }
                    path.quadTo(x1, y1, x, y);
                    lastCtrlX = x1;
                    lastCtrlY = y1;
                    curX = x;
                    curY = y;
                    lastCmd = cmd;
                }
                case 'A', 'a' -> {
                    double rx = sc.nextNumber();
                    double ry = sc.nextNumber();
                    double xRot = sc.nextNumber();
                    boolean largeArc = sc.nextFlag();
                    boolean sweep = sc.nextFlag();
                    double x = sc.nextNumber();
                    double y = sc.nextNumber();
                    if (cmd == 'a') {
                        x += curX;
                        y += curY;
                    }
                    arcTo(path, curX, curY, rx, ry, xRot, largeArc, sweep, x, y);
                    curX = x;
                    curY = y;
                    lastCtrlX = curX;
                    lastCtrlY = curY;
                    lastCmd = cmd;
                }
                case 'Z', 'z' -> {
                    path.closePath();
                    curX = startX;
                    curY = startY;
                    lastCtrlX = curX;
                    lastCtrlY = curY;
                    lastCmd = cmd;
                    cmd = 0;
                }
                default -> {
                    return path;
                }
            }
        }
        return path;
    }

    /** Converts an SVG elliptical arc (A/a) into cubic Bezier segments per SVG 1.1 F.6.5-F.6.6. */
    private static void arcTo(Path2D.Double path, double x0, double y0,
                              double rxIn, double ryIn, double angleDeg,
                              boolean largeArc, boolean sweep, double x, double y) {
        if (Math.hypot(x - x0, y - y0) < 1e-6) {
            return;
        }
        double rx = Math.abs(rxIn);
        double ry = Math.abs(ryIn);
        if (rx < 1e-6 || ry < 1e-6) {
            path.lineTo(x, y);
            return;
        }
        double phi = Math.toRadians(angleDeg % 360.0);
        double cosPhi = Math.cos(phi);
        double sinPhi = Math.sin(phi);

        double dx2 = (x0 - x) / 2.0;
        double dy2 = (y0 - y) / 2.0;
        double x1p = cosPhi * dx2 + sinPhi * dy2;
        double y1p = -sinPhi * dx2 + cosPhi * dy2;

        double lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry);
        if (lambda > 1.0) {
            double root = Math.sqrt(lambda);
            rx *= root;
            ry *= root;
        }

        double rxSq = rx * rx;
        double rySq = ry * ry;
        double x1pSq = x1p * x1p;
        double y1pSq = y1p * y1p;
        double num = Math.max(0.0, rxSq * rySq - rxSq * y1pSq - rySq * x1pSq);
        double den = rxSq * y1pSq + rySq * x1pSq;
        double coef = Math.sqrt(den > 0 ? num / den : 0.0);
        if (largeArc == sweep) {
            coef = -coef;
        }
        double cxp = coef * (rx * y1p / ry);
        double cyp = coef * (-ry * x1p / rx);

        double cx = cosPhi * cxp - sinPhi * cyp + (x0 + x) / 2.0;
        double cy = sinPhi * cxp + cosPhi * cyp + (y0 + y) / 2.0;

        double ux = (x1p - cxp) / rx;
        double uy = (y1p - cyp) / ry;
        double vx = (-x1p - cxp) / rx;
        double vy = (-y1p - cyp) / ry;

        double theta1 = vectorAngle(1, 0, ux, uy);
        double dTheta = vectorAngle(ux, uy, vx, vy);
        if (!sweep && dTheta > 0) {
            dTheta -= 2.0 * Math.PI;
        } else if (sweep && dTheta < 0) {
            dTheta += 2.0 * Math.PI;
        }

        int segments = Math.max(1, (int) Math.ceil(Math.abs(dTheta) / (Math.PI / 2.0)));
        double delta = dTheta / segments;
        double alpha = (4.0 / 3.0) * Math.tan(delta / 4.0);

        for (int i = 0; i < segments; i++) {
            double t1 = theta1 + i * delta;
            double t2 = t1 + delta;
            double cos1 = Math.cos(t1), sin1 = Math.sin(t1);
            double cos2 = Math.cos(t2), sin2 = Math.sin(t2);

            double p1x = cos1 - alpha * sin1;
            double p1y = sin1 + alpha * cos1;
            double p2x = cos2 + alpha * sin2;
            double p2y = sin2 - alpha * cos2;

            double c1x = cx + cosPhi * (rx * p1x) - sinPhi * (ry * p1y);
            double c1y = cy + sinPhi * (rx * p1x) + cosPhi * (ry * p1y);
            double c2x = cx + cosPhi * (rx * p2x) - sinPhi * (ry * p2y);
            double c2y = cy + sinPhi * (rx * p2x) + cosPhi * (ry * p2y);
            double ex = (i == segments - 1) ? x : (cx + cosPhi * (rx * cos2) - sinPhi * (ry * sin2));
            double ey = (i == segments - 1) ? y : (cy + sinPhi * (rx * cos2) + cosPhi * (ry * sin2));
            path.curveTo(c1x, c1y, c2x, c2y, ex, ey);
        }
    }

    private static double vectorAngle(double ux, double uy, double vx, double vy) {
        double dot = ux * vx + uy * vy;
        double mag = Math.hypot(ux, uy) * Math.hypot(vx, vy);
        double ratio = mag > 0 ? Math.max(-1.0, Math.min(1.0, dot / mag)) : 1.0;
        double angle = Math.acos(ratio);
        return (ux * vy - uy * vx) < 0 ? -angle : angle;
    }

    private static final class PathScanner {
        private final String s;
        private int pos;

        PathScanner(String s) {
            this.s = s;
        }

        private void skip() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == ',') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        boolean hasNext() {
            skip();
            return pos < s.length();
        }

        boolean isCommand() {
            skip();
            return pos < s.length() && Character.isLetter(s.charAt(pos));
        }

        char nextCommand() {
            skip();
            return pos < s.length() ? s.charAt(pos++) : 0;
        }

        boolean nextFlag() {
            skip();
            if (pos < s.length()) {
                char c = s.charAt(pos++);
                return c == '1';
            }
            return false;
        }

        double nextNumber() {
            skip();
            int start = pos;
            if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                pos++;
            }
            boolean hasDot = false;
            boolean hasExp = false;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c >= '0' && c <= '9') {
                    pos++;
                } else if (c == '.' && !hasDot && !hasExp) {
                    hasDot = true;
                    pos++;
                } else if ((c == 'e' || c == 'E') && !hasExp && pos > start) {
                    hasExp = true;
                    pos++;
                    if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                        pos++;
                    }
                } else {
                    break;
                }
            }
            if (pos == start) {
                return 0;
            }
            try {
                return Double.parseDouble(s.substring(start, pos));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
    }

    private static void applyPaint(Graphics2D g, Color color, float opacity) {
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, Math.max(0f, Math.min(1f, opacity))));
        g.setColor(color);
    }

    private static String firstFontFamily(String raw) {
        if (raw == null || raw.isBlank()) {
            return Font.SANS_SERIF;
        }
        String[] parts = raw.split(",");
        for (String part : parts) {
            String candidate = part.replace("'", "").replace("\"", "").trim();
            if (candidate.isEmpty()) {
                continue;
            }
            if ("sans-serif".equalsIgnoreCase(candidate)) {
                return Font.SANS_SERIF;
            }
            // Pick the first font family in the CSS fallback list that is actually installed on this OS.
            Font probe = new Font(candidate, Font.PLAIN, 12);
            if (probe.getFamily().equalsIgnoreCase(candidate)) {
                return candidate;
            }
        }
        return Font.SANS_SERIF;
    }

    private static double parseDouble(String value, double fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            String cleaned = value.replace("px", "").replace("pt", "").trim();
            return Double.parseDouble(cleaned);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static Color color(String value) {
        if (value == null || value.isBlank() || "none".equalsIgnoreCase(value.trim())
                || "transparent".equalsIgnoreCase(value.trim())) {
            return null;
        }
        String s = value.trim();
        try {
            if (s.startsWith("#")) {
                String hex = s.substring(1);
                if (hex.length() == 3) {
                    hex = "" + hex.charAt(0) + hex.charAt(0)
                            + hex.charAt(1) + hex.charAt(1)
                            + hex.charAt(2) + hex.charAt(2);
                }
                if (hex.length() == 6) {
                    return Color.decode("#" + hex);
                }
                if (hex.length() == 8) {
                    int r = Integer.parseInt(hex.substring(0, 2), 16);
                    int gg = Integer.parseInt(hex.substring(2, 4), 16);
                    int b = Integer.parseInt(hex.substring(4, 6), 16);
                    int a = Integer.parseInt(hex.substring(6, 8), 16);
                    return new Color(r, gg, b, a);
                }
                return null;
            }
            if (s.toLowerCase(Locale.ROOT).startsWith("rgb(") && s.endsWith(")")) {
                String[] parts = s.substring(4, s.length() - 1).split(",");
                return new Color(Integer.parseInt(parts[0].trim()),
                        Integer.parseInt(parts[1].trim()),
                        Integer.parseInt(parts[2].trim()));
            }
            if (s.toLowerCase(Locale.ROOT).startsWith("rgba(") && s.endsWith(")")) {
                String[] parts = s.substring(5, s.length() - 1).split(",");
                int a = (int) Math.round(Math.max(0, Math.min(1, Double.parseDouble(parts[3].trim()))) * 255);
                return new Color(Integer.parseInt(parts[0].trim()),
                        Integer.parseInt(parts[1].trim()),
                        Integer.parseInt(parts[2].trim()), a);
            }
            return switch (s.toLowerCase(Locale.ROOT)) {
                case "white" -> Color.WHITE;
                case "black" -> Color.BLACK;
                case "red" -> new Color(0xE0, 0x5D, 0x44);
                case "green", "brightgreen" -> new Color(0x4C, 0xC6, 0x1E);
                case "blue" -> new Color(0x00, 0x7E, 0xC6);
                case "orange" -> new Color(0xFE, 0x7D, 0x37);
                case "yellow" -> new Color(0xDF, 0xB3, 0x17);
                case "purple" -> new Color(0x67, 0x50, 0xA4);
                case "gray", "grey" -> new Color(0x55, 0x55, 0x55);
                case "lightgrey", "lightgray", "silver" -> new Color(0x9F, 0x9F, 0x9F);
                default -> null;
            };
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
