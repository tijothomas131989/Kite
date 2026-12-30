in vec3 vPos;
in vec3 vN;
in vec2 vUv;
flat in float vMat;
flat in float vExtra;
in vec4 vLight;
in float vDist;
float gDist; // per pixel: gDist is wrong across the huge ground quad

uniform vec3 uEye;
uniform vec3 uSunDir;      // toward the sun (or moon)
uniform vec3 uSunColor;
uniform vec3 uSkyColor;    // light from the sky above
uniform vec3 uBounce;      // light from the ground below
uniform vec3 uFogColor;
uniform float uFogDensity;
uniform vec3 uCarColor;
uniform sampler2D uCarMask; // on the car's body: red windows, green black trim, blue lamps
uniform float uNight;
uniform vec2 uOrigin;      // the build origin in map metres, so patterns never jump
uniform sampler2D uLand;   // land kinds around the origin, one byte per cell
uniform float uLandHalf;
uniform highp sampler2DShadow uShadow;
uniform float uShadowTexel;

out vec4 frag;

const float M_GROUND = 0.0;
const float M_ROAD = 1.0;
const float M_SHOULDER = 2.0;
const float M_WALL = 3.0;
const float M_TILE = 4.0;
const float M_FLAT = 5.0;
const float M_TRUNK = 6.0;
const float M_PALM = 7.0;
const float M_CANOPY = 8.0;
const float M_PAINT = 9.0;
const float M_GLASS = 10.0;
const float M_TYRE = 11.0;
const float M_RIM = 12.0;
const float M_TAIL = 13.0;
const float M_PLATE = 14.0;
const float M_TRIM = 15.0;
const float M_HEAD = 16.0;
const float M_CHROME = 19.0;
const float M_CHEVRON = 17.0;
const float M_HILLS = 18.0;
const float M_ROUTE = 20.0;

bool is(float m) { return abs(vMat - m) < 0.5; }

vec3 aces(vec3 x) {
    return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0);
}

vec3 lin(vec3 srgb) { return srgb * srgb; }

float shadowAt() {
    vec3 p = vLight.xyz / vLight.w * 0.5 + 0.5;
    if (p.x <= 0.0 || p.x >= 1.0 || p.y <= 0.0 || p.y >= 1.0 || p.z >= 1.0) return 1.0;
    float bias = 0.0015;
    float s = 0.0;
    for (int i = -1; i <= 1; i++) {
        for (int j = -1; j <= 1; j++) {
            s += texture(uShadow, vec3(p.xy + vec2(float(i), float(j)) * uShadowTexel, p.z - bias));
        }
    }
    return s / 9.0;
}

// The sky as a reflection: blue above, the horizon's haze, the ground below.
vec3 envAt(vec3 r) {
    vec3 sky = mix(uSkyColor * 1.4, uFogColor, pow(1.0 - max(r.z, 0.0), 3.0));
    vec3 ground = uBounce * 0.6;
    vec3 c = r.z > 0.0 ? sky : mix(uFogColor * 0.7, ground, min(-r.z * 4.0, 1.0));
    float s = max(dot(r, uSunDir), 0.0);
    return c + uSunColor * pow(s, 600.0) * 12.0;
}

vec3 shade(vec3 albedo, vec3 n, float specular, float gloss, float sh) {
    float ndl = max(dot(n, uSunDir), 0.0);
    vec3 amb = mix(uBounce, uSkyColor, n.z * 0.5 + 0.5);
    vec3 c = albedo * (amb + uSunColor * ndl * sh);
    vec3 v = normalize(uEye - vPos);
    vec3 h = normalize(v + uSunDir);
    c += uSunColor * specular * pow(max(dot(n, h), 0.0), gloss) * sh * step(0.0, ndl);
    return c;
}

int landAt(vec2 p) {
    vec2 uv = (p + uLandHalf) / (2.0 * uLandHalf);
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) return 255;
    return int(texture(uLand, uv).r * 255.0 + 0.5);
}

vec3 groundColor(vec2 w, out float wet) {
    wet = 0.0;
    // Wobble the land edges so the 2.4 m cells never show.
    vec2 j = (vec2(vnoise(w * 0.35), vnoise(w * 0.35 + 7.7)) - 0.5) * 3.0;
    int k = landAt(vPos.xy + j);
    float n1 = fbm(w * 0.15);
    float n2 = vnoise(w * 1.7);
    float n3 = vnoise(w * 7.0);
    float fine = mix(n3, 0.5, clamp(gDist / 60.0, 0.0, 1.0));
    vec3 grass = mix(lin(vec3(0.27, 0.36, 0.15)), lin(vec3(0.40, 0.44, 0.22)), n1);
    grass *= 0.85 + 0.3 * fine;
    vec3 soil = lin(vec3(0.55, 0.33, 0.21)) * (0.85 + 0.3 * n2); // Kerala laterite
    if (k == 0 || k == 1) { // water, wetland
        wet = 1.0;
        return lin(vec3(0.10, 0.20, 0.20));
    }
    if (k == 3 || k == 10) { // forest, plantation: shaded floor under the trees
        return mix(lin(vec3(0.17, 0.28, 0.10)), lin(vec3(0.30, 0.25, 0.14)), n1 * 0.5) * (0.8 + 0.3 * fine);
    }
    if (k == 4) { // paddy fields: bright green rows
        float rows = 0.85 + 0.15 * step(0.5, fract(w.x * 0.8 + n1 * 2.0));
        return mix(lin(vec3(0.42, 0.62, 0.20)), lin(vec3(0.55, 0.66, 0.26)), n2) * rows;
    }
    if (k == 2 || k == 5) return grass * 1.08; // park, grass
    if (k == 7 || k == 8) return mix(mix(lin(vec3(0.40, 0.39, 0.36)), soil, 0.3 * n1), grass, 0.35 * smoothstep(0.5, 0.7, n2)) * (0.85 + 0.25 * fine); // paved
    // Beside roads: dusty red earth with weeds; round the houses: swept yards and grass.
    if (k == 100) return mix(soil * 0.8, grass * 0.9, 0.45 * smoothstep(0.35, 0.65, n1 + 0.2 * n2)) * (0.85 + 0.25 * fine);
    if (k == 101) return mix(mix(soil, lin(vec3(0.36, 0.33, 0.29)), 0.5), grass, 0.5 * smoothstep(0.4, 0.6, n1)) * (0.85 + 0.25 * fine);
    // Yards and open land: grass with bare red earth showing through.
    return mix(grass, soil, smoothstep(0.55, 0.75, n1 + 0.15 * n2));
}

void main() {
    gDist = length(uEye - vPos);
    vec3 n = normalize(vN);
    vec3 v = normalize(uEye - vPos);
    vec2 w = vPos.xy + uOrigin;   // map metres: patterns stay put when the world is rebuilt
    float sh = shadowAt();
    vec3 col;
    float alpha = 1.0;
    float t;
    vec2 p;

    if (is(M_GROUND)) {
        float wet;
        vec3 a = groundColor(w, wet);
        if (wet > 0.5) {
            // Water: dark, with the sky in it and small ripples.
            vec3 rn = normalize(vec3((vnoise(w * 0.9) - 0.5) * 0.12, (vnoise(w * 0.9 + 3.0) - 0.5) * 0.12, 1.0));
            float f = 0.03 + 0.97 * pow(1.0 - max(dot(v, rn), 0.0), 5.0);
            col = mix(shade(a, rn, 0.0, 1.0, sh), envAt(reflect(-v, rn)), f);
        } else {
            col = shade(a, n, 0.0, 1.0, sh);
        }
    } else if (is(M_ROAD)) {
        float width = floor(vExtra / 8.0) / 10.0;
        float flags = mod(vExtra, 8.0);
        float across = vUv.x * width;
        float along = vUv.y;
        float g = fbm(w * 0.6);
        vec3 a = lin(vec3(0.24, 0.24, 0.25)) * (0.85 + 0.25 * g) * (0.9 + 0.2 * mix(vnoise(w * 9.0), 0.5, clamp(gDist / 40.0, 0.0, 1.0)));
        // Patches and the polished tracks of tyres.
        a *= 0.92 + 0.12 * smoothstep(0.62, 0.7, fbm(w * 0.08));
        float trackX = fract(across / (width * 0.5));
        a *= 1.0 + 0.06 * smoothstep(0.2, 0.0, abs(trackX - 0.3)) + 0.06 * smoothstep(0.2, 0.0, abs(trackX - 0.7));
        float aa = max(fwidth(across), 0.01);
        float paint = 0.0;
        if (mod(flags, 2.0) > 0.5) {
            float dash = step(fract(along / 9.0), 0.36);
            paint = max(paint, dash * (1.0 - smoothstep(0.06, 0.06 + aa, abs(across - width * 0.5))));
        }
        if (mod(floor(flags / 2.0), 2.0) > 0.5) {
            float e1 = 1.0 - smoothstep(0.08, 0.08 + aa, abs(across - 0.3));
            float e2 = 1.0 - smoothstep(0.08, 0.08 + aa, abs(across - (width - 0.3)));
            paint = max(paint, max(e1, e2));
        }
        if (mod(floor(flags / 4.0), 2.0) > 0.5) {
            float dash = step(fract(along / 9.0), 0.36);
            paint = max(paint, dash * (1.0 - smoothstep(0.06, 0.06 + aa, abs(across - width * 0.5))));
        }
        paint *= 0.75 + 0.25 * step(0.35, vnoise(w * 3.0)); // worn paint
        a = mix(a, lin(vec3(0.86, 0.86, 0.82)), paint);
        col = shade(a, n, 0.12, 24.0, sh);
    } else if (is(M_SHOULDER)) {
        vec3 soil = lin(vec3(0.46, 0.34, 0.26)) * (0.75 + 0.35 * fbm(w * 1.3));
        col = shade(mix(soil, lin(vec3(0.36, 0.38, 0.22)), 0.45 * smoothstep(0.4, 0.7, vnoise(w * 0.8))), n, 0.0, 1.0, sh);
    } else if (is(M_WALL)) {
        float seed = vExtra;
        vec3 pal[7];
        pal[0] = vec3(0.86, 0.82, 0.73); pal[1] = vec3(0.90, 0.82, 0.55); pal[2] = vec3(0.72, 0.80, 0.66);
        pal[3] = vec3(0.68, 0.78, 0.86); pal[4] = vec3(0.88, 0.72, 0.60); pal[5] = vec3(0.88, 0.87, 0.84);
        pal[6] = vec3(0.84, 0.70, 0.72);
        vec3 a = lin(pal[int(mod(seed, 7.0))]);
        float u = vUv.x;
        float h = vUv.y;
        // Rain streaks and dirt toward the bottom; a grey plinth.
        float streak = fbm(vec2(u * 1.3 + seed, h * 0.15));
        a *= 0.82 + 0.2 * streak - 0.12 * smoothstep(2.0, 0.0, h) * fbm(vec2(u * 2.0, h * 3.0));
        a *= 0.82;
        if (h < 0.45) a = lin(vec3(0.46, 0.45, 0.43)) * (0.85 + 0.2 * streak);
        // Ambient occlusion where the wall meets the ground.
        a *= 0.6 + 0.4 * smoothstep(0.0, 1.2, h);
        // Windows: one row per floor, a door now and then on the ground floor.
        float fl = mod(h, 3.2);
        float cu = fract(u / 3.0);
        float win = step(1.0, fl) * step(fl, 2.3) * step(0.3, cu) * step(cu, 0.7) * step(0.9, h);
        float frame = win * (1.0 - step(1.07, fl) * step(fl, 2.23) * step(0.33, cu) * step(cu, 0.67));
        float door = step(h, 2.1) * step(0.45, h) * step(0.08, fract(u / 11.0 + seed * 0.1)) * step(fract(u / 11.0 + seed * 0.1), 0.17);
        if (door > 0.5) a = lin(vec3(0.36, 0.22, 0.13)) * (0.8 + 0.3 * vnoise(vec2(u * 30.0, h)));
        col = shade(a, n, 0.03, 8.0, sh);
        if (win > 0.5 && frame < 0.5) {
            vec3 glass = lin(vec3(0.10, 0.13, 0.16));
            float f = 0.06 + 0.94 * pow(1.0 - max(dot(v, n), 0.0), 5.0);
            vec3 g = mix(glass * (uSkyColor + uSunColor * 0.2), envAt(reflect(-v, n)), f);
            float lit = step(0.72, hash12(vec2(floor(u / 3.0), floor(h / 3.2)) + seed)) * uNight;
            col = g + lin(vec3(1.0, 0.78, 0.45)) * lit * 1.4;
        } else if (frame > 0.5) {
            col = shade(lin(vec3(0.85, 0.85, 0.82)), n, 0.05, 10.0, sh);
        }
    } else if (is(M_TILE)) {
        // Clay tiles in rows down the slope, darker with age and moss.
        float row = fract(vUv.y / 0.32);
        float colm = fract(vUv.x / 0.24 + step(0.5, fract(vUv.y / 0.64)) * 0.5);
        vec3 a = lin(vec3(0.62, 0.27, 0.15)) * (0.75 + 0.3 * vnoise(vec2(floor(vUv.x / 0.24), floor(vUv.y / 0.32)) + vExtra));
        a *= 0.72 + 0.28 * smoothstep(0.0, 0.25, row);
        a *= 0.9 + 0.1 * smoothstep(0.0, 0.12, min(colm, 1.0 - colm));
        a = mix(a, lin(vec3(0.20, 0.20, 0.14)), 0.45 * smoothstep(0.55, 0.8, fbm(w * 0.7 + vExtra)));
        col = shade(a, n, 0.05, 12.0, sh);
    } else if (is(M_FLAT)) {
        vec3 a = lin(vec3(0.62, 0.61, 0.58)) * (0.7 + 0.35 * fbm(w * 0.5 + vExtra));
        col = shade(a, n, 0.02, 8.0, sh);
    } else if (is(M_TRUNK)) {
        float rings = 0.85 + 0.15 * step(0.5, fract(vUv.y * 7.0));
        vec3 a = lin(vec3(0.42, 0.37, 0.31)) * rings * (0.85 + 0.25 * vnoise(vec2(vUv.x * 4.0, vUv.y * 20.0) + vExtra));
        col = shade(a, n, 0.0, 1.0, sh);
    } else if (is(M_PALM)) {
        float c = vExtra >= 256.0 ? palmTop(vUv, vExtra, t) : palmSide(vUv, vExtra, t);
        if (c < 0.5) discard;
        vec3 a = mix(lin(vec3(0.16, 0.28, 0.08)), lin(vec3(0.40, 0.44, 0.16)), smoothstep(0.6, 1.0, t));
        a *= 0.8 + 0.3 * hash12(vec2(vExtra, floor(t * 26.0)));
        // Leaves: light from both sides, a little shine through.
        vec3 ln = normalize(vec3(0.0, 0.0, 1.0) + n * 0.4);
        col = shade(a, ln, 0.05, 16.0, sh) * 0.85 + a * uSunColor * 0.12 * sh;
    } else if (is(M_CANOPY)) {
        if (canopy(vUv, vExtra, p) < 0.5) discard;
        vec3 right = normalize(cross(vec3(0.0, 0.0, 1.0), n));
        float d = min(length(p), 1.0);
        vec3 sn = normalize(right * p.x + vec3(0.0, 0.0, 1.0) * p.y + (dot(n, v) > 0.0 ? n : -n) * sqrt(1.0 - d * d));
        vec3 a = mix(lin(vec3(0.13, 0.26, 0.09)), lin(vec3(0.26, 0.40, 0.14)), fbm(p * 3.0 + vExtra));
        a *= 0.65 + 0.35 * (1.0 - d * 0.8);
        col = shade(a, sn, 0.04, 10.0, sh);
    } else if (is(M_PAINT)) {
        // The car's body: the owner's paint, with the windows, trim and lamps where the mask says.
        vec3 mk = texture(uCarMask, vUv).rgb;
        vec3 a = lin(uCarColor);
        float f = 0.04 + 0.96 * pow(1.0 - max(dot(v, n), 0.0), 5.0);
        col = shade(a, n, 1.2, 90.0, sh);
        col = mix(col, envAt(reflect(-v, n)) * 0.8, f * 0.6);
        col = mix(col, shade(lin(vec3(0.05)), n, 0.2, 20.0, sh), mk.g);
        float fg = 0.08 + 0.92 * pow(1.0 - max(dot(v, n), 0.0), 5.0);
        vec3 glass = mix(lin(vec3(0.02, 0.025, 0.03)), envAt(reflect(-v, n)), max(fg, 0.18));
        glass += uSunColor * pow(max(dot(n, normalize(v + uSunDir)), 0.0), 200.0) * 2.0 * sh;
        col = mix(col, glass, mk.r);
        // Head lamps on the front half, tail lamps on the back.
        vec3 lamp = vExtra > 0.5
            ? shade(lin(vec3(0.80, 0.82, 0.85)), n, 1.5, 120.0, sh) + envAt(reflect(-v, n)) * 0.25 + lin(vec3(1.0, 0.95, 0.8)) * uNight * 1.5
            : lin(vec3(0.60, 0.04, 0.03)) * (0.7 + 1.3 * uNight) + envAt(reflect(-v, n)) * 0.1;
        col = mix(col, lamp, mk.b);
    } else if (is(M_GLASS)) {
        float f = 0.08 + 0.92 * pow(1.0 - max(dot(v, n), 0.0), 5.0);
        col = mix(lin(vec3(0.02, 0.025, 0.03)), envAt(reflect(-v, n)), max(f, 0.18));
        col += uSunColor * pow(max(dot(n, normalize(v + uSunDir)), 0.0), 200.0) * 2.0 * sh;
    } else if (is(M_TYRE)) {
        col = shade(lin(vec3(0.05, 0.05, 0.05)), n, 0.05, 8.0, sh);
    } else if (is(M_RIM)) {
        col = shade(lin(vec3(0.62, 0.63, 0.65)), n, 1.0, 60.0, sh);
    } else if (is(M_CHROME)) {
        col = shade(lin(vec3(0.55, 0.56, 0.58)), n, 1.5, 120.0, sh) + envAt(reflect(-v, n)) * 0.3;
    } else if (is(M_HEAD)) {
        col = shade(lin(vec3(0.80, 0.82, 0.85)), n, 1.5, 120.0, sh) + envAt(reflect(-v, n)) * 0.25;
    } else if (is(M_TAIL)) {
        col = lin(vec3(0.75, 0.05, 0.04)) * (0.6 + 1.4 * uNight) + envAt(reflect(-v, n)) * 0.1;
    } else if (is(M_PLATE)) {
        col = shade(lin(vec3(0.88, 0.88, 0.86)), n, 0.2, 20.0, sh); // blank: no number
    } else if (is(M_TRIM)) {
        col = shade(lin(vec3(0.07, 0.07, 0.08)), n, 0.1, 12.0, sh);
    } else if (is(M_CHEVRON)) {
        float x = abs(vUv.x - 0.5) * 2.0;
        float d = vUv.y - (1.0 - x) * 0.75;
        float a = step(0.0, d) * step(d, 0.3) * step(x, 1.0);
        if (a < 0.5) discard;
        col = lin(vec3(0.20, 0.55, 1.0)) * 1.6;
        alpha = 0.85;
    } else if (is(M_ROUTE)) {
        float edge = smoothstep(0.62, 0.78, abs(vUv.x - 0.5) * 2.0);
        col = mix(lin(vec3(0.10, 0.45, 0.95)), lin(vec3(0.75, 0.88, 1.0)), edge) * 1.5;
        alpha = 0.72;
    } else if (is(M_HILLS)) {
        vec3 a = mix(lin(vec3(0.20, 0.32, 0.16)), lin(vec3(0.30, 0.40, 0.22)), fbm(vec2(vUv.x * 40.0, vUv.y * 3.0)));
        col = shade(a, n, 0.0, 1.0, 1.0);
    } else {
        col = vec3(1.0, 0.0, 1.0);
    }

    // Haze: thicker far away; the far hills keep a little of their shape.
    float fogD = is(M_HILLS) ? 0.00045 : uFogDensity;
    float fog = 1.0 - exp(-gDist * fogD);
    col = mix(col, uFogColor, clamp(fog, 0.0, 1.0));
    frag = vec4(pow(aces(col * 0.8), vec3(1.0 / 2.2)), alpha);
}
