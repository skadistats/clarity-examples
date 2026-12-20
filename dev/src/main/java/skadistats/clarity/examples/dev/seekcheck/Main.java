package skadistats.clarity.examples.dev.seekcheck;

import skadistats.clarity.examples.shared.Category;
import skadistats.clarity.examples.shared.Example;
import skadistats.clarity.model.Entity;
import skadistats.clarity.model.FieldPath;
import skadistats.clarity.model.s2.Serializer;
import skadistats.clarity.processor.entities.Entities;
import skadistats.clarity.processor.entities.UsesEntities;
import skadistats.clarity.processor.reader.OnTickEnd;
import skadistats.clarity.processor.runner.Context;
import skadistats.clarity.processor.runner.ControllableRunner;
import skadistats.clarity.processor.runner.SimpleRunner;
import skadistats.clarity.source.MappedFileSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Regression check for seeking. Plays the replay linearly and records the complete entity state (class, serial and
 * every property value of every entity) at every {@code step}th tick, then seeks to those ticks in random order with
 * a {@link ControllableRunner} and compares. Prints one line per inexact seek and a summary per replay, with the
 * differing entities grouped by kind (missing, extra, other class, other activity, other values), activity and
 * class. Entities that are inactive (out of PVS) are not part of a full packet, so after a seek they may be missing.
 * Seeks start from the latest full packet the runner has indexed so far, which depends on earlier seeks, so the
 * result for a tick can depend on the seek order (fixed seed).
 * <p>Arguments: {@code [--step N] replay...}, default step 3000.
 * <p>Run: {@code ./gradlew :dev:seekcheckRun --args "path/to/replay.dem"}
 */
@Example(name = "seekcheck", description = "Compare entity state after seeking with linear playback", category = Category.DEV)
public class Main {

    @UsesEntities
    public static class Recorder {
        final int step;
        final Map<Integer, Map<Integer, Snapshot>> states = new TreeMap<>();

        Recorder(int step) {
            this.step = step;
        }

        @OnTickEnd
        public void onTickEnd(Context ctx, boolean synthetic) {
            var tick = ctx.getTick();
            if (tick > 0 && tick % step == 0) {
                states.put(tick, snapshot(ctx.getProcessor(Entities.class)));
            }
        }
    }

    @UsesEntities
    public static class Seeker {
    }

    record Snapshot(String dtName, boolean active, long hash) {
    }

    static Map<Integer, Snapshot> snapshot(Entities entities) {
        var result = new HashMap<Integer, Snapshot>();
        for (var it = entities.stream().iterator(); it.hasNext(); ) {
            Entity e = it.next();
            long hash = e.getSerial();
            for (var fpi = e.getState().fieldPathIterator(); fpi.hasNext(); ) {
                FieldPath fp = fpi.next();
                hash = hash * 31 + fp.hashCode();
                hash = hash * 31 + valueHash(e.getPropertyForFieldPath(fp));
            }
            result.put(e.getIndex(), new Snapshot(e.getDtClass().getDtName(), e.isActive(), hash));
        }
        return result;
    }

    static int valueHash(Object v) {
        if (v == null) return 0;
        if (v instanceof Object[] a) return Arrays.deepHashCode(a);
        if (v instanceof int[] a) return Arrays.hashCode(a);
        if (v instanceof long[] a) return Arrays.hashCode(a);
        if (v instanceof float[] a) return Arrays.hashCode(a);
        if (v instanceof byte[] a) return Arrays.hashCode(a);
        if (v instanceof Serializer s) return Objects.hash(s.getId().toString(), s.getFieldCount());
        if (v instanceof Float f) return Float.floatToIntBits(f);
        if (v.hashCode() == System.identityHashCode(v)) return v.getClass().getName().hashCode();
        return v.hashCode();
    }

    static String state(Snapshot s) {
        return s.active() ? "active " : "inactive ";
    }

    static void check(String replay, int step) throws Exception {
        var recorder = new Recorder(step);
        try (var source = new MappedFileSource(replay)) {
            new SimpleRunner(source).runWith(recorder);
        }
        var ticks = new ArrayList<>(recorder.states.keySet());
        Collections.shuffle(ticks, new Random(42));
        var inexact = 0;
        var kinds = new TreeMap<String, Integer>();
        try (var source = new MappedFileSource(replay)) {
            var runner = new ControllableRunner(source).runWith(new Seeker());
            try {
                for (var tick : ticks) {
                    runner.seek(tick);
                    var actual = snapshot(runner.getContext().getProcessor(Entities.class));
                    var expected = recorder.states.get(tick);
                    var indices = new TreeSet<>(expected.keySet());
                    indices.addAll(actual.keySet());
                    var differing = 0;
                    for (var idx : indices) {
                        var exp = expected.get(idx);
                        var act = actual.get(idx);
                        if (Objects.equals(exp, act)) continue;
                        differing++;
                        String kind;
                        if (act == null) kind = "missing " + state(exp) + exp.dtName();
                        else if (exp == null) kind = "extra " + state(act) + act.dtName();
                        else if (!exp.dtName().equals(act.dtName())) kind = "class " + exp.dtName() + " -> " + act.dtName();
                        else if (exp.active() != act.active()) kind = "activity " + state(exp) + "-> " + state(act) + exp.dtName();
                        else kind = "values " + state(exp) + exp.dtName();
                        kinds.merge(kind, 1, Integer::sum);
                    }
                    if (differing > 0) {
                        inexact++;
                        System.out.println(replay + " tick " + tick + " entities " + expected.size() + " differing " + differing);
                    }
                }
            } finally {
                runner.halt();
                runner.join();
            }
        }
        System.out.println(replay + " seeks " + ticks.size() + " inexact " + inexact);
        kinds.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .forEach(e -> System.out.println("  " + e.getValue() + " " + e.getKey()));
    }

    public static void main(String[] args) throws Exception {
        var step = 3000;
        var i = 0;
        if (args.length > 1 && args[0].equals("--step")) {
            step = Integer.parseInt(args[1]);
            i = 2;
        }
        for (; i < args.length; i++) {
            check(args[i], step);
        }
    }

}
