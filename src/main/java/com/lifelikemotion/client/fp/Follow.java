package com.lifelikemotion.client.fp;

import com.lifelikemotion.client.Motion;
import com.lifelikemotion.config.LMConfig;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.util.Mth;

/**
 * Follow-through: what you hold is carried by the hand, not glued to it. Each hand's swing angles drive a springy
 * "wrist" that trails behind while the hand moves fast, whips through when it stops and settles with a little
 * overshoot, the way a real blade or tool keeps going after the arm has stopped.
 * <p>
 * Two characters: the flashy moves (sword cuts, axe blows, punches, throws) are stiff and snappy, a sharp whip and a
 * quick settle; everything else (mining, digging, placing, using things) is softer, a slow graceful drag and a
 * gentle settle. The spring runs in game ticks, so it looks the same at any frame rate.
 */
public final class Follow {
    private Follow() {}

    /** per hand: angle (pitch, yaw, roll) and its velocity, the drive last frame, and when it was last stepped */
    static final float[][] ang = new float[2][3], vel = new float[2][3], drive = new float[2][3];
    static final float[] lastT = {Float.NaN, Float.NaN};
    static final boolean[] cool = new boolean[2];

    /** the flashy moves: fast and sharp; the rest move gracefully */
    static boolean flashy(Clip c) {
        return c == Clips.SLASH_A || c == Clips.SLASH_B || c == Clips.STAB || c == Clips.AXE_HIT || c == Clips.PUNCH
                || c == Clips.THROW || c == Clips.HACK || c == Clips.CAST;
    }

    /** the angles a swing pose drives the wrist with: pitch, yaw, roll (the item trails behind each of them) */
    static void driveOf(float[] q, float[] out) {
        if (q == null) {
            out[0] = out[1] = out[2] = 0;
        } else if (q.length == 7) {
            out[0] = q[1] + q[4];
            out[1] = q[2];
            out[2] = q[0] + q[3];
        } else {
            out[0] = q[3];
            out[1] = q[4];
            out[2] = q[5];
        }
    }

    /**
     * Steps this hand's spring toward its swing pose {@code q} (null at rest; {@code pre} is what is left of the last
     * swing, by {@code preW}) and turns what is held by how far it trails, about the hand. {@code c} is the clip playing (null at rest), {@code s} the hand's side.
     */
    public static void apply(PoseStack ps, int h, float[] q, float[] pre, float preW, Clip c, float s, float partial) {
        float k = (float) (double) LMConfig.FP_FOLLOW.get();
        float now = Motion.ticks + partial;
        float[] target = new float[3];
        driveOf(q, target);
        if (pre != null && preW > 0.001f) {
            // (what is left of the last swing while a new kind fades in: part of where the hand is)
            float[] old = new float[3];
            driveOf(pre, old);
            for (int i = 0; i < 3; i++) target[i] += old[i] * preW;
        }
        if (c != null) cool[h] = flashy(c);
        if (Float.isNaN(lastT[h]) || FirstPersonAnimator.testSwing != null || k <= 0) {
            // (a frozen test shot, or switched off: no trailing, start from where the hand is)
            for (int i = 0; i < 3; i++) {
                ang[h][i] = target[i];
                vel[h][i] = 0;
            }
            lastT[h] = now;
            if (FirstPersonAnimator.testSwing != null || k <= 0) return;
        }
        float dt = Mth.clamp(now - lastT[h], 0, 2f);
        lastT[h] = now;
        // stiffness (radians a tick) and damping: the flashy moves whip and settle fast, the rest drag and float
        float w = cool[h] ? 1.25f : 0.8f, z = cool[h] ? 0.42f : 0.55f;
        int n = Math.max(1, (int) Math.ceil(dt / 0.1f));
        float sdt = dt / n;
        for (int step = 0; step < n; step++)
            for (int i = 0; i < 3; i++) {
                float x = ang[h][i] - target[i];
                vel[h][i] += (-w * w * x - 2 * z * w * vel[h][i]) * sdt;
                ang[h][i] += vel[h][i] * sdt;
            }
        float gain = (cool[h] ? 0.42f : 0.55f) * k, lim = cool[h] ? 20 : 14;
        float pitch = Mth.clamp((ang[h][0] - target[0]) * gain, -lim, lim);
        float yaw = Mth.clamp((ang[h][1] - target[1]) * gain, -lim, lim);
        float roll = Mth.clamp((ang[h][2] - target[2]) * gain, -lim, lim);
        if (Math.abs(pitch) + Math.abs(yaw) + Math.abs(roll) < 0.01f) return;
        ps.mulPose(Axis.ZP.rotationDegrees(s * roll));
        ps.mulPose(Axis.XP.rotationDegrees(pitch));
        ps.mulPose(Axis.YP.rotationDegrees(s * yaw));
    }
}
