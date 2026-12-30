layout(location = 0) in vec3 aPos;
layout(location = 2) in vec2 aUv;
layout(location = 3) in float aMat;
layout(location = 4) in float aExtra;
uniform mat4 uLightVP;
uniform mat4 uModel;
out vec2 vUv;
flat out float vMat;
flat out float vExtra;
void main() {
    vUv = aUv;
    vMat = aMat;
    vExtra = aExtra;
    gl_Position = uLightVP * uModel * vec4(aPos, 1.0);
}
