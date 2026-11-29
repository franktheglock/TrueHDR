package com.truehdr.render;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reflection-based Iris shaderpack compatibility bridge.
 * Queries live IrisApi.isShaderPackInUse() every frame so pack reloads or toggle-offs
 * take effect immediately, and validates native HDR1000 support via hdr1000.properties.
 */
public final class IrisCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("TrueHDR");

    private static boolean checkedIris = false;
    private static boolean irisPresent = false;
    private static Method mGetIrisConfig;
    private static Method mGetCurrentPackName;
    private static Method mGetShaderpacksDir;
    private static Method mAreShadersEnabled;

    // Live IrisApi.getInstance().isShaderPackInUse()
    private static Object irisApiInstance = null;
    private static Method mIsShaderPackInUse = null;

    private static String cachedPackName = "";
    private static boolean cachedShadersEnabled = false;
    private static boolean cachedNativeHdrPack = false;
    private static boolean forceRefresh = true;

    private IrisCompat() {}

    private static void initReflection() {
        if (checkedIris) return;
        checkedIris = true;
        try {
            Class<?> irisCls = Class.forName("net.irisshaders.iris.Iris");
            mGetIrisConfig = irisCls.getMethod("getIrisConfig");
            mGetCurrentPackName = irisCls.getMethod("getCurrentPackName");
            mGetShaderpacksDir = irisCls.getMethod("getShaderpacksDirectory");
            Class<?> cfgCls = Class.forName("net.irisshaders.iris.config.IrisConfig");
            mAreShadersEnabled = cfgCls.getMethod("areShadersEnabled");
            irisPresent = true;

            try {
                Class<?> apiCls = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                Method mGetInst = apiCls.getMethod("getInstance");
                irisApiInstance = mGetInst.invoke(null);
                if (irisApiInstance != null) {
                    mIsShaderPackInUse = apiCls.getMethod("isShaderPackInUse");
                }
            } catch (Throwable ignored) {
                irisApiInstance = null;
                mIsShaderPackInUse = null;
            }

            LOGGER.info("[TrueHDR] Iris detected (IrisApi={}); native HDR1000 shaderpack detection enabled.",
                    mIsShaderPackInUse != null);
        } catch (Throwable t) {
            irisPresent = false;
        }
    }

    public static void invalidate() {
        forceRefresh = true;
    }

    public static void update(long frameIndex) {
        initReflection();
        if (!irisPresent) return;

        try {
            boolean enabled;
            if (irisApiInstance != null && mIsShaderPackInUse != null) {
                enabled = Boolean.TRUE.equals(mIsShaderPackInUse.invoke(irisApiInstance));
            } else {
                Object cfg = mGetIrisConfig.invoke(null);
                enabled = cfg != null && Boolean.TRUE.equals(mAreShadersEnabled.invoke(cfg));
            }

            String packName = enabled ? (String) mGetCurrentPackName.invoke(null) : "";
            if (packName == null) packName = "";

            if (forceRefresh || enabled != cachedShadersEnabled || !packName.equals(cachedPackName)) {
                forceRefresh = false;
                cachedShadersEnabled = enabled;
                cachedPackName = packName;
                cachedNativeHdrPack = enabled && checkPackSupportsNativeHdr1000(packName);
                LOGGER.info("[TrueHDR] Iris state changed: shadersEnabled={}, pack='{}', nativeHdr1000={}",
                        cachedShadersEnabled, cachedPackName, cachedNativeHdrPack);
            }
        } catch (Throwable t) {
            cachedShadersEnabled = false;
            cachedNativeHdrPack = false;
        }
    }

    private static boolean checkPackSupportsNativeHdr1000(String packName) {
        if (packName == null || packName.isBlank()) return false;
        try {
            Path dir = (Path) mGetShaderpacksDir.invoke(null);
            if (dir == null) return false;
            Path packPath = dir.resolve(packName);
            if (Files.isDirectory(packPath)) {
                Path p1 = packPath.resolve("shaders").resolve("hdr1000.properties");
                Path p2 = packPath.resolve("hdr1000.properties");
                Path target = Files.exists(p1) ? p1 : (Files.exists(p2) ? p2 : null);
                if (target != null) {
                    try (InputStream in = Files.newInputStream(target)) {
                        return parseHdrProperties(in);
                    }
                }
            } else if (Files.isRegularFile(packPath) && packName.toLowerCase().endsWith(".zip")) {
                try (ZipFile zf = new ZipFile(packPath.toFile())) {
                    ZipEntry entry = zf.getEntry("shaders/hdr1000.properties");
                    if (entry == null) entry = zf.getEntry("hdr1000.properties");
                    if (entry != null) {
                        try (InputStream in = zf.getInputStream(entry)) {
                            return parseHdrProperties(in);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean parseHdrProperties(InputStream in) {
        try {
            Properties props = new Properties();
            props.load(in);
            String fmt = props.getProperty("hdr.format", "").trim();
            return fmt.equalsIgnoreCase("LINEAR_REC2020_100NITS") || fmt.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isIrisPresent() {
        initReflection();
        return irisPresent;
    }

    public static boolean isShadersEnabled() {
        return cachedShadersEnabled;
    }

    public static boolean isNativeHdr1000PackActive() {
        return cachedShadersEnabled && cachedNativeHdrPack;
    }

    public static String getCurrentPackName() {
        return cachedShadersEnabled ? cachedPackName : "(vanilla)";
    }
}
