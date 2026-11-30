package com.yourname.hb3d.runtime;

import com.yourname.hb3d.asset.NodeTransform;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

public final class NodePoseCache {
    private final Map<String, NodeTransform> poses = new HashMap<>();
    private List<String> deferredNodes = List.of();
    private Function<String, NodeTransform> deferredResolver;
    private Map<String, NodeTransform> cachedSnapshot;

    /** Installs a memoized resolver for a pose that is complete but evaluated on demand. */
    public void resolveLazily(List<String> nodeNames, Function<String, NodeTransform> resolver) {
        deferredNodes = nodeNames;
        deferredResolver = resolver;
        cachedSnapshot = null;
    }

    public void put(String nodeName, NodeTransform transform) {
        poses.put(nodeName, transform);
        cachedSnapshot = null;
    }

    public Optional<NodeTransform> get(String nodeName) {
        NodeTransform transform = poses.get(nodeName);
        if (transform == null && !poses.containsKey(nodeName) && deferredResolver != null) {
            transform = deferredResolver.apply(nodeName);
        }
        return Optional.ofNullable(transform);
    }

    public Map<String, NodeTransform> snapshot() {
        if (cachedSnapshot != null) {
            return cachedSnapshot;
        }
        Map<String, NodeTransform> snapshot = new HashMap<>();
        if (deferredResolver != null) {
            for (String nodeName : deferredNodes) {
                snapshot.put(nodeName, deferredResolver.apply(nodeName));
            }
        }
        snapshot.putAll(poses);
        cachedSnapshot = Collections.unmodifiableMap(snapshot);
        return cachedSnapshot;
    }

    void copyFrom(NodePoseCache source) {
        Map<String, NodeTransform> snapshot = source.snapshot();
        clear();
        poses.putAll(snapshot);
        cachedSnapshot = snapshot;
    }

    public void clear() {
        poses.clear();
        deferredNodes = List.of();
        deferredResolver = null;
        cachedSnapshot = null;
    }
}
