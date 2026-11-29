#version 330 compatibility

out vec2 vTexCoord;
out vec2 vLmCoord;
out vec4 vColor;
out vec3 vNormalWorld;

uniform mat4 gbufferModelViewInverse;

void main() {
    vTexCoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    vLmCoord  = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
    vColor    = gl_Color;
    vec3 nView = normalize(gl_NormalMatrix * gl_Normal);
    vNormalWorld = normalize(mat3(gbufferModelViewInverse) * nView);
    gl_Position = ftransform();
}
