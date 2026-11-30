package com.yourname.hb3d.render;

import com.yourname.hb3d.asset.MeshPrimitiveData;
import com.yourname.hb3d.asset.MaterialData;
import com.yourname.hb3d.render.GpuSkinnedModelRenderer.IrisAttributeLayout;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.util.Identifier;
import java.util.Optional;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

final class GpuSkinnedPrimitive implements AutoCloseable {
    private final MeshPrimitiveData source;
    private final Identifier textureId;
    private final Optional<Identifier> normalTextureId;
    private final MaterialData material;
    private final int vao;
    private final int vertexBuffer;
    private final int indexBuffer;
    private final int indexCount;
    private final int vertexCount;
    private final int skinnedVertexBuffer;
    private final Map<IrisAttributeLayout, Integer> irisVaos = new HashMap<>();

    GpuSkinnedPrimitive(
            MeshPrimitiveData source,
            Identifier textureId,
            Optional<Identifier> normalTextureId,
            MaterialData material,
            int vao,
            int vertexBuffer,
            int indexBuffer,
            int indexCount,
            int vertexCount,
            int skinnedVertexBuffer
    ) {
        this.source = source;
        this.textureId = textureId;
        this.normalTextureId = normalTextureId;
        this.material = material;
        this.vao = vao;
        this.vertexBuffer = vertexBuffer;
        this.indexBuffer = indexBuffer;
        this.indexCount = indexCount;
        this.vertexCount = vertexCount;
        this.skinnedVertexBuffer = skinnedVertexBuffer;
    }

    MeshPrimitiveData source() {
        return source;
    }

    Identifier textureId() {
        return textureId;
    }

    Optional<Identifier> normalTextureId() {
        return normalTextureId;
    }

    MaterialData material() {
        return material;
    }

    int vao() {
        return vao;
    }

    int indexCount() {
        return indexCount;
    }

    int vertexCount() {
        return vertexCount;
    }

    int vertexBuffer() {
        return vertexBuffer;
    }

    int indexBuffer() {
        return indexBuffer;
    }

    int skinnedVertexBuffer() {
        return skinnedVertexBuffer;
    }

    void bindIrisVao(IrisAttributeLayout layout, int vertexStride) {
        Integer cached = irisVaos.get(layout);
        if (cached != null) {
            GL30.glBindVertexArray(cached);
            return;
        }

        int irisVao = GL30.glGenVertexArrays();
        try {
            GL30.glBindVertexArray(irisVao);
            int skinnedStride = 10 * Float.BYTES;
            bindFloatAttribute(layout.position(), skinnedVertexBuffer, 3, skinnedStride, 0L);
            bindFloatAttribute(layout.normal(), skinnedVertexBuffer, 3, skinnedStride, 3L * Float.BYTES);
            bindFloatAttribute(layout.uv0(), vertexBuffer, 2, vertexStride, 6L * Float.BYTES);
            disableAttributeArray(layout.midTexCoord());
            disableAttributeArray(layout.color());
            bindFloatAttribute(layout.tangent(), skinnedVertexBuffer, 4, skinnedStride, 6L * Float.BYTES);
            disableAttributeArray(layout.uv1());
            disableAttributeArray(layout.uv2());
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
            irisVaos.put(layout, irisVao);
        } catch (RuntimeException exception) {
            GL30.glDeleteVertexArrays(irisVao);
            throw exception;
        }
    }

    private static void bindFloatAttribute(int location, int buffer, int size, int stride, long offset) {
        if (location < 0) return;
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer);
        GL20.glEnableVertexAttribArray(location);
        GL20.glVertexAttribPointer(location, size, GL11.GL_FLOAT, false, stride, offset);
    }

    private static void disableAttributeArray(int location) {
        if (location >= 0) GL20.glDisableVertexAttribArray(location);
    }

    @Override
    public void close() {
        GL30.glDeleteVertexArrays(vao);
        irisVaos.values().forEach(GL30::glDeleteVertexArrays);
        irisVaos.clear();
        GL15.glDeleteBuffers(vertexBuffer);
        GL15.glDeleteBuffers(indexBuffer);
        GL15.glDeleteBuffers(skinnedVertexBuffer);
    }
}
