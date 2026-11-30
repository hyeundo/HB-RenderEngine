package com.yourname.hb3d.animation;

import com.yourname.hb3d.asset.AnimationSamplerData;
import java.util.List;

/** Tracks the last sampled interval of each channel for one playback instance. */
public final class KeyframeCursor {
    private List<AnimationSamplerData> samplers = List.of();
    private int[] intervals = new int[0];

    public void reset() {
        samplers = List.of();
    }

    public void prepare(List<AnimationSamplerData> samplers) {
        if (this.samplers != samplers) {
            this.samplers = samplers;
            intervals = new int[samplers.size()];
        }
    }

    /** Resolves a time between the first and last keys of a track. */
    public int resolveInterval(int samplerIndex, float sampleTime) {
        float[] times = samplers.get(samplerIndex).keyTimes();
        int interval = intervals[samplerIndex];
        // An exact interior key belongs to the preceding interval, including for STEP.
        if (sampleTime > times[interval] && sampleTime <= times[interval + 1]) {
            return interval;
        }

        if (interval + 2 < times.length
                && sampleTime > times[interval + 1] && sampleTime <= times[interval + 2]) {
            interval++;
        } else {
            // Find the first end key at or after the sample time.
            int low = 1;
            int high = times.length - 1;
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (times[mid] < sampleTime) {
                    low = mid + 1;
                } else {
                    high = mid;
                }
            }
            interval = low - 1;
        }
        intervals[samplerIndex] = interval;
        return interval;
    }
}
