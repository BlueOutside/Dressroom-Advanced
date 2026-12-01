package dev.denver.dressroomadvanced;

import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import java.io.File;
import java.io.FileInputStream;
import java.util.HashSet;
import java.util.Set;

/** Asset semantics from Samsung's active form factor, never guessed from obfuscated actor names. */
final class GraphicalDepthScene {
    private static final java.util.regex.Pattern PACKAGE = java.util.regex.Pattern.compile("com\\.samsung\\.android\\.wallpaper\\.content\\.[A-Za-z0-9_]+");
    private static final Set<String> FAMILIES = Set.of("basketball85", "tennis85", "cloud85", "building85", "stairs85", "geometry85", "pool85", "gate85");
    final String source;
    final Set<String> subjects = new HashSet<>(), excluded = new HashSet<>(), shaders = new HashSet<>();
    private GraphicalDepthScene(String source) { this.source = source; }

    static GraphicalDepthScene read(String modelPath, boolean cover) throws Exception {
        File model = new File(modelPath).getCanonicalFile(), root = model.getParentFile();
        for (int i = 0; i < 5 && root != null && !new File(root, "wallpaper.xml").isFile(); i++) root = root.getParentFile();
        if (root == null || !new File(root, "wallpaper.xml").isFile()) throw new IllegalArgumentException("Graphical content manifest missing");
        File xml = new File(root, "wallpaper.xml");
        if (xml.length() > 1024 * 1024) throw new IllegalArgumentException("Graphical manifest too large");
        String pack = "";
        for (File cursor = root; cursor != null; cursor = cursor.getParentFile())
            if (!canonicalPackage(cursor.getName()).isEmpty()) { pack = canonicalPackage(cursor.getName()); break; }
        if (pack.isEmpty()) throw new IllegalArgumentException("Graphical package identity missing");
        GraphicalDepthScene scene = new GraphicalDepthScene(pack);
        boolean active = false, modelSeen = false, tilt = false;
        String node = "", name = "", version = "";
        try (FileInputStream input = new FileInputStream(xml)) {
            XmlPullParser parser = Xml.newPullParser(); parser.setInput(input, "UTF-8");
            for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
                String tag = parser.getName();
                if (event == XmlPullParser.END_TAG) {
                    if ("formfactor".equals(tag)) active = false;
                    if ("node".equals(tag)) node = "";
                    if ("effect".equals(tag)) tilt = false;
                    continue;
                }
                if (event != XmlPullParser.START_TAG) continue;
                if ("content".equals(tag)) { name = attr(parser, "name"); version = attr(parser, "version"); }
                if ("formfactor".equals(tag)) active = (cover ? "flipCover" : "phone").equals(attr(parser, "type"));
                if (!active) continue;
                if ("model".equals(tag)) {
                    if (!model.getName().equals(new File(attr(parser, "file")).getName())) throw new IllegalArgumentException("Active graphical model mismatch");
                    modelSeen = true;
                    add(scene.excluded, attr(parser, "backgroundNode"));
                } else if ("node".equals(tag)) {
                    node = attr(parser, "id");
                    add(scene.excluded, attr(parser, "shadowId"));
                    if ("true".equals(attr(parser, "oscillatory"))) add(scene.subjects, node);
                } else if ("rigidBody".equals(tag)) {
                    if ("ground".equals(attr(parser, "shape"))) add(scene.excluded, node);
                    else if (Float.parseFloat(defaultValue(attr(parser, "mass"), "0")) > 0) add(scene.subjects, node);
                } else if ("effect".equals(tag)) tilt = "tilt".equals(attr(parser, "trigger"));
                else if ("target".equals(tag) && tilt && "node".equals(attr(parser, "type"))) add(scene.subjects, attr(parser, "id"));
                else if ("shader".equals(tag)) add(scene.shaders, attr(parser, "materialId"));
            }
        }
        // Future shader/deformation contracts fail closed.
        if (!Set.of("Basketball", "Tennis", "Cloud", "Building", "Stairs", "Geometry", "Pool", "Gate").contains(name)
                || !"26.01.13".equals(version) || !modelSeen || scene.subjects.isEmpty())
            throw new IllegalArgumentException("Graphical content contract not audited");
        scene.subjects.removeAll(scene.excluded);
        // These audited packs animate colors on their background planes too. Color/tilt
        // membership is not a subject label: select the raised pieces, not the whole scene.
        Set<String> foreground=foregroundPieces(pack);
        if (!foreground.isEmpty()) { scene.subjects.clear();scene.subjects.addAll(foreground); }
        return scene;
    }
    static Set<String> foregroundPieces(String source) {
        if(source.endsWith(".gate85")) return Set.of("Object_02","Object_03");
        if(source.endsWith(".geometry85")) return Set.of("Object_08","Object_09");
        return Set.of();
    }
    static String source(Object editorData) {
        if (editorData == null) return "";
        for (String method : new String[]{"getDownloadedContentPkgName", "getDownloadedContentFilePath", "getDownloadedContentPackagingFilePath", "getStorageFilePath", "getUri", "getOriginalUri", "getPackageName", "getWallpaperPackageName"}) {
            try {
                String text = String.valueOf(editorData.getClass().getMethod(method).invoke(editorData));
                java.util.regex.Matcher match = PACKAGE.matcher(text);
                if (match.find()) {
                    String source = match.group();
                    if (FAMILIES.contains(source.substring(source.lastIndexOf('.') + 1))) return source;
                }
            } catch (ReflectiveOperationException ignored) {}
        }
        return "";
    }
    static String canonicalPackage(String directory) {
        String value = directory.endsWith(".zip") ? directory.substring(0, directory.length() - 4) : directory;
        if (!value.startsWith("com.samsung.android.wallpaper.content.")) return "";
        return FAMILIES.contains(value.substring(value.lastIndexOf('.') + 1)) ? value : "";
    }
    static boolean ownsMask(String active, String current, byte[] expected, byte[] candidate) {
        return active != null && !active.isEmpty() && active.equals(current)
                && expected != null && expected.length > 0 && java.util.Arrays.equals(expected, candidate);
    }
    private static String attr(XmlPullParser p, String name) { return defaultValue(p.getAttributeValue(null, name), ""); }
    private static String defaultValue(String value, String fallback) { return value == null || value.isEmpty() ? fallback : value; }
    private static void add(Set<String> values, String value) { if (!value.isEmpty()) values.add(value); }
}
