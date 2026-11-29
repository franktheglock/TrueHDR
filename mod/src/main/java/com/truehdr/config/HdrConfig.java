package com.truehdr.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class HdrConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("TrueHDR");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("truehdr.json");
    /** Config file name used before the mod was renamed; migrated once so existing settings survive. */
    private static final Path LEGACY_CONFIG_PATH = CONFIG_PATH.resolveSibling("truehdr1000.json");

    public enum Mode {
        AUTO,
        HDR1000_NATIVE,
        SDR_CALIBRATED
    }

    public enum DebugView {
        OFF,
        HEATMAP,
        GAMUT,
        SPLIT,
        PATTERN
    }

    public boolean enabled = true;
    public float peakNits = 1000.0f;
    public float paperWhiteNits = 203.0f; // ITU-R BT.2408 HDR reference white
    public float uiNits = 220.0f;
    /** Vulkan only: anchor scene and UI white to the Windows SDR white level instead of the two values above. */
    public boolean matchWindowsSdrWhite = true;
    public float sdrHighlightExpansion = 1.15f; // Gentle highlight headroom for vanilla/SDR packs only
    public float ditherStrength = 1.0f;
    public Mode mode = Mode.AUTO;
    public DebugView debugView = DebugView.OFF;

    private static HdrConfig instance;

    public static HdrConfig get() {
        if (instance == null) {
            instance = load();
        }
        return instance;
    }

    public static HdrConfig load() {
        if (!Files.exists(CONFIG_PATH) && Files.exists(LEGACY_CONFIG_PATH)) {
            try {
                Files.move(LEGACY_CONFIG_PATH, CONFIG_PATH);
                LOGGER.info("[TrueHDR] Migrated {} to {}", LEGACY_CONFIG_PATH.getFileName(), CONFIG_PATH.getFileName());
            } catch (IOException e) {
                LOGGER.warn("[TrueHDR] Failed to migrate {}", LEGACY_CONFIG_PATH.getFileName(), e);
            }
        }
        if (Files.exists(CONFIG_PATH)) {
            try {
                String json = Files.readString(CONFIG_PATH);
                HdrConfig loaded = GSON.fromJson(json, HdrConfig.class);
                if (loaded != null) {
                    loaded.clamp();
                    instance = loaded;
                    return loaded;
                }
            } catch (Exception e) {
                LOGGER.warn("Failed to read truehdr.json, using defaults", e);
            }
        }
        HdrConfig fresh = new HdrConfig();
        instance = fresh;
        fresh.save();
        return fresh;
    }

    public void clamp() {
        peakNits = Math.max(250.0f, Math.min(4000.0f, peakNits));
        paperWhiteNits = Math.max(80.0f, Math.min(600.0f, paperWhiteNits));
        uiNits = Math.max(80.0f, Math.min(600.0f, uiNits));
        sdrHighlightExpansion = Math.max(1.0f, Math.min(2.0f, sdrHighlightExpansion));
        ditherStrength = Math.max(0.0f, Math.min(2.0f, ditherStrength));
        if (mode == null) mode = Mode.AUTO;
        if (debugView == null) debugView = DebugView.OFF;
    }

    public void save() {
        clamp();
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            Files.writeString(CONFIG_PATH, GSON.toJson(this));
        } catch (IOException e) {
            LOGGER.warn("Failed to save truehdr.json", e);
        }
    }

    public DebugView cycleDebugView() {
        DebugView[] values = DebugView.values();
        debugView = values[(debugView.ordinal() + 1) % values.length];
        save();
        return debugView;
    }
}
