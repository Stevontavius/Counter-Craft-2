// Smoke grenades' clouds as volumes, ray-marched in the composite with the pack's depth and lit by its sun and sky:
// Counter-Craft 2's SmokeVolumes (the same march as its own pass without shaders, cc_smoke.fsh). Each cloud is a grid
// of half-block cells holding how far along the fill from the grenade reached it (0 the grenade, 1 its edge, more:
// empty) and how cleared it is (bullets, HE); its edges and holes eaten into billows by drifting noise on Minecraft's
// pixel grid (eighth-block voxels), shaded in flat steps where more smoke lies above it.
#ifndef CC2_SMOKE
#define CC2_SMOKE

uniform sampler2D cc_smokeTex;  // the clouds' cells: a band of rows per slot, the grid's slices side by side
uniform vec4 cc_smokeParams;    // x: how many clouds (up to 4), y: seconds (the churn)
uniform vec4 cc_smokeBox0;      // the grid's corner (camera-relative); w: its slot in cc_smokeTex
uniform vec4 cc_smokeBox1;
uniform vec4 cc_smokeBox2;
uniform vec4 cc_smokeBox3;
uniform vec4 cc_smokeLook0;     // x: how far along the fill shows now (0..1), y: density, z: block light, w: sky light
uniform vec4 cc_smokeLook1;
uniform vec4 cc_smokeLook2;
uniform vec4 cc_smokeLook3;
uniform vec4 cc_smokeLo0;       // the filled cells' bounds (camera-relative): what the march goes through
uniform vec4 cc_smokeLo1;
uniform vec4 cc_smokeLo2;
uniform vec4 cc_smokeLo3;
uniform vec4 cc_smokeHi0;
uniform vec4 cc_smokeHi1;
uniform vec4 cc_smokeHi2;
uniform vec4 cc_smokeHi3;

const vec3 CC_SMOKE_GRID = vec3(24.0, 24.0, 24.0);
const float CC_SMOKE_PIX = 8.0;
const float CC_SMOKE_CELL = 0.5;
const float CC_SMOKE_SLOTS = 8.0;
const float CC_SMOKE_FILLED = 200.0;
const float CC_SMOKE_DEPTH = 4.0;
const float CC_SMOKE_SIGMA = 3.2;

float ccSmokeHash(vec3 p) {
	p = fract(p * 0.1031);
	p += dot(p, p.zyx + 31.32);
	return fract((p.x + p.y) * p.z);
}

float ccSmokeNoise(vec3 p) {
	vec3 i = floor(p);
	vec3 f = fract(p);
	f = f * f * (3.0 - 2.0 * f);
	return mix(mix(mix(ccSmokeHash(i), ccSmokeHash(i + vec3(1, 0, 0)), f.x), mix(ccSmokeHash(i + vec3(0, 1, 0)), ccSmokeHash(i + vec3(1, 1, 0)), f.x), f.y),
			mix(mix(ccSmokeHash(i + vec3(0, 0, 1)), ccSmokeHash(i + vec3(1, 0, 1)), f.x), mix(ccSmokeHash(i + vec3(0, 1, 1)), ccSmokeHash(i + vec3(1, 1, 1)), f.x), f.y), f.z);
}

/** Cell data at grid point {@code c} (cells): how far along the fill (past 1: its edge), how cleared, how deep inside (cells). */
vec3 ccSmokeCell(float slot, vec3 c) {
	if (any(lessThan(c, vec3(0.0))) || any(greaterThan(c, CC_SMOKE_GRID))) {
		return vec3(2.0, 0.0, 0.0);
	}
	c = clamp(c, vec3(0.5), CC_SMOKE_GRID - 0.5);
	float z = c.z - 0.5;
	float z0 = floor(z);
	float z1 = min(z0 + 1.0, CC_SMOKE_GRID.z - 1.0);
	float v = (slot * CC_SMOKE_GRID.y + c.y) / (CC_SMOKE_GRID.y * CC_SMOKE_SLOTS);
	vec3 a = texture(cc_smokeTex, vec2((z0 * CC_SMOKE_GRID.x + c.x) / (CC_SMOKE_GRID.x * CC_SMOKE_GRID.z), v)).rgb;
	vec3 b = texture(cc_smokeTex, vec2((z1 * CC_SMOKE_GRID.x + c.x) / (CC_SMOKE_GRID.x * CC_SMOKE_GRID.z), v)).rgb;
	vec3 m = mix(a, b, z - z0);
	return vec3(m.r * 255.0 / CC_SMOKE_FILLED, m.g, m.b * CC_SMOKE_DEPTH);
}

/** The smoke at grid-relative {@code g} (blocks), on Minecraft's pixel grid: as cc_smoke.fsh's density. */
float ccSmokeDensity(vec4 box, vec4 look, vec3 g, float time) {
	vec3 gq = (floor(g * CC_SMOKE_PIX) + 0.5) / CC_SMOKE_PIX;
	vec3 c = ccSmokeCell(box.w, gq / CC_SMOKE_CELL);
	if (c.x > look.x + 0.3 || c.z < 0.02) {
		return 0.0;
	}
	if (c.z > CC_SMOKE_DEPTH - 1.2 && c.y < 0.01 && c.x < look.x - 0.3) {
		return look.y;
	}
	vec3 w = gq + vec3(0.0, time * 0.2, -time * 0.07);
	vec3 q = (floor(w * CC_SMOKE_PIX) + 0.5) / CC_SMOKE_PIX * 1.1;
	float n = ccSmokeNoise(q) * 0.55 + ccSmokeNoise(q * 2.3 + 7.3) * 0.3 + ccSmokeNoise(q * 4.7 + 3.1) * 0.15;
	float shape = smoothstep(look.x, look.x - 0.18, c.x + (n - 0.5) * 0.7);
	float deep = smoothstep(1.2, 2.2, c.z + (n - 0.5) * 1.6);
	float grow = smoothstep(look.x + 0.05, look.x - 0.05, c.x + (n - 0.5) * 0.25);
	float open = 1.0 - smoothstep(0.3, 0.7, c.y + (n - 0.5) * 0.5);
	return max(shape, deep * grow) * open * look.y;
}

/** The clouds over {@code col} (linear) along camera-relative direction {@code dir}, from {@code from} to {@code scene} blocks. */
vec3 ccSmoke(vec3 col, vec3 dir, float from, float scene) {
	int count = int(cc_smokeParams.x + 0.5);
	if (count == 0) {
		return col;
	}
	vec4 boxes[4] = vec4[](cc_smokeBox0, cc_smokeBox1, cc_smokeBox2, cc_smokeBox3);
	vec4 looks[4] = vec4[](cc_smokeLook0, cc_smokeLook1, cc_smokeLook2, cc_smokeLook3);
	vec4 los[4] = vec4[](cc_smokeLo0, cc_smokeLo1, cc_smokeLo2, cc_smokeLo3);
	vec4 his[4] = vec4[](cc_smokeHi0, cc_smokeHi1, cc_smokeHi2, cc_smokeHi3);
	float time = cc_smokeParams.y;
	float t0[4];
	float t1[4];
	int order[4];
	int n = 0;
	for (int k = 0; k < count; k++) {
		vec3 inv = 1.0 / mix(dir, vec3(1e-6), lessThan(abs(dir), vec3(1e-6)));
		vec3 a = los[k].xyz * inv;
		vec3 b = his[k].xyz * inv;
		vec3 near = min(a, b);
		vec3 far = max(a, b);
		float enter = max(max(max(near.x, near.y), near.z), from);
		float leave = min(min(min(far.x, far.y), far.z), scene);
		if (leave > enter) {
			int i = n++;
			t0[i] = enter;
			t1[i] = leave;
			order[i] = k;
			while (i > 0 && t0[i - 1] < t0[i]) {
				float s0 = t0[i]; t0[i] = t0[i - 1]; t0[i - 1] = s0;
				float s1 = t1[i]; t1[i] = t1[i - 1]; t1[i - 1] = s1;
				int so = order[i]; order[i] = order[i - 1]; order[i - 1] = so;
				i--;
			}
		}
	}
	float jitter = hash12(gl_FragCoord.xy + fract(time) * 61.0);
	vec3 albedo = toLinear(vec3(0.80, 0.80, 0.81));
	for (int j = 0; j < n; j++) {
		int k = order[j];
		vec4 box = boxes[k];
		vec4 look = looks[k];
		float len = t1[j] - t0[j];
		int steps = clamp(int(len / 0.25), 8, 40);
		float dt = len / float(steps);
		float t = t0[j] + dt * jitter;
		// lit as the haze it is: the sun (where the sky reaches), the sky, the block light
#if defined NETHER
		vec3 light = dimAmbient(vec3(0.0, 1.0, 0.0));
#elif defined END
		vec3 light = END_LIGHT * SUN_INTENSITY * 0.75 + dimAmbient(vec3(0.0, 1.0, 0.0));
#else
		vec3 light = sunLightColor() * 0.75 * smoothstep(0.05, 0.6, look.w) + ambientLight(vec3(0.0, 1.0, 0.0)) * look.w * look.w;
#endif
		light += vec3(1.00, 0.70, 0.42) * pow(look.z, 2.6) * 1.6 * BLOCK_LIGHT + vec3(0.012, 0.012, 0.016);
		light *= albedo;
		float through = 1.0;
		vec3 gathered = vec3(0.0);
		for (int i = 0; i < steps; i++) {
			vec3 g = dir * t - box.xyz;
			float d = ccSmokeDensity(box, look, g, time);
			if (d <= 0.002) {
				t += dt * 1.5; // (empty here: on a little faster)
				if (t > t1[j]) {
					break;
				}
				continue;
			}
			{
				vec3 up = ccSmokeCell(box.w, (g + vec3(0.0, 0.9, 0.0)) / CC_SMOKE_CELL);
				float above = clamp(up.z / 2.0, 0.0, 1.0) * (1.0 - up.y) * look.y;
				above = floor(above * 3.0 + 0.5) / 3.0; // (flat steps of shade, as Minecraft's clouds have)
				float a = 1.0 - exp(-CC_SMOKE_SIGMA * d * dt);
				gathered += through * a * light * (1.0 - 0.3 * above);
				through *= 1.0 - a;
				if (through < 0.02) {
					break;
				}
			}
			t += dt;
		}
		col = col * through + gathered;
	}
	return col;
}

#endif
