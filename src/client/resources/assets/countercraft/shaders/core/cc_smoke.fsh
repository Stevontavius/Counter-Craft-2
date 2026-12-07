#version 330
#extension GL_ARB_separate_shader_objects : require

// Counter-Craft 2: smoke grenades' clouds as volumes (SmokeVolumes), drawn over the 3D world before the viewmodel. Each
// cloud is a grid of half-block cells, each holding how far along the fill from the grenade reached it (0 the grenade,
// 1 its edge, past that empty), how cleared it is (bullets, HE grenades; it rolls back in) and how deep inside the cloud
// it is (the smoke is drawn by that, so what pours down a ledge is as solid as the rest). Along each pixel's line
// of sight, up to what's there (the depth buffer), the march through each cloud's grid gathers the smoke: dense inside,
// its edges (and the cleared holes' rims) eaten into billows by drifting noise on Minecraft's pixel grid (eighth-block
// voxels), shaded in a few flat steps darker where more smoke lies above it, lit by Minecraft's light where it is. The
// clouds are blended far to near. Where what's there is a water surface (the cells say where the water is), the march
// carries on under it, down to the ground, the smoke there tinted by the water and fainter.

uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
uniform sampler2D SmokeSampler; // the clouds' cells: a band of GRID.y rows per slot, GRID.z slices side by side
uniform sampler2D LightSampler; // Minecraft's light map (block light across, sky light down)

layout(std140) uniform SmokeInfo {
    mat4 InvViewProj; // NDC to a camera-relative position
    vec4 Params;      // x: 1 when depth runs 0..1, y: seconds (the churn), z: how many clouds, w: 1 with the eye in water
    vec4 Box[8];      // the grid's corner (camera-relative); w: its slot in SmokeSampler
    vec4 Look[8];     // x: how far along the fill shows now (0..1), y: density, z: block light, w: sky light (0..1)
    vec4 Lo[8];       // the filled cells' bounds (camera-relative): what the march goes through
    vec4 Hi[8];
};

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

const vec3 GRID = vec3(24.0, 24.0, 24.0);
/** The billows' voxels: eighth-block cubes (two of Minecraft's pixels), so the smoke's edges match its blocky art. */
const float PIX = 8.0;
const float CELL = 0.5;
const float SLOTS = 8.0;
const float FILLED = 200.0;
const float DEPTH_MAX = 4.0;
/** How much of the smoke under a water surface shows through it. */
const float UNDER_SHOW = 0.6;
/** How thick the smoke is (per block at full density): a block or two of it hides what's behind. */
const float SIGMA = 3.2;
/** CS2's light grey smoke. */
const vec3 SMOKE = vec3(0.80, 0.80, 0.81);

float hash13(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.zyx + 31.32);
    return fract((p.x + p.y) * p.z);
}

float noise3(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(mix(hash13(i), hash13(i + vec3(1, 0, 0)), f.x), mix(hash13(i + vec3(0, 1, 0)), hash13(i + vec3(1, 1, 0)), f.x), f.y),
            mix(mix(hash13(i + vec3(0, 0, 1)), hash13(i + vec3(1, 0, 1)), f.x), mix(hash13(i + vec3(0, 1, 1)), hash13(i + vec3(1, 1, 1)), f.x), f.y), f.z);
}

/** Cell data at grid point {@code c} (cells) of slot {@code slot}: how far along the fill (more than 1: past its edge), how cleared, how deep inside (cells). */
vec3 cellAt(float slot, vec3 c) {
    if (any(lessThan(c, vec3(0.0))) || any(greaterThan(c, GRID))) {
        return vec3(2.0, 0.0, 0.0);
    }
    c = clamp(c, vec3(0.5), GRID - 0.5);
    float z = c.z - 0.5;
    float z0 = floor(z);
    float z1 = min(z0 + 1.0, GRID.z - 1.0);
    float v = (slot * GRID.y + c.y) / (GRID.y * SLOTS);
    vec3 a = texture(SmokeSampler, vec2((z0 * GRID.x + c.x) / (GRID.x * GRID.z), v)).rgb;
    vec3 b = texture(SmokeSampler, vec2((z1 * GRID.x + c.x) / (GRID.x * GRID.z), v)).rgb;
    vec3 m = mix(a, b, z - z0);
    return vec3(m.r * 255.0 / FILLED, m.g, m.b * DEPTH_MAX);
}

/** What the cell at grid-relative point {@code g} (blocks) of slot {@code slot} is: 1 open, 0.5 water, 0 solid (outside: open). */
float kindAt(float slot, vec3 g) {
    ivec3 c = ivec3(floor(g / CELL));
    if (any(lessThan(c, ivec3(0))) || any(greaterThanEqual(c, ivec3(GRID)))) {
        return 1.0;
    }
    return texelFetch(SmokeSampler, ivec2(c.z * int(GRID.x) + c.x, int(slot) * int(GRID.y) + c.y), 0).a;
}

/**
 * Cloud k's smoke at grid-relative point {@code g} (blocks), on Minecraft's pixel grid (eighth-block voxels): there once
 * the burst reaches it (the fill's order), as solid as it is deep inside the cloud, its rim and any cleared hole eaten
 * into billows by drifting noise.
 */
float density(int k, vec3 g, float time) {
    vec3 gq = (floor(g * PIX) + 0.5) / PIX;
    vec3 c = cellAt(Box[k].w, gq / CELL);
    float edge = Look[k].x;
    if (c.x > edge + 0.3 || c.z < 0.02) {
        return 0.0;
    }
    if (c.z > DEPTH_MAX - 1.2 && c.y < 0.01 && c.x < edge - 0.3) {
        return Look[k].y; // deep inside: all smoke
    }
    vec3 w = gq + vec3(0.0, time * 0.2, -time * 0.07);
    vec3 q = (floor(w * PIX) + 0.5) / PIX * 1.1;
    float n = noise3(q) * 0.55 + noise3(q * 2.3 + 7.3) * 0.3 + noise3(q * 4.7 + 3.1) * 0.15;
    // its shape: billows out from the grenade as far as the fill's order says (the dome), and solid wherever it's deep
    // inside the cloud (what pours down a ledge), each edge eaten by the noise
    float shape = smoothstep(edge, edge - 0.18, c.x + (n - 0.5) * 0.7);
    float deep = smoothstep(1.2, 2.2, c.z + (n - 0.5) * 1.6);
    float grow = smoothstep(edge + 0.05, edge - 0.05, c.x + (n - 0.5) * 0.25);
    float open = 1.0 - smoothstep(0.3, 0.7, c.y + (n - 0.5) * 0.5);
    return max(shape, deep * grow) * open * Look[k].y;
}

void main() {
    vec3 col = texture(InSampler, texCoord).rgb;
    int count = int(Params.z + 0.5);
    float depth = texture(DepthSampler, texCoord).r;
    bool zeroToOne = Params.x > 0.5;
    vec4 h = InvViewProj * vec4(texCoord * 2.0 - 1.0, zeroToOne ? depth : depth * 2.0 - 1.0, 1.0);
    float scene = length(h.xyz / h.w);
    if (!(scene < 1e5) || depth >= 0.99999) {
        scene = 1e6; // the sky (or the far plane of reversed depth)
    }
    vec4 m = InvViewProj * vec4(texCoord * 2.0 - 1.0, zeroToOne ? 0.5 : 0.0, 1.0);
    vec3 dir = normalize(m.xyz / m.w);
    float time = Params.y;

    // what's there is a water surface (just past it, a cloud's cells say water): the clouds go on under it
    float under = 1e6;
    if (Params.w < 0.5 && scene < 1e5) {
        vec3 past = dir * (scene + 0.04);
        for (int k = 0; k < count; k++) {
            float w = kindAt(Box[k].w, past - Box[k].xyz);
            if (w > 0.25 && w < 0.75) {
                under = scene;
            }
        }
    }
    vec3 tint = col / max(max(col.r, col.g), max(col.b, 1e-3));
    tint = mix(vec3(1.0), tint, 0.8);

    // the clouds the line of sight crosses in front of what's there, far to near
    float t0[8];
    float t1[8];
    int order[8];
    int n = 0;
    for (int k = 0; k < count; k++) {
        vec3 lo = Lo[k].xyz;
        vec3 hi = Hi[k].xyz;
        vec3 inv = 1.0 / mix(dir, vec3(1e-6), lessThan(abs(dir), vec3(1e-6)));
        vec3 a = lo * inv;
        vec3 b = hi * inv;
        vec3 near = min(a, b);
        vec3 far = max(a, b);
        float enter = max(max(max(near.x, near.y), near.z), 0.0);
        float leave = min(min(min(far.x, far.y), far.z), under < 1e5 ? 1e6 : scene);
        if (leave > enter) {
            int i = n++;
            t0[i] = enter;
            t1[i] = leave;
            order[i] = k;
            // keep them sorted, the farthest first
            while (i > 0 && t0[i - 1] < t0[i]) {
                float s0 = t0[i]; t0[i] = t0[i - 1]; t0[i - 1] = s0;
                float s1 = t1[i]; t1[i] = t1[i - 1]; t1[i - 1] = s1;
                int so = order[i]; order[i] = order[i - 1]; order[i - 1] = so;
                i--;
            }
        }
    }
    float jitter = fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233)) + time) * 43758.5453);
    for (int j = 0; j < n; j++) {
        int k = order[j];
        float len = t1[j] - t0[j];
        int steps = clamp(int(len / 0.25), 8, 40);
        float dt = len / float(steps);
        float t = t0[j] + dt * jitter;
        vec2 lm = clamp(vec2(Look[k].z, Look[k].w) * (15.0 / 16.0) + 0.5 / 16.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0));
        vec3 light = SMOKE * texture(LightSampler, lm).rgb;
        float through = 1.0;
        vec3 gathered = vec3(0.0);
        for (int i = 0; i < steps; i++) {
            vec3 g = dir * t - Box[k].xyz;
            bool below = t > under;
            if (below && kindAt(Box[k].w, g) < 0.25) {
                break; // (the ground under the water)
            }
            float d = density(k, g, time) * (below ? UNDER_SHOW : 1.0);
            if (d <= 0.002) {
                t += dt * 1.5; // (empty here: on a little faster)
                if (t > t1[j]) {
                    break;
                }
                continue;
            }
            {
                // shaded by the smoke above (its fill only, no churn: cheaper)
                vec3 up = cellAt(Box[k].w, (g + vec3(0.0, 0.9, 0.0)) / CELL);
                float above = clamp(up.z / 2.0, 0.0, 1.0) * (1.0 - up.y) * Look[k].y;
                above = floor(above * 3.0 + 0.5) / 3.0; // (flat steps of shade, as Minecraft's clouds have)
                float a = 1.0 - exp(-SIGMA * d * dt);
                gathered += through * a * light * (1.0 - 0.3 * above) * (below ? tint : vec3(1.0));
                through *= 1.0 - a;
                if (through < 0.02) {
                    break;
                }
            }
            t += dt;
        }
        col = col * through + gathered;
    }
    fragColor = vec4(col, 1.0);
}
