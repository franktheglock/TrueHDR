package com.truehdr.nativebridge;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class HdrDxgiNative {
    private static final Logger LOGGER = LoggerFactory.getLogger("TrueHDR");
    private static volatile boolean loaded = false;
    private static volatile boolean loadAttempted = false;
    private static volatile String loadError = "";

    private HdrDxgiNative() {}

    public static synchronized boolean ensureLoaded() {
        if (loadAttempted) return loaded;
        loadAttempted = true;

        String os = System.getProperty("os.name", "").toLowerCase();
        if (!os.contains("win")) {
            loadError = "Not running on Windows (" + os + ")";
            LOGGER.warn("[TrueHDR] {}", loadError);
            return false;
        }

        String resourcePath = "/natives/windows/x64/hdr_dxgi_bridge.dll";
        try (InputStream in = HdrDxgiNative.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                loadError = "Bundled native DLL missing: " + resourcePath;
                LOGGER.error("[TrueHDR] {}", loadError);
                return false;
            }
            Path tempDir = Files.createTempDirectory("truehdr-native-");
            Path dllPath = tempDir.resolve("hdr_dxgi_bridge.dll");
            Files.copy(in, dllPath, StandardCopyOption.REPLACE_EXISTING);
            dllPath.toFile().deleteOnExit();
            tempDir.toFile().deleteOnExit();

            System.load(dllPath.toAbsolutePath().toString());
            loaded = true;
            LOGGER.info("[TrueHDR] Loaded native HDR10 DXGI bridge from {}", dllPath);
            return true;
        } catch (Throwable t) {
            loadError = t.toString();
            LOGGER.error("[TrueHDR] Failed to load hdr_dxgi_bridge.dll", t);
            return false;
        }
    }

    public static boolean isLoaded() {
        return loaded;
    }

    public static String getLoadError() {
        return loadError;
    }

    public static native long nativeInit(long hwnd, int width, int height, float peakNits);
    public static native boolean nativeResize(long ctx, int width, int height);
    public static native int nativeBeginFrame(long ctx);
    public static native boolean nativePresent(long ctx, int syncInterval);
    public static native void nativeSetMetadata(long ctx, float maxCll, float maxFall, float maxMastering);
    public static native void nativeDestroy(long ctx);
    public static native String nativeGetStatus(long ctx);
    public static native float nativeGetMonitorMaxNits(long ctx);
    public static native boolean nativeIsHdrActive(long ctx);
    public static native boolean nativeNeedsReinit(long ctx);
    public static native void nativeSetVisible(long ctx, boolean visible);
}
