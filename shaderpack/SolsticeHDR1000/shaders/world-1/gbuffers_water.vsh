#version 330 compatibility
#include "../lib/config.glsl"

attribute vec4 mc_Entity;
uniform vec3 cameraPosition;
uniform mat4 gbufferModelViewInverse;

out vec2 vTexCoord;
out vec2 vLmCoord;
out vec4 vColor;
out vec3 vNormalView;
out vec3 vNormalWorld;
out vec3 vWorldPos;
out vec3 vViewPos;
flat out float vMatCode;

void main() {
    vTexCoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    vLmCoord = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
    vColor = gl_Color;
    vNormalView = normalize(gl_NormalMatrix * gl_Normal);
    vNormalWorld = normalize(mat3(gbufferModelViewInverse) * vNormalView);

    int id = int(mc_Entity.x + 0.5);
    int code = 3; // Default translucent (stained glass/ice)
    if (id == 10002) code = 2; // Water
    else if (id == 10004) code = 4; // Clear glass / glass_pane
    else if (id == 10015) code = 15; // Nether portal / stained glowing translucent
    vMatCode = float(code);

    vec4 viewPos = gl_ModelViewMatrix * gl_Vertex;
    vViewPos = viewPos.xyz;
    vec4 playerPos = gbufferModelViewInverse * viewPos;
    vWorldPos = playerPos.xyz + cameraPosition;

    gl_Position = gl_ProjectionMatrix * viewPos;
}
