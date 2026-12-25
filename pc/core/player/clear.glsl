//!DESC SeriesHub clear picture
//!HOOK OUTPUT
//!BIND HOOKED
// Sharpness without halos (AMD's RCAS formula), local contrast from a wide soft copy of the picture, and a little more colour.
float Y(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
vec3 at(vec2 d) { return clamp(HOOKED_texOff(d).rgb, 0.0, 1.0); }
vec4 hook() {
    float u = max(1.0, HOOKED_size.y / 1080.0) * 1.3;
    vec3 e = at(vec2(0.0)), b = at(vec2(0.0, -u)), d = at(vec2(-u, 0.0)), f = at(vec2(u, 0.0)), h = at(vec2(0.0, u));
    vec3 mn = min(min(b, d), min(f, h)), mx = max(max(b, d), max(f, h));
    vec3 lo = min(mn, e) / (4.0 * mx + 0.001), hi = (1.0 - max(mx, e)) / (4.0 * mn - 4.001);
    vec3 l = max(-lo, hi);
    float k = clamp(max(l.r, max(l.g, l.b)), -0.1875, 0.0);
    vec3 c = (k * (b + d + f + h) + e) / (4.0 * k + 1.0);
    float r = HOOKED_size.y / 135.0, w = 0.0;
    for (int i = 0; i < 12; i++) {
        float a = 2.399963 * float(i);
        w += Y(at(r * sqrt((float(i) + 0.5) / 12.0) * vec2(cos(a), sin(a))));
    }
    float y = Y(e), g = y - w / 12.0;
    g = sign(g) * max(abs(g) - 0.006, 0.0);
    c += clamp(g * 0.55, -0.09, 0.09) * (0.35 + 2.6 * y * (1.0 - y));
    float n = Y(c);
    c = mix(vec3(n), c, 1.12);
    return vec4(clamp(c, 0.0, 1.0), 1.0);
}
