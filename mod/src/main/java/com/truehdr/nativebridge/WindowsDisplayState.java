package com.truehdr.nativebridge;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Locale;

/**
 * Reads the Windows HDR state and SDR white level of the monitor hosting a window, through
 * Java FFM calls into user32.dll (QueryDisplayConfig / DisplayConfigGetDeviceInfo).
 * Needs no bundled native DLL, so the Vulkan backend stays DLL-free.
 *
 * All queries are fail-soft: on a non-Windows OS or any Win32 error, {@link #query} returns null.
 */
public final class WindowsDisplayState {
    /**
     * @param device       GDI device name of the matched monitor (DISPLAY1, DISPLAY2, ...)
     * @param hdrActive    true when Windows is compositing this monitor in HDR
     * @param sdrWhiteNits luminance Windows gives SDR white on this monitor, or 0 when unavailable
     * @param exactMonitor true when matched to the window's own monitor rather than the fallback
     */
    public record Info(String device, boolean hdrActive, float sdrWhiteNits, boolean exactMonitor) {
        @Override
        public String toString() {
            return String.format(Locale.US, "%s WinHDR=%b WinSDRWhite=%.1fnit%s",
                    device, hdrActive, sdrWhiteNits, exactMonitor ? "" : " (fallback monitor)");
        }
    }

    private static final int QDC_ONLY_ACTIVE_PATHS = 0x2;
    private static final int ERROR_INSUFFICIENT_BUFFER = 122;
    private static final int MONITOR_DEFAULTTONEAREST = 2;

    private static final int INFO_GET_SOURCE_NAME = 1;
    private static final int INFO_GET_ADVANCED_COLOR_INFO = 9;
    private static final int INFO_GET_SDR_WHITE_LEVEL = 11;
    private static final int INFO_GET_ADVANCED_COLOR_INFO_2 = 15; // Windows 11 24H2+
    private static final int ADVANCED_COLOR_MODE_HDR = 2;

    private static final int PATH_INFO_SIZE = 72;
    private static final int MODE_INFO_SIZE = 64;
    private static final int MONITORINFOEXW_SIZE = 104;

    // Header = type(4) size(4) LUID adapterId(8) id(4)
    private static final int HEADER_SIZE = 20;

    private static final class User32 {
        static final MethodHandle GET_BUFFER_SIZES;
        static final MethodHandle QUERY_DISPLAY_CONFIG;
        static final MethodHandle GET_DEVICE_INFO;
        static final MethodHandle MONITOR_FROM_WINDOW;
        static final MethodHandle GET_MONITOR_INFO;

        static {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32.dll", Arena.global());
            var i32 = ValueLayout.JAVA_INT;
            var ptr = ValueLayout.ADDRESS;
            GET_BUFFER_SIZES = linker.downcallHandle(user32.findOrThrow("GetDisplayConfigBufferSizes"),
                    FunctionDescriptor.of(i32, i32, ptr, ptr));
            QUERY_DISPLAY_CONFIG = linker.downcallHandle(user32.findOrThrow("QueryDisplayConfig"),
                    FunctionDescriptor.of(i32, i32, ptr, ptr, ptr, ptr, ptr));
            GET_DEVICE_INFO = linker.downcallHandle(user32.findOrThrow("DisplayConfigGetDeviceInfo"),
                    FunctionDescriptor.of(i32, ptr));
            MONITOR_FROM_WINDOW = linker.downcallHandle(user32.findOrThrow("MonitorFromWindow"),
                    FunctionDescriptor.of(ptr, ptr, i32));
            GET_MONITOR_INFO = linker.downcallHandle(user32.findOrThrow("GetMonitorInfoW"),
                    FunctionDescriptor.of(i32, ptr, ptr));
        }
    }

    private static volatile long polledHwnd = 0L;
    private static volatile Info latest = null;
    private static volatile String lastError = "";
    private static Thread poller = null;

    private WindowsDisplayState() {}

    /** Last known state, kept fresh by the poller. Null until the first successful query. */
    public static Info latest() {
        return latest;
    }

    public static String lastError() {
        return lastError;
    }

    /**
     * Starts (or retargets) a low-priority 1 Hz poller for this window's monitor. Display-config
     * queries can take several milliseconds, so they never run per-frame on the render thread.
     */
    public static synchronized void startPolling(long hwnd) {
        polledHwnd = hwnd;
        if (poller != null && poller.isAlive()) return;
        poller = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(1000L);
                } catch (InterruptedException e) {
                    return;
                }
                refresh();
            }
        }, "TrueHDR-DisplayState");
        poller.setDaemon(true);
        poller.setPriority(Thread.MIN_PRIORITY);
        poller.start();
    }

    public static synchronized void stopPolling() {
        if (poller != null) {
            poller.interrupt();
            poller = null;
        }
    }

    /** Queries now. A failed query keeps the previous state, e.g. during a display mode switch. */
    public static Info refresh() {
        Info info = query(polledHwnd);
        if (info != null) latest = info;
        return latest;
    }

    /**
     * Queries the monitor hosting {@code hwnd}. With no window (or no match) falls back to the
     * first HDR-enabled monitor, then to the first active monitor.
     */
    public static Info query(long hwnd) {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            lastError = "not Windows";
            return null;
        }
        try (Arena arena = Arena.ofConfined()) {
            String wanted = monitorDeviceName(arena, hwnd);

            MemorySegment numPaths = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment numModes = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment paths = MemorySegment.NULL;
            int rc = ERROR_INSUFFICIENT_BUFFER;
            for (int attempt = 0; attempt < 4 && rc == ERROR_INSUFFICIENT_BUFFER; attempt++) {
                rc = (int) User32.GET_BUFFER_SIZES.invokeExact(QDC_ONLY_ACTIVE_PATHS, numPaths, numModes);
                if (rc != 0) break;
                int p = Math.max(1, numPaths.get(ValueLayout.JAVA_INT, 0));
                int m = Math.max(1, numModes.get(ValueLayout.JAVA_INT, 0));
                paths = arena.allocate((long) p * PATH_INFO_SIZE, 8);
                MemorySegment modes = arena.allocate((long) m * MODE_INFO_SIZE, 8);
                rc = (int) User32.QUERY_DISPLAY_CONFIG.invokeExact(QDC_ONLY_ACTIVE_PATHS,
                        numPaths, paths, numModes, modes, MemorySegment.NULL);
            }
            if (rc != 0) {
                lastError = "QueryDisplayConfig rc=" + rc;
                return null;
            }

            Info fallback = null;
            int count = numPaths.get(ValueLayout.JAVA_INT, 0);
            for (int i = 0; i < count; i++) {
                MemorySegment path = paths.asSlice((long) i * PATH_INFO_SIZE, PATH_INFO_SIZE);
                // DISPLAYCONFIG_PATH_INFO: sourceInfo @0 (adapterId, id @8), targetInfo @20 (adapterId, id @28)
                String device = sourceName(arena,
                        path.get(ValueLayout.JAVA_INT, 0), path.get(ValueLayout.JAVA_INT, 4), path.get(ValueLayout.JAVA_INT, 8));
                int adapterLo = path.get(ValueLayout.JAVA_INT, 20);
                int adapterHi = path.get(ValueLayout.JAVA_INT, 24);
                int targetId = path.get(ValueLayout.JAVA_INT, 28);

                boolean exact = wanted != null && wanted.equalsIgnoreCase(device);
                Boolean hdr = queryHdrActive(arena, adapterLo, adapterHi, targetId);
                if (hdr == null) continue;
                Info info = new Info(device, hdr, querySdrWhite(arena, adapterLo, adapterHi, targetId), exact);
                if (exact) return info;
                if (fallback == null || (hdr && !fallback.hdrActive())) fallback = info;
            }
            if (fallback == null) lastError = "no active display answered DisplayConfigGetDeviceInfo";
            return fallback;
        } catch (Throwable t) {
            lastError = t.toString();
            return null;
        }
    }

    private static String monitorDeviceName(Arena arena, long hwnd) throws Throwable {
        if (hwnd == 0L) return null;
        MemorySegment monitor = (MemorySegment) User32.MONITOR_FROM_WINDOW.invokeExact(
                MemorySegment.ofAddress(hwnd), MONITOR_DEFAULTTONEAREST);
        if (monitor.address() == 0L) return null;
        MemorySegment mi = arena.allocate(MONITORINFOEXW_SIZE, 8);
        mi.set(ValueLayout.JAVA_INT, 0, MONITORINFOEXW_SIZE);
        int ok = (int) User32.GET_MONITOR_INFO.invokeExact(monitor, mi);
        return ok != 0 ? readWide(mi, 40, 32) : null;
    }

    private static String sourceName(Arena arena, int adapterLo, int adapterHi, int id) throws Throwable {
        MemorySegment packet = packet(arena, INFO_GET_SOURCE_NAME, HEADER_SIZE + 64, adapterLo, adapterHi, id);
        return send(packet) ? readWide(packet, HEADER_SIZE, 32) : "unknown";
    }

    private static Boolean queryHdrActive(Arena arena, int adapterLo, int adapterHi, int id) throws Throwable {
        // 24H2+ names the active colour mode, so Auto Color Management (wide-gamut SDR) is not mistaken for HDR.
        MemorySegment v2 = packet(arena, INFO_GET_ADVANCED_COLOR_INFO_2, HEADER_SIZE + 16, adapterLo, adapterHi, id);
        if (send(v2)) {
            return v2.get(ValueLayout.JAVA_INT, HEADER_SIZE + 12) == ADVANCED_COLOR_MODE_HDR;
        }
        MemorySegment v1 = packet(arena, INFO_GET_ADVANCED_COLOR_INFO, HEADER_SIZE + 12, adapterLo, adapterHi, id);
        if (send(v1)) {
            int bits = v1.get(ValueLayout.JAVA_INT, HEADER_SIZE);
            boolean advancedColorEnabled = (bits & 0x2) != 0;
            boolean wideColorEnforced = (bits & 0x4) != 0;
            return advancedColorEnabled && !wideColorEnforced;
        }
        return null;
    }

    private static float querySdrWhite(Arena arena, int adapterLo, int adapterHi, int id) throws Throwable {
        MemorySegment packet = packet(arena, INFO_GET_SDR_WHITE_LEVEL, HEADER_SIZE + 4, adapterLo, adapterHi, id);
        if (!send(packet)) return 0.0f;
        return packet.get(ValueLayout.JAVA_INT, HEADER_SIZE) * 80.0f / 1000.0f; // raw 1000 == 80 nits
    }

    private static MemorySegment packet(Arena arena, int type, int size, int adapterLo, int adapterHi, int id) {
        MemorySegment s = arena.allocate(size, 8);
        s.set(ValueLayout.JAVA_INT, 0, type);
        s.set(ValueLayout.JAVA_INT, 4, size);
        s.set(ValueLayout.JAVA_INT, 8, adapterLo);
        s.set(ValueLayout.JAVA_INT, 12, adapterHi);
        s.set(ValueLayout.JAVA_INT, 16, id);
        return s;
    }

    private static boolean send(MemorySegment packet) throws Throwable {
        return (int) User32.GET_DEVICE_INFO.invokeExact(packet) == 0;
    }

    private static String readWide(MemorySegment s, long offset, int maxChars) {
        StringBuilder sb = new StringBuilder(maxChars);
        for (int i = 0; i < maxChars; i++) {
            char c = s.get(ValueLayout.JAVA_CHAR, offset + i * 2L);
            if (c == 0) break;
            sb.append(c);
        }
        return sb.toString();
    }
}
