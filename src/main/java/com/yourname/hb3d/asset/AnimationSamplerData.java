package com.yourname.hb3d.asset;

public record AnimationSamplerData(
        String targetNode,
        String targetPath,
        String interpolation,
        float[] keyTimes,
        float[] values,
        int componentWidth
) {
}
