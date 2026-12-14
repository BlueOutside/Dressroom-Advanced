package dev.denver.dressroomadvanced;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Compares installation-time indexing with the original uncached instruction scanner. */
public final class DexIndexCheck {
    private record CallTarget(String owner,String name,List<String> parameters,String result) {
        List<DexSignatures.Body> read(File apk) throws Exception {
            return DexSignatures.readCallers(apk,owner,name,parameters,result);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException("rules.tsv apk [apk ...]");
        Set<String> anchors = new LinkedHashSet<>();
        for (String line : Files.readAllLines(Path.of(args[0]))) {
            if (line.startsWith("#")) continue;
            String[] row = line.split("\t", -1);
            if (row.length >= 7 && row[2].equals("anchor"))
                for (String anchor : row[6].split("\\|")) if (!anchor.isEmpty()) anchors.add(anchor);
        }
        if (anchors.isEmpty()) throw new IllegalArgumentException("No audit anchors");
        for (int i = 1; i < args.length; i++) {
            File apk = new File(args[i]);
            // One linear pass is an independent oracle for every individual anchor.
            List<DexSignatures.Body> linear = DexSignatures.read(apk, anchors);
            var targets = new LinkedHashSet<CallTarget>();
            for (var body : linear) for (var call : body.calls()) {
                if (targets.size() < 8 && (call.owner().startsWith("Lcom/samsung/android/")
                        || call.owner().startsWith("Laod/")))
                    targets.add(new CallTarget(call.owner(),call.name(),call.parameters(),call.result()));
            }
            var linearCallers = new java.util.LinkedHashMap<CallTarget,List<DexSignatures.Body>>();
            for (CallTarget target : targets) linearCallers.put(target,target.read(apk));
            DexSignatures.cached(() -> {
                if (!DexSignatures.read(apk, anchors).equals(linear))
                    throw new AssertionError("Union result differs: " + apk);
                for (String anchor : anchors) {
                    List<DexSignatures.Body> expected = new ArrayList<>();
                    for (var body : linear) {
                        Integer pc = body.anchors().get(anchor);
                        if (pc != null) expected.add(new DexSignatures.Body(body.owner(),body.name(),
                                body.parameters(),body.result(),body.access(),Map.of(anchor,pc),
                                body.reads(),body.writes(),body.calls()));
                    }
                    if (!DexSignatures.read(apk, Set.of(anchor)).equals(expected))
                        throw new AssertionError("Anchor result differs: " + apk + " / " + anchor);
                }
                for (var entry : linearCallers.entrySet())
                    if (!entry.getKey().read(apk).equals(entry.getValue()))
                        throw new AssertionError("Caller result differs: " + apk + " / " + entry.getKey());
                var palettes = DexSignatures.read(apk,Set.of("onDozingChanged: ")).stream()
                        .filter(body -> body.owner().equals("Lcom/samsung/android/uniform/widget/clock/AbsClockView;")
                                && body.matches("onDozingChanged: ")).toList();
                if (!palettes.isEmpty()) {
                    if (palettes.size() != 1) throw new AssertionError("Ambiguous dozing palette: " + apk);
                    var palette = palettes.get(0);
                    long setters = DexSignatures.readCallers(apk,palette.owner(),palette.name(),List.of(),"V")
                            .stream().filter(body -> body.owner().equals(palette.owner())
                                    && body.name().equals("setDozing") && body.result().equals("V")
                                    && body.parameters().equals(List.of("Z"))).count();
                    if (setters != 1) throw new AssertionError("Dozing palette call order missing: " + apk);
                }
                System.out.println("PASS " + apk.getName() + ": " + anchors.size()
                        + " individual anchors + union, " + linearCallers.size() + " caller targets, "
                        + linear.size() + " bodies, "
                        + DexSignatures.sessionStats());
                return null;
            });
        }
    }
}
