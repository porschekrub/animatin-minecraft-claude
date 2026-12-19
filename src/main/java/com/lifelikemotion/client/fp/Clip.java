package com.lifelikemotion.client.fp;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.util.Mth;

/**
 * A first-person animation: keyframes of where the item (or fist) is, in 0..1 of the swing, joined by a smooth spline
 * so it moves in curves (wind-up, fast strike, overshoot, settle) rather than straight lines between poses. The spline
 * is monotone: between two keys it never overshoots them, so a held pose stays still and a strike never wobbles back.
 * A pose is {x, y, z, pitch, yaw, roll}: x toward the hand's own side, y up, z toward the camera; pitch + tips the item
 * forward/down, yaw + turns it in across the screen, roll + leans it in toward the middle. All are mirrored for the
 * left hand. Times must start at 0 and end at 1 (both normally the rest pose).
 */
public final class Clip {
    final float[] times;
    final float[][] poses;
    /** slope at each key, per channel (per unit of u) */
    final float[][] slopes;
    /** an arm swing (see {@link #arm}) rather than a pose about the hand */
    public final boolean arm;

    private Clip(float[] times, float[][] poses, boolean arm) {
        this.times = times;
        this.poses = poses;
        this.arm = arm;
        this.slopes = slopes(times, poses);
        this.loopSlope = loopSlope(times, poses);
    }

    /** the slope at the rest pose when the clip plays round and round (the last key flowing on into the first) */
    final float[] loopSlope;

    static float[] loopSlope(float[] t, float[][] p) {
        int n = t.length, nc = p[0].length;
        float[] m = new float[nc];
        if (n < 3) return m;
        float h0 = Math.max(t[n - 1] - t[n - 2], 1e-4f), h1 = Math.max(t[1] - t[0], 1e-4f);
        for (int c = 0; c < nc; c++) {
            float d0 = (p[n - 1][c] - p[n - 2][c]) / h0, d1 = (p[1][c] - p[0][c]) / h1;
            m[c] = d0 * d1 <= 0 ? 0 : 3 * (h0 + h1) / ((2 * h1 + h0) / d0 + (h1 + 2 * h0) / d1);
        }
        return m;
    }

    /**
     * Fritsch-Butland slopes: zero at the ends (the clip starts and stops at rest), zero at a key where the motion turns
     * round, and otherwise a weighted harmonic mean of the two neighbouring slopes, which keeps each segment monotone.
     */
    static float[][] slopes(float[] t, float[][] p) {
        int n = t.length, nc = p[0].length;
        float[][] m = new float[n][nc];
        for (int k = 1; k < n - 1; k++) {
            float h0 = Math.max(t[k] - t[k - 1], 1e-4f), h1 = Math.max(t[k + 1] - t[k], 1e-4f);
            for (int c = 0; c < nc; c++) {
                float d0 = (p[k][c] - p[k - 1][c]) / h0, d1 = (p[k + 1][c] - p[k][c]) / h1;
                m[k][c] = d0 * d1 <= 0 ? 0 : 3 * (h0 + h1) / ((2 * h1 + h0) / d0 + (h1 + 2 * h0) / d1);
            }
        }
        return m;
    }

    /** of(t0, x,y,z,pitch,yaw,roll,  t1, ...) */
    public static Clip of(float... v) {
        return make(v, 6, false);
    }

    /**
     * An arm swing: the whole arm turns about the shoulder (below the bottom corner of the screen), so the hand and
     * what it holds sweep round in an arc, and the wrist turns the item on top of that. Keys:
     * arm(t0, roll, pitch, yaw, wristRoll, wristPitch, reach, lift,  t1, ...): roll + sweeps the hand across toward the
     * middle (like a clock hand turning back), pitch + lifts the arm up and back, yaw + turns it in; wristRoll + lays
     * the item over toward the middle, wristPitch + tips it forward; reach pushes it forward, lift raises it.
     */
    public static Clip arm(float... v) {
        return make(v, 7, true);
    }

    static Clip make(float[] v, int c, boolean arm) {
        int n = v.length / (c + 1);
        float[] t = new float[n];
        float[][] p = new float[n][c];
        for (int i = 0; i < n; i++) {
            t[i] = v[i * (c + 1)];
            System.arraycopy(v, i * (c + 1) + 1, p[i], 0, c);
        }
        return new Clip(t, p, arm);
    }

    /** the shoulder the arm swings about, in the hand's camera space (x toward the hand's side) */
    public static float PX = 0.62f, PY = -0.92f, PZ = -0.50f;
    /** where the wrist turns, from the hand's place: about where the fist holds a tool's handle */
    public static float WX = 0.10f, WY = 0.19f, WZ = 0.22f;

    /** an arm swing's pose as a matrix, about the hand at (s * hx, hy, hz); k scales it */
    public static org.joml.Matrix4f armMatrix(float[] q, float s, float k, float hx, float hy, float hz) {
        float px = s * (PX - hx), py = PY - hy, pz = PZ - hz;
        return new org.joml.Matrix4f().translate(0, q[6] * k, -q[5] * k)
                .translate(px, py, pz)
                .rotateZ((float) Math.toRadians(s * q[0] * k))
                .rotateX((float) Math.toRadians(q[1] * k))
                .rotateY((float) Math.toRadians(s * q[2] * k))
                .translate(-px, -py, -pz)
                .translate(s * WX, WY, WZ)
                .rotateZ((float) Math.toRadians(s * q[3] * k))
                .rotateX((float) Math.toRadians(q[4] * k))
                .translate(-s * WX, -WY, -WZ);
    }

    /** The pose at time u (0..1): a monotone cubic through the keyframes (times may be uneven). */
    public float[] sample(float u) {
        return sample(u, false, false);
    }

    /**
     * As {@link #sample(float)}, for a clip played in a loop: {@code fromLoop} when this round follows another (it
     * leaves the rest pose still moving), {@code intoLoop} when another round follows (it passes through rest
     * without stopping).
     */
    public float[] sample(float u, boolean fromLoop, boolean intoLoop) {
        u = Mth.clamp(u, 0, 1);
        int i = 0;
        while (i < times.length - 2 && u > times[i + 1]) i++;
        int j = Math.min(i + 1, times.length - 1);
        float span = Math.max(times[j] - times[i], 1e-4f);
        float x = Mth.clamp((u - times[i]) / span, 0, 1);
        float x2 = x * x, x3 = x2 * x;
        float h00 = 2 * x3 - 3 * x2 + 1, h10 = x3 - 2 * x2 + x, h01 = -2 * x3 + 3 * x2, h11 = x3 - x2;
        int nc = poses[0].length;
        float[] out = new float[nc];
        int last = times.length - 1;
        for (int c = 0; c < nc; c++) {
            float mi = i == 0 && fromLoop ? loopSlope[c] : slopes[i][c];
            float mj = j == last && intoLoop ? loopSlope[c] : slopes[j][c];
            out[c] = h00 * poses[i][c] + h10 * mi * span + h01 * poses[j][c] + h11 * mj * span;
        }
        return out;
    }

    /** Applies a pose about a pivot (the hand's grip), mirrored for the left hand (s = -1), scaled by k. */
    public static void apply(PoseStack ps, float[] p, float s, float k, float px, float py, float pz) {
        ps.translate(s * p[0] * k, p[1] * k, p[2] * k);
        ps.translate(s * px, py, pz);
        ps.mulPose(Axis.YP.rotationDegrees(s * p[4] * k));
        ps.mulPose(Axis.XP.rotationDegrees(p[3] * k));
        ps.mulPose(Axis.ZP.rotationDegrees(s * p[5] * k));
        ps.translate(-s * px, -py, -pz);
    }
}
