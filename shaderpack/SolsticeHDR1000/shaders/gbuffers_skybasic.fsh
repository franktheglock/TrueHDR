#version 330 compatibility

/* DRAWBUFFERS:0 */
layout(location = 0) out vec4 outColor;

void main() {
    // Deferred pass renders our full physical linear Rec.2020 atmosphere + clouds
    outColor = vec4(0.0, 0.0, 0.0, 1.0);
}
