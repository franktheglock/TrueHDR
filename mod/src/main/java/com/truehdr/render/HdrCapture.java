package com.truehdr.render;

import net.minecraft.client.Minecraft;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL21;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Captures the live 16-bit floating-point linear Rec.2020 scene buffer and writes:
 *  1. *_sdr_preview.png  - Accurate filmic Rec.709 preview for visual review
 *  2. *_heatmap.png      - False-color luminance nit map (0..1000+ nits) with legend
 *  3. *_gamut.png        - Rec.2020 wide-gamut excursion visualizer (pixels outside Rec.709)
 *  4. *_hdr10_pq16.png   - True 16-bit PNG with cICP (BT.2020 + ST.2084 PQ) HDR metadata
 *  5. *_stats.json       - Quantitative HDR1000 + Rec.2020 telemetry report
 */
public final class HdrCapture {
    private static final Logger LOGGER = LoggerFactory.getLogger("TrueHDR");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private HdrCapture() {}

    public static Path captureLinearHdrTexture(
            int glTexId,
            int width,
            int height,
            boolean isLinearRec2020,
            float paperWhiteNits,
            float peakNits,
            String dxgiStatus,
            String packName,
            String tag
    ) {
        if (glTexId <= 0 || width <= 0 || height <= 0) return null;

        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);

        int prevPbo = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int prevRowLen = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH);
        int prevSkipRows = GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS);
        int prevSkipPixels = GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS);
        int prevAlign = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);

        GL11.glBindTexture(GL11.GL_TEXTURE_2D, glTexId);
        int actualW = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        int actualH = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        if (actualW <= 0 || actualH <= 0) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
            GL13.glActiveTexture(prevActive);
            return null;
        }
        width = actualW;
        height = actualH;

        GL21.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
        GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);

        FloatBuffer buf = BufferUtils.createFloatBuffer(width * height * 4);
        GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_FLOAT, buf);

        GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, prevRowLen);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, prevSkipRows);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, prevSkipPixels);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, prevAlign);
        GL21.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPbo);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        GL13.glActiveTexture(prevActive);

        float[] pixels = new float[width * height * 4];
        buf.get(pixels);

        String customDir = System.getProperty("truehdr.captureDir", "");
        Path outDir = (!customDir.isBlank())
                ? Path.of(customDir)
                : Minecraft.getInstance().gameDirectory.toPath().resolve("hdr_captures");
        String prefix = (tag != null && !tag.isBlank())
                ? ("hdr_" + tag + "_" + LocalDateTime.now().format(TS_FMT))
                : ("hdr_" + LocalDateTime.now().format(TS_FMT));

        try {
            Files.createDirectories(outDir);
            processAndWrite(outDir, prefix, pixels, width, height, isLinearRec2020, paperWhiteNits, peakNits, dxgiStatus, packName);
            LOGGER.info("[TrueHDR] Saved HDR diagnostic bundle to {}", outDir.resolve(prefix + "_stats.json"));
            return outDir.resolve(prefix + "_stats.json");
        } catch (Exception e) {
            LOGGER.error("[TrueHDR] Failed to write HDR diagnostic capture", e);
            return null;
        }
    }

    /**
     * Captures a Vulkan RGB10A2_UNORM (A2B10G10R10_UNORM_PACK32) ST.2084 PQ Rec.2020 buffer
     * directly from the GPU, decodes exact SMPTE ST.2084 EOTF -> linear Rec.2020 (100-nit units),
     * and writes the full HDR10 diagnostic bundle (PQ16 PNG, SDR preview, heatmap, gamut, stats).
     */
    public static Path captureVulkanPq10Buffer(
            int[] packedRgba10,
            int width,
            int height,
            float paperWhiteNits,
            float peakNits,
            String status,
            String packName,
            String tag
    ) {
        if (packedRgba10 == null || width <= 0 || height <= 0 || packedRgba10.length < width * height) return null;

        float[] linearPixels = new float[width * height * 4];
        for (int i = 0; i < width * height; i++) {
            int p = packedRgba10[i];
            float pqR = (p & 0x3FF) / 1023.0f;
            float pqG = ((p >>> 10) & 0x3FF) / 1023.0f;
            float pqB = ((p >>> 20) & 0x3FF) / 1023.0f;
            // Decode ST.2084 PQ -> linear Rec.2020 in 100-nit units (1.0 == 100 nits)
            linearPixels[i * 4]     = pqToNits(pqR) / 100.0f;
            linearPixels[i * 4 + 1] = pqToNits(pqG) / 100.0f;
            linearPixels[i * 4 + 2] = pqToNits(pqB) / 100.0f;
            linearPixels[i * 4 + 3] = 1.0f;
        }

        String customDir = System.getProperty("truehdr.captureDir", "");
        Path outDir = (!customDir.isBlank())
                ? Path.of(customDir)
                : Minecraft.getInstance().gameDirectory.toPath().resolve("hdr_captures");
        String prefix = (tag != null && !tag.isBlank())
                ? ("hdr_" + tag + "_" + LocalDateTime.now().format(TS_FMT))
                : ("hdr_vk_" + LocalDateTime.now().format(TS_FMT));

        try {
            Files.createDirectories(outDir);
            processAndWrite(outDir, prefix, linearPixels, width, height, true, paperWhiteNits, peakNits, status, packName);
            LOGGER.info("[TrueHDR/Vulkan] Saved HDR diagnostic bundle to {}", outDir.resolve(prefix + "_stats.json"));
            return outDir.resolve(prefix + "_stats.json");
        } catch (Exception e) {
            LOGGER.error("[TrueHDR/Vulkan] Failed to write Vulkan HDR diagnostic capture", e);
            return null;
        }
    }

    private static float pqToNits(float pq) {
        double N = Math.max(0.0, Math.min(1.0, pq));
        double m1 = 2610.0 / 16384.0;
        double m2 = 2523.0 / 32.0;
        double c1 = 3424.0 / 4096.0;
        double c2 = 2413.0 / 128.0;
        double c3 = 2392.0 / 128.0;
        double nm2 = Math.pow(N, 1.0 / m2);
        double num = Math.max(nm2 - c1, 0.0);
        double den = Math.max(c2 - c3 * nm2, 1e-12);
        double L = Math.pow(num / den, 1.0 / m1);
        return (float) (L * 10000.0);
    }

    private static float srgbToLinear(float c) {
        c = Math.max(0.0f, c);
        return (c <= 0.04045f) ? (c / 12.92f) : (float) Math.pow((c + 0.055f) / 1.055f, 2.4f);
    }

    private static float linearToSrgb(float c) {
        c = Math.max(0.0f, Math.min(1.0f, c));
        return (c <= 0.0031308f) ? (c * 12.92f) : (float) (1.055 * Math.pow(c, 1.0 / 2.4) - 0.055);
    }

    private static float nitsToPq(float nits) {
        double L = Math.max(0.0, Math.min(10000.0, nits)) / 10000.0;
        double m1 = 2610.0 / 16384.0;
        double m2 = 2523.0 / 32.0;
        double c1 = 3424.0 / 4096.0;
        double c2 = 2413.0 / 128.0;
        double c3 = 2392.0 / 128.0;
        double lm1 = Math.pow(L, m1);
        return (float) Math.pow((c1 + c2 * lm1) / (1.0 + c3 * lm1), m2);
    }

    private static void processAndWrite(
            Path outDir, String prefix, float[] pixels, int w, int h,
            boolean isLinearRec2020, float paperWhiteNits, float peakNits,
            String dxgiStatus, String packName
    ) throws IOException {
        int total = w * h;
        float[] luma = new float[total];
        int nanCount = 0;
        int gt203 = 0, gt400 = 0, gt700 = 0, gt900 = 0, gtPaper = 0;
        int wideGamutCount = 0;
        double sumLuma = 0.0;
        float maxLuma = 0.0f;
        float minLuma = Float.MAX_VALUE;
        float maxR2020 = 0, maxG2020 = 0, maxB2020 = 0;

        BufferedImage sdrImg = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        BufferedImage heatImg = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        BufferedImage gamutImg = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        byte[] pq16Raw = new byte[h * (1 + w * 6)]; // 1 filter byte + 3x16-bit RGB per pixel

        for (int y = 0; y < h; y++) {
            int srcY = h - 1 - y; // OpenGL bottom-to-top -> PNG top-to-bottom
            int pqRowOff = y * (1 + w * 6);
            pq16Raw[pqRowOff] = 0; // PNG filter type None

            for (int x = 0; x < w; x++) {
                int idx = (srcY * w + x) * 4;
                float rIn = pixels[idx];
                float gIn = pixels[idx + 1];
                float bIn = pixels[idx + 2];

                if (!Float.isFinite(rIn) || !Float.isFinite(gIn) || !Float.isFinite(bIn)) {
                    nanCount++;
                    rIn = gIn = bIn = 0.0f;
                }

                float r2020, g2020, b2020; // Linear Rec.2020 in nits
                if (isLinearRec2020) {
                    r2020 = Math.max(0.0f, rIn) * 100.0f;
                    g2020 = Math.max(0.0f, gIn) * 100.0f;
                    b2020 = Math.max(0.0f, bIn) * 100.0f;
                } else {
                    float rl = srgbToLinear(rIn);
                    float gl = srgbToLinear(gIn);
                    float bl = srgbToLinear(bIn);
                    r2020 = (0.6274039f * rl + 0.3292830f * gl + 0.0433131f * bl) * paperWhiteNits;
                    g2020 = (0.0690973f * rl + 0.9195404f * gl + 0.0113623f * bl) * paperWhiteNits;
                    b2020 = (0.0163914f * rl + 0.0880133f * gl + 0.8955953f * bl) * paperWhiteNits;
                }

                // Soft peak clamp preserving hue
                float maxC = Math.max(r2020, Math.max(g2020, b2020));
                if (maxC > peakNits) {
                    float s = peakNits / maxC;
                    r2020 *= s; g2020 *= s; b2020 *= s;
                }

                // Exact BT.2020 luminance in nits
                float Y = 0.2627f * r2020 + 0.6780f * g2020 + 0.0593f * b2020;
                luma[y * w + x] = Y;
                sumLuma += Y;
                if (Y > maxLuma) maxLuma = Y;
                if (Y < minLuma) minLuma = Y;
                if (r2020 > maxR2020) maxR2020 = r2020;
                if (g2020 > maxG2020) maxG2020 = g2020;
                if (b2020 > maxB2020) maxB2020 = b2020;

                if (Y > 203.0f) gt203++;
                if (Y > paperWhiteNits) gtPaper++;
                if (Y > 400.0f) gt400++;
                if (Y > 700.0f) gt700++;
                if (Y > 900.0f) gt900++;

                // Rec.2020 -> Rec.709 conversion for gamut check & SDR preview
                float r709 =  1.6604910f * r2020 - 0.5876411f * g2020 - 0.0728499f * b2020;
                float g709 = -0.1245505f * r2020 + 1.1328999f * g2020 - 0.0083494f * b2020;
                float b709 = -0.0181508f * r2020 - 0.1005789f * g2020 + 1.1187297f * b2020;

                float min709 = Math.min(r709, Math.min(g709, b709));
                boolean outside709 = (Y > 1.0f) && (min709 < -0.008f * Y);
                if (outside709) wideGamutCount++;

                // 1) SDR preview (shoulder-only roll-off above 0.80 so diffuse midtones match paper white 1:1)
                float sdrScale = 1.0f / Math.max(paperWhiteNits, 100.0f);
                float sr = Math.max(0.0f, r709) * sdrScale;
                float sg = Math.max(0.0f, g709) * sdrScale;
                float sb = Math.max(0.0f, b709) * sdrScale;
                float sLum = 0.2126f * sr + 0.7152f * sg + 0.0722f * sb;
                final float knee = 0.80f;
                if (sLum > knee) {
                    float excess = sLum - knee;
                    float mappedLum = knee + (1.0f - knee) * (excess / (excess + (1.0f - knee)));
                    float ratio = mappedLum / sLum;
                    sr *= ratio; sg *= ratio; sb *= ratio;
                }
                int r8 = Math.round(linearToSrgb(sr) * 255.0f);
                int g8 = Math.round(linearToSrgb(sg) * 255.0f);
                int b8 = Math.round(linearToSrgb(sb) * 255.0f);
                sdrImg.setRGB(x, y, (r8 << 16) | (g8 << 8) | b8);

                // 2) Luminance nit heatmap
                heatImg.setRGB(x, y, nitToHeatmapRgb(Y));

                // 3) Rec.2020 wide-gamut map
                float grey = linearToSrgb(Math.min(1.0f, Y / (paperWhiteNits * 1.5f))) * 0.45f;
                if (outside709) {
                    float exc = Math.min(1.0f, (-min709 / Math.max(Y, 1.0f)) * 4.5f);
                    int gr = Math.round(Math.min(1.0f, grey + exc * 0.95f) * 255.0f);
                    int gg = Math.round(Math.min(1.0f, grey * (1.0f - exc * 0.5f) + exc * 0.2f) * 255.0f);
                    int gb = Math.round(Math.min(1.0f, grey + exc * 0.85f) * 255.0f);
                    gamutImg.setRGB(x, y, (gr << 16) | (gg << 8) | gb);
                } else {
                    int gVal = Math.round(grey * 255.0f);
                    gamutImg.setRGB(x, y, (gVal << 16) | (gVal << 8) | gVal);
                }

                // 4) True 16-bit ST.2084 PQ Rec.2020 pixel
                int pqR = Math.round(nitsToPq(r2020) * 65535.0f);
                int pqG = Math.round(nitsToPq(g2020) * 65535.0f);
                int pqB = Math.round(nitsToPq(b2020) * 65535.0f);
                int pxOff = pqRowOff + 1 + x * 6;
                pq16Raw[pxOff]     = (byte) ((pqR >> 8) & 0xFF);
                pq16Raw[pxOff + 1] = (byte) (pqR & 0xFF);
                pq16Raw[pxOff + 2] = (byte) ((pqG >> 8) & 0xFF);
                pq16Raw[pxOff + 3] = (byte) (pqG & 0xFF);
                pq16Raw[pxOff + 4] = (byte) ((pqB >> 8) & 0xFF);
                pq16Raw[pxOff + 5] = (byte) (pqB & 0xFF);
            }
        }

        // Bake a clean legend strip along the bottom 14px of the heatmap (0 -> 1000 nits)
        int legendH = Math.min(14, h / 16);
        for (int y = h - legendH; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float nit = ((float) x / Math.max(1, w - 1)) * 1000.0f;
                int rgb = (y == h - legendH) ? 0xFFFFFF : nitToHeatmapRgb(nit);
                heatImg.setRGB(x, y, rgb);
            }
        }

        ImageIO.write(sdrImg, "PNG", outDir.resolve(prefix + "_sdr_preview.png").toFile());
        ImageIO.write(heatImg, "PNG", outDir.resolve(prefix + "_heatmap.png").toFile());
        ImageIO.write(gamutImg, "PNG", outDir.resolve(prefix + "_gamut.png").toFile());
        writeHdr10Pq16Png(outDir.resolve(prefix + "_hdr10_pq16.png"), w, h, pq16Raw);

        Arrays.sort(luma);
        float p10  = luma[(int) (total * 0.10)];
        float p50  = luma[(int) (total * 0.50)];
        float p95  = luma[(int) (total * 0.95)];
        float p99  = luma[(int) (total * 0.99)];
        float p999 = luma[Math.min(total - 1, (int) (total * 0.999))];
        double mean = sumLuma / total;

        String statsJson = String.format(Locale.US, """
                {
                  "width": %d,
                  "height": %d,
                  "isLinearRec2020Input": %b,
                  "shaderPack": "%s",
                  "paperWhiteNits": %.1f,
                  "dxgiStatus": "%s",
                  "nits": {
                    "min": %.4f,
                    "p10": %.2f,
                    "median_p50": %.2f,
                    "mean": %.2f,
                    "p95": %.2f,
                    "p99": %.2f,
                    "p99_9": %.2f,
                    "max": %.2f,
                    "maxChannelRec2020": [%.2f, %.2f, %.2f]
                  },
                  "headroomPercent": {
                    "above_203_nits_sdr_white": %.2f,
                    "above_paper_white": %.2f,
                    "above_400_nits": %.2f,
                    "above_700_nits": %.2f,
                    "above_900_nits": %.2f
                  },
                  "wideGamutOutsideRec709Percent": %.2f,
                  "nanPixelCount": %d
                }
                """,
                w, h, isLinearRec2020,
                packName.replace("\\", "\\\\").replace("\"", "'"),
                paperWhiteNits,
                dxgiStatus.replace("\\", "\\\\").replace("\"", "'"),
                minLuma == Float.MAX_VALUE ? 0.0f : minLuma,
                p10, p50, mean, p95, p99, p999, maxLuma,
                maxR2020, maxG2020, maxB2020,
                100.0 * gt203 / total,
                100.0 * gtPaper / total,
                100.0 * gt400 / total,
                100.0 * gt700 / total,
                100.0 * gt900 / total,
                100.0 * wideGamutCount / total,
                nanCount
        );
        Files.writeString(outDir.resolve(prefix + "_stats.json"), statsJson);
    }

    private static int nitToHeatmapRgb(float nits) {
        // 0..1000 nits false-color perceptual scale:
        // 0: black, 5: deep navy, 50: blue-cyan, 150: teal-green, 203: green,
        // 350: yellow, 600: orange, 850: red, 1000: bright magenta-white
        float[] stops = { 0f, 5f, 50f, 150f, 203f, 350f, 600f, 850f, 1000f };
        int[][] cols = {
                {  5,   5,  15},
                { 18,  25, 110},
                {  0, 120, 210},
                {  0, 195, 130},
                { 80, 225,  60},
                {245, 225,  30},
                {255, 125,  15},
                {245,  25,  35},
                {255, 195, 255}
        };
        float v = Math.max(0f, Math.min(1000f, nits));
        for (int i = 0; i < stops.length - 1; i++) {
            if (v <= stops[i + 1]) {
                float t = (v - stops[i]) / (stops[i + 1] - stops[i]);
                int r = Math.round(cols[i][0] + t * (cols[i + 1][0] - cols[i][0]));
                int g = Math.round(cols[i][1] + t * (cols[i + 1][1] - cols[i][1]));
                int b = Math.round(cols[i][2] + t * (cols[i + 1][2] - cols[i][2]));
                return (r << 16) | (g << 8) | b;
            }
        }
        return 0xFFFFFF;
    }

    /**
     * Writes a standards-compliant 16-bit RGB PNG with a cICP chunk declaring
     * ITU-R BT.2020 (9), SMPTE ST.2084 PQ (16), Identity RGB (0), Full Range (1).
     */
    private static void writeHdr10Pq16Png(Path path, int width, int height, byte[] rawScanlines) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(rawScanlines.length / 2);
        DataOutputStream dos = new DataOutputStream(out);

        // PNG signature
        dos.write(new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10});

        // IHDR: 16-bit RGB (colorType = 2)
        ByteArrayOutputStream ihdr = new ByteArrayOutputStream(13);
        DataOutputStream idos = new DataOutputStream(ihdr);
        idos.writeInt(width);
        idos.writeInt(height);
        idos.writeByte(16); // bit depth 16
        idos.writeByte(2);  // truecolor RGB
        idos.writeByte(0);  // deflate
        idos.writeByte(0);  // adaptive filter
        idos.writeByte(0);  // no interlace
        writeChunk(dos, "IHDR", ihdr.toByteArray());

        // cICP: Coding-independent code points -> BT.2020 (9), PQ ST.2084 (16), RGB (0), Full Range (1)
        writeChunk(dos, "cICP", new byte[]{ 9, 16, 0, 1 });

        // Compress IDAT
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        deflater.setInput(rawScanlines);
        deflater.finish();
        ByteArrayOutputStream idat = new ByteArrayOutputStream(rawScanlines.length / 2);
        byte[] tmp = new byte[65536];
        while (!deflater.finished()) {
            int n = deflater.deflate(tmp);
            if (n > 0) idat.write(tmp, 0, n);
        }
        deflater.end();
        writeChunk(dos, "IDAT", idat.toByteArray());

        // IEND
        writeChunk(dos, "IEND", new byte[0]);
        dos.flush();
        Files.write(path, out.toByteArray());
    }

    private static void writeChunk(DataOutputStream dos, String type, byte[] data) throws IOException {
        byte[] typeBytes = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        dos.writeInt(data.length);
        dos.write(typeBytes);
        dos.write(data);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        dos.writeInt((int) crc.getValue());
    }
}
