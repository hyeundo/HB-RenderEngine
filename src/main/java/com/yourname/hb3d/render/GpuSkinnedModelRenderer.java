package com.yourname.hb3d.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.yourname.hb3d.Hb3dMod;
import com.yourname.hb3d.asset.MeshPrimitiveData;
import com.yourname.hb3d.asset.MaterialData;
import com.yourname.hb3d.asset.NodeTransform;
import com.yourname.hb3d.asset.RuntimeModelAsset;
import com.yourname.hb3d.runtime.VisualInstance;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import java.util.Optional;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.ShaderProgram;
import net.minecraft.client.gl.ShaderProgramKeys;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.util.Identifier;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

public final class GpuSkinnedModelRenderer {
    private static final GpuSkinnedModelRenderer INSTANCE = new GpuSkinnedModelRenderer();
    private static final int VERTEX_FLOATS = 20;
    private static final int VERTEX_STRIDE = VERTEX_FLOATS * Float.BYTES;

    private final Map<String, GpuModel> models = new ConcurrentHashMap<>();
    private final Map<ShaderProgram, Map<Integer, IrisProgramBindings>> irisProgramBindings = new WeakHashMap<>();
    private final GpuSkinningShader shader = new GpuSkinningShader();
    private final GpuTransformSkinningShader irisSkinningShader = new GpuTransformSkinningShader();
    private final SkeletonPoseCalculator poseCalculator = new SkeletonPoseCalculator();
    private final ExperimentalSkinningSolver skinningSolver = new ExperimentalSkinningSolver();
    private boolean disabled;
    private boolean failureLogged;

    public static GpuSkinnedModelRenderer getInstance() {
        return INSTANCE;
    }

    public void warmUp() {
        RenderSystem.assertOnRenderThread();
        if (IrisCompatibility.isShaderPackInUse()) {
            if (!irisSkinningShader.ensureInitialized()) {
                disabled = true;
            }
            return;
        }
        if (!shader.ensureInitialized()) {
            disabled = true;
        }
    }

    public boolean render(
            RuntimeModelAsset asset,
            VisualInstance instance,
            Matrix4f modelView,
            Matrix4f projection,
            float interpolationAlpha,
            int packedLight
    ) {
        return render(asset, instance, modelView, projection, interpolationAlpha, () -> packedLight);
    }

    boolean render(
            RuntimeModelAsset asset,
            VisualInstance instance,
            Matrix4f modelView,
            Matrix4f projection,
            float interpolationAlpha,
            IntSupplier packedLight
    ) {
        RenderSystem.assertOnRenderThread();
        boolean irisShaderPack = IrisCompatibility.isShaderPackInUse();
        if (irisShaderPack) {
            return renderThroughIris(asset, instance, modelView, projection, interpolationAlpha, packedLight);
        }
        if (disabled || !shader.ensureInitialized()) {
            disabled = true;
            return false;
        }

        try {
            GpuModel model = models.computeIfAbsent(assetKey(asset), ignored -> uploadModel(asset));
            if (!model.renderable()) {
                return false;
            }

            Map<String, NodeTransform> poseOverrides = poseCalculator.renderLocalPoses(asset, instance, interpolationAlpha);
            ExperimentalSkinningContext skinningContext = new ExperimentalSkinningContext(
                    asset,
                    poseOverrides,
                    new HashMap<>(),
                    new HashMap<>(),
                    skinningSolver
            );
            NodeGlobalTransformCache globalTransforms = new NodeGlobalTransformCache(
                    asset,
                    nodeName -> poseOverrides.getOrDefault(
                            nodeName,
                            asset.nodeTransform(nodeName).orElse(NodeTransform.identity(nodeName)))
            );
            Recenter recenter = resolveRecenter(asset, globalTransforms);
            shader.bind(modelView, projection, recenter.x(), recenter.y(), recenter.z());

            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(true);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableCull();
            GL13.glActiveTexture(GL13.GL_TEXTURE0);

            for (GpuSkinnedPrimitive gpuPrimitive : model.primitives()) {
                MeshPrimitiveData primitive = gpuPrimitive.source();
                List<Matrix4f> boneMatrices = isSkinned(primitive)
                        ? skinningContext.resolveSkinMatrices(
                                primitive,
                                ExperimentalSkinningSolver.SkinMatrixVariant.ROOTLESS_WORLD_MESH_COMP
                        )
                        : List.of();
                if (boneMatrices.size() > GpuSkinningShader.MAX_BONES) {
                    throw new IllegalStateException("Model " + asset.modelId() + " uses " + boneMatrices.size()
                            + " bones; GPU limit is " + GpuSkinningShader.MAX_BONES);
                }

                shader.bindPrimitive(globalTransforms.globalTransform(primitive.nodeName()), boneMatrices);
                shader.bindNormalMapped(gpuPrimitive.normalTextureId().isPresent());
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
                MinecraftClient.getInstance().getTextureManager().getTexture(gpuPrimitive.textureId()).bindTexture();
                if (gpuPrimitive.normalTextureId().isPresent()) {
                    GL13.glActiveTexture(GL13.GL_TEXTURE1);
                    MinecraftClient.getInstance().getTextureManager()
                            .getTexture(gpuPrimitive.normalTextureId().get()).bindTexture();
                    GL13.glActiveTexture(GL13.GL_TEXTURE0);
                }
                GL30.glBindVertexArray(gpuPrimitive.vao());
                GL11.glDrawElements(GL11.GL_TRIANGLES, gpuPrimitive.indexCount(), GL11.GL_UNSIGNED_INT, 0L);
            }

            GL30.glBindVertexArray(0);
            shader.unbind();
            RenderSystem.enableCull();
            return true;
        } catch (RuntimeException exception) {
            GL30.glBindVertexArray(0);
            shader.unbind();
            RenderSystem.enableCull();
            disabled = true;
            if (!failureLogged) {
                failureLogged = true;
                Hb3dMod.LOGGER.error("GPU skinning failed; falling back to CPU rendering", exception);
            }
            return false;
        }
    }

    public void invalidate() {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(this::invalidate);
            return;
        }
        models.values().forEach(GpuModel::close);
        models.clear();
        irisProgramBindings.clear();
        shader.close();
        irisSkinningShader.close();
        disabled = false;
        failureLogged = false;
    }

    private GpuModel uploadModel(RuntimeModelAsset asset) {
        List<GpuSkinnedPrimitive> primitives = new ArrayList<>();
        for (MeshPrimitiveData primitive : asset.meshPrimitives()) {
            if (primitive.mode() != 4 || primitive.positions().length == 0 || primitive.texCoords().length == 0) {
                continue;
            }
            Identifier textureId = Hb3dEmbeddedTextureCache.getInstance()
                    .prepareEmbeddedBaseColorTexture(asset, primitive)
                    .orElse(null);
            if (textureId == null) {
                continue;
            }
            MaterialData material = primitive.materialIndex() >= 0 && primitive.materialIndex() < asset.materials().size()
                    ? asset.materials().get(primitive.materialIndex())
                    : new MaterialData("default", -1, "OPAQUE", 0.5F, false, -1, -1, -1);
            primitives.add(uploadPrimitive(primitive, textureId, Optional.empty(), material));
        }
        Hb3dMod.LOGGER.info("Uploaded GPU model {} once: primitives={} vertices={}",
                asset.modelId(), primitives.size(), asset.meshSummary().totalVertexCount());
        long normalMappedPrimitives = primitives.stream()
                .filter(primitive -> primitive.normalTextureId().isPresent())
                .count();
        long uniqueNormalTextures = primitives.stream()
                .flatMap(primitive -> primitive.normalTextureId().stream())
                .distinct()
                .count();
        Hb3dMod.LOGGER.info("HB_Renderengine normal maps: model={} mappedPrimitives={} uniqueTextures={}",
                asset.modelId(), normalMappedPrimitives, uniqueNormalTextures);
        // Keep the order of first material-pass use and the original order within each pass.
        Map<MaterialPass, List<GpuSkinnedPrimitive>> irisBatches = new LinkedHashMap<>();
        for (GpuSkinnedPrimitive primitive : primitives) {
            irisBatches.computeIfAbsent(materialPass(primitive.material()), ignored -> new ArrayList<>()).add(primitive);
        }
        return new GpuModel(
                List.copyOf(primitives),
                irisBatches,
                Optional.empty(),
                Optional.empty());
    }

    private GpuSkinnedPrimitive uploadPrimitive(
            MeshPrimitiveData primitive,
            Identifier textureId,
            Optional<Identifier> normalTextureId,
            MaterialData material
    ) {
        int vertexCount = primitive.vertexCount();
        float[] normals = primitive.normals().length >= vertexCount * 3
                ? primitive.normals()
                : StaticMeshBuilder.generateSmoothNormals(primitive.positions(), primitive.indices());
        float[] tangents = generateTangents(primitive, normals);
        FloatBuffer vertices = BufferUtils.createFloatBuffer(vertexCount * VERTEX_FLOATS);
        boolean skinned = isSkinned(primitive);
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            put3(vertices, primitive.positions(), vertex * 3, 0.0F, 0.0F, 0.0F);
            put3(vertices, normals, vertex * 3, 0.0F, 1.0F, 0.0F);
            put2(vertices, primitive.texCoords(), vertex * 2, 0.0F, 0.0F);
            int tangentBase = vertex * 4;
            vertices.put(tangents[tangentBase]);
            vertices.put(tangents[tangentBase + 1]);
            vertices.put(tangents[tangentBase + 2]);
            vertices.put(tangents[tangentBase + 3]);
            int skinBase = vertex * 4;
            for (int component = 0; component < 4; component++) {
                int index = skinBase + component;
                vertices.put(skinned && index < primitive.joints().length ? primitive.joints()[index] : 0.0F);
            }
            for (int component = 0; component < 4; component++) {
                int index = skinBase + component;
                float fallback = component == 0 ? 1.0F : 0.0F;
                vertices.put(skinned && index < primitive.weights().length ? primitive.weights()[index] : fallback);
            }
        }
        vertices.flip();

        int indexCount = primitive.indices().length == 0 ? vertexCount : primitive.indices().length;
        IntBuffer indices = BufferUtils.createIntBuffer(indexCount);
        if (primitive.indices().length == 0) {
            for (int i = 0; i < vertexCount; i++) {
                indices.put(i);
            }
        } else {
            indices.put(primitive.indices());
        }
        indices.flip();

        int vao = GL30.glGenVertexArrays();
        int vbo = GL15.glGenBuffers();
        int ebo = GL15.glGenBuffers();
        int skinnedVbo = GL15.glGenBuffers();
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vertices, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, indices, GL15.GL_STATIC_DRAW);
        attribute(0, 3, 0);
        attribute(1, 3, 3 * Float.BYTES);
        attribute(2, 2, 6 * Float.BYTES);
        attribute(3, 4, 12 * Float.BYTES);
        attribute(4, 4, 16 * Float.BYTES);
        attribute(5, 4, 8 * Float.BYTES);
        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, skinnedVbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) vertexCount * 10L * Float.BYTES, GL15.GL_STREAM_DRAW);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        return new GpuSkinnedPrimitive(primitive, textureId, normalTextureId, material, vao, vbo, ebo, indexCount,
                vertexCount, skinnedVbo);
    }

    private boolean renderThroughIris(
            RuntimeModelAsset asset,
            VisualInstance instance,
            Matrix4f modelView,
            Matrix4f projection,
            float interpolationAlpha,
            IntSupplier packedLight
    ) {
        if (disabled || !irisSkinningShader.ensureInitialized()) {
            return false;
        }
        try {
            GpuModel model = models.computeIfAbsent(assetKey(asset), ignored -> uploadModel(asset));
            if (!model.renderable()) return false;

            if (model.needsSkinning(instance, interpolationAlpha)) {
                Map<String, NodeTransform> poseOverrides = poseCalculator.renderLocalPoses(asset, instance, interpolationAlpha);
                ExperimentalSkinningContext skinningContext = new ExperimentalSkinningContext(
                        asset, poseOverrides, new HashMap<>(), new HashMap<>(), skinningSolver);
                NodeGlobalTransformCache globalTransforms = new NodeGlobalTransformCache(
                        asset,
                        nodeName -> poseOverrides.getOrDefault(
                                nodeName,
                                asset.nodeTransform(nodeName).orElse(NodeTransform.identity(nodeName)))
                );
                Recenter recenter = resolveRecenter(asset, globalTransforms);

                irisSkinningShader.begin();
                GL11.glEnable(GL30.GL_RASTERIZER_DISCARD);
                for (GpuSkinnedPrimitive gpuPrimitive : model.primitives()) {
                    MeshPrimitiveData primitive = gpuPrimitive.source();
                    List<Matrix4f> boneMatrices = isSkinned(primitive)
                            ? skinningContext.resolveSkinMatrices(
                                    primitive,
                                    ExperimentalSkinningSolver.SkinMatrixVariant.ROOTLESS_WORLD_MESH_COMP)
                            : List.of();
                    if (boneMatrices.size() > GpuSkinningShader.MAX_BONES) {
                        throw new IllegalStateException("Model uses more than " + GpuSkinningShader.MAX_BONES + " bones");
                    }
                    transformPrimitive(gpuPrimitive, globalTransforms.globalTransform(primitive.nodeName()), boneMatrices,
                            recenter.x(), recenter.y(), recenter.z());
                }
                GL11.glDisable(GL30.GL_RASTERIZER_DISCARD);
                irisSkinningShader.unbind();
                model.markSkinned(instance, interpolationAlpha);
            }
            drawPrimitivesThroughIris(model, modelView, projection, packedLight.getAsInt());
            GL30.glBindVertexArray(0);
            return true;
        } catch (RuntimeException exception) {
            GL30.glBindVertexArray(0);
            GL11.glDisable(GL30.GL_RASTERIZER_DISCARD);
            irisSkinningShader.unbind();
            if (!failureLogged) {
                failureLogged = true;
                Hb3dMod.LOGGER.error("Iris GPU skinning failed; falling back to CPU rendering", exception);
            }
            return false;
        }
    }

    private void transformPrimitive(
            GpuSkinnedPrimitive primitive,
            Matrix4f primitiveTransform,
            List<Matrix4f> boneMatrices,
            float centerX,
            float minY,
            float centerZ
    ) {
        irisSkinningShader.bind(primitiveTransform, boneMatrices, centerX, minY, centerZ);
        GL30.glBindVertexArray(primitive.vao());
        GL30.glBindBufferBase(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 0, primitive.skinnedVertexBuffer());
        GL30.glBeginTransformFeedback(GL11.GL_POINTS);
        GL11.glDrawArrays(GL11.GL_POINTS, 0, primitive.vertexCount());
        GL30.glEndTransformFeedback();
        GL30.glBindBufferBase(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 0, 0);
    }

    private void drawPrimitivesThroughIris(
            GpuModel model,
            Matrix4f modelView,
            Matrix4f projection,
            int packedLight
    ) {
        for (var batch : model.irisBatches.entrySet()) {
            drawIrisBatch(batch.getValue(), batch.getKey(), model, modelView, projection, packedLight);
        }
    }

    private void drawIrisBatch(
            List<GpuSkinnedPrimitive> primitives,
            MaterialPass pass,
            GpuModel model,
            Matrix4f modelView,
            Matrix4f projection,
            int packedLight
    ) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.gameRenderer.getLightmapTextureManager().enable();
        client.gameRenderer.getOverlayTexture().setupOverlayColor();
        ShaderProgram irisShader = null;
        Map<Integer, Integer> savedAuxiliaryTextures = new LinkedHashMap<>();
        try {
            RenderSystem.setShaderTexture(0, primitives.getFirst().textureId());
            RenderSystem.setShader(pass.shader());
            irisShader = RenderSystem.getShader();
            if (irisShader == null) throw new IllegalStateException("Iris entity shader is unavailable");
            irisShader.initializeUniforms(VertexFormat.DrawMode.TRIANGLES, modelView, projection, client.getWindow());
            irisShader.bind();
            int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            if (program == 0) throw new IllegalStateException("Iris did not bind an active GL program");
            // Use the shader owner as well as its GL name, which can be recycled after a pack change.
            IrisProgramBindings bindings = irisProgramBindings
                    .computeIfAbsent(irisShader, ignored -> new HashMap<>())
                    .computeIfAbsent(program, this::resolveIrisProgramBindings);
            IrisAttributeLayout layout = bindings.attributes();
            int normalUnit = samplerUnit(program, bindings.normalSampler());
            int specularUnit = samplerUnit(program, bindings.specularSampler());
            captureSamplerTexture(normalUnit, savedAuxiliaryTextures);
            captureSamplerTexture(specularUnit, savedAuxiliaryTextures);

            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(true);
            if (pass.blended()) {
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
            } else {
                RenderSystem.disableBlend();
            }
            if (pass.cull()) RenderSystem.enableCull(); else RenderSystem.disableCull();
            GL13.glActiveTexture(GL13.GL_TEXTURE0);

            for (GpuSkinnedPrimitive primitive : primitives) {
                // Iris observes diffuse texture binds and installs the PBR textures associated
                // with that diffuse texture. Bind our embedded GLB material textures afterwards,
                // otherwise that callback immediately replaces them with Iris' default maps.
                client.getTextureManager().getTexture(primitive.textureId()).bindTexture();
                bindAuxiliarySampler(normalUnit,
                        primitive.normalTextureId().or(() -> model.normalTextureId()));
                bindAuxiliarySampler(specularUnit, model.specularTextureId());
                primitive.bindIrisVao(layout, VERTEX_STRIDE);
                // GLB material images are standalone textures rather than atlas sprites, so their
                // UV rectangle midpoint is always (0.5, 0.5). Shader packs use this value for PBR/POM.
                bindConstantFloat(layout.midTexCoord(), 0.5F, 0.5F, 0.0F, 1.0F);
                bindConstantFloat(layout.color(), 1.0F, 1.0F, 1.0F, 1.0F);
                bindConstantInt(layout.uv1(), 0, 10);
                bindConstantInt(layout.uv2(), packedLight & 0xFFFF, (packedLight >>> 16) & 0xFFFF);
                GL11.glDrawElements(GL11.GL_TRIANGLES, primitive.indexCount(), GL11.GL_UNSIGNED_INT, 0L);
            }
        } finally {
            GL30.glBindVertexArray(0);
            restoreSamplerTextures(savedAuxiliaryTextures);
            if (irisShader != null) irisShader.unbind();
            client.gameRenderer.getOverlayTexture().teardownOverlayColor();
            RenderSystem.enableCull();
            RenderSystem.enableBlend();
            RenderSystem.depthMask(true);
        }
    }

    private int samplerUnit(int program, int location) {
        if (location < 0) return -1;
        int unit = GL20.glGetUniformi(program, location);
        return unit > 0 && unit < 32 ? unit : -1;
    }

    private void captureSamplerTexture(int unit, Map<Integer, Integer> savedTextures) {
        if (unit < 0 || savedTextures.containsKey(unit)) return;
        int previousActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        savedTextures.put(unit, GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D));
        GL13.glActiveTexture(previousActiveTexture);
    }

    private void restoreSamplerTextures(Map<Integer, Integer> savedTextures) {
        int previousActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        for (var saved : savedTextures.entrySet()) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + saved.getKey());
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, saved.getValue());
        }
        GL13.glActiveTexture(previousActiveTexture);
    }

    private void bindAuxiliarySampler(int unit, Optional<Identifier> textureId) {
        if (unit < 0 || textureId.isEmpty()) return;
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        MinecraftClient.getInstance().getTextureManager().getTexture(textureId.get()).bindTexture();
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }

    private MaterialPass materialPass(MaterialData material) {
        String alphaMode = material.alphaMode().toUpperCase(java.util.Locale.ROOT);
        return switch (alphaMode) {
            case "MASK" -> new MaterialPass(
                    material.doubleSided()
                            ? ShaderProgramKeys.RENDERTYPE_ENTITY_CUTOUT_NO_CULL
                            : ShaderProgramKeys.RENDERTYPE_ENTITY_CUTOUT,
                    false,
                    !material.doubleSided());
            case "BLEND" -> new MaterialPass(
                    ShaderProgramKeys.RENDERTYPE_ENTITY_TRANSLUCENT,
                    true,
                    !material.doubleSided());
            default -> new MaterialPass(ShaderProgramKeys.RENDERTYPE_ENTITY_SOLID, false, !material.doubleSided());
        };
    }

    private void bindConstantFloat(int location, float x, float y, float z, float w) {
        if (location < 0) return;
        GL20.glVertexAttrib4f(location, x, y, z, w);
    }

    private void bindConstantInt(int location, int x, int y) {
        if (location < 0) return;
        GL30.glVertexAttribI2i(location, x, y);
    }

    private int firstAttribute(int program, String[] names) {
        for (String name : names) {
            int location = GL20.glGetAttribLocation(program, name);
            if (location >= 0) return location;
        }
        return -1;
    }

    private IrisProgramBindings resolveIrisProgramBindings(int program) {
        // Minecraft binds the entity vertex format to these locations before link.
        // Shader-pack preprocessors are free to rename the GLSL inputs, so names are only a fast-path.
        IrisAttributeLayout attributes = new IrisAttributeLayout(
                attributeOrDefault(program, new String[]{"Position", "vaPosition"}, 0),
                attributeOrDefault(program, new String[]{"Normal", "vaNormal"}, 5),
                attributeOrDefault(program, new String[]{"UV0", "vaUV0"}, 2),
                firstAttribute(program, new String[]{"mc_midTexCoord"}),
                attributeOrDefault(program, new String[]{"Color", "vaColor"}, 1),
                firstAttribute(program, new String[]{"at_tangent"}),
                attributeOrDefault(program, new String[]{"UV1", "vaUV1"}, 3),
                attributeOrDefault(program, new String[]{"UV2", "vaUV2"}, 4)
        );
        return new IrisProgramBindings(attributes, GL20.glGetUniformLocation(program, "normals"),
                GL20.glGetUniformLocation(program, "specular"));
    }

    private int attributeOrDefault(int program, String[] names, int fallbackLocation) {
        int location = firstAttribute(program, names);
        return location >= 0 ? location : fallbackLocation;
    }

    private void attribute(int location, int size, long offset) {
        GL20.glVertexAttribPointer(location, size, GL11.GL_FLOAT, false, VERTEX_STRIDE, offset);
        GL20.glEnableVertexAttribArray(location);
    }

    private Matrix4f toMatrix(NodeTransform transform) {
        return new Matrix4f()
                .translation(transform.tx(), transform.ty(), transform.tz())
                .rotate(new Quaternionf(transform.rx(), transform.ry(), transform.rz(), transform.rw()))
                .scale(transform.sx(), transform.sy(), transform.sz());
    }

    private boolean isSkinned(MeshPrimitiveData primitive) {
        return primitive.skinIndex() >= 0 && primitive.joints().length != 0 && primitive.weights().length != 0;
    }

    private Recenter resolveRecenter(RuntimeModelAsset asset, NodeGlobalTransformCache globalTransforms) {
        if (!asset.skins().isEmpty()) {
            var bounds = asset.meshSummary().bounds();
            return new Recenter(bounds.centerX(), bounds.minY(), bounds.centerZ());
        }

        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;
        Vector3f corner = new Vector3f();
        for (MeshPrimitiveData primitive : asset.meshPrimitives()) {
            var bounds = primitive.bounds();
            Matrix4f transform = globalTransforms.globalTransform(primitive.nodeName());
            for (int x = 0; x < 2; x++) {
                for (int y = 0; y < 2; y++) {
                    for (int z = 0; z < 2; z++) {
                        corner.set(
                                x == 0 ? bounds.minX() : bounds.maxX(),
                                y == 0 ? bounds.minY() : bounds.maxY(),
                                z == 0 ? bounds.minZ() : bounds.maxZ()
                        );
                        transform.transformPosition(corner);
                        minX = Math.min(minX, corner.x);
                        minY = Math.min(minY, corner.y);
                        minZ = Math.min(minZ, corner.z);
                        maxX = Math.max(maxX, corner.x);
                        maxY = Math.max(maxY, corner.y);
                        maxZ = Math.max(maxZ, corner.z);
                    }
                }
            }
        }
        if (!Float.isFinite(minX) || !Float.isFinite(minY) || !Float.isFinite(minZ)) {
            return new Recenter(0.0F, 0.0F, 0.0F);
        }
        // Static scenes retain their authored vertical origin. Using the lowest
        // node as a floor anchor is unsafe for backgrounds containing distant
        // helper/shadow geometry, while horizontal centering keeps the debug
        // scene around its spawn point.
        return new Recenter((minX + maxX) * 0.5F, 0.0F, (minZ + maxZ) * 0.5F);
    }

    private String assetKey(RuntimeModelAsset asset) {
        return asset.modelId() + "|" + asset.sourceId();
    }

    private record Recenter(float x, float y, float z) {
    }

    private void put3(FloatBuffer target, float[] values, int offset, float x, float y, float z) {
        target.put(offset < values.length ? values[offset] : x);
        target.put(offset + 1 < values.length ? values[offset + 1] : y);
        target.put(offset + 2 < values.length ? values[offset + 2] : z);
    }

    private void put2(FloatBuffer target, float[] values, int offset, float x, float y) {
        target.put(offset < values.length ? values[offset] : x);
        target.put(offset + 1 < values.length ? values[offset + 1] : y);
    }

    private float[] generateTangents(MeshPrimitiveData primitive, float[] normals) {
        int vertexCount = primitive.vertexCount();
        float[] tanX = new float[vertexCount];
        float[] tanY = new float[vertexCount];
        float[] tanZ = new float[vertexCount];
        float[] bitanX = new float[vertexCount];
        float[] bitanY = new float[vertexCount];
        float[] bitanZ = new float[vertexCount];
        int[] indices = primitive.indices();
        int count = indices.length == 0 ? vertexCount : indices.length;
        for (int i = 0; i + 2 < count; i += 3) {
            int a = indices.length == 0 ? i : indices[i];
            int b = indices.length == 0 ? i + 1 : indices[i + 1];
            int c = indices.length == 0 ? i + 2 : indices[i + 2];
            int ap = a * 3, bp = b * 3, cp = c * 3;
            int au = a * 2, bu = b * 2, cu = c * 2;
            if (cp + 2 >= primitive.positions().length || cu + 1 >= primitive.texCoords().length) continue;
            float e1x = primitive.positions()[bp] - primitive.positions()[ap];
            float e1y = primitive.positions()[bp + 1] - primitive.positions()[ap + 1];
            float e1z = primitive.positions()[bp + 2] - primitive.positions()[ap + 2];
            float e2x = primitive.positions()[cp] - primitive.positions()[ap];
            float e2y = primitive.positions()[cp + 1] - primitive.positions()[ap + 1];
            float e2z = primitive.positions()[cp + 2] - primitive.positions()[ap + 2];
            float du1 = primitive.texCoords()[bu] - primitive.texCoords()[au];
            float dv1 = primitive.texCoords()[bu + 1] - primitive.texCoords()[au + 1];
            float du2 = primitive.texCoords()[cu] - primitive.texCoords()[au];
            float dv2 = primitive.texCoords()[cu + 1] - primitive.texCoords()[au + 1];
            float determinant = du1 * dv2 - du2 * dv1;
            if (Math.abs(determinant) < 0.000001F) continue;
            float r = 1.0F / determinant;
            float tx = (e1x * dv2 - e2x * dv1) * r;
            float ty = (e1y * dv2 - e2y * dv1) * r;
            float tz = (e1z * dv2 - e2z * dv1) * r;
            float bx = (e2x * du1 - e1x * du2) * r;
            float by = (e2y * du1 - e1y * du2) * r;
            float bz = (e2z * du1 - e1z * du2) * r;
            for (int vertex : new int[]{a, b, c}) {
                tanX[vertex] += tx; tanY[vertex] += ty; tanZ[vertex] += tz;
                bitanX[vertex] += bx; bitanY[vertex] += by; bitanZ[vertex] += bz;
            }
        }
        float[] result = new float[vertexCount * 4];
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            float nx = normals[vertex * 3], ny = normals[vertex * 3 + 1], nz = normals[vertex * 3 + 2];
            float dot = nx * tanX[vertex] + ny * tanY[vertex] + nz * tanZ[vertex];
            float tx = tanX[vertex] - nx * dot;
            float ty = tanY[vertex] - ny * dot;
            float tz = tanZ[vertex] - nz * dot;
            float length = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (length < 0.000001F) { tx = 1.0F; ty = 0.0F; tz = 0.0F; }
            else { tx /= length; ty /= length; tz /= length; }
            float cx = ny * tz - nz * ty;
            float cy = nz * tx - nx * tz;
            float cz = nx * ty - ny * tx;
            float handedness = cx * bitanX[vertex] + cy * bitanY[vertex] + cz * bitanZ[vertex] < 0.0F ? -1.0F : 1.0F;
            int base = vertex * 4;
            result[base] = tx;
            result[base + 1] = ty;
            result[base + 2] = tz;
            result[base + 3] = handedness;
        }
        return result;
    }

    private static final class GpuModel implements AutoCloseable {
        private final List<GpuSkinnedPrimitive> primitives;
        private final Map<MaterialPass, List<GpuSkinnedPrimitive>> irisBatches;
        private final Optional<Identifier> normalTextureId;
        private final Optional<Identifier> specularTextureId;
        private long skinningSignature = Long.MIN_VALUE;

        private GpuModel(
                List<GpuSkinnedPrimitive> primitives,
                Map<MaterialPass, List<GpuSkinnedPrimitive>> irisBatches,
                Optional<Identifier> normalTextureId,
                Optional<Identifier> specularTextureId
        ) {
            this.primitives = primitives;
            this.irisBatches = irisBatches;
            this.normalTextureId = normalTextureId;
            this.specularTextureId = specularTextureId;
        }

        List<GpuSkinnedPrimitive> primitives() {
            return primitives;
        }

        Optional<Identifier> normalTextureId() {
            return normalTextureId;
        }

        Optional<Identifier> specularTextureId() {
            return specularTextureId;
        }

        boolean renderable() {
            return !primitives.isEmpty();
        }

        boolean needsSkinning(VisualInstance instance, float interpolationAlpha) {
            return skinningSignature != signature(instance, interpolationAlpha);
        }

        void markSkinned(VisualInstance instance, float interpolationAlpha) {
            skinningSignature = signature(instance, interpolationAlpha);
        }

        private long signature(VisualInstance instance, float interpolationAlpha) {
            long value = instance.entityId();
            value = value * 31L + instance.actionSequence();
            value = value * 31L + Float.floatToIntBits(instance.animationPlayer().getClipTimeSeconds());
            value = value * 31L + Float.floatToIntBits(interpolationAlpha);
            value = value * 31L + instance.animationPlayer().getActiveClip().map(String::hashCode).orElse(0);
            return value;
        }

        @Override
        public void close() {
            primitives.forEach(GpuSkinnedPrimitive::close);
        }
    }

    record IrisAttributeLayout(
            int position,
            int normal,
            int uv0,
            int midTexCoord,
            int color,
            int tangent,
            int uv1,
            int uv2
    ) {
    }

    private record IrisProgramBindings(IrisAttributeLayout attributes, int normalSampler, int specularSampler) {
    }

    private record MaterialPass(net.minecraft.client.gl.ShaderProgramKey shader, boolean blended, boolean cull) {
    }
}
