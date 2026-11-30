package com.yourname.hb3d.asset;

/** Decoded attributes are owned by the asset and shared as read-only arrays. */
public record MeshPrimitiveData(
        String name,
        String nodeName,
        int skinIndex,
        float[] positions,
        float[] texCoords,
        float[] normals,
        int[] joints,
        float[] weights,
        int[] indices,
        int materialIndex,
        int mode,
        int vertexCount,
        MeshBounds bounds
) {
    public boolean hasTexCoords() {
        return texCoords != null && texCoords.length != 0;
    }
}
