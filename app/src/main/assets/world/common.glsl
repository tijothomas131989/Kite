// Shared by the world and shadow shaders (D77). Materials: domain/usecase/WorldGeometry.kt (Mat).
// Noise and leaf shapes are computed here: the world view uses no picture files.

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = hash12(i);
    float b = hash12(i + vec2(1.0, 0.0));
    float c = hash12(i + vec2(0.0, 1.0));
    float d = hash12(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float fbm(vec2 p) {
    float s = 0.0;
    float a = 0.5;
    for (int i = 0; i < 4; i++) {
        s += a * vnoise(p);
        p = p * 2.03 + vec2(17.1, 9.3);
        a *= 0.5;
    }
    return s;
}

// A coconut palm's fronds on a vertical card. uv 0..1; the crown sits at 58% of the height.
// Returns coverage 0..1 and the distance along the frond in t (0 at the crown, 1 at the tip).
float palmSide(vec2 uv, float seed, out float t) {
    float x = (uv.x - 0.5) * 2.0;           // −1..1 across, in crown radii
    float z = uv.y * 1.3 - 0.75;            // −0.75..0.55, crown at 0
    t = abs(x);
    float cover = 0.0;
    for (int f = 0; f < 3; f++) {
        float k = 0.35 + float(f) * 0.55 + fract(seed * 0.137 + float(f) * 0.31) * 0.25;
        float lift = 0.32 - float(f) * 0.12;
        float zc = lift * t - k * t * t;     // rises a little, then droops
        float w = 0.11 * sin(3.1416 * min(t, 1.0)) + 0.012;
        // Leaflets: slanted gaps along the frond.
        float g = t * 22.0 + (z - zc) * 7.0 * sign(x) + float(f) * 0.4;
        float fw = fwidth(g);
        // Far away the leaflets blur into a solid frond instead of flickering stripes.
        float leaf = mix(smoothstep(0.45 - fw, 0.45 + fw, fract(g)), 1.0, smoothstep(0.25, 0.6, fw));
        float inside = step(abs(z - zc), w) * step(t, 1.0);
        float rib = step(abs(z - zc), 0.012) * step(t, 0.95);
        cover = max(cover, max(inside * leaf, rib));
    }
    return cover;
}

// A palm crown seen from above on the flat card: nine fronds in a star.
float palmTop(vec2 uv, float seed, out float t) {
    vec2 p = (uv - 0.5) * 2.0;
    t = length(p);
    float a = atan(p.y, p.x) + seed;
    float n = 9.0;
    float s = abs(fract(a / 6.2832 * n + 0.5) - 0.5) / n * 6.2832; // angle to the nearest frond
    float w = 0.16 * (1.0 - t) * sin(3.1416 * min(t, 1.0)) + 0.01;
    float g = t * 24.0 + s * 30.0;
    float leaf = mix(step(0.3, fract(g)), 1.0, smoothstep(0.25, 0.6, fwidth(g)));
    return step(s * t, w) * step(t, 1.0) * max(leaf, step(s * t, 0.012));
}

// A leafy tree's crown on a vertical card: a lumpy round shape with gaps between leaf clusters.
float canopy(vec2 uv, float seed, out vec2 p) {
    p = (uv - 0.5) * 2.0;
    float d = length(p * vec2(1.0, 1.12));
    float edge = 0.78 + 0.22 * fbm(vec2(atan(p.y, p.x) * 2.0 + seed, seed));
    float holes = fbm(p * 4.5 + seed * 3.1);
    return step(d, edge) * step(0.3, holes + (1.0 - d) * 0.35);
}
