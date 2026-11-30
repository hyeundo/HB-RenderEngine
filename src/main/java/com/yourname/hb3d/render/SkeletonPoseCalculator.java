package com.yourname.hb3d.render;

import com.yourname.hb3d.animation.KeyframeCursor;
import com.yourname.hb3d.asset.AnimationSamplerData;
import com.yourname.hb3d.asset.NodeTransform;
import com.yourname.hb3d.asset.RuntimeModelAsset;
import com.yourname.hb3d.runtime.VisualInstance;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.joml.Quaternionf;

public final class SkeletonPoseCalculator {
    public void updatePose(VisualInstance instance, RuntimeModelAsset asset, float tickDelta) {
        instance.localNodePoseCache().clear();
        instance.worldNodePoseCache().clear();

        for (String nodeName : asset.nodeNames()) {
            asset.nodeTransform(nodeName).ifPresent(transform -> instance.localNodePoseCache().put(nodeName, transform));
        }

        String activeClip = instance.animationPlayer().getActiveClip().orElse(null);
        if (activeClip == null) {
            return;
        }

        float clipDuration = asset.clipDurationSeconds(activeClip).orElse(1.0F);
        float clipTime = instance.animationPlayer().getClipTimeSeconds();
        float sampleTime = clipDuration > 0.0F && instance.animationPlayer().isLoop()
                ? clipTime % clipDuration
                : clipTime;

        List<AnimationSamplerData> samplers = asset.clipSamplers(activeClip);
        KeyframeCursor cursor = instance.animationPlayer().keyframeCursor();
        cursor.prepare(samplers);
        float[] sampled = new float[4];
        for (int samplerIndex = 0; samplerIndex < samplers.size(); samplerIndex++) {
            AnimationSamplerData sampler = samplers.get(samplerIndex);
            String nodeName = sampler.targetNode();
            NodeTransform current = instance.localNodePoseCache().get(nodeName)
                    .or(() -> asset.nodeTransform(nodeName))
                    .orElseGet(() -> NodeTransform.identity(nodeName));
            NodeTransform animated = applySampler(current, sampler, sampleTime, cursor, samplerIndex, sampled);
            instance.localNodePoseCache().put(nodeName, animated);
        }

        Map<String, NodeTransform> localPoses = instance.localNodePoseCache().snapshot();
        Map<String, NodeTransform> worldPoses = new HashMap<>();
        instance.worldNodePoseCache().resolveLazily(asset.nodeNames(), nodeName -> {
            if (!asset.hasNode(nodeName)) {
                return null;
            }
            return WorldTransformResolver.resolveWorldTransform(asset, nodeName, name -> {
                NodeTransform local = localPoses.get(name);
                return local != null ? local : asset.nodeTransform(name).orElseGet(() -> NodeTransform.identity(name));
            }, worldPoses);
        });
    }

    Map<String, NodeTransform> renderLocalPoses(RuntimeModelAsset asset, VisualInstance instance, float alpha) {
        float clamped = Math.max(0.0F, Math.min(1.0F, alpha));
        Map<String, NodeTransform> current = instance.localNodePoseCache().snapshot();
        if (clamped >= 0.999999F) {
            return current;
        }
        Map<String, NodeTransform> previous = instance.previousLocalNodePoseCache().snapshot();
        if (previous.isEmpty()) {
            return current;
        }
        if (clamped <= 0.000001F) {
            return previous;
        }
        return interpolateLocalPoses(asset, previous, current, clamped);
    }

    public Map<String, NodeTransform> interpolateLocalPoses(
            RuntimeModelAsset asset,
            Map<String, NodeTransform> previous,
            Map<String, NodeTransform> current,
            float alpha
    ) {
        float clampedAlpha = Math.max(0.0F, Math.min(1.0F, alpha));
        if (previous.isEmpty()) {
            return new HashMap<>(current);
        }
        if (clampedAlpha <= 0.000001F) {
            return new HashMap<>(previous);
        }
        if (clampedAlpha >= 0.999999F) {
            return new HashMap<>(current);
        }

        Map<String, NodeTransform> interpolated = new HashMap<>();
        for (String nodeName : asset.nodeNames()) {
            NodeTransform currentTransform = current.getOrDefault(
                    nodeName,
                    asset.nodeTransform(nodeName).orElse(NodeTransform.identity(nodeName))
            );
            NodeTransform previousTransform = previous.getOrDefault(nodeName, currentTransform);
            interpolated.put(nodeName, interpolate(previousTransform, currentTransform, clampedAlpha));
        }
        return interpolated;
    }

    private NodeTransform applySampler(
            NodeTransform current, AnimationSamplerData sampler, float sampleTime,
            KeyframeCursor cursor, int samplerIndex, float[] sampled
    ) {
        if (sampler.keyTimes().length == 0 || sampler.values().length == 0 || sampler.componentWidth() <= 0) {
            return current;
        }

        int width = sampleValues(sampler, sampleTime, cursor, samplerIndex, sampled);
        return switch (sampler.targetPath()) {
            case "translation" -> new NodeTransform(
                    current.name(),
                    component(sampled, width, 0, current.tx()),
                    component(sampled, width, 1, current.ty()),
                    component(sampled, width, 2, current.tz()),
                    current.rx(), current.ry(), current.rz(), current.rw(),
                    current.sx(), current.sy(), current.sz()
            );
            case "rotation" -> {
                float x = component(sampled, width, 0, current.rx());
                float y = component(sampled, width, 1, current.ry());
                float z = component(sampled, width, 2, current.rz());
                float w = component(sampled, width, 3, current.rw());
                float length = (float) Math.sqrt((x * x) + (y * y) + (z * z) + (w * w));
                if (length < 0.000001F) {
                    x = y = z = 0.0F;
                    w = 1.0F;
                } else {
                    x /= length;
                    y /= length;
                    z /= length;
                    w /= length;
                }
                yield new NodeTransform(
                        current.name(),
                        current.tx(), current.ty(), current.tz(),
                        x, y, z, w,
                        current.sx(), current.sy(), current.sz()
                );
            }
            case "scale" -> new NodeTransform(
                    current.name(),
                    current.tx(), current.ty(), current.tz(),
                    current.rx(), current.ry(), current.rz(), current.rw(),
                    component(sampled, width, 0, current.sx()),
                    component(sampled, width, 1, current.sy()),
                    component(sampled, width, 2, current.sz())
            );
            default -> current;
        };
    }

    private int sampleValues(
            AnimationSamplerData sampler, float sampleTime, KeyframeCursor cursor, int samplerIndex, float[] sampled
    ) {
        float[] keyTimes = sampler.keyTimes();
        int componentWidth = sampler.componentWidth();
        int lastIndex = keyTimes.length - 1;
        int startFrame = 0;
        int endFrame = 0;
        float alpha = 0.0F;
        if (lastIndex > 0 && !(sampleTime <= keyTimes[0])) {
            if (sampleTime >= keyTimes[lastIndex]) {
                startFrame = endFrame = lastIndex;
            } else {
                startFrame = endFrame = cursor.resolveInterval(samplerIndex, sampleTime);
                float startTime = keyTimes[startFrame];
                float endTime = keyTimes[startFrame + 1];
                if (!"STEP".equalsIgnoreCase(sampler.interpolation()) && !(endTime <= startTime)) {
                    endFrame++;
                    alpha = (sampleTime - startTime) / (endTime - startTime);
                }
            }
        }

        int width = Math.min(componentWidth, sampled.length);
        int startOffset = startFrame * componentWidth;
        int endOffset = endFrame * componentWidth;
        float[] values = sampler.values();
        if (startFrame == endFrame) {
            for (int i = 0; i < width; i++) {
                sampled[i] = frameComponent(values, startOffset + i);
            }
        } else if ("rotation".equals(sampler.targetPath()) && width == 4) {
            Quaternionf result = readQuaternion(values, startOffset)
                    .slerp(readQuaternion(values, endOffset), alpha).normalize();
            sampled[0] = result.x;
            sampled[1] = result.y;
            sampled[2] = result.z;
            sampled[3] = result.w;
        } else {
            for (int i = 0; i < width; i++) {
                sampled[i] = lerp(frameComponent(values, startOffset + i), frameComponent(values, endOffset + i), alpha);
            }
        }
        return width;
    }

    private float frameComponent(float[] values, int index) {
        return index < values.length ? values[index] : 0.0F;
    }

    private Quaternionf readQuaternion(float[] values, int offset) {
        return new Quaternionf(
                frameComponent(values, offset), frameComponent(values, offset + 1),
                frameComponent(values, offset + 2), frameComponent(values, offset + 3)
        ).normalize();
    }

    private NodeTransform interpolate(NodeTransform start, NodeTransform end, float alpha) {
        Quaternionf rotation = new Quaternionf(start.rx(), start.ry(), start.rz(), start.rw()).normalize()
                .slerp(new Quaternionf(end.rx(), end.ry(), end.rz(), end.rw()).normalize(), alpha).normalize();
        return new NodeTransform(
                end.name(),
                lerp(start.tx(), end.tx(), alpha),
                lerp(start.ty(), end.ty(), alpha),
                lerp(start.tz(), end.tz(), alpha),
                rotation.x, rotation.y, rotation.z, rotation.w,
                lerp(start.sx(), end.sx(), alpha),
                lerp(start.sy(), end.sy(), alpha),
                lerp(start.sz(), end.sz(), alpha)
        );
    }

    private float lerp(float start, float end, float alpha) {
        return start + ((end - start) * alpha);
    }

    private float component(float[] values, int width, int index, float fallback) {
        return index < width ? values[index] : fallback;
    }

}
