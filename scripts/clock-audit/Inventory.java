package dev.denver.dressroomadvanced;

import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.value.IntEncodedValue;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipFile;

/** Declaration inventory only. Never instantiates a Samsung class or infers support from its name. */
public final class Inventory {
    private static final String BASE = "Lcom/samsung/android/uniform/widget/clock/AbsClockView;";
    private static final String FONT = "Lcom/samsung/android/clockpack/plugins/clock/ClockFontData;";
    private static final String TYPES = "Lcom/samsung/android/clockpack/plugins/clock/ClockType;";
    private final Map<String, ClassDef> classes = new TreeMap<>();

    private Inventory(File apk) throws Exception {
        try (var zip = new ZipFile(apk)) {
            for (var entry : Collections.list(zip.entries())) {
                if (!entry.getName().matches("classes[0-9]*\\.dex")) continue;
                try (var in = zip.getInputStream(entry)) {
                    for (var dex : Scan.dexSections(in.readAllBytes()))
                        for (var type : dex.getClasses())
                            if (classes.putIfAbsent(type.getType(), type) != null)
                                throw new IllegalStateException("Duplicate DEX class " + type.getType());
                }
            }
        }
    }

    private boolean clock(String name) {
        Set<String> seen = new HashSet<>();
        for (String current = name; current != null && seen.add(current);) {
            if (BASE.equals(current)) return true;
            var type = classes.get(current);
            current = type == null ? null : type.getSuperclass();
        }
        return false;
    }

    private static String javaName(String descriptor) {
        return descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
    }

    private static String proto(Method method) {
        return "(" + String.join("", method.getParameterTypes()) + ")" + method.getReturnType();
    }

    private static JSONObject method(Method method) {
        var result = new JSONObject().put("owner", javaName(method.getDefiningClass()))
                .put("name", method.getName()).put("descriptor", proto(method));
        var code = method.getImplementation();
        int instructions = 0;
        boolean noOp = code != null;
        if (code != null) for (var instruction : code.getInstructions()) {
            instructions++;
            if (!instruction.getOpcode().name().equals("RETURN_VOID")) noOp = false;
        }
        return result.put("instructions", instructions).put("emptyVoidBody", noOp)
                .put("abstractOrNative", code == null);
    }

    private JSONObject nearest(ClassDef type, String name, String descriptor) {
        Set<String> seen = new HashSet<>();
        for (ClassDef current = type; current != null && seen.add(current.getType());
                current = classes.get(current.getSuperclass())) {
            for (var candidate : current.getMethods())
                if ((candidate.getAccessFlags() & 8) == 0 && candidate.getName().equals(name)
                        && proto(candidate).equals(descriptor)) return method(candidate);
        }
        return new JSONObject().put("missing", true);
    }

    private JSONObject report() {
        var output = new JSONObject();
        var clockTypes = new JSONObject();
        var constants = classes.get(TYPES);
        if (constants != null) for (var field : constants.getStaticFields())
            if (field.getInitialValue() instanceof IntEncodedValue value)
                clockTypes.put(field.getName(), value.getValue());
        output.put("typeConstants", clockTypes);
        var roles = new LinkedHashMap<String, String[]>();
        roles.put("dateVisibility", new String[]{"setDateVisibility", "(I)V"});
        roles.put("weatherVisibility", new String[]{"setShowWeatherInformation", "(Z)V"});
        roles.put("dozing", new String[]{"setDozing", "(Z)V"});
        roles.put("dozeAmount", new String[]{"setDozeAmount", "(F)V"});
        roles.put("mediaExpanded", new String[]{"setMediaExpanded", "(Z)V"});
        roles.put("fontData", new String[]{"setFontType", "(" + FONT + ")V"});
        var base = classes.get(BASE);
        var renderers = new ArrayList<Method>();
        if (base != null) for (var candidate : base.getMethods())
            if ((candidate.getAccessFlags() & 8) == 0 && proto(candidate).equals("(" + FONT + ")V")
                    && !Set.of("setFontType", "setFontTypeInternal", "startSpringAnimation").contains(candidate.getName()))
                renderers.add(candidate);
        if (renderers.size() == 1) roles.put("fontRenderer",
                new String[]{renderers.get(0).getName(), proto(renderers.get(0))});
        output.put("baseRendererCandidates", new JSONArray(renderers.stream().map(Inventory::method).toList()));
        var clocks = new JSONArray();
        for (var type : classes.values()) if (clock(type.getType())) {
            var item = new JSONObject().put("class", javaName(type.getType()))
                    .put("parent", javaName(type.getSuperclass()))
                    .put("abstract", (type.getAccessFlags() & 0x400) != 0)
                    .put("interfaces", type.getInterfaces());
            var implementations = new JSONObject();
            roles.forEach((role, signature) -> implementations.put(role, nearest(type, signature[0], signature[1])));
            item.put("implementations", implementations);
            clocks.put(item);
        }
        return output.put("clocks", clocks).put("scope", "DEX declarations and nearest implementations; not rendering certification");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("apk output.json");
        var report = new Inventory(new File(args[0])).report();
        Files.writeString(Path.of(args[1]), report.toString(2) + "\n");
        System.out.println(report.getJSONArray("clocks").length() + " clock classes, "
                + report.getJSONObject("typeConstants").length() + " type constants");
    }
}
