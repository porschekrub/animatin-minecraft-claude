package com.lifelikemotion.client.fp;

import com.lifelikemotion.client.ItemKind;
import com.lifelikemotion.client.Motion;
import com.lifelikemotion.config.LMConfig;
import com.lifelikemotion.mixin.ItemInHandRendererInvoker;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.RenderHandEvent;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * First-person hands with weight: your arm holds what you carry, swings are big and readable (sword slashes that
 * alternate forehand / backhand, overhead axe chops, quick pickaxe strikes, shovel scoops, punches that jab), and the
 * whole rig lags behind when you turn, bobs when you walk, pumps when you sprint, trails your jumps and dips when you
 * land. Items the game draws its own special way (bows, maps, shields...) keep their own motion but still sway.
 */
public final class FirstPersonAnimator {
    private FirstPersonAnimator() {}

    static float lastFrameKey = Float.NaN;
    /** client test: holds a swing at this point so a screenshot catches it */
    public static Float testSwing;
    /**
     * Where a held item sits (the game's is 0.56, -0.52, -0.72) and how big it is drawn: a little higher, nearer the
     * middle and bigger than the game's, so what you hold is there to be seen.
     */
    public static float HX = 0.40f, HY = -0.38f, HZ = -0.72f, SIZE = 1.4f;

    public static void onRenderHand(RenderHandEvent e) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || !LMConfig.FP_ENABLED.get()) return;
        float partial = e.getPartialTick();
        float key = Motion.ticks * 2f + partial;
        if (key != lastFrameKey) {
            lastFrameKey = key;
            Motion.frame(p, partial, (float) (double) LMConfig.FP_SWAY.get());
        }
        InteractionHand hand = e.getHand();
        boolean right = (hand == InteractionHand.MAIN_HAND) == (p.getMainArm() == HumanoidArm.RIGHT);
        float s = right ? 1 : -1;
        ItemStack stack = e.getItemStack();
        ItemKind kind = ItemKind.of(stack);
        // an emote: your arms do it
        var emote = com.lifelikemotion.client.emote.Emotes.of(p);
        if (emote != null && !p.isInvisible()) {
            e.setCanceled(true);
            PoseStack eps = e.getPoseStack();
            eps.pushPose();
            try {
                rig(eps, p, s, ItemKind.EMPTY, false, partial);
                if (com.lifelikemotion.client.emote.EmotePoses.arm(eps, emote, right, hand == InteractionHand.MAIN_HAND, partial))
                    vanillaArm(eps, e.getMultiBufferSource(), e.getPackedLight(), p, right);
            } finally {
                eps.popPose();
            }
            return;
        }
        // an empty off hand: up in a guard at the side of the screen (both fists up when both hands are empty), or not
        // drawn at all when asked (unless both hands are busy: swimming, climbing, reins... or running, both arms pump)
        float runArm = Mth.clamp((Motion.lerp(Motion.sprintO, Motion.sprint, partial) - 0.2f) / 0.6f, 0, 1)
                * (p.isUsingItem() ? 0 : 1);
        boolean offRun = kind == ItemKind.EMPTY && hand == InteractionHand.OFF_HAND && runArm > 0.01f;
        ItemKind mainKind = ItemKind.of(p.getMainHandItem());
        boolean guard = kind == ItemKind.EMPTY && hand == InteractionHand.OFF_HAND && LMConfig.FP_BOTH_HANDS.get()
                && mainKind != ItemKind.SPECIAL && !(p.isUsingItem() && p.getUsedItemHand() == InteractionHand.MAIN_HAND);
        if (kind == ItemKind.EMPTY && hand == InteractionHand.OFF_HAND && (!Activities.bothArms(partial) && !offRun && !guard || p.isInvisible())) {
            e.setCanceled(true);
            return;
        }
        PoseStack ps = e.getPoseStack();
        Arm.captureRoot(ps);
        float swingProgress = testSwing != null && hand == InteractionHand.MAIN_HAND ? testSwing : e.getSwingProgress();
        // faster than the game's own swing if asked (never slower: the swing would be cut short)
        float speed = (float) (double) LMConfig.FP_SPEED.get();
        if (speed > 1 && swingProgress > 0) swingProgress = Math.min(1, swingProgress * speed);
        boolean using = p.isUsingItem() && p.getUseItemRemainingTicks() > 0 && p.getUsedItemHand() == hand;
        boolean eating = using && (kind == ItemKind.FOOD || kind == ItemKind.DRINK);
        e.setCanceled(true);
        ps.pushPose();
        try {
            rig(ps, p, s, kind, using, partial);
            float px = kind == ItemKind.EMPTY ? 0.64f : HX, py = kind == ItemKind.EMPTY ? -0.6f : HY, pz = kind == ItemKind.EMPTY ? -0.72f : HZ;
            boolean mainHand = hand == InteractionHand.MAIN_HAND;
            if (offRun && !guard && !Activities.bothArms(partial)) ps.translate(0, -0.55f * (1 - runArm * runArm * (3 - 2 * runArm)), 0);
            if (!p.isAutoSpinAttack()) {
                // physics (inertia, floating, flutter, pendulum, slosh), then what you're doing with the world
                float[] ph = ItemPhysics.pose(mainHand, partial);
                Clip.apply(ps, new float[]{ph[0] * s, ph[1], ph[2], ph[3], ph[4] * s, ph[5] * s}, s, 1, px, py, pz);
                Clip.apply(ps, Activities.pose(p, mainHand, s, kind, partial), s, 1, px, py, pz);
            }
            if (!using && !p.isAutoSpinAttack()) {
                // how it's carried (standing / walking / running), and a show-off move when standing still
                Stance.apply(ps, p, kind, s, partial, px, py, pz);
                if (mainHand) Flourish.apply(ps, s, partial, px, py, pz);
            }
            if (kind == ItemKind.SPECIAL || (using && !eating) || p.isAutoSpinAttack()) {
                ((ItemInHandRendererInvoker) mc.getEntityRenderDispatcher().getItemInHandRenderer()).lm$renderArmWithItem(
                        p, partial, e.getInterpolatedPitch(), hand, swingProgress, stack, e.getEquipProgress(), ps, e.getMultiBufferSource(), e.getPackedLight());
            } else {
                // our own swing-in when the item changes; the game's attack-cooldown dip only as a light settle
                float equip = Motion.equip(hand == InteractionHand.MAIN_HAND, partial);
                ps.translate(0, -0.1f * e.getEquipProgress() * (1 - equip), 0);
                if (kind == ItemKind.EMPTY) {
                    if (!p.isInvisible()) emptyArm(ps, e.getMultiBufferSource(), e.getPackedLight(), p, right, equip,
                            hand == InteractionHand.OFF_HAND && mainKind != ItemKind.EMPTY, partial);
                } else held(ps, e.getMultiBufferSource(), e.getPackedLight(), p, right, stack, kind, swingProgress, equip, eating, partial);
            }
        } finally {
            ps.popPose();
        }
    }

    /** client test: plays this clip instead of the one the item would choose */
    public static Clip testClip;

    // ------------------------------------------------------------------ the whole rig: sway, bob, run, jump, land
    /** Moves everything in this hand by how you move: all of it pivots about the hand, so nothing swings off screen. */
    static void rig(PoseStack ps, LocalPlayer p, float s, ItemKind kind, boolean using, float partial) {
        float bobK = (float) (double) LMConfig.FP_BOB.get();
        float t = Motion.ticks + partial;
        float sprint = Motion.lerp(Motion.sprintO, Motion.sprint, partial);
        float walk = Motion.lerp(Motion.walkO, Motion.walk, partial);
        float air = Motion.lerp(Motion.airO, Motion.air, partial);
        float sneak = Motion.lerp(Motion.sneakO, Motion.sneak, partial);
        float water = Motion.lerp(Motion.waterO, Motion.water, partial);
        float aim = using ? 0.35f : 1; // aiming a bow or eating: steadier
        float phase = Mth.lerp(partial, p.walkDistO, p.walkDist) * Mth.PI;
        float amt = walk * bobK * (1 + sprint * 0.8f) * aim;
        float ly = Motion.lagYaw * aim, lp = Motion.lagPitch * aim;
        // each step: a dip and a sway from side to side
        // (cos² rather than |cos|: the same rhythm, but round at the footfall too, so no jolt each step)
        float dip = 0.5f + 0.5f * Mth.cos(2 * phase);
        float sway = Mth.sin(phase);
        // slides: trailing the camera, the step, the jump, the landing spring, sneaking, breathing, treading water
        ps.translate(-ly * 0.0018f + sway * 0.022f * amt,
                lp * 0.0016f - dip * 0.034f * amt - air * 0.045f * bobK + Motion.landPos * 1.3f * bobK
                        - 0.03f * sneak + Mth.sin(t * 0.075f) * 0.007f * bobK
                        + Mth.sin(t * 0.1f) * 0.012f * water,
                0.03f * sneak + sprint * 0.02f * walk);
        // turns: about the hand
        float yaw = ly * 0.4f + sway * 1.2f * amt;
        float pitch = lp * 0.35f + dip * 2.6f * amt + air * 6 * bobK - Motion.landPos * 80 * bobK
                + Mth.sin(t * 0.075f + 1) * 0.9f * bobK;
        float roll = ly * 0.3f + sway * 3.4f * amt + s * Mth.sin(t * 0.08f) * 3 * water + Mth.sin(t * 0.05f) * 0.6f * bobK;
        Clip.apply(ps, new float[]{0, 0, 0, pitch, s * yaw, s * roll}, s, 1, HX, HY, HZ);
    }

    // ------------------------------------------------------------------ an empty hand: fists up
    /** where an empty hand's fist rests (x toward its side, y up, z toward you), and the off hand's guard beside a held item */
    public static float[] FIST = {0.30f, -0.25f, -0.66f}, GUARD = {0.56f, -0.36f, -0.66f};

    static void emptyArm(PoseStack ps, MultiBufferSource buf, int light, AbstractClientPlayer p, boolean right, float equip,
                         boolean guard, float partial) {
        float s = right ? 1 : -1;
        float k = (float) (double) LMConfig.FP_SWING.get();
        float[] f = guard ? GUARD : FIST;
        equip(ps, s, equip, f[0], f[1], f[2]);
        ps.translate(s * f[0], f[1], f[2]);
        // breathing: the fists rise and fall a little, each in its own time
        float t = Motion.ticks + partial;
        ps.translate(0, Mth.sin(t * 0.09f + (right ? 0 : 1.7f)) * 0.006f, 0);
        float[] q = swing(p, hand(p, right), ItemKind.EMPTY, partial);
        if (q != null) applySwing(ps, hand(p, right) ? 0 : 1, q, s, k);
        Matrix4f m = ps.last().pose();
        Vector3f fist = Arm.toRoot(m, 0, 0, 0);
        Arm.draw(ps, buf, light, p, right, fist, outer(m, s));
    }

    /** which way the back of the hand faces: as at rest, turned with the hand */
    static Vector3f outer(Matrix4f m, float s) {
        Vector3f rest = Arm.restOuter(s);
        return Arm.dirToRoot(m, rest.x, rest.y, rest.z);
    }

    /** Switching to an item: it swings up into the hand from below, turning as it comes (instead of a straight drop). */
    static void equip(PoseStack ps, float s, float equip, float px, float py, float pz) {
        if (equip <= 0.001f) return;
        // (equip runs 1 -> 0) springs up from below, overshoots a touch and settles
        float x = 1 - equip;
        float c1 = 1.9f, c3 = c1 + 1;
        float back = 1 + c3 * (float) Math.pow(x - 1, 3) + c1 * (float) Math.pow(x - 1, 2);   // ease out, with overshoot
        float e = 1 - back;
        ps.translate(s * 0.10f * e, -0.62f * e, 0.06f * e);
        Clip.apply(ps, new float[]{0, 0, 0, 34 * e, -14 * e, -24 * e}, s, 1, px, py, pz);
    }

    // ------------------------------------------------------------------ an item in the hand
    static void held(PoseStack ps, MultiBufferSource buf, int light, AbstractClientPlayer p, boolean right, ItemStack stack, ItemKind kind,
                     float sw, float equip, boolean eating, float partial) {
        float s = right ? 1 : -1;
        float k = (float) (double) LMConfig.FP_SWING.get();
        if (kind == ItemKind.PICKAXE && Motion.action != Motion.Action.MINE) k *= 0.8f;
        // the hand's place, then the switch-in
        equip(ps, s, equip, HX, HY, HZ);
        ps.translate(s * HX, HY, HZ);
        Matrix4f base = new Matrix4f(ps.last().pose());
        float[] q = eating ? null : swing(p, hand(p, right), kind, partial);
        if (q != null) applySwing(ps, hand(p, right) ? 0 : 1, q, s, k);
        Matrix4f afterSwing = new Matrix4f(ps.last().pose());
        if (eating) {
            // (the item's middle, here: eating moves and turns it about that)
            ps.pushPose();
            ps.scale(size(kind), size(kind), size(kind));
            Object[] mp0 = Arm.modelPose(ps, p, stack, right);
            ps.popPose();
            Vector3f mid = Arm.points((net.minecraft.client.resources.model.BakedModel) mp0[0], stack, kind).mid();
            Vector4f c = new Vector4f(mid, 1);
            ((Matrix4f) mp0[1]).transform(c);
            new Matrix4f(ps.last().pose()).invert().transform(c);
            eat(ps, p, s, stack, kind, partial, new Vector3f(c.x, c.y, c.z));
        }
        // what is held trails behind the hand's swing and whips through after it (see Follow)
        int fh = hand(p, right) ? 0 : 1;
        Follow.apply(ps, fh, q, pre[fh], preW[fh], q == null ? null : lastClip[fh], s, partial);
        wrist(ps, p, s, kind, partial);
        float size = size(kind);
        // the ready grip: a blade or tool stands up out of the fist, across the forearm, instead of carrying on in a
        // line from it (eased out while a swing, a show-off move or eating takes the hand)
        float hw = holdWeight(fh, kind, eating, fh == 0 ? Flourish.weight(partial) : 0, partial);
        float ew = eatWeight(fh, eating, partial);
        if (hw > 0.001f) {
            ps.pushPose();
            ps.scale(size, size, size);
            Object[] mpH = Arm.modelPose(ps, p, stack, right);
            ps.popPose();
            Vector3f gH = Arm.points((net.minecraft.client.resources.model.BakedModel) mpH[0], stack, kind).grip();
            Vector4f c = new Vector4f(gH, 1);
            ((Matrix4f) mpH[1]).transform(c);
            new Matrix4f(ps.last().pose()).invert().transform(c);
            Clip.apply(ps, new float[]{HOLD_X * hw, HOLD_Y * hw, 0, HOLD_PITCH * hw, 0, HOLD_ROLL * hw}, s, 1, s * c.x, c.y, c.z);
        }
        // a show-off move that throws the item: the hand stays where it is (and the fist closes round where the grip
        // was), the item flies on its own
        float[] thrown = hand(p, right) && !eating ? Flourish.itemPose(partial) : null;
        Matrix4f handModel = null;
        if (thrown != null) {
            ps.pushPose();
            ps.scale(size, size, size);
            handModel = (Matrix4f) Arm.modelPose(ps, p, stack, right)[1];
            ps.popPose();
            float[] pv = Flourish.pivot(stack);
            Clip.apply(ps, thrown, s, 1, pv[0], pv[1], pv[2]);
        }
        ps.scale(size, size, size);
        // the item, and the arm whose fist closes round its grip
        Object[] mp = Arm.modelPose(ps, p, stack, right);
        Arm.Points pts = Arm.points((net.minecraft.client.resources.model.BakedModel) mp[0], stack, kind);
        Matrix4f model = (Matrix4f) mp[1];
        if (handModel == null) handModel = model;
        Minecraft.getInstance().getEntityRenderDispatcher().getItemInHandRenderer().renderItem(p, stack,
                right ? ItemDisplayContext.FIRST_PERSON_RIGHT_HAND : ItemDisplayContext.FIRST_PERSON_LEFT_HAND, !right, ps, buf, light);
        // your arm holds it while you eat, while you show it off (it comes up from below to take it) or always if asked
        float showing = hand(p, right) ? Flourish.weight(partial) : 0;
        if ((LMConfig.FP_ARMS_WITH_ITEMS.get() || eating || showing > 0) && !p.isInvisible()) {
            if (eating && twoHanded(stack)) {
                // a bowl or a bucket is held in both hands, one at each side (the free hand, if it is free)
                Vector3f a = Arm.toRoot(model, pts.lo().x, pts.lo().y, pts.lo().z), b = Arm.toRoot(model, pts.hi().x, pts.hi().y, pts.hi().z);
                boolean aMine = a.x * s > b.x * s;
                Arm.draw(ps, buf, light, p, right, aMine ? a : b, outer(afterSwing, s), 1 - ew);
                ItemStack other = right == (p.getMainArm() == HumanoidArm.RIGHT) ? p.getOffhandItem() : p.getMainHandItem();
                if (other.isEmpty()) Arm.draw(ps, buf, light, p, !right, aMine ? b : a, Arm.restOuter(-s), 1 - ew);
            } else {
                Vector3f g = pts.grip();
                Vector3f fist = Arm.toRoot(handModel, g.x, g.y, g.z);
                // the fist closes round the handle from the front: drawn a little toward you, so the hand covers the
                // grip and the handle runs out behind it (above and below), instead of the handle poking through the hand
                fist.add(new Vector3f(fist).negate().normalize().mul(GRIP_FRONT));
                if (!LMConfig.FP_ARMS_WITH_ITEMS.get() && !eating) fist.y -= 0.7f * (1 - showing);
                Arm.draw(ps, buf, light, p, right, fist, outer(afterSwing, s), 1 - ew);
                // a show-off move with your other hand on it (running along a blade, polishing a head), if it's free
                float[] off = hand(p, right) && !eating ? Flourish.offHand(partial) : null;
                ItemStack other = right == (p.getMainArm() == HumanoidArm.RIGHT) ? p.getOffhandItem() : p.getMainHandItem();
                if (off != null && other.isEmpty()) {
                    Vector3f along = new Vector3f(pts.grip()).lerp(pts.tip(), 0.12f + 0.88f * off[0]);
                    // (the palm under the item and a little behind it, so neither the hand nor the arm hides what is shown)
                    Vector3f at = Arm.toRoot(model, along.x, along.y, along.z).add(0, -0.16f, -0.10f);
                    // (it comes in from below its own side of the screen, steeply, so the forearm stays low)
                    Vector3f from = new Vector3f(-s * 0.62f, -1.05f, -0.62f);
                    Arm.draw(ps, buf, light, p, !right, from.lerp(at, off[1]), Arm.restOuter(-s));
                }
            }
        }
        // the blade's trail while it cuts
        if (q != null && lastClip[hand(p, right) ? 0 : 1] != null && SwingFx.trails(kind)) {
            int h = hand(p, right) ? 0 : 1;
            Matrix4f after = new Matrix4f(afterSwing).invert().mul(model);
            SwingFx.trail(ps, buf, lastClip[h], lastU[h], s, k, base, after, pts, stack);
        }
    }

    /** the ready grip's turn about the grip (degrees): the blade raised up out of the fist (pitch), and leant (roll) */
    public static float HOLD_ROLL = 9, HOLD_PITCH = 20;
    /** and the hand drawn in a little from the edge and down for it, so the guard stays on screen */
    public static float HOLD_X = -0.07f, HOLD_Y = -0.05f;
    /** how far in front of the handle the fist sits (blocks, toward you) */
    public static float GRIP_FRONT = 0.09f;
    /** how much of the ready grip a tool keeps while it works (0..1) */
    public static float WORK_HOLD = 0.7f;
    /** how much of the ready grip each hand shows (eased), the swing's share of the hand (0..1), and when it was last stepped */
    static final float[] holdW = {1, 1}, holdEnv = new float[2], holdT = {Float.NaN, Float.NaN};

    /** how far each hand's arm has gone over to eating (eased, 0..1), and when it was last stepped */
    static final float[] eatW = new float[2], eatT = {Float.NaN, Float.NaN};

    static float eatWeight(int h, boolean eating, float partial) {
        float now = Motion.ticks + partial;
        float target = eating ? 1 : 0;
        if (Float.isNaN(eatT[h]) || testSwing != null) eatW[h] = target;
        else eatW[h] += (target - eatW[h]) * (1 - (float) Math.exp(-Mth.clamp(now - eatT[h], 0, 2) / 1.6f));
        eatT[h] = now;
        float w = Mth.clamp(eatW[h], 0, 1);
        return w * w * (3 - 2 * w);
    }

    /** how much of the ready grip to show: all of it at rest with a tool, none while a swing, a show-off move or eating has the hand */
    static float holdWeight(int h, ItemKind kind, boolean eating, float showing, float partial) {
        // (at work, digging, chopping, mining, hoeing, the tool keeps most of the grip, so its head stays up instead
        // of drooping down toward the ground with each stroke; a fight takes the hand right over)
        Clip c = lastClip[h];
        boolean work = c == Clips.CHOP || c == Clips.MINE || c == Clips.DIG || c == Clips.TILL;
        float target = kind.tool() && kind != ItemKind.ROD && !eating ? (1 - holdEnv[h] * (work ? 1 - WORK_HOLD : 1)) * (1 - showing) : 0;
        float now = Motion.ticks + partial;
        if (testSwing != null || Flourish.testMove != null || Float.isNaN(holdT[h])) {
            holdW[h] = target;
        } else {
            float dt = Mth.clamp(now - holdT[h], 0, 2);
            // (eased, so a swing cut short by the next one never makes the grip jump)
            holdW[h] += (target - holdW[h]) * (1 - (float) Math.exp(-dt / 1.1f));
        }
        holdT[h] = now;
        float w = Mth.clamp(holdW[h], 0, 1);
        return w * w * (3 - 2 * w);
    }

    /** a swing's hold on the hand: rises over its wind-up, falls over its settle (0 at rest) */
    static float swingEnv(float u, boolean ramp0, boolean ramp1) {
        float e = 1;
        if (ramp0 && u < 0.24f) e = Math.min(e, u / 0.24f);
        if (ramp1 && u > 0.76f) e = Math.min(e, (1 - u) / 0.24f);
        e = Mth.clamp(e, 0, 1);
        return e * e * (3 - 2 * e);
    }

    /** how big a held thing is drawn: tools and weapons big, small things (snowballs, food...) near the game's size */
    static float size(ItemKind kind) {
        return kind.tool() ? SIZE : kind == ItemKind.LIGHT || kind == ItemKind.BLOCK ? 1.2f : 1.05f;
    }

    /**
     * The wrist: what you hold has weight, so it tips behind as you turn and look up and down and wobbles with each
     * step, a lantern or torch most of all.
     */
    static void wrist(PoseStack ps, AbstractClientPlayer p, float s, ItemKind kind, float partial) {
        float sway = (float) (double) LMConfig.FP_SWAY.get();
        float loose = kind == ItemKind.LIGHT ? 1.3f : kind.tool() ? 1f : 0.8f;
        float walk = Motion.lerp(Motion.walkO, Motion.walk, partial) * (float) (double) LMConfig.FP_BOB.get();
        float phase = Mth.lerp(partial, p.walkDistO, p.walkDist) * Mth.PI;
        float roll = (-Motion.lagYaw * 1.5f + Mth.sin(phase) * 5 * walk) * loose * sway;
        float pitch = (-Motion.lagPitch * 1.1f + (0.5f + 0.5f * Mth.cos(2 * phase)) * 5 * walk) * loose * sway;
        ps.mulPose(Axis.ZP.rotationDegrees(roll));
        ps.mulPose(Axis.XP.rotationDegrees(pitch));
    }

    // ------------------------------------------------------------------ swings, on our own clock
    static final long[] seenStart = {Long.MIN_VALUE, Long.MIN_VALUE};
    static final float[][] lastPose = new float[2][7], fromPose = new float[2][7];
    static final boolean[] lastArm = new boolean[2], fromArm = new boolean[2];

    /** a swing pose at the hand: an arm swing (about the shoulder) or a pose about the hand */
    static void applySwing(PoseStack ps, float[] q, float s, float k) {
        if (q.length == 7) ps.mulPoseMatrix(Clip.armMatrix(q, s, k, HX, HY, HZ));
        else Clip.apply(ps, q, s, k, 0, 0, 0);
    }

    /** this hand's swing, after what is left of the last one when the two are of different kinds (see {@link #swing}) */
    static void applySwing(PoseStack ps, int h, float[] q, float s, float k) {
        if (preW[h] > 0.001f) applySwing(ps, pre[h], s, k * preW[h]);
        applySwing(ps, q, s, k);
    }

    /** how long a new swing takes to flow out of where the last one left the hand (ticks) */
    static final float BLEND = 3.2f;
    /** what is left of the last swing while a new one of another kind starts: its pose, and how much of it */
    static final float[][] pre = {new float[7], new float[7]};
    static final float[] preW = new float[2];
    static final long[] seenMine = {Long.MIN_VALUE, Long.MIN_VALUE};
    static final float[] fromAt = {-1000, -1000};

    /** the mining loop's length for a clip (ticks) */
    static int loopTicks(Clip c) {
        return c == Clips.CHOP ? 10 : c == Clips.DIG || c == Clips.TILL ? 9 : Clips.ticks(c);
    }

    /** a new swing starts: remember where the last one left the hand, to blend out of it */
    static void from(int h, float at) {
        System.arraycopy(lastPose[h], 0, fromPose[h], 0, 7);
        fromArm[h] = lastArm[h];
        // (if the last one was still fading another kind out, keep the more visible of the two)
        if (preW[h] > 0.5f) {
            System.arraycopy(pre[h], 0, fromPose[h], 0, pre[h].length);
            if (pre[h].length < 7) fromPose[h][6] = 0;
            fromArm[h] = pre[h].length == 7;
        }
        fromAt[h] = at;
        lastU[h] = 0;
        lastClip[h] = null;
    }

    /** the clip each hand is playing and how far in it is (for the trail and the strike) */
    static final Clip[] lastClip = new Clip[2];
    static final float[] lastU = new float[2];

    /**
     * This hand's swing pose now, or null when it isn't swinging. A swing plays its clip over its own time (longer
     * than the game's quick swing) and stops dead for a moment when it hits something; mining loops the clip for as long
     * as a block is being broken, finishing the stroke when you stop; a new swing in the middle of one blends out of
     * where the hand is. With both hands empty the fists punch in turn.
     */
    static float[] swing(AbstractClientPlayer p, boolean main, ItemKind kind, float partial) {
        int h = main ? 0 : 1;
        float s = main == (p.getMainArm() == HumanoidArm.RIGHT) ? 1 : -1;
        float now = Motion.ticks + partial;
        if (testSwing != null) {
            if (!main) return null;
            Clip c = testClip != null ? testClip : clipFor(kind);
            lastClip[h] = c;
            lastU[h] = testSwing;
            preW[h] = 0;
            holdEnv[h] = swingEnv(testSwing, true, true);
            return c.sample(testSwing);
        }
        float[] q = null;
        Clip playing = null;
        float u = 0;
        if (main && (Motion.mining || Motion.mineStop >= Motion.mineStart)) {
            Clip c = testClip != null ? testClip : clipFor(kind);
            int n = loopTicks(c);
            float a = now - Motion.mineStart;
            long end = Motion.mining ? Long.MAX_VALUE
                    : Motion.mineStart + (long) Math.ceil((Motion.mineStop - Motion.mineStart) / (double) n) * n;
            if (now < end) {
                if (seenMine[h] != Motion.mineStart) {
                    // starting to mine: flow out of whatever the hand was doing
                    seenMine[h] = Motion.mineStart;
                    from(h, Motion.mineStart);
                }
                u = (a % n) / n;
                // (round and round without stopping at rest between strokes; the first and the last ease in and out)
                boolean fromLoop = a >= n, intoLoop = Motion.mineStart + a - a % n + n < end - 0.01f;
                q = c.sample(u, fromLoop, intoLoop);
                holdEnv[h] = swingEnv(u, !fromLoop, !intoLoop);
                playing = c;
            }
        }
        // whose turn: the hand that swung (with both hands empty, the fists take turns)
        boolean mine = main != Motion.swingOffHand;
        boolean fists = p.getMainHandItem().isEmpty() && p.getOffhandItem().isEmpty() && LMConfig.FP_BOTH_HANDS.get();
        if (fists && Math.floorMod(Motion.swingCount, 2) == 1 && Motion.action == Motion.Action.ATTACK) mine = !mine;
        if (q == null && mine) {
            Clip c = testClip != null ? testClip : clipFor(kind);
            float age = SwingFx.clock(now, Motion.swingStart) - Motion.swingStart;
            int n = Math.max(1, Math.round(Clips.ticks(c) / Math.max(1f, (float) (double) LMConfig.FP_SPEED.get())));
            if (age >= 0 && age < n) {
                if (seenStart[h] != Motion.swingStart) {
                    // a new swing: blend out of wherever the last one left the hand
                    seenStart[h] = Motion.swingStart;
                    from(h, Motion.swingStart);
                }
                u = age / n;
                q = c.sample(u);
                holdEnv[h] = swingEnv(u, true, true);
                playing = c;
            }
        }
        preW[h] = 0;
        if (q != null) {
            // flow out of where the last swing (or the mining loop) left the hand: the same kind blends pose to pose;
            // another kind keeps what is left of the old pose underneath the new swing and fades it out
            float b = Mth.clamp((now - fromAt[h]) / BLEND, 0, 1);
            b = b * b * b * (b * (b * 6 - 15) + 10);
            if (b < 1) {
                // (flowing out of a swing that was still under way: it keeps its hold on the hand meanwhile)
                float away = 0;
                for (float v : fromPose[h]) away = Math.max(away, Math.abs(v));
                if (away > 1) holdEnv[h] = Math.max(holdEnv[h], 1 - b);
                if (fromArm[h] == playing.arm) for (int i = 0; i < q.length; i++) q[i] = Mth.lerp(b, fromPose[h][i], q[i]);
                else {
                    pre[h] = java.util.Arrays.copyOf(fromPose[h], fromArm[h] ? 7 : 6);
                    preW[h] = 1 - b;
                }
            }
        }
        if (q == null) {
            holdEnv[h] = 0;
            java.util.Arrays.fill(lastPose[h], 0);
            lastArm[h] = false;
            lastClip[h] = null;
            return null;
        }
        // the strike lands: kick the camera (and, if it hit something, freeze and shake)
        float at = SwingFx.impact(playing);
        if (lastClip[h] == playing && at >= 0) {
            float prev = lastU[h];
            boolean crossed = prev < at && u >= at || prev > u && u >= at;   // (a mining loop wraps round)
            if (crossed) SwingFx.landed(playing, s);
        }
        lastClip[h] = playing;
        lastU[h] = u;
        java.util.Arrays.fill(lastPose[h], 0);
        System.arraycopy(q, 0, lastPose[h], 0, q.length);
        lastArm[h] = playing != null && playing.arm;
        return q;
    }

    /** The swings that belong to an action rather than to what is held (pouring, opening a door...), or null. */
    static Clip actionClip(Motion.Action a) {
        return switch (a) {
            case POUR -> Clips.POUR;
            case SCOOP -> Clips.SCOOP;
            case STRIKE -> Clips.STRIKE;
            case SNIP -> Clips.SNIP;
            case SPRINKLE -> Clips.SPRINKLE;
            case TILL -> Clips.TILL;
            case STRIP -> Clips.STRIP;
            case FLATTEN -> Clips.FLATTEN;
            case CAST -> Clips.CAST;
            case REEL -> Clips.REEL;
            case OPEN -> Clips.OPEN;
            case PRESS -> Clips.PRESS;
            case PULL -> Clips.PULL;
            default -> null;
        };
    }

    /**
     * Which swing: hitting something (or the air) is an attack, each thing swung as a weapon; breaking a block is the
     * item's own job, done over and over while the block breaks (a pickaxe picks, an axe chops, a shovel digs, a hoe
     * hoes, a sword cuts). A sword's hits go one way then the other.
     */
    static Clip clipFor(ItemKind kind) {
        Motion.Action a = Motion.action;
        Clip own = actionClip(a);
        if (own != null) return own;
        if (a == Motion.Action.USE) return kind == ItemKind.THROWABLE ? Clips.THROW : Clips.PLACE;
        boolean job = a == Motion.Action.MINE;
        if (kind == ItemKind.EMPTY) return Clips.PUNCH;
        return switch (kind) {
            case SWORD -> job ? Clips.HACK : switch (Math.floorMod(Motion.swingCount - 1, 3)) {
                case 0 -> Clips.SLASH_A;
                case 1 -> Clips.SLASH_B;
                default -> Clips.STAB;
            };
            case AXE -> job ? Clips.CHOP : Clips.AXE_HIT;
            case PICKAXE -> job ? Clips.MINE : Clips.SLASH_A;
            case SHOVEL -> job ? Clips.DIG : Clips.SLASH_A;
            case HOE -> job ? Clips.TILL : Clips.SLASH_A;
            case THROWABLE -> job ? Clips.SWAT : Clips.THROW;
            default -> Clips.SWAT;
        };
    }

    /** a bowl of soup or a bucket of milk: held up in both hands */
    static boolean twoHanded(ItemStack st) {
        return soup(st) || st.getItem() instanceof net.minecraft.world.item.MilkBucketItem;
    }

    /**
     * Eating and drinking, done properly: food is brought round to the middle, up to your mouth, and bitten into, a
     * bite every four ticks as the game crunches (pushed in, the hand jolting, crumbs flying), with a last big bite;
     * a bowl of soup comes up in both hands and is tipped toward you so you see into it, and gulped from; a bottle is
     * tipped right up and drunk; a bucket of milk is lifted in both hands and tipped up. Afterwards it all drops back
     * into the hand with a little bounce.
     */
    static void eat(PoseStack ps, AbstractClientPlayer p, float s, ItemStack stack, ItemKind kind, float partial, Vector3f mid) {
        float used = p.getTicksUsingItem() + partial;
        float total = stack.getUseDuration();
        float left = p.getUseItemRemainingTicks() - partial;
        boolean bowl = soup(stack);
        boolean bucket = stack.getItem() instanceof net.minecraft.world.item.MilkBucketItem;
        boolean drink = kind == ItemKind.DRINK && !bowl && !bucket;
        // up to the mouth: quick, with a little overshoot
        float x = Mth.clamp(used / 5f, 0, 1);
        float m = 1 + 2.2f * (float) Math.pow(x - 1, 3) + 1.2f * (float) Math.pow(x - 1, 2);
        // where its middle goes (camera space: x right, y up, z toward you): just below the middle of the screen
        Vector3f mouth = bowl ? new Vector3f(0, -0.20f, -0.50f) : bucket ? new Vector3f(0, -0.13f, -0.68f)
                : drink ? new Vector3f(s * 0.03f, -0.11f, -0.56f) : new Vector3f(s * 0.02f, -0.15f, -0.54f);
        Vector4f t = new Vector4f(mouth, 1);
        Arm.ROOT.transform(t);
        new Matrix4f(ps.last().pose()).invert().transform(t);
        ps.translate((t.x - mid.x) * m, (t.y - mid.y) * m, (t.z - mid.z) * m);
        float beat = (used % 4f) / 4f;                                   // the game's crunch / gulp every four ticks
        float hit = beat < 0.3f ? beat / 0.3f : Math.max(0, 1 - (beat - 0.3f) / 0.7f);
        hit = hit * hit * (3 - 2 * hit) * m * Mth.clamp((used - 5) / 2f, 0, 1);
        // everything below turns about the item's middle
        ps.translate(mid.x, mid.y, mid.z);
        if (bowl || bucket) {
            // tipped toward you (you see into it), tipped further with each gulp
            ps.mulPose(Axis.YP.rotationDegrees(-s * 10 * m));
            ps.mulPose(Axis.XP.rotationDegrees((bucket ? 50 : 38) * m + hit * 8));
            ps.translate(0, hit * 0.012f, hit * 0.015f);
        } else if (drink) {
            // the bottle tipped right up to the lips, the bottom raised; a gulp lifts it a little more
            ps.mulPose(Axis.YP.rotationDegrees(-s * 18 * m));
            ps.mulPose(Axis.XP.rotationDegrees(62 * m + hit * 8));
            ps.mulPose(Axis.ZP.rotationDegrees(s * 12 * m));
            ps.translate(0, hit * 0.01f, 0);
        } else {
            // food: turned to face you; each bite pushes it in and up, a jolt and a little shake
            ps.mulPose(Axis.YP.rotationDegrees(-s * 28 * m));
            ps.mulPose(Axis.XP.rotationDegrees(-16 * m + hit * 14));
            ps.translate(0, hit * 0.025f, hit * 0.07f);
            ps.mulPose(Axis.ZP.rotationDegrees(Mth.sin(used * 2.3f) * 5 * hit + s * Mth.sin(used * 0.7f) * 3 * m));
            // the last big bite: pushed right in
            float last = Mth.clamp(1 - left / 4f, 0, 1);
            if (last > 0) ps.translate(0, 0.02f * last, 0.1f * last * last);
            // eaten away a little with every bite
            float size = 1 - 0.22f * Mth.clamp(used / total, 0, 1);
            ps.scale(size, size, size);
        }
        ps.translate(-mid.x, -mid.y, -mid.z);
    }

    static boolean hand(AbstractClientPlayer p, boolean right) {
        return right == (p.getMainArm() == HumanoidArm.RIGHT);
    }

    /** bowls of soup and stew are drunk from, not chewed */
    static boolean soup(ItemStack s) {
        return s.getItem() instanceof net.minecraft.world.item.BowlFoodItem || s.getItem() instanceof net.minecraft.world.item.SuspiciousStewItem;
    }

    /** small crunchy things are nibbled quickly */
    static boolean nibble(ItemStack s) {
        return s.is(net.minecraft.world.item.Items.CARROT) || s.is(net.minecraft.world.item.Items.GOLDEN_CARROT) || s.is(net.minecraft.world.item.Items.BEETROOT)
                || s.is(net.minecraft.world.item.Items.DRIED_KELP) || s.is(net.minecraft.world.item.Items.COOKIE) || s.is(net.minecraft.world.item.Items.SWEET_BERRIES)
                || s.is(net.minecraft.world.item.Items.GLOW_BERRIES) || s.is(net.minecraft.world.item.Items.MELON_SLICE) || s.is(net.minecraft.world.item.Items.POTATO);
    }

    /** how far food or a drink has come up to the mouth (0..1) */
    static float toMouth(AbstractClientPlayer p, ItemStack stack, float partial) {
        float f = p.getUseItemRemainingTicks() - partial + 1;
        return 1 - (float) Math.pow(f / stack.getUseDuration(), 27);
    }

    // ------------------------------------------------------------------ drawing the arm
    /** Rotate about the hand (not the camera). */
    static void around(PoseStack ps, float s, Runnable rot) {
        float bx = s * HX, by = HY, bz = HZ;
        ps.translate(bx, by, bz);
        rot.run();
        ps.translate(-bx, -by, -bz);
    }

    /** Rotate about the shoulder of the empty arm. */
    static void pivotArm(PoseStack ps, float s, Runnable rot) {
        float bx = s * 0.64f, by = -0.6f, bz = -0.72f;
        ps.translate(bx, by, bz);
        rot.run();
        ps.translate(-bx, -by, -bz);
    }

    /** The game's own first-person arm (no swing, fully raised). */
    static void vanillaArm(PoseStack ps, MultiBufferSource buf, int light, AbstractClientPlayer p, boolean right) {
        float s = right ? 1 : -1;
        ps.pushPose();
        ps.translate(s * 0.64000005f, -0.6f, -0.71999997f);
        ps.mulPose(Axis.YP.rotationDegrees(s * 45));
        ps.translate(s * -1.0f, 3.6f, 3.5f);
        ps.mulPose(Axis.ZP.rotationDegrees(s * 120));
        ps.mulPose(Axis.XP.rotationDegrees(200));
        ps.mulPose(Axis.YP.rotationDegrees(s * -135));
        ps.translate(s * 5.6f, 0, 0);
        PlayerRenderer r = (PlayerRenderer) Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(p);
        if (right) r.renderRightHand(ps, buf, light, p);
        else r.renderLeftHand(ps, buf, light, p);
        ps.popPose();
    }

    static float ease(float x) {
        x = Mth.clamp(x, 0, 1);
        return x * x * (3 - 2 * x);
    }

    static float easeOut(float x) {
        x = Mth.clamp(x, 0, 1);
        return 1 - (1 - x) * (1 - x) * (1 - x);
    }
}
