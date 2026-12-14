package com.expnai.relay.features.promote.render.runtime;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-function timeline builder for flip-through videos.
 * Computes hold durations and page-turn segments to target ~18s runtime
 * with cycling support for small image sets.
 */
public final class FlipThroughTimeline {

	public static final double TARGET_SEC = 18.0;
	public static final double MAX_SEC = 20.0;
	public static final double TURN_SEC = 0.8;
	public static final double MIN_HOLD_SEC = 1.5;
	public static final double ABSOLUTE_MIN_HOLD_SEC = 1.2;
	public static final double MAX_HOLD_SEC = 4.0;
	public static final double COVER_EXTRA_SEC = 0.5;
	public static final int MAX_IMAGES = 9;
	public static final int FPS = 30;

	private FlipThroughTimeline() {
	}

	public record Segment(int imageIndex, int holdFrames) {
	}

	public record Timeline(List<Segment> segments, int totalFrames, double durationSeconds) {
	}

	/**
	 * Build a timeline from n usable images (cover first if present).
	 * n must be >= 2.
	 */
	public static Timeline build(int imageCount) {
		return build(imageCount, false);
	}

	/**
	 * Build a timeline from n usable images.
	 * When {@code coverLast} is true, the cover is at index {@code n - 1}, plays last as an end card
	 * with the cover hold, and cycling repeats only interior pages ({@code 0..n-2}) before turning into the cover.
	 * n must be >= 2.
	 */
	public static Timeline build(int imageCount, boolean coverLast) {
		if (imageCount < 2) {
			throw new IllegalArgumentException("Flip-through requires at least 2 images, got " + imageCount);
		}
		int n = Math.min(imageCount, MAX_IMAGES);

		// Compute base hold
		double rawHold = (TARGET_SEC - (n - 1) * TURN_SEC) / n;
		double hold = clamp(rawHold, MIN_HOLD_SEC, MAX_HOLD_SEC);

		// Build initial sequence: cover gets extra
		List<Double> holdSecs = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			double h = hold + (i == 0 ? COVER_EXTRA_SEC : 0.0);
			holdSecs.add(h);
		}

		double totalSec = computeTotal(holdSecs, n);

		// If too short even at MAX_HOLD_SEC, cycle interior pages
		if (totalSec < TARGET_SEC) {
			// Try extending holds to max first
			List<Double> maxHolds = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				double h = MAX_HOLD_SEC + (i == 0 ? COVER_EXTRA_SEC : 0.0);
				maxHolds.add(h);
			}
			double maxTotal = computeTotal(maxHolds, n);

			if (maxTotal < TARGET_SEC) {
				// Need to cycle interior pages
				holdSecs = new ArrayList<>(maxHolds);
				int cycleIdx = 1; // start from first interior page, never repeat cover
				while (computeTotal(holdSecs, holdSecs.size()) < TARGET_SEC) {
					int imgIdx = cycleIdx % (n - 1) + 1; // cycles through 1..n-1
					holdSecs.add(MAX_HOLD_SEC);
					cycleIdx++;
					// Safety: don't exceed reasonable length
					if (holdSecs.size() > 60) break;
				}
			} else {
				// Can reach target by adjusting holds proportionally
				holdSecs = adjustHoldsToTarget(holdSecs, n, TARGET_SEC);
			}
		}

		// Convert to frames first, then cap based on actual frame count
		int turnFramesPerTurn = (int) Math.round(TURN_SEC * FPS);
		List<Integer> holdFrameCounts = new ArrayList<>();
		for (double h : holdSecs) {
			holdFrameCounts.add(Math.max(1, (int) Math.round(h * FPS)));
		}

		// Compute actual total frames
		int totalFrames = 0;
		for (int f : holdFrameCounts) {
			totalFrames += f;
		}
		totalFrames += (holdFrameCounts.size() - 1) * turnFramesPerTurn;

		// If over MAX_SEC, shrink all holds proportionally (never drop real images).
		// Only cycled segments (index >= n) may be removed.
		int maxFrames = (int) Math.round(MAX_SEC * FPS);
		if (totalFrames > maxFrames) {
			// First try removing cycled segments from the end
			while (totalFrames > maxFrames && holdFrameCounts.size() > n) {
				int removedHold = holdFrameCounts.remove(holdFrameCounts.size() - 1);
				totalFrames -= removedHold + turnFramesPerTurn;
			}
			// If still over, shrink all holds proportionally down to ABSOLUTE_MIN_HOLD_SEC
			if (totalFrames > maxFrames) {
				double turnTotalSec = (holdFrameCounts.size() - 1) * TURN_SEC;
				double availableHoldSec = MAX_SEC - turnTotalSec;
				if (availableHoldSec < holdFrameCounts.size() * ABSOLUTE_MIN_HOLD_SEC) {
					availableHoldSec = holdFrameCounts.size() * ABSOLUTE_MIN_HOLD_SEC;
				}
				double currentHoldTotalSec = 0;
				for (double h : holdSecs) {
					currentHoldTotalSec += h;
				}
				double shrinkFactor = availableHoldSec / currentHoldTotalSec;
				holdFrameCounts.clear();
				totalFrames = 0;
				for (double h : holdSecs) {
					double shrunk = Math.max(ABSOLUTE_MIN_HOLD_SEC, h * shrinkFactor);
					int frames = Math.max(1, (int) Math.round(shrunk * FPS));
					holdFrameCounts.add(frames);
					totalFrames += frames;
				}
				totalFrames += (holdFrameCounts.size() - 1) * turnFramesPerTurn;
				// Final adjustment: if rounding pushed us over, reduce largest holds
				while (totalFrames > maxFrames) {
					int maxIdx = 0;
					for (int mi = 1; mi < holdFrameCounts.size(); mi++) {
						if (holdFrameCounts.get(mi) > holdFrameCounts.get(maxIdx)) {
							maxIdx = mi;
						}
					}
					int cur = holdFrameCounts.get(maxIdx);
					if (cur <= 1) break; // cannot reduce further
					holdFrameCounts.set(maxIdx, cur - 1);
					totalFrames--;
				}
			}
		}

		// Build segments (cover hold is currently at holdFrameCounts[0]; move to last if coverLast)
		if (coverLast && holdFrameCounts.size() > 1) {
			int coverFrames = holdFrameCounts.remove(0);
			holdFrameCounts.add(coverFrames);
		}

		List<Segment> segments = new ArrayList<>();
		int finalTotalFrames = 0;
		int segCount = holdFrameCounts.size();
		for (int i = 0; i < segCount; i++) {
			int imgIdx;
			if (coverLast) {
				if (i == segCount - 1) {
					imgIdx = n - 1;
				}
				else {
					imgIdx = i % (n - 1);
				}
			}
			else if (i < n) {
				imgIdx = i;
			}
			else {
				imgIdx = ((i - n) % (n - 1)) + 1;
			}
			segments.add(new Segment(imgIdx, holdFrameCounts.get(i)));
			finalTotalFrames += holdFrameCounts.get(i);
			if (i < segCount - 1) {
				finalTotalFrames += turnFramesPerTurn;
			}
		}

		double durationSeconds = Math.round((double) finalTotalFrames / FPS * 10.0) / 10.0;
		return new Timeline(List.copyOf(segments), finalTotalFrames, durationSeconds);
	}

	private static double computeTotal(List<Double> holdSecs, int segmentCount) {
		double total = 0;
		for (double h : holdSecs) {
			total += h;
		}
		// Add turn durations between consecutive segments
		total += (holdSecs.size() - 1) * TURN_SEC;
		return total;
	}

	private static List<Double> adjustHoldsToTarget(List<Double> holdSecs, int n, double target) {
		// Scale holds proportionally to reach target
		double currentTotal = computeTotal(holdSecs, n);
		double turnTotal = (holdSecs.size() - 1) * TURN_SEC;
		double holdTotal = currentTotal - turnTotal;
		double neededHoldTotal = target - turnTotal;
		double scale = neededHoldTotal / holdTotal;

		List<Double> adjusted = new ArrayList<>();
		for (double h : holdSecs) {
			double scaled = h * scale;
			adjusted.add(clamp(scaled, MIN_HOLD_SEC, MAX_HOLD_SEC + COVER_EXTRA_SEC));
		}
		return adjusted;
	}

	private static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}
}