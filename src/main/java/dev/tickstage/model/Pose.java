package dev.tickstage.model;

import java.util.Arrays;
import org.joml.Matrix4f;
import dev.tickstage.model.Catalog.*;

final class Pose {
    private static final float RAD = (float) (Math.PI / 180);
    private final Rig rig;
    private final float[] channels;
    private final Matrix4f[] world;
    private final Matrix4f root = new Matrix4f().scaling(1f / 16);
    private final Layer[] layers = new Layer[8];
    private record Layer(Clip clip, long start, boolean loop) {}

    Pose(Rig rig) {
        this.rig = rig;
        channels = new float[9 * rig.bones().length];
        world = new Matrix4f[rig.bones().length];
        Arrays.setAll(world, i -> new Matrix4f());
    }

    boolean play(int layer, String name, boolean loop, long tick) {
        Clip clip = rig.clips().get(name);
        if (clip == null || layer < 0 || layer >= layers.length) return false;
        layers[layer] = new Layer(clip, tick, loop);
        return true;
    }

    void stop(int layer) {
        if (layer >= 0 && layer < layers.length) layers[layer] = null;
    }

    private void mix(int layer, long tick) {
        Layer active = layers[layer];
        if (active == null) return;
        Clip clip = active.clip;
        long elapsed = tick - active.start - clip.delay();
        if (elapsed < 0) return;
        if (!active.loop && elapsed > clip.ticks()) {
            stop(layer);
            return;
        }
        int frame = active.loop ? (int) (elapsed % Math.max(1, clip.ticks())) : (int) elapsed;
        for (Track track : clip.tracks()) {
            int offset = track.bone() * 9 + track.kind() * 3;
            for (int axis = 0; axis < 3; axis++) {
                float v = track.values()[frame * 3 + axis];
                int i = offset + axis;
                if (clip.replace()) channels[i] = v;
                else if (track.kind() == 2) channels[i] *= v;
                else channels[i] += v;
            }
        }
    }

    void sample(long tick) {
        Arrays.fill(channels, 0);
        for (int i = 6; i < channels.length; i += 9) Arrays.fill(channels, i, i + 3, 1);
        for (int i = 0; i < layers.length; i++) mix(i, tick);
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
        Socket socket = rig.sockets().get(name);
        return socket == null ? null : parent(socket.bone()).mul(new Matrix4f().set(socket.local()), new Matrix4f());
    }
}
