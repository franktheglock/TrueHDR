#version 330
#extension GL_ARB_separate_shader_objects : require

// First-person "player is on fire" overlay as incandescent Rec.2020 HDR light.
// Output: premultiplied linear Rec.2020 in 100-nit units (10.0 == 1000 nits).

uniform sampler2D Sampler0;

layout(location = 0) in vec2 texCoord0;
layout(location = 1) in vec4 vertexColor;
layout(location = 2) in float flameHeight;

layout(location = 0) out vec4 fragColor;

const mat3 REC709_TO_REC2020 = mat3(
    0.6274039, 0.0690973, 0.0163914,
    0.3292830, 0.9195404, 0.0880133,
    0.0433131, 0.0113623, 0.8955953
);

vec3 srgbToLinear(vec3 c) {
    vec3 lo = c / 12.92;
    vec3 hi = pow((c + 0.055) / 1.055, vec3(2.4));
    return mix(lo, hi, step(vec3(0.04045), c));
}

void main() {
    vec4 tex = texture(Sampler0, texCoord0);
    float a = tex.a * vertexColor.a;
    if (a <= 0.001) discard;

    vec3 lin2020 = max(REC709_TO_REC2020 * srgbToLinear(tex.rgb), vec3(0.0));
    float Y = dot(lin2020, vec3(0.2627, 0.6780, 0.0593));

    // Flame temperature from texture luma plus height: deep crimson-orange tongues, near-white-hot base.
    // (The sprite's brightest texels mostly sit below the screen edge, so luma alone never looks hot.)
    float base = smoothstep(0.06, -0.32, flameHeight);
    float heat = pow(clamp((Y - 0.10) / 0.60, 0.0, 1.0), 0.8);
    float t = clamp(heat * 0.72 + base * 0.52, 0.0, 1.0);
    const vec3 EMBER  = vec3(2.60, 0.21, 0.004); // ~80 nits, outside Rec.709
    const vec3 ORANGE = vec3(7.40, 1.70, 0.030); // ~310 nits
    const vec3 AMBER  = vec3(9.60, 5.30, 0.550); // ~615 nits
    const vec3 CORE   = vec3(9.90, 8.60, 4.000); // ~865 nits
    vec3 flame = mix(EMBER, ORANGE, smoothstep(0.02, 0.36, t));
    flame = mix(flame, AMBER, smoothstep(0.36, 0.70, t));
    flame = mix(flame, CORE, smoothstep(0.70, 1.0, t));

    // Resource packs that recolor fire (e.g. soul-blue) keep their own hue
    float warm = smoothstep(-0.02, 0.06, lin2020.r - lin2020.b);
    float neutral = smoothstep(0.85, 1.0, min(tex.r, min(tex.g, tex.b)));
    vec3 tinted = lin2020 / max(max(lin2020.r, lin2020.g), max(lin2020.b, 1e-4)) * mix(2.4, 9.6, t);
    flame = mix(tinted, flame, max(warm, neutral));

    // Vanilla draws the quad at 0.9 opacity; the flame's own light is not dimmed by that
    float emission = min(a / 0.9, 1.0);
    fragColor = vec4(flame * emission, a);
}
