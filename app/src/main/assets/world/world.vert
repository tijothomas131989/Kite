layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aUv;
layout(location = 3) in float aMat;
layout(location = 4) in float aExtra;

uniform mat4 uViewProj;
uniform mat4 uModel;
uniform mat4 uLightVP;
uniform vec3 uEye;

out vec3 vPos;
out vec3 vN;
out vec2 vUv;
flat out float vMat;
flat out float vExtra;
out vec4 vLight;
out float vDist;

void main() {
    vec4 wp = uModel * vec4(aPos, 1.0);
    vPos = wp.xyz;
    vN = normalize(mat3(uModel) * aNormal);
    vUv = aUv;
    vMat = aMat;
    vExtra = aExtra;
    vLight = uLightVP * wp;
    vDist = length(wp.xyz - uEye);
    gl_Position = uViewProj * wp;
}
