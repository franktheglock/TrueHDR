package com.truehdr.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.truehdr.config.HdrConfig;
import com.truehdr.mixin.RenderTypeInvoker;
import com.truehdr.mixin.ScreenEffectRendererInvoker;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Draws the first-person "player is on fire" overlay as HDR light.
 *
 * Vanilla draws it in GameRenderer.render3dHud, after the level (and any Iris final pass) is done, with a
 * plain sRGB shader. Over a native linear Rec.2020 scene (1.0 == 100 nits) that caps flames at 100 nits;
 * over an sRGB scene they can never exceed SDR white. This replaces that draw with an emissive shader and
 * targets either the linear main target directly, or (sRGB scene) an RGBA16F layer that the HDR composite
 * adds between the scene and the GUI.
 */
public final class HdrScreenFire {
    private static final Logger LOGGER = LoggerFactory.getLogger("TrueHDR");
    private static final HdrScreenFire INSTANCE = new HdrScreenFire();
    private static final Vector4fc CLEAR_TRANSPARENT = new Vector4f(0.0f, 0.0f, 0.0f, 0.0f);

    /** Where the flames go this frame; OFF leaves vanilla's draw untouched. */
    private enum Target { OFF, LINEAR_SCENE, LAYER }

    // MainTarget reports RGBA8 to RenderPearl even where MixinGlDevice backs it with RGBA16F
    private static final RenderPipeline SCENE_PIPELINE = pipeline("screen_fire_scene", GpuFormat.RGBA8_UNORM);
    private static final RenderPipeline LAYER_PIPELINE = pipeline("screen_fire_layer", GpuFormat.RGBA16_FLOAT);

    private final Map<Identifier, RenderType> sceneTypes = new HashMap<>();
    private final Map<Identifier, RenderType> layerTypes = new HashMap<>();
    private final SubmitNodeStorage storage = new SubmitNodeStorage();

    private TextureAtlasSprite pendingSprite = null;
    private Target drawing = Target.OFF;
    private boolean failed = false;

    private GpuTexture layerTex = null;
    private GpuTextureView layerView = null;
    private boolean layerDrawnThisFrame = false;

    private HdrScreenFire() {}

    public static HdrScreenFire get() {
        return INSTANCE;
    }

    private static RenderPipeline pipeline(String name, GpuFormat format) {
        return RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("truehdr", "pipeline/" + name))
                .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                .withVertexShader(Identifier.fromNamespaceAndPath("truehdr", "core/screen_fire"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("truehdr", "core/screen_fire"))
                .withColorTargetState(new ColorTargetState(
                        Optional.of(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA), format, ColorTargetState.WRITE_ALL))
                .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .build();
    }

    private static Target chooseTarget() {
        VulkanHdrPipeline vk = VulkanHdrPipeline.get();
        if (vk.isVulkanActive()) {
            // F8 off must reproduce the vanilla SDR frame exactly
            return (vk.isHdr10SwapchainActive() && HdrConfig.get().enabled) ? Target.LAYER : Target.OFF;
        }
        HdrPipeline gl = HdrPipeline.get();
        if (gl.rendersLinearRec2020Scene()) return Target.LINEAR_SCENE;
        return gl.isHdrEffectivelyActive() ? Target.LAYER : Target.OFF;
    }

    public void onFrameBegin() {
        pendingSprite = null;
        layerDrawnThisFrame = false;
    }

    /** Called in place of vanilla's fire submit. Returns false when vanilla should draw it. */
    public boolean defer(TextureAtlasSprite sprite) {
        if (failed || chooseTarget() == Target.OFF) return false;
        pendingSprite = sprite;
        return true;
    }

    /** Render type override for the one submit issued from {@link #drawPending}. */
    public RenderType overrideRenderType(Identifier atlas, RenderType vanilla) {
        return switch (drawing) {
            case OFF -> vanilla;
            case LINEAR_SCENE -> sceneTypes.computeIfAbsent(atlas, id -> renderType("truehdr_screen_fire_scene", SCENE_PIPELINE, id));
            case LAYER -> layerTypes.computeIfAbsent(atlas, id -> renderType("truehdr_screen_fire_layer", LAYER_PIPELINE, id));
        };
    }

    private static RenderType renderType(String name, RenderPipeline pipeline, Identifier atlas) {
        return RenderTypeInvoker.truehdr$create(name,
                RenderSetup.builder(pipeline).withTexture("Sampler0", atlas).createRenderSetup());
    }

    /** Draws the deferred overlay; runs at the end of render3dHud while its projection is still bound. */
    public void drawPending(GameRenderer gameRenderer) {
        TextureAtlasSprite sprite = pendingSprite;
        pendingSprite = null;
        if (sprite == null) return;

        Target target = chooseTarget();
        if (target == Target.OFF) return;
        try {
            GpuTextureView mainView = gameRenderer.mainRenderTarget().getColorTextureView();
            GpuTextureView view = mainView;
            Optional<Vector4fc> clear = Optional.empty();
            if (target == Target.LAYER) {
                ensureLayer(mainView.getWidth(0), mainView.getHeight(0));
                view = layerView;
                clear = Optional.of(CLEAR_TRANSPARENT);
            }

            drawing = target;
            try {
                ScreenEffectRendererInvoker.truehdr$submitFire(new PoseStack(), storage, sprite);
            } finally {
                drawing = Target.OFF;
            }

            try (FeatureRenderDispatcher.PreparedFrame frame = gameRenderer.featureRenderDispatcher().prepareFrame(storage);
                 RenderPass pass = RenderSystem.getDevice().createCommandEncoder()
                         .createRenderPass(() -> "TrueHDR_ScreenFire", view, clear)) {
                RenderSystem.bindDefaultUniforms(pass);
                FeatureRenderDispatcher.renderAllFeatures(pass, frame);
            }
            layerDrawnThisFrame = (target == Target.LAYER);
        } catch (RuntimeException e) {
            failed = true; // From the next frame on, vanilla draws its SDR overlay again
            LOGGER.error("[TrueHDR] HDR screen fire failed; using the vanilla overlay", e);
        }
    }

    /** Premultiplied linear Rec.2020 (1.0 == 100 nits) flames to add over this frame's scene, or null. */
    public GpuTextureView layerForComposite() {
        return layerDrawnThisFrame ? layerView : null;
    }

    private void ensureLayer(int w, int h) {
        if (layerTex != null && layerTex.getWidth(0) == w && layerTex.getHeight(0) == h) return;
        close();
        GpuDevice device = RenderSystem.getDevice();
        layerTex = device.createTexture("TrueHDR_ScreenFire",
                GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                GpuFormat.RGBA16_FLOAT, w, h, 1, 1);
        layerView = device.createTextureView(layerTex);
    }

    public void close() {
        layerDrawnThisFrame = false;
        if (layerView != null) { layerView.close(); layerView = null; }
        if (layerTex != null) { layerTex.close(); layerTex = null; }
    }
}
