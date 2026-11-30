#version 330 compatibility
#include "../lib/color_rec2020.glsl"

uniform sampler2D gtexture;
uniform float alphaTestRef;
uniform int blockEntityId;

in vec2 vTexCoord;
in vec2 vLmCoord;
in vec4 vColor;
in vec3 vNormalView;

/* DRAWBUFFERS:012 */
layout(location = 0) out vec4 outAlbedo;
layout(location = 1) out vec4 outNormal;
layout(location = 2) out vec4 outLightmap;

void main() {
    vec4 tex = texture(gtexture, vTexCoord) * vColor;
    if (tex.a < max(alphaTestRef, 0.05)) discard;

    vec3 albedo2020 = srgbToLinear2020(tex.rgb);
    float matEnc = (blockEntityId == 10030) ? (30.0 / 255.0) : 0.0;
    outAlbedo   = vec4(albedo2020, tex.a);
    outNormal   = vec4(normalize(vNormalView) * 0.5 + 0.5, 0.60);
    outLightmap = vec4(clamp(vLmCoord, 0.0, 1.0), matEnc, 1.0);
}
