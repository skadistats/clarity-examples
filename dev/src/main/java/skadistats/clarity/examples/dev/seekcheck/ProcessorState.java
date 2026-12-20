package skadistats.clarity.examples.dev.seekcheck;

import skadistats.clarity.model.EngineId;
import skadistats.clarity.processor.resources.Resources;
import skadistats.clarity.processor.resources.UsesResources;
import skadistats.clarity.processor.runner.Context;
import skadistats.clarity.processor.stringtables.PlayerInfo;
import skadistats.clarity.processor.stringtables.StringTables;
import skadistats.clarity.processor.stringtables.UsesPlayerInfo;
import skadistats.clarity.processor.stringtables.UsesStringTable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Observable state of the processors other than entities: all string tables (per entry key and value hash), the
 * resource manifests and the player infos. Entry level hashes are kept so that a mismatch can be described without
 * the linear run being available any more.
 */
record ProcessorState(Map<String, TableState> tables, ResourceState resources, Map<Integer, Integer> players) {

    private static final int MAX_TABLE_ID = 256;
    private static final int MAX_PLAYER_INDEX = 512;
    private static final int MAX_DETAIL_LINES = 6;
    private static final int MAX_INDICES = 8;

    record TableState(int[] keys, int[] values) {
    }

    record ResourceState(long gameSession, Map<Integer, Long> spawnGroups) {
    }

    @UsesStringTable("*")
    public static class StringTableProbe {
    }

    @UsesResources
    public static class ResourcesProbe {
    }

    @UsesPlayerInfo
    public static class PlayerInfoProbe {
    }

    static List<Object> probes(EngineId engine) {
        var probes = new ArrayList<Object>();
        probes.add(new StringTableProbe());
        if (hasResources(engine)) probes.add(new ResourcesProbe());
        if (hasPlayerInfo(engine)) probes.add(new PlayerInfoProbe());
        return probes;
    }

    private static boolean hasResources(EngineId engine) {
        return engine == EngineId.DOTA_S2 || engine == EngineId.CS2 || engine == EngineId.DEADLOCK;
    }

    private static boolean hasPlayerInfo(EngineId engine) {
        return engine == EngineId.CSGO || engine == EngineId.CS2;
    }

    static ProcessorState capture(Context ctx, EngineId engine) {
        var stringTables = ctx.getProcessor(StringTables.class);
        var tables = new TreeMap<String, TableState>();
        for (var id = 0; id < MAX_TABLE_ID; id++) {
            var table = stringTables.forId(id);
            if (table == null) continue;
            var n = table.getEntryCount();
            var keys = new int[n];
            var values = new int[n];
            for (var i = 0; i < n; i++) {
                keys[i] = Objects.hashCode(table.getNameByIndex(i));
                values[i] = Objects.hashCode(table.getValueByIndex(i));
            }
            tables.put(table.getName(), new TableState(keys, values));
        }
        ResourceState resources = null;
        if (hasResources(engine)) {
            var r = ctx.getProcessor(Resources.class);
            var groups = new TreeMap<Integer, Long>();
            for (var m : r.getManifests()) {
                groups.put(m.getSpawnGroupHandle(), Objects.hash(m.getCreationSequence(), m.isIncomplete()) * 31L + manifestHash(m));
            }
            var gsm = r.getGameSessionManifest();
            resources = new ResourceState(gsm == null ? -1 : manifestHash(gsm), groups);
        }
        var players = new TreeMap<Integer, Integer>();
        if (hasPlayerInfo(engine)) {
            var p = ctx.getProcessor(PlayerInfo.class);
            for (var i = 0; i < MAX_PLAYER_INDEX; i++) {
                var info = p.getPlayerInfoForEntityIndex(i);
                if (info != null) players.put(i, info.hashCode());
            }
        }
        return new ProcessorState(tables, resources, players);
    }

    private static long manifestHash(Resources.Manifest manifest) {
        long hash = 0;
        for (var e : manifest.getEntries()) {
            hash = hash * 31 + Objects.hash(e.getDir(), e.getName(), e.getExtension());
        }
        return hash;
    }

    /**
     * Compares {@code actual} with the {@code expected} (linear) state, counting every difference as a kind and
     * printing a few detail lines.
     *
     * @return the number of differing items
     */
    static int compare(String header, ProcessorState expected, ProcessorState actual, Map<String, Integer> kinds) {
        var differing = new ArrayList<String>();
        var count = 0;
        var names = new TreeSet<>(expected.tables.keySet());
        names.addAll(actual.tables.keySet());
        for (var name : names) {
            var e = expected.tables.get(name);
            var a = actual.tables.get(name);
            if (a == null) {
                count += add(kinds, differing, "string table missing " + name, "");
            } else if (e == null) {
                count += add(kinds, differing, "string table extra " + name, "");
            } else {
                if (e.keys.length != a.keys.length) {
                    count += add(kinds, differing, "string table entry count " + name, e.keys.length + " -> " + a.keys.length);
                }
                var n = Math.min(e.keys.length, a.keys.length);
                count += compareEntries(kinds, differing, "string table key " + name, e.keys, a.keys, n);
                count += compareEntries(kinds, differing, "string table value " + name, e.values, a.values, n);
            }
        }
        if (expected.resources != null) {
            if (expected.resources.gameSession != actual.resources.gameSession) {
                count += add(kinds, differing, "resources game session manifest", "");
            }
            var handles = new TreeSet<>(expected.resources.spawnGroups.keySet());
            handles.addAll(actual.resources.spawnGroups.keySet());
            for (var handle : handles) {
                var e = expected.resources.spawnGroups.get(handle);
                var a = actual.resources.spawnGroups.get(handle);
                if (a == null) {
                    count += add(kinds, differing, "resources spawn group missing", "handle " + handle);
                } else if (e == null) {
                    count += add(kinds, differing, "resources spawn group extra", "handle " + handle);
                } else if (!e.equals(a)) {
                    count += add(kinds, differing, "resources spawn group changed", "handle " + handle);
                }
            }
        }
        var indices = new TreeSet<>(expected.players.keySet());
        indices.addAll(actual.players.keySet());
        for (var index : indices) {
            var e = expected.players.get(index);
            var a = actual.players.get(index);
            if (a == null) {
                count += add(kinds, differing, "player info missing", "index " + index);
            } else if (e == null) {
                count += add(kinds, differing, "player info extra", "index " + index);
            } else if (!e.equals(a)) {
                count += add(kinds, differing, "player info changed", "index " + index);
            }
        }
        if (count > 0) {
            System.out.println(header + " processor differing " + count);
            differing.stream().limit(MAX_DETAIL_LINES).forEach(line -> System.out.println("    " + line));
        }
        return count;
    }

    private static int compareEntries(Map<String, Integer> kinds, List<String> differing, String kind, int[] expected, int[] actual, int n) {
        var indices = new ArrayList<Integer>();
        for (var i = 0; i < n; i++) {
            if (expected[i] != actual[i]) indices.add(i);
        }
        if (indices.isEmpty()) return 0;
        kinds.merge(kind, indices.size(), Integer::sum);
        var shown = indices.stream().limit(MAX_INDICES).toList();
        differing.add(kind + " indices " + shown + (indices.size() > MAX_INDICES ? " of " + indices.size() : ""));
        return indices.size();
    }

    private static int add(Map<String, Integer> kinds, List<String> differing, String kind, String detail) {
        kinds.merge(kind, 1, Integer::sum);
        differing.add(detail.isEmpty() ? kind : kind + " " + detail);
        return 1;
    }

}
