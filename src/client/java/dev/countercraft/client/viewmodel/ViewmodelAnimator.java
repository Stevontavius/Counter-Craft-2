package dev.countercraft.client.viewmodel;

import java.util.Arrays;
import java.util.function.Consumer;
import net.minecraft.resources.Identifier;

/**
 * Plays one clip at a time on a viewmodel. Non-looping clips fall back to "idle" when they end. Fires the clip's
 * sound events as playback passes them. A clip can repeat one section a set number of times first (CS2's shotgun
 * reload: intro, one loop per shell, outro).
 */
public final class ViewmodelAnimator {
	private final ViewmodelAsset asset;
	private ViewmodelAsset.ClipData clip;
	private long startNanos;
	private float rate = 1f;
	private int nextEvent;
	private final float[] pose;
	/** Clip to rest in when nothing else plays ("idle", or "idle_empty" with the slide locked back). */
	private String idleRole;
	private float loopStart;
	private float loopEnd;
	private int loopsLeft;
	/** Clip time to go on from once the loop section's last pass ends (-1: straight on). */
	private float resumeAt = -1f;
	/** Crossfade from the pose shown when the clip changed (CS2's animgraph blends transitions instead of snapping). */
	private float[] blendFrom;
	private long blendStart;
	private float blendSeconds;

	public ViewmodelAnimator(ViewmodelAsset asset) {
		this(asset, "idle");
	}

	/** {@code idleRole}: the resting clip, e.g. "ads_idle" for the aim-down-sights pose of an AUG / SG 553. */
	public ViewmodelAnimator(ViewmodelAsset asset, String idleRole) {
		this.asset = asset;
		this.pose = new float[asset.boneCount * 12];
		this.idleRole = idleRole;
		play(idleRole, 1f);
	}

	public ViewmodelAsset asset() {
		return asset;
	}

	public String current() {
		return clip == null ? "" : clip.name();
	}

	/** The resting clip ("idle", "idle_empty", "ads_idle"). */
	public String idleRole() {
		return idleRole;
	}

	public boolean has(String role) {
		return asset.clips.containsKey(role);
	}

	/** Switch the resting clip (e.g. to "idle_empty" when the magazine runs dry); applies at once if resting. */
	public void setIdle(String role) {
		String r = has(role) ? role : "idle";
		if (!r.equals(idleRole)) {
			boolean resting = clip != null && clip.name().equals(idleRole);
			idleRole = r;
			if (resting) {
				play(r, 1f);
			}
		}
	}

	/** Start {@code role} from the beginning; {@code rate} > 1 plays faster. Unknown roles are ignored. */
	public void play(String role, float rate) {
		play(role, rate, defaultBlend(role));
	}

	/**
	 * A draw starts from its own first frame (the weapon comes up from below); shots and the R8's hammer pull cut in
	 * almost at once; everything else (inspect, back to idle, reloads, an interrupted inspect) eases over 0.2 s.
	 */
	private static float defaultBlend(String role) {
		if (role.startsWith("draw")) {
			return 0f;
		}
		return role.startsWith("shoot") || role.startsWith("ads_shoot") || role.equals("dryfire") || role.equals("prepare") ? 0.03f : 0.2f;
	}

	/** Start {@code role}, crossfading from the current pose over {@code blend} seconds (0 = cut). */
	public void play(String role, float rate, float blend) {
		ViewmodelAsset.ClipData c = asset.clips.get(role);
		if (c == null) {
			return;
		}
		if (clip != null && blend > 0f) {
			blendFrom = pose().clone();
			blendStart = System.nanoTime();
			blendSeconds = blend;
		} else {
			blendFrom = null;
		}
		clip = c;
		this.rate = rate;
		startNanos = System.nanoTime();
		nextEvent = 0;
		loopsLeft = 0;
		resumeAt = -1f;
	}

	/**
	 * Play {@code role}, running its [loopStart, loopEnd) section {@code passes} times in all (seconds of clip time),
	 * then going on from {@code resumeAt} (past loopEnd: what lies between is skipped, as the XM1014's reload since CS2's
	 * 2026-11 update, which repeats its loop for 3, 2 and 1 shells before the outro).
	 */
	public void playLooped(String role, float loopStart, float loopEnd, int passes, float resumeAt) {
		play(role, 1f);
		if (clip != null && clip.name().equals(role) && loopEnd > loopStart) {
			this.loopStart = loopStart;
			this.loopEnd = loopEnd;
			this.loopsLeft = Math.max(0, passes - 1);
			this.resumeAt = resumeAt > loopEnd + 1e-3f ? resumeAt : -1f;
		}
	}

	/** Keep looping the current clip's [start, end) section (seconds) until {@link #releaseHold}: a held inspect. */
	public void hold(float start, float end) {
		if (clip != null && end > start) {
			loopStart = start;
			loopEnd = end;
			loopsLeft = Integer.MAX_VALUE;
		}
	}

	/**
	 * Hold the current clip (a held inspect): loop the part of it between {@code from} and {@code to} (fractions of it),
	 * at least {@code minSeconds} long, whose ends' poses match best, so the jump back hardly shows. False (nothing
	 * held) if the clip is already past that part.
	 */
	public boolean holdBestLoop(float from, float to, float minSeconds) {
		if (clip == null) {
			return false;
		}
		float[] l = loops.computeIfAbsent(clip, c -> bestLoop(c, from, to, minSeconds));
		if (l == null || clipTime() >= l[1]) {
			return false;
		}
		hold(l[0], l[1]);
		return true;
	}

	/** Per clip: its best held loop (seconds), found once. */
	private final java.util.Map<ViewmodelAsset.ClipData, float[]> loops = new java.util.IdentityHashMap<>();

	/** The [start, end) frames in the clip's [from, to) whose poses differ least (every 2nd frame: plenty at 60 fps). */
	private float[] bestLoop(ViewmodelAsset.ClipData c, float from, float to, float minSeconds) {
		int n = asset.boneCount * 12;
		float[] m = c.mats();
		int lo = (int) (c.frames() * from), hi = Math.min(c.frames() - 1, (int) (c.frames() * to));
		int min = Math.max(2, (int) (minSeconds * c.fps()));
		int bestA = -1, bestB = -1;
		double best = Double.MAX_VALUE;
		for (int a = lo; a + min <= hi; a += 2) {
			for (int b = a + min; b <= hi; b += 2) {
				double d = 0;
				for (int i = 0, oa = a * n, ob = b * n; i < n && d < best; i++) {
					float x = m[oa + i] - m[ob + i];
					d += x * x;
				}
				if (d < best) {
					best = d;
					bestA = a;
					bestB = b;
				}
			}
		}
		return bestA < 0 ? null : new float[] {bestA / c.fps(), bestB / c.fps()};
	}

	/** Crossfade at a held loop's jump back (s): what little of a mismatch is left eases over. */
	private static final float HOLD_BLEND = 0.12f;

	/** A held section plays out: the clip runs on to its end. */
	public void releaseHold() {
		loopsLeft = 0;
	}

	/** A section is being held ({@link #hold}). */
	public boolean holding() {
		return loopsLeft > 1_000_000;
	}

	/** The current clip's length (seconds). */
	public float duration() {
		return clip == null ? 0f : clip.duration();
	}

	/** How many of the current clip's sound events whose sound's name has {@code part} in it have played so far. */
	public int eventsPassed(String part) {
		if (clip == null) {
			return 0;
		}
		float t = clipTime();
		int n = 0;
		for (ViewmodelAsset.Event e : clip.events()) {
			if (e.time() <= t && e.sound().getPath().contains(part)) {
				n++;
			}
		}
		return n;
	}

	/** Seconds into the current clip. */
	public float clipTime() {
		return clip == null ? 0f : Math.min(time(), clip.duration());
	}

	private float time() {
		return (System.nanoTime() - startNanos) / 1e9f * rate;
	}

	/** Advance: fire due sound events, return to idle when a clip finishes. Call once per frame. */
	public void update(Consumer<Identifier> sound) {
		float t = time();
		ViewmodelAsset.Event[] ev = clip.events();
		if (loopsLeft > 0 && t >= loopEnd) {
			while (nextEvent < ev.length && ev[nextEvent].time() < loopEnd) {
				sound.accept(ev[nextEvent++].sound());
			}
			// back to the start of the loop section (its sounds, e.g. the shell going in, play again)
			if (holding()) {
				blendFrom = pose().clone();
				blendStart = System.nanoTime();
				blendSeconds = HOLD_BLEND;
			}
			startNanos += (long) ((loopEnd - loopStart) / rate * 1e9);
			loopsLeft--;
			t = time();
			nextEvent = 0;
			while (nextEvent < ev.length && ev[nextEvent].time() < loopStart) {
				nextEvent++;
			}
		}
		if (loopsLeft == 0 && resumeAt > 0f && t >= loopEnd) {
			while (nextEvent < ev.length && ev[nextEvent].time() < loopEnd) {
				sound.accept(ev[nextEvent++].sound());
			}
			startNanos -= (long) ((resumeAt - loopEnd) / rate * 1e9);
			t = time();
			while (nextEvent < ev.length && ev[nextEvent].time() < resumeAt) {
				nextEvent++; // (the skipped part's sounds)
			}
			resumeAt = -1f;
		}
		while (nextEvent < ev.length && ev[nextEvent].time() <= t) {
			sound.accept(ev[nextEvent++].sound());
		}
		if (!clip.name().equals(idleRole) && t >= clip.duration()) {
			play(idleRole, 1f);
		}
	}

	/** Collapse a bone's vertices to a point (hides e.g. an unscrewed silencer). Call after {@link #pose()}. */
	public void hideBone(float[] pose, String bone) {
		Integer i = asset.bones.get(bone);
		if (i != null) {
			Arrays.fill(pose, i * 12, i * 12 + 12, 0f);
		}
	}

	/** Current skinning matrices (bones x 12 floats), linearly blended between the two nearest baked frames. */
	public float[] pose() {
		float f = Math.min(time(), clip.duration()) * clip.fps();
		int f0 = Math.min((int) f, clip.frames() - 1);
		int f1 = Math.min(f0 + 1, clip.frames() - 1);
		float a = f - f0;
		int n = asset.boneCount * 12;
		float[] m = clip.mats();
		int o0 = f0 * n;
		int o1 = f1 * n;
		for (int i = 0; i < n; i++) {
			pose[i] = m[o0 + i] + (m[o1 + i] - m[o0 + i]) * a;
		}
		if (blendFrom != null) {
			float w = (System.nanoTime() - blendStart) / 1e9f / blendSeconds;
			if (w >= 1f) {
				blendFrom = null;
			} else {
				float k = w * w * (3f - 2f * w); // smoothstep
				for (int i = 0; i < n; i++) {
					pose[i] = blendFrom[i] + (pose[i] - blendFrom[i]) * k;
				}
			}
		}
		return pose;
	}
}
