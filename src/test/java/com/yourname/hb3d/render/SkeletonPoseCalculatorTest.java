package com.yourname.hb3d.render;

import com.yourname.hb3d.asset.AnimationSamplerData;
import com.yourname.hb3d.asset.ModelDefinition;
import com.yourname.hb3d.asset.NodeHierarchy;
import com.yourname.hb3d.asset.NodeTransform;
import com.yourname.hb3d.asset.RuntimeModelAsset;
import com.yourname.hb3d.runtime.VisualInstance;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.joml.Quaternionf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class SkeletonPoseCalculatorTest {
    private final SkeletonPoseCalculator calculator = new SkeletonPoseCalculator();

    @Test
    void reusesRenderSnapshotsAndPreservesQuaternionSampling() {
        var track = new AnimationSamplerData("joint", "rotation", "LINEAR",
                new float[] {0, 1}, new float[] {0, 0, 0, 2, 0, 3, 0, 4}, 4);
        var asset = new RuntimeModelAsset("model", null, List.of("turn"), Map.of("turn", 1.0F),
                List.of("joint"), Map.of("joint", NodeTransform.identity("joint")),
                Map.of(), Map.of(), Map.of(), Map.of("turn", List.of(track)),
                List.of(), List.of(), List.of(), List.of(), List.of(), null, "{}");
        var instance = new VisualInstance(1);
        instance.animationPlayer().play("turn", false, false, 0);
        sample(instance, asset, 0.25F);

        var snapshot = instance.localNodePoseCache().snapshot();
        assertSame(snapshot, calculator.renderLocalPoses(asset, instance, 1.0F));
        var start = new Quaternionf(0, 0, 0, 2).normalize();
        var end = new Quaternionf(0, 3, 0, 4).normalize();
        var expected = new Quaternionf(start).slerp(end, 0.25F).normalize();
        float length = (float) Math.sqrt(expected.y * expected.y + expected.w * expected.w);
        assertEquals(expected.y / length, snapshot.get("joint").ry());
        assertEquals(expected.w / length, snapshot.get("joint").rw());

        sample(instance, asset, 1.0F);
        assertEquals(expected.y / length, snapshot.get("joint").ry());
        assertEquals(0.6F, calculator.renderLocalPoses(asset, instance, 1.0F).get("joint").ry());
    }

    @Test
    void resolvesSocketAncestorsAndPreservesCompleteWorldPoseSnapshots() {
        var parent = new NodeTransform("parent", 3, 0, 0, 0, 0, 0, 1, 2, 2, 2);
        var child = new NodeTransform("child", 2, 0, 0, 0, 0, 0, 1, 1, 1, 1);
        var asset = new RuntimeModelAsset("model", null, List.of("idle"), Map.of("idle", 1.0F),
                List.of("parent", "child", "other"),
                Map.of("parent", parent, "child", child, "other", NodeTransform.identity("other")),
                Map.of("child", new NodeHierarchy("child", "parent")),
                Map.of(), Map.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, "{}");
        var definition = new ModelDefinition("model", null, 1.0F, Map.of(), Map.of(),
                Map.of("weapon", "child", "head", "missing"), Map.of(), null, null);
        var instance = new VisualInstance(1);
        instance.animationPlayer().play("idle", true, false, 0);
        calculator.updatePose(instance, asset, 0);

        instance.localNodePoseCache().put("parent", NodeTransform.identity("parent"));
        new SocketResolver().populateSockets(instance, definition, asset);
        assertEquals(7.0, instance.socketPoseCache().get("weapon").orElseThrow().x());
        assertEquals(1.5, instance.socketPoseCache().get("head").orElseThrow().y());
        assertEquals(3, instance.worldNodePoseCache().snapshot().size());
        assertEquals(3.0F, instance.worldNodePoseCache().get("parent").orElseThrow().tx());
    }

    @Test
    void samplesPlaybackAcrossKeyBoundariesJumpsAndLoops() {
        var asset = asset("STEP", 10);
        var instance = new VisualInstance(1);
        instance.animationPlayer().play("step", true, false, 0);

        assertEquals(0.0F, sample(instance, asset, 0.5F));
        assertEquals(0.0F, sample(instance, asset, 1.0F));
        assertEquals(10.0F, sample(instance, asset, 1.5F));
        assertEquals(40.0F, sample(instance, asset, 4.5F));
        assertEquals(30.0F, sample(instance, asset, 4.0F));
        assertEquals(50.0F, sample(instance, asset, 5.0F));
        assertEquals(10.0F, sample(instance, asset, 7.5F));
        assertEquals(0.0F, sample(instance, asset, 6.0F));
    }

    @Test
    void isolatesInstancesAndSwitchesTracks() {
        var original = asset("LINEAR", 10);
        var replacement = asset("LINEAR", 20);
        var first = new VisualInstance(1);
        var second = new VisualInstance(2);
        first.animationPlayer().play("step", false, false, 0);
        second.animationPlayer().play("step", false, false, 0);

        assertEquals(45.0F, sample(first, original, 4.5F));
        assertEquals(5.0F, sample(second, original, 0.5F));
        assertEquals(30.0F, sample(first, replacement, 1.5F));
        first.animationPlayer().play("single", false, false, 0);
        assertEquals(123.0F, sample(first, replacement, 4.5F));
    }

    private float sample(VisualInstance instance, RuntimeModelAsset asset, float time) {
        instance.animationPlayer().setClipTimeSeconds(time);
        calculator.updatePose(instance, asset, 0);
        return instance.localNodePoseCache().get("joint").orElseThrow().tx();
    }

    private static RuntimeModelAsset asset(String interpolation, int step) {
        var track = new AnimationSamplerData("joint", "translation", interpolation,
                new float[] {0, 1, 2, 3, 4, 5},
                new float[] {0, 0, 0, step, 0, 0, 2 * step, 0, 0, 3 * step, 0, 0, 4 * step, 0, 0, 5 * step, 0, 0}, 3);
        var single = new AnimationSamplerData("joint", "translation", "STEP",
                new float[] {0}, new float[] {123, 0, 0}, 3);
        return new RuntimeModelAsset("model", null, List.of("step", "single"),
                Map.of("step", 6.0F), List.of("joint"), Map.of("joint", NodeTransform.identity("joint")),
                Map.of(), Map.of(), Map.of(), Map.of("step", List.of(track), "single", List.of(single)),
                List.of(), List.of(), List.of(), List.of(), List.of(), null, "{}");
    }
}
