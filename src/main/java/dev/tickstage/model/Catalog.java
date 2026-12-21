package dev.tickstage.model;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

record Catalog(int version, String sha1, Map<String, Rig> models) {
    record Bone(String name, int parent, float[] offset, float[] rotation) {}
    record Part(int bone, float[] local, String item, boolean bright) {}
    record Socket(int bone, float[] local) {}
    record Track(int bone, int kind, float[] values) {}
    record Cue(int tick, String effect, boolean sound, String locator) {}
    record Clip(int ticks, int period, float[] weights, int delay, boolean replace, Track[] tracks, Cue[] events,
                Map<String,Integer> combat) {
        Clip {
            if (events == null) events = new Cue[0];
            combat = combat == null ? Map.of() : Map.copyOf(combat);
        }
        Clip(int ticks, int period, float[] weights, int delay, boolean replace, Track[] tracks, Cue[] events) {
            this(ticks, period, weights, delay, replace, tracks, events, null);
        }
        void validateCombat() throws IOException {
            if (combat.isEmpty()) return;
            int release = combat.getOrDefault("release", -1);
            int hit = combat.getOrDefault("hit", release);
            int end = combat.getOrDefault("end", -1);
            if (!java.util.Set.of("release", "hit", "end").containsAll(combat.keySet())
                    || release < 1 || release > hit || hit >= end || end > ticks)
                throw new IOException("Invalid combat keyframes");
        }
        Clip(int ticks, int period, float[] weights, int delay, boolean replace, Track[] tracks) {
            this(ticks, period, weights, delay, replace, tracks, null);
        }
    }
    record Rig(Bone[] bones, Part[] parts, Map<String, Socket> sockets, Map<String, Clip> clips) {}

    static Catalog load(Path root) throws IOException {
        try { return read(root); }
        catch (com.google.gson.JsonParseException | NullPointerException e) {
            throw new IOException("Malformed or incomplete model catalog", e);
        }
    }

    private static Catalog read(Path root) throws IOException {
        Catalog catalog;
        try (var reader = Files.newBufferedReader(root.resolve("models.json"))) {
            catalog = new Gson().fromJson(reader, Catalog.class);
        }
        if (catalog.version != 2 || catalog.models.isEmpty()) throw new IOException("Unsupported or empty catalog");
        try {
            var hash = MessageDigest.getInstance("SHA-1");
            try (var in = Files.newInputStream(root.resolve("resources.zip"))) {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0;) hash.update(buf, 0, n);
            }
            if (!HexFormat.of().formatHex(hash.digest()).equals(catalog.sha1))
                throw new IOException("Resource pack hash mismatch");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        for (Rig r : catalog.models.values()) validate(r);
        return catalog;
    }

    private static void check(int bone, int count, float[] data, int size) throws IOException {
        if (bone < -1 || bone >= count || data.length != size) throw new IOException("Invalid rig structure");
        for (float x : data) if (!Float.isFinite(x)) throw new IOException("Invalid rig number");
    }

    private static void validate(Rig r) throws IOException {
        int n = r.bones.length;
        if (n > 4096 || r.parts.length == 0 || r.parts.length > 64) throw new IOException("Invalid rig size");
        for (int i = 0; i < n; i++) {
            Bone b = r.bones[i];
            check(b.parent, i, b.offset, 3);
            check(b.parent, i, b.rotation, 3);
        }
        for (Part p : r.parts) {
            check(p.bone, n, p.local, 16);
            if (!p.item.matches("tickstage_model:[a-z0-9_./-]+")) throw new IOException("Invalid item name");
        }
        for (Socket s : r.sockets.values()) check(s.bone, n, s.local, 16);
        for (Clip c : r.clips.values()) {
            if (c.period < 1 || c.period > 6000 || c.ticks < 0 || c.ticks > 6000 || c.delay < 0 || c.delay > 6000)
                throw new IOException("Invalid timeline");
            c.validateCombat();
            if (c.events.length > 64) throw new IOException("Too many cues");
            for (Cue e : c.events) {
                if (e == null || e.tick < 0 || e.tick > c.ticks || e.locator == null
                        || (!e.locator.isEmpty() && !r.sockets.containsKey(e.locator)) || e.effect == null
                        || !e.effect.matches(e.sound ? "minecraft:[a-z0-9_./-]{1,118}" : "minecraft:(enchant|end_rod|flash)"))
                    throw new IOException("Invalid animation cue");
            }
            check(-1,n,c.weights,c.ticks+1);
            for (Track t : c.tracks) {
                if (t.bone < 0 || t.kind < 0 || t.kind > 2) throw new IOException("Invalid channel");
                check(t.bone, n, t.values, 3 * (c.ticks + 1));
            }
        }
    }
}
