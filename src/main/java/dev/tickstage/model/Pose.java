package dev.tickstage.model;

import java.util.Arrays;
import java.util.BitSet;
import org.joml.Matrix4f;
import dev.tickstage.model.Catalog.*;

final class Pose {
    private static final float RAD = (float) (Math.PI / 180);
    private final Rig rig;
    private final float[] channels;
    private final Matrix4f[] world;
    private final Matrix4f root = new Matrix4f().scaling(1f / 16);
    private float scale = 1;

    void scale(float value) {
        if (!Float.isFinite(value) || value <= 0) throw new IllegalArgumentException("Invalid model scale");
        scale = value;
        root.scaling(value / 16);
    }

    float scale() { return scale; }
    private final Layer[] layers = new Layer[8];
    private final long[] delivered = new long[8];

    // Sampling also runs during fades and reloads. Only the instance clock emits effects.
    void cues(long tick, java.util.function.Consumer<Cue> emit) {
        for (int i = 0; i < layers.length; i++) {
            Layer layer = layers[i];
            if (layer == null || layer.clip.events().length == 0 || delivered[i] >= tick) continue;
            long start = layer.start + layer.clip.delay();
            long from = Math.max(start, Math.max(tick - 1, delivered[i] + 1));
            delivered[i] = tick;
            for (long t = from; t <= tick; t++) {
                long elapsed = t - start;
                for (Cue e : layer.clip.events()) {
                    long delta = elapsed - e.tick();
                    if (delta == 0 || (delta > 0 && layer.mode == ModelApi.Mode.LOOP && delta % layer.clip.period() == 0))
                        emit.accept(e);
                }
            }
        }
    }

    private record Layer(String name, Clip clip, long start, ModelApi.Mode mode, String rootName, BitSet mask) {}
    private record Fade(long start, int duration, float[] bias, float[] gain) {}
    private final Fade[] fades = new Fade[8];
    private float[] before;
    private record Head(String bone, int index, float yawLimit, float pitchLimit) {}
    private Head head;

    boolean tracking() { return head != null; }

    boolean trackHead(String bone, float yawLimit, float pitchLimit) {
        if (bone == null) { head = null; return true; }
        if (bone.isBlank() || !(yawLimit >= 0 && yawLimit <= 180 && pitchLimit >= 0 && pitchLimit <= 90))
            return false;
        int index = -1;
        for (int i = 0; i < rig.bones().length; i++) {
            if (!bone.equals(rig.bones()[i].name())) continue;
            if (index != -1) return false;
            index = i;
        }
        if (index == -1) return false;
        head = new Head(bone, index, yawLimit, pitchLimit);
        return true;
    }

    Pose(Rig rig) {
        this.rig = rig;
        channels = new float[9 * rig.bones().length];
        world = new Matrix4f[rig.bones().length];
        Arrays.setAll(world, i -> new Matrix4f());
    }

    boolean play(int layer, String name, boolean loop, long tick) {
        return play(layer,name,loop ? ModelApi.Mode.LOOP : ModelApi.Mode.ONCE,tick);
    }

    boolean play(int layer, String name, ModelApi.Mode mode, long tick) {
        return play(layer, name, mode, tick, 0, null);
    }

    boolean play(int layer, String name, ModelApi.Mode mode, long tick, int fadeTicks, String rootName) {
        if (mode == null || name == null || fadeTicks < 0 || layer < 0 || layer >= layers.length) return false;
        Clip clip = rig.clips().get(name);
        if (clip == null) return false;
        BitSet mask = null;
        if (rootName != null) {
            mask = new BitSet(rig.bones().length);
            int found = 0;
            for (int i = 0; i < rig.bones().length; i++) {
                Bone bone = rig.bones()[i];
                if (rootName.equals(bone.name())) {
                    found++;
                    mask.set(i);
                } else if (bone.parent() >= 0 && mask.get(bone.parent())) mask.set(i);
            }
            if (found != 1) return false;
        }
        transition(layer, tick, fadeTicks);
        delivered[layer] = tick - 1;
        layers[layer] = new Layer(name, clip, tick, mode, rootName, mask);
        return true;
    }

    Pose rebind(Rig next, long tick) {
        Pose result = new Pose(next);
        result.scale(scale);
        for (int i = 0; i < layers.length; i++) {
            Layer layer = layers[i];
            // Bind by name: bone indices and baked samples can change on reload.
            if (layer != null && layer.mode == ModelApi.Mode.LOOP
                    && result.play(i, layer.name, layer.mode, layer.start, 0, layer.rootName)) continue;
            if (i == 0 && layer != null) result.play(0, "idle", true, tick);
        }
        if (head != null) result.trackHead(head.bone, head.yawLimit, head.pitchLimit);
        Arrays.fill(result.delivered, tick);
        result.sample(tick);
        return result;
    }

    void stop(int layer) { stop(layer, 0, 0); }

    void stop(int layer, long tick, int fadeTicks) {
        if (layer < 0 || layer >= layers.length || fadeTicks < 0) return;
        transition(layer, tick, fadeTicks);
        layers[layer] = null;
    }

    private void transition(int layer, long tick, int duration) {
        if (duration == 0) {
            fades[layer] = null;
            return;
        }
        // Freeze just this layer's affine effect on the channels below it.
        // Evaluating at zero and one captures interrupted fades without chaining them.
        if (before == null) before = new float[channels.length];
        float[] bias = new float[channels.length], gain = new float[channels.length];
        Arrays.fill(gain, 1f);
        mix(layer, tick, bias);
        mix(layer, tick, gain);
        for (int i=0; i<gain.length; i++) gain[i] -= bias[i];
        fades[layer] = new Fade(tick, duration, bias, gain);
    }

    private void mix(int layer, long tick, float[] output) {
        Fade fade = fades[layer];
        if (fade != null && tick - fade.start >= fade.duration) fade = fades[layer] = null;
        if (fade != null) System.arraycopy(output,0,before,0,output.length);
        Layer active = layers[layer];
        if (active != null && !apply(active, tick, output)) layers[layer] = null;
        if (fade != null) {
            float t = Math.max(0, tick - fade.start) / (float) fade.duration;
            for (int i=0; i<output.length; i++) {
                float from = fade.gain[i] * before[i] + fade.bias[i];
                output[i] = from + (output[i] - from) * t;
            }
        }
    }

    private boolean apply(Layer active, long tick, float[] output) {
        Clip clip = active.clip;
        long elapsed = tick - active.start - clip.delay();
        if (elapsed < 0) return true;
        if (active.mode == ModelApi.Mode.ONCE && elapsed > clip.ticks()) return false;
        long local = active.mode == ModelApi.Mode.LOOP ? elapsed % clip.period() : elapsed;
        int frame = (int) Math.min(local, clip.ticks());
        float weight = clip.weights()[frame];
        if (weight == 0) return true;
        for (Track track : clip.tracks()) {
            if (active.mask != null && !active.mask.get(track.bone())) continue;
            int offset = track.bone() * 9 + track.kind() * 3;
            for (int axis = 0; axis < 3; axis++) {
                float v = track.values()[frame * 3 + axis];
                int i = offset + axis;
                if (clip.replace()) output[i] += (v - output[i]) * weight;
                else if (track.kind() == 2) output[i] *= 1 + (v - 1) * weight;
                else output[i] += v * weight;
            }
        }
        return true;
    }

    void sample(long tick) { sample(tick, 0, 0); }

    void sample(long tick, float relativeYaw, float pitch) {
        Arrays.fill(channels, 0);
        for (int i = 6; i < channels.length; i += 9) Arrays.fill(channels, i, i + 3, 1);
        for (int i = 0; i < layers.length; i++) mix(i, tick, channels);
        if (head != null && Float.isFinite(relativeYaw) && Float.isFinite(pitch)) {
            int rotation = head.index * 9 + 3;
            float yaw = (float) Math.IEEEremainder(relativeYaw, 360);
            channels[rotation] -= Math.clamp(pitch, -head.pitchLimit, head.pitchLimit);
            channels[rotation + 1] += Math.clamp(yaw, -head.yawLimit, head.yawLimit);
        }
        for (int i = 0; i < world.length; i++) {
            Bone bone = rig.bones()[i];
            int k = 9 * i;
            float[] p = bone.offset(), r = bone.rotation();
            // Blockbench channel signs and ZYX order match studio_model::Model::sample.
            world[i].set(parent(bone.parent()))
                .translate(p[0] - channels[k], p[1] + channels[k+1], p[2] + channels[k+2])
                .rotateZYX((r[2] + channels[k+5])*RAD, (r[1] - channels[k+4])*RAD, (r[0] - channels[k+3])*RAD)
                .scale(channels[k+6], channels[k+7], channels[k+8]);
        }
    }

    private Matrix4f parent(int bone) { return bone < 0 ? root : world[bone]; }

    Matrix4f part(int index, Matrix4f out) {
        Part part = rig.parts()[index];
        return parent(part.bone()).mul(out.set(part.local()), out);
    }

    Matrix4f locator(String name) {
        return locator(name, new Matrix4f());
    }

    Matrix4f locator(String name, Matrix4f out) {
        Socket socket = rig.sockets().get(name);
        return socket == null ? null : parent(socket.bone()).mul(out.set(socket.local()), out);
    }
}
