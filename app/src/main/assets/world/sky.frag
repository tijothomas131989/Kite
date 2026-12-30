in vec2 vNdc;
uniform mat4 uInvViewProj;
uniform vec3 uSunDir;
uniform vec3 uZenith;
uniform vec3 uHorizon;
uniform vec3 uSunColor;
uniform vec2 uCloudShift;
uniform float uNight;
out vec4 frag;

vec3 aces(vec3 x) {
    return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0);
}

void main() {
    vec4 a = uInvViewProj * vec4(vNdc, -1.0, 1.0);
    vec4 b = uInvViewProj * vec4(vNdc, 1.0, 1.0);
    vec3 d = normalize(b.xyz / b.w - a.xyz / a.w);
    float e = d.z;
    float hz = pow(1.0 - max(e, 0.0), 4.0);
    vec3 c = mix(uZenith, uHorizon, hz);
    float s = max(dot(d, uSunDir), 0.0);
    // Sun (or moon) disk and glow.
    c += uSunColor * (pow(s, 900.0) * 30.0 + pow(s, 12.0) * 0.25 * (1.0 - uNight));
    // Clouds on a layer 1500 m up, thinning toward the horizon.
    if (e > 0.01) {
        vec2 p = d.xy * (1500.0 / e) + uCloudShift;
        float n = fbm(p / 1400.0) * 0.7 + fbm(p / 420.0) * 0.3;
        float cover = smoothstep(0.50, 0.78, n) * smoothstep(0.01, 0.18, e);
        float lit = 0.75 + 0.35 * fbm(p / 900.0 + uSunDir.xy * 0.6);
        vec3 cloud = mix(uHorizon * 0.9, vec3(1.0, 0.98, 0.95) * (1.0 - uNight * 0.92), lit);
        c = mix(c, cloud, cover * 0.85);
    }
    // Stars at night.
    if (uNight > 0.5 && e > 0.05) {
        vec2 g = floor(d.xy / max(e, 0.1) * 300.0);
        float st = step(0.997, hash12(g));
        c += vec3(st) * 0.8;
    }
    frag = vec4(pow(aces(c * 0.8), vec3(1.0 / 2.2)), 1.0);
}
