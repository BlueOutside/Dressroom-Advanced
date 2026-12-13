package dev.denver.dressroomadvanced;

import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

/** Checks the native Battery binding against DEX metadata without initializing any APK code. */
public final class NativeBatteryAudit {
    private static final String CARD = "Lcom/samsung/android/app/facewidget/presentation/NowBarBatteryCardView;";
    private static final String OWNER = "Lcom/samsung/android/app/facewidget/domain/NowBarItemManager;";
    private static final String DATA = "Lcom/samsung/android/uniform/widget/battery/BatteryData;";
    private static final String ITEM = "Lcom/android/systemui/plugins/keyguardstatusview/NowBarItem;";

    public static void main(String[] args) throws Exception {
        for (String apk : args) {
            Map<String, ClassDef> classes = new HashMap<>();
            try (ZipFile zip = new ZipFile(apk)) {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    if (!entry.getName().matches("classes[0-9]*\\.dex")) continue;
                    byte[] bytes;
                    try (var in = zip.getInputStream(entry)) { bytes = in.readAllBytes(); }
                    for (var dex : Scan.dexSections(bytes)) {
                        for (var cls : dex.getClasses()) classes.put(cls.getType(), cls);
                    }
                }
            }
            String result;
            try { result = check(classes); }
            catch (IllegalStateException missing) { result = "UNAVAILABLE: " + missing.getMessage(); }
            System.out.println(Path.of(apk).toAbsolutePath().normalize() + "\t" + result);
        }
    }

    private static String check(Map<String, ClassDef> classes) {
        if (!classes.containsKey(CARD)) return "ABSENT: native Battery renderer";
        Method getter = method(classes, CARD, "getBatteryManager", null, "");
        String manager = getter.getReturnType();
        require(!manager.equals("Ljava/lang/Object;"), "untyped Battery manager getter");
        require(fields(classes, OWNER, manager) == 1, "manager dependency must be unique");
        require(fields(classes, manager, DATA) == 1, "Battery data field must be unique");
        method(classes, DATA, "clone", DATA, "");
        Method payload = method(classes, ITEM, "getObject", null, "");
        require(assignable(classes, DATA, payload.getReturnType(), new HashSet<>()), "incompatible item payload");
        method(classes, ITEM, "setObject", "V", payload.getReturnType());
        return "PASS: getter, manager, data, clone and typed payload";
    }

    private static Method method(Map<String, ClassDef> classes, String owner, String name,
            String result, String parameters) {
        ClassDef cls = classes.get(owner);
        require(cls != null, "missing " + owner);
        for (Method method : cls.getMethods()) {
            if ((method.getAccessFlags() & (8 | 64)) != 0 || !method.getName().equals(name)) continue;
            if (result != null && !method.getReturnType().equals(result)) continue;
            if (String.join("", method.getParameterTypes()).equals(parameters)) return method;
        }
        if (result == null && cls.getSuperclass() != null && classes.containsKey(cls.getSuperclass())) {
            return method(classes, cls.getSuperclass(), name, null, parameters);
        }
        throw new IllegalStateException("missing " + name + "(" + parameters + ")");
    }

    private static int fields(Map<String, ClassDef> classes, String owner, String type) {
        int count = 0;
        for (ClassDef cls = classes.get(owner); cls != null; cls = classes.get(cls.getSuperclass())) {
            for (var field : cls.getFields()) {
                if ((field.getAccessFlags() & 8) == 0 && field.getType().equals(type)) count++;
            }
        }
        return count;
    }

    private static boolean assignable(Map<String, ClassDef> classes, String type, String target, Set<String> seen) {
        if (type.equals(target) || target.equals("Ljava/lang/Object;")) return true;
        if (!seen.add(type)) return false;
        ClassDef cls = classes.get(type);
        if (cls == null) return false;
        for (String parent : cls.getInterfaces()) if (assignable(classes, parent, target, seen)) return true;
        return cls.getSuperclass() != null && assignable(classes, cls.getSuperclass(), target, seen);
    }

    private static void require(boolean value, String reason) {
        if (!value) throw new IllegalStateException(reason);
    }
}
