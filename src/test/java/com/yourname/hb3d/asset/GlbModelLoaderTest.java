package com.yourname.hb3d.asset;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import net.minecraft.util.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class GlbModelLoaderTest {
    @Test
    void decodesStridedAndNormalizedAttributesIntoSharedArrays() {
        String json = """
                {
                  "asset": {"version": "2.0"},
                  "buffers": [{"byteLength": 60}],
                  "bufferViews": [
                    {"buffer": 0, "byteOffset": 4, "byteLength": 32, "byteStride": 16},
                    {"buffer": 0, "byteOffset": 36, "byteLength": 8},
                    {"buffer": 0, "byteOffset": 44, "byteLength": 4},
                    {"buffer": 0, "byteOffset": 48, "byteLength": 12}
                  ],
                  "accessors": [
                    {"bufferView": 0, "byteOffset": 4, "componentType": 5126, "count": 2, "type": "VEC3"},
                    {"bufferView": 1, "componentType": 5121, "normalized": true, "count": 2, "type": "VEC4"},
                    {"bufferView": 2, "componentType": 5123, "count": 2, "type": "SCALAR"},
                    {"bufferView": 3, "componentType": 5125, "count": 3, "type": "SCALAR"}
                  ],
                  "meshes": [{"primitives": [
                    {"attributes": {"POSITION": 0, "WEIGHTS_0": 1}, "indices": 2},
                    {"attributes": {"POSITION": 0}, "indices": 3}
                  ]}],
                  "nodes": [{"mesh": 0, "name": "first"}, {"mesh": 0, "name": "second"}]
                }
                """;
        ByteBuffer bin = ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN);
        bin.position(8);
        bin.putFloat(1).putFloat(2).putFloat(3);
        bin.position(24);
        bin.putFloat(4).putFloat(5).putFloat(6);
        bin.put(new byte[] {(byte) 255, 0, 0, 0, 0, (byte) 255, 0, 0});
        bin.putShort((short) 0).putShort((short) 60_000);
        bin.putInt(0).putInt(1).putInt(70_000);

        var definition = new ModelDefinition("fixture", Identifier.of("hb3d", "fixture.glb"), 1.0F,
                Map.of(), Map.of(), Map.of(), Map.of(), null, null);
        var primitives = new GlbModelLoader().decode(definition, glb(json, bin.array())).meshPrimitives();

        assertEquals(4, primitives.size());
        var first = primitives.get(0);
        var second = primitives.get(1);
        assertArrayEquals(new float[] {1, 2, 3, 4, 5, 6}, first.positions());
        assertArrayEquals(new float[] {1, 0, 0, 0, 0, 1, 0, 0}, first.weights());
        assertArrayEquals(new int[] {0, 60_000}, first.indices());
        assertArrayEquals(new int[] {0, 1, 70_000}, primitives.get(2).indices());
        assertEquals(0, primitives.get(2).weights().length);
        assertSame(first.positions(), second.positions());
        assertSame(first.indices(), second.indices());
    }

    private static byte[] glb(String json, byte[] bin) {
        String paddedJson = json + " ".repeat((4 - json.length() % 4) % 4);
        byte[] jsonBytes = paddedJson.getBytes(StandardCharsets.UTF_8);
        ByteBuffer file = ByteBuffer.allocate(12 + 8 + jsonBytes.length + 8 + bin.length)
                .order(ByteOrder.LITTLE_ENDIAN);
        file.putInt(0x46546C67).putInt(2).putInt(file.capacity());
        file.putInt(jsonBytes.length).putInt(0x4E4F534A).put(jsonBytes);
        file.putInt(bin.length).putInt(0x004E4942).put(bin);
        return file.array();
    }
}
