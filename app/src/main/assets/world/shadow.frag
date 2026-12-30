in vec2 vUv;
flat in float vMat;
flat in float vExtra;
out vec4 frag;
void main() {
    float t;
    vec2 p;
    if (vMat > 6.5 && vMat < 7.5) {
        float c = vExtra >= 256.0 ? palmTop(vUv, vExtra, t) : palmSide(vUv, vExtra, t);
        if (c < 0.5) discard;
    } else if (vMat > 7.5 && vMat < 8.5) {
        if (canopy(vUv, vExtra, p) < 0.5) discard;
    } else if (vMat > 0.5 && vMat < 2.5) {
        discard; // roads and shoulders lie on the ground: they cast nothing
    }
    frag = vec4(1.0);
}
