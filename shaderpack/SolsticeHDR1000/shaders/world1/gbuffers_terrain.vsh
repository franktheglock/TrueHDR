#version 330 compatibility
#include "../lib/config.glsl"

attribute vec4 mc_Entity;
uniform float frameTimeCounter;
uniform vec3 cameraPosition;
uniform mat4 gbufferModelViewInverse;
uniform mat4 gbufferModelView;

out vec2 vTexCoord;
out vec2 vLmCoord;
out vec4 vColor;
out vec3 vNormalView;
flat out float vMatCode;
out vec3 vWorldPos;

void main() {
    vTexCoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    vLmCoord = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
    vColor = gl_Color;
    vNormalView = normalize(gl_NormalMatrix * gl_Normal);

    int id = int(mc_Entity.x + 0.5);
    int code = 0;
    if (id == 10001) code = 1;       // Foliage (SSS + wind)
    else if (id == 10003) code = 22; // Clear glass / glass pane cutout
    else if (id == 10010) code = 10; // Warm fire emissive
    else if (id == 10011) code = 11; // Lava & magma
    else if (id == 10012) code = 12; // Soul fire
    else if (id == 10013) code = 13; // Warm glowstone/lamps
    else if (id == 10014) code = 14; // Cool sea lantern/beacon
    else if (id == 10015) code = 15; // Wide-gamut redstone/amethyst/portal
    else if (id == 10020) code = 20; // Semi-polished stone/crystal block
    else if (id == 10021) code = 21; // Ore block (glinting veins in matte rock)
    else if (id == 10022) code = 23; // High-polish metallic & gem block (iron, copper, gold, diamond)
    vMatCode = float(code);

    vec4 viewPos = gl_ModelViewMatrix * gl_Vertex;
    vec4 playerPos = gbufferModelViewInverse * viewPos;
    vWorldPos = playerPos.xyz + cameraPosition;

    if (id == 10001) {
        float sway = sin(frameTimeCounter * 1.9 + vWorldPos.x * 0.7 + vWorldPos.z * 0.5 + vWorldPos.y * 0.3) * 0.045;
        playerPos.x += sway;
        playerPos.z += sway * 0.65;
        viewPos = gbufferModelView * playerPos;
    }

    gl_Position = gl_ProjectionMatrix * viewPos;
}
