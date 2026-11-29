package com.truehdr.render;

/**
 * GLSL for the PATTERN debug view, shared by the OpenGL and Vulkan composite shaders.
 *
 * Scene-independent calibration chart, in absolute nits (linear Rec.2020), bottom to top:
 *  - Rec.2020 primaries/secondaries, with the same drive limited to Rec.709 underneath
 *  - a strip at the current SDR white, touching every bar for direct comparison
 *  - labelled bars at 0, 80, 203, 480, 600, 800 and 1000 nits
 *
 * Callers must declare REC709_TO_REC2020 first.
 */
final class HdrPatternGlsl {
    private HdrPatternGlsl() {}

    static final String FUNCTIONS = """

            const int PATTERN_FONT[10] = int[10](
                0x7B6F, 0x2C97, 0x73E7, 0x73CF, 0x5BC9, 0x79CF, 0x79EF, 0x7249, 0x7BEF, 0x7BCF
            );
            const float PATTERN_NITS[7] = float[7](0.0, 80.0, 203.0, 480.0, 600.0, 800.0, 1000.0);

            // 1.0 where `cell` (3x5 font cells, 4 wide per digit, y down) is inked for `value`
            float patternNumber(int value, int digits, ivec2 cell) {
                if (cell.x < 0 || cell.y < 0 || cell.y > 4) return 0.0;
                int slot = cell.x / 4;
                int col = cell.x - slot * 4;
                if (slot >= digits || col > 2) return 0.0;
                for (int i = slot; i < digits - 1; i++) value /= 10;
                int digit = value - (value / 10) * 10;
                return float((PATTERN_FONT[digit] >> (14 - (cell.y * 3 + col))) & 1);
            }

            // uv: origin bottom-left. res: output size in pixels.
            vec3 calibrationPattern(vec2 uv, vec2 res, float sdrWhiteNits, float peakNits) {
                if (uv.y < 0.16) {
                    int s = int(clamp(floor(uv.x * 6.0), 0.0, 5.0));
                    vec3 c = (s == 0) ? vec3(1.0, 0.0, 0.0)
                           : (s == 1) ? vec3(0.0, 1.0, 0.0)
                           : (s == 2) ? vec3(0.0, 0.0, 1.0)
                           : (s == 3) ? vec3(0.0, 1.0, 1.0)
                           : (s == 4) ? vec3(1.0, 0.0, 1.0)
                           :            vec3(1.0, 1.0, 0.0);
                    float drive = peakNits * 0.8;
                    return (uv.y >= 0.08) ? c * drive : max(REC709_TO_REC2020 * c, vec3(0.0)) * drive;
                }
                if (uv.y < 0.24) {
                    return vec3(sdrWhiteNits);
                }

                int bar = int(clamp(floor(uv.x * 7.0), 0.0, 6.0));
                float nits = PATTERN_NITS[bar];

                float barW = res.x / 7.0;
                float px = max(floor(barW / 28.0), 2.0);
                int value = int(nits);
                int digits = (value >= 1000) ? 4 : (value >= 100) ? 3 : (value >= 10) ? 2 : 1;
                float startX = (barW - float(digits * 4 - 1) * px) * 0.5;
                vec2 local = vec2((uv.x * 7.0 - float(bar)) * barW - startX, (1.0 - uv.y) * res.y - res.y * 0.30);
                float ink = patternNumber(value, digits, ivec2(floor(local / px)));
                float inkNits = (bar == 0) ? 120.0 : 0.0;
                return vec3(mix(nits, inkNits, ink));
            }

            """;
}
