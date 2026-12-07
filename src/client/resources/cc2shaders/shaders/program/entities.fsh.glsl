// Mobs, players, block entities and the hand: lit as the blocks are (no detail bump), the hurt flash kept.
#include "/lib/settings.glsl"
#include "/lib/lighting.glsl"
#include "/lib/agent.glsl"

uniform sampler2D gtexture;
uniform vec4 entityColor;
// Counter-Craft 2's meshes (set by the mod): the CS2 material's roughness (R), metalness (G), AO (B) and 1 - its
// pearlescence mask (A); its normal map (tangent space)
uniform sampler2D cc_spec;
uniform sampler2D cc_normal;

in vec2 texcoord;
in vec2 lmcoord;
in vec4 glcolor;
in vec3 viewNormal;
in vec3 viewPos;
in vec3 agentPos;
flat in int agentOverlay;

/* RENDERTARGETS: 0,1,2,9 */
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outNormal;
layout(location = 2) out vec4 outData;
// r: how much haze-lit faint stuff (smoke, blood) covers the pixel, blended in by its own alpha (see composite)
layout(location = 3) out vec4 outCover;

/**
 * Counter-Craft 2's agents, guns and viewmodel, shaded as without shaders (agent_vm.fsh: CS:GO's way), with the pack's
 * sun, sky and shadows: the normal map (in a frame from screen derivatives), diffuse for all but metal, reflections of
 * the pack's own sky above and the ground below (metal in its own colour, the rest a faint clear coat), blurred by
 * roughness, the sun's highlight, and Printstream's pearlescent sheen (EnvUp.w: the player's Pearlescence slider).
 */
vec3 agentMaterial(vec3 albedo, vec3 n) {
	vec4 spa = texture(cc_spec, texcoord);
	float rough = clamp(spa.r, 0.04, 1.0);
	float metal = spa.g;
	float ao = spa.b;
	vec3 dp1 = dFdx(viewPos);
	vec3 dp2 = dFdy(viewPos);
	vec2 duv1 = dFdx(texcoord);
	vec2 duv2 = dFdy(texcoord);
	vec3 dp2perp = cross(dp2, n);
	vec3 dp1perp = cross(n, dp1);
	vec3 t = dp2perp * duv1.x + dp1perp * duv2.x;
	vec3 b = dp2perp * duv1.y + dp1perp * duv2.y;
	float invmax = inversesqrt(max(dot(t, t), dot(b, b)) + 1e-12);
	vec3 N = normalize(mat3(t * invmax, -b * invmax, n) * (texture(cc_normal, texcoord).xyz * 2.0 - 1.0));
	if (dot(N, n) < 0.2) {
		N = n; // a degenerate frame (UV seams): the mesh normal
	}
	vec3 lin = toLinear(albedo);
	vec3 col = lightFragment(lin * (1.0 - metal * 0.85), N, viewPos, lmcoord, 0.0) * ao;
	vec3 V = normalize(-viewPos);
	vec3 f0 = mix(vec3(0.04), lin, metal);
	float nv = max(dot(N, V), 0.0);
	vec3 fresnel = f0 + (max(vec3(1.0 - rough), f0) - f0) * pow(1.0 - nv, 5.0);
	// what it reflects: the pack's sky above, the sunlit ground below, flatter the rougher it is; as much as the sky
	// reaches it (dark indoors and at night: the sky itself is)
	vec3 r = mat3(gbufferModelViewInverse) * reflect(-V, N);
	vec3 sky = skyLook(normalize(vec3(r.x, max(r.y, 0.02), r.z)));
	vec3 ground = ambientLight(vec3(0.0, -1.0, 0.0)) * 0.8;
	float blur = 0.05 + rough * 0.6;
	vec3 env = mix(ground, sky, smoothstep(-blur, blur, r.y));
	env = mix(env, (sky + ground) * 0.5, rough * rough * 0.7);
	env *= max(lmcoord.y * lmcoord.y, 0.12 * lmcoord.x);
	col += fresnel * env * mix(0.35, 1.0, metal) * ao;
	// the sun's highlight (normalized Blinn-Phong, the GGX-equivalent exponent), in its shadow
	vec3 L = normalize(shadowLightPosition);
	float nl = max(dot(N, L), 0.0);
	if (nl > 0.0 && lmcoord.y > 0.05) {
		float a = max(rough * rough, 0.03);
		float shin = min(2.0 / (a * a) - 2.0, 2048.0);
		vec3 playerPos = (gbufferModelViewInverse * vec4(viewPos, 1.0)).xyz;
		float sun = shadowVisibility(playerPos, mat3(gbufferModelViewInverse) * N, nl) * smoothstep(0.05, 0.6, lmcoord.y);
		col += f0 * pow(max(dot(N, normalize(L + V)), 0.0), shin) * nl * (shin + 8.0) / 25.0 * sunLightColor() * sun;
	}
	// pearlescence: a pastel rainbow tint shifting with the viewing angle (an APPROXIMATION of CS2's sheen, as
	// without shaders: the mask and strength are CS2's data, the colour shift is not)
	float pearl = (1.0 - spa.a) * EnvUp.w;
	if (pearl > 0.001) {
		vec3 up = mat3(gbufferModelView) * vec3(0.0, 1.0, 0.0);
		float h = (1.0 - nv) * 1.6 + dot(N, up) * 0.35 + nv * 0.15;
		vec3 rainbow = 0.5 + 0.5 * cos(6.2831853 * (h + vec3(0.0, 0.33, 0.67)));
		vec3 pastel = mix(vec3(1.0), rainbow / max(dot(rainbow, vec3(0.299, 0.587, 0.114)), 0.25), 0.15);
		col = mix(col, col * pastel, clamp(min(pearl, 2.0) * (0.2 + 0.6 * (1.0 - nv)), 0.0, 1.0));
	}
	return col;
}

/**
 * Smoke and the like (a smoke grenade's cloud, a sniper's trail: see-through billboards, vertex alpha below 0.99), lit
 * as the haze it is: the sun where it isn't shadowed and the sky, from no direction. (Iris gives a quad the normal of its
 * face: a camera-facing puff was lit as a card turned to the camera, dark with the sun overhead.)
 */
vec3 hazeLight(vec3 albedo, vec3 viewPos, vec2 lm) {
#if defined NETHER || defined END
	return lightFragment(albedo, mat3(gbufferModelView) * vec3(0.0, 1.0, 0.0), viewPos, lm, 0.0);
#else
	vec3 playerPos = (gbufferModelViewInverse * vec4(viewPos, 1.0)).xyz;
	float sun = lm.y > 0.05 ? shadowVisibility(playerPos, vec3(0.0, 1.0, 0.0), 1.0) * smoothstep(0.05, 0.6, lm.y) : 0.0;
	vec3 light = sunLightColor() * sun * 0.75 + ambientLight(vec3(0.0, 1.0, 0.0)) * lm.y * lm.y;
	light += vec3(1.00, 0.70, 0.42) * pow(lm.x, 2.6) * 1.6 * BLOCK_LIGHT + vec3(0.012, 0.012, 0.016) + nightVision * 0.5;
	return albedo * light;
#endif
}

void main() {
	if (agentOverlay >= 0) {
		// your own first-person legs: nothing nearer than the near clip (CS2's legs trick)
		if (LensEye.w > 0.0 && length(viewPos) < LensEye.w) {
			discard;
		}
		// an aimed scope: the gun behind the eyepiece glass, seen through it, isn't drawn (CS2's lens shows the world)
		if (LensNormal.w > 0.5) {
			vec3 w = agentPos - LensEye.xyz;
			float den = dot(w, LensNormal.xyz);
			float num = dot(LensCenter.xyz - LensEye.xyz, LensNormal.xyz);
			if (num > 0.0 && den > num) {
				vec3 q = LensEye.xyz + w * (num / den) - LensCenter.xyz;
				if (dot(q, q) < LensCenter.w * LensCenter.w) {
					discard;
				}
			}
		}
	}
	vec4 albedo = texture(gtexture, texcoord) * glcolor;
	// (things drawn faint on purpose, below full vertex alpha: smoke, decals' soft edges, keep their faint parts)
	if (albedo.a < (glcolor.a < 0.999 ? 0.004 : 0.1)) {
		discard;
	}
	// the hurt flash: Counter-Craft 2's meshes have it in their block (entityColor is the last entity's), the rest as is
	albedo.rgb = agentOverlay >= 0 ? (agentOverlay < 8 ? mix(albedo.rgb, vec3(1.0, 0.0, 0.0), 0.3) : albedo.rgb)
			: mix(albedo.rgb, entityColor.rgb, entityColor.a);
	vec3 n = normalize(viewNormal);
	if (agentOverlay >= 0) {
		outColor = vec4(agentMaterial(albedo.rgb, n), albedo.a);
		outNormal = vec4(n * 0.5 + 0.5, 1.0);
		outData = vec4(lmcoord, 1.0, 1.0);
		outCover = vec4(0.0);
		return;
	}
	// the texture's own alpha: a name tag's see-through background and text blend (mobs, drawn without blending, don't care)
	outColor = vec4(glcolor.a < 0.99 ? hazeLight(toLinear(albedo.rgb), viewPos, lmcoord)
			: lightFragment(toLinear(albedo.rgb), n, viewPos, lmcoord, 0.0), albedo.a);
	// what's drawn faint on purpose (a smoke grenade's cloud, decals' edges) leaves the surface behind its normal, and
	// marks itself (data.b 0) so the ambient occlusion doesn't shade it as a surface
	bool faint = glcolor.a < 0.999;
	outNormal = vec4(n * 0.5 + 0.5, faint ? 0.0 : 1.0);
	outData = vec4(lmcoord, faint ? 0.0 : 1.0, 1.0);
	// (decals, at vertex alpha 254, lie on their surface and haze with it)
	outCover = glcolor.a < 0.99 ? vec4(1.0, 0.0, 0.0, albedo.a) : vec4(0.0);
}
