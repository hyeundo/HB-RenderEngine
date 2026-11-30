package com.yourname.hb3d.render;

import com.yourname.hb3d.asset.MeshPrimitiveData;
import com.yourname.hb3d.asset.NodeTransform;
import com.yourname.hb3d.asset.RuntimeModelAsset;
import com.yourname.hb3d.asset.SkinDefinition;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.yourname.hb3d.render.ExperimentalSkinningSolver.SkinMatrixVariant.*;
import static org.junit.jupiter.api.Assertions.*;

class ExperimentalSkinningContextTest {
    @Test
    void sharesMatricesOnlyWhenTheirInputsMatch() {
        var skin = new SkinDefinition(0, "skin", null, List.of("joint"), List.of());
        var asset = new RuntimeModelAsset(
                "model", null, List.of(), Map.of(), List.of("joint"), Map.of(), Map.of(),
                Map.of(0, skin), Map.of(), Map.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), null, "{}");
        var first = primitive("first", "mesh_a");
        var sameNode = primitive("second", "mesh_a");
        var otherNode = primitive("third", "mesh_b");
        var pose = Map.of("mesh_b", translatedNode("mesh_b", 2.0F));
        var solver = new ExperimentalSkinningSolver();
        var context = new ExperimentalSkinningContext(asset, pose, new HashMap<>(), new HashMap<>(), solver);

        var rootless = context.resolveSkinMatrices(first, ROOTLESS_WORLD_MESH_COMP);
        assertSame(rootless, context.resolveSkinMatrices(otherNode, true));
        assertSame(context.resolveSkinMatrices(first, WORLD_SPACE), context.resolveSkinMatrices(otherNode, WORLD_SPACE));

        for (var variant : List.of(MESH_SPACE, WORLD_MESH_COMP, WORLD_MESH_COMP_ALIGNED)) {
            var matrices = context.resolveSkinMatrices(first, variant);
            assertSame(matrices, context.resolveSkinMatrices(sameNode, variant));
            assertNotEquals(matrices, context.resolveSkinMatrices(otherNode, variant));
        }

        var nextPose = new ExperimentalSkinningContext(
                asset, Map.of("joint", translatedNode("joint", 3.0F)), new HashMap<>(), new HashMap<>(), solver);
        assertEquals(0.0F, rootless.getFirst().m30());
        assertEquals(3.0F, nextPose.resolveSkinMatrices(first, ROOTLESS_WORLD_MESH_COMP).getFirst().m30());
    }

    private static MeshPrimitiveData primitive(String name, String node) {
        return new MeshPrimitiveData(name, node, 0, new float[0], new float[0], new float[0], new int[0],
                new float[0], new int[0], -1, 4, 0, null);
    }

    private static NodeTransform translatedNode(String name, float x) {
        return new NodeTransform(name, x, 0, 0, 0, 0, 0, 1, 1, 1, 1);
    }
}
