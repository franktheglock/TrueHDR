#version 330 compatibility
#include "lib/config.glsl"
#include "lib/shadow_util.glsl"

attribute vec4 mc_Entity;
uniform float frameTimeCounter;
uniform vec3 cameraPosition;
uniform mat4 shadowModelViewInverse;
uniform mat4 shadowModelView;

out vec2 vTexCoord;
out vec4 vColor;
out float vIsWater;

void main() {
    vTexCoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    vColor = gl_Color;
    int id = int(mc_Entity.x + 0.5);
    vIsWater = (id == 10002) ? 1.0 : 0.0;

    vec4 viewPos = gl_ModelViewMatrix * gl_Vertex;
    if (id == 10001) {
        vec4 playerPos = shadowModelViewInverse * viewPos;
        vec3 wp = playerPos.xyz + cameraPosition;
        float sway = sin(frameTimeCounter * 1.9 + wp.x * 0.7 + wp.z * 0.5 + wp.y * 0.3) * 0.045;
        playerPos.x += sway;
        playerPos.z += sway * 0.65;
        viewPos = shadowModelView * playerPos;
    }

    vec4 clipPos = gl_ProjectionMatrix * viewPos;
    clipPos.xy = distortShadowPos(clipPos.xy);
    gl_Position = clipPos;
}
