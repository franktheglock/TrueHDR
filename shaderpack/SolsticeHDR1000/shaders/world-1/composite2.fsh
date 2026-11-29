#version 330 compatibility

uniform sampler2D colortex4;
uniform float viewWidth;
uniform float viewHeight;

in vec2 vTexCoord;

/* DRAWBUFFERS:5 */
layout(location = 0) out vec4 outBlurH;

// Smooth 13-tap bilinear-optimized horizontal Gaussian blur (zero banding on thin emissives!)
void main() {
    vec2 px = vec2(1.0 / max(viewWidth, 1.0), 0.0);
    const float offsets[7] = float[7](0.0, 1.45, 3.35, 5.30, 7.25, 9.20, 11.15);
    const float w[7]       = float[7](0.1630, 0.1480, 0.1180, 0.0800, 0.0450, 0.0205, 0.0070);

    vec3 sum = texture(colortex4, vTexCoord).rgb * w[0];
    for (int i = 1; i < 7; i++) {
        vec2 off = px * offsets[i];
        sum += texture(colortex4, clamp(vTexCoord + off, vec2(0.001), vec2(0.999))).rgb * w[i];
        sum += texture(colortex4, clamp(vTexCoord - off, vec2(0.001), vec2(0.999))).rgb * w[i];
    }

    outBlurH = vec4(max(sum, vec3(0.0)), 1.0);
}
