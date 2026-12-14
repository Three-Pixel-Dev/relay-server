package com.expnai.relay.features.promote.render.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import com.expnai.relay.features.promote.service.PromoteMediaSelector.CoverMedia;

/**
 * Pure deterministic per-variant media & motion selector for flip-through promo Shorts.
 * Makes each Short in a 10-video batch visibly distinct (pages, order, cover placement,
 * cover variant rotation, and zoom direction) while remaining reproducible per variant.
 */
public final class FlipThroughVariantSelector {

	public static final int MAX_INTERIOR_PAGES = FlipThroughTimeline.MAX_IMAGES - 1;
	public static final int BATCH_SIZE = 10;

	private FlipThroughVariantSelector() {
	}

	/** Variant 0 and even variants place the cover first; odd variants place it last as an end card. */
	public static boolean isCoverLast(int variantIndex) {
		return Math.floorMod(Math.max(0, variantIndex), 2) == 1;
	}

	/** Even variants zoom in (1.00 -> 1.035); odd variants zoom out (1.035 -> 1.00). */
	public static boolean isZoomOut(int variantIndex) {
		return Math.floorMod(Math.max(0, variantIndex), 2) == 1;
	}

	/**
	 * Selects which readable cover to use for a given variant.
	 * Variant 0 always uses the chosen cover at {@code chosenPos}; variants 1..9 rotate across readable covers.
	 */
	public static <T> T selectCover(List<T> readableCovers, int chosenPos, int variantIndex) {
		if (readableCovers == null || readableCovers.isEmpty()) {
			return null;
		}
		int v = Math.max(0, variantIndex);
		int base = (chosenPos >= 0 && chosenPos < readableCovers.size()) ? chosenPos : 0;
		int idx = Math.floorMod(base + v, readableCovers.size());
		return readableCovers.get(idx);
	}

	/**
	 * Convenience overload for {@link CoverMedia}: finds the chosen cover position by matching the
	 * preferred storage key / owner path, then rotates across readable covers.
	 */
	public static CoverMedia selectCover(
			List<CoverMedia> readableCovers,
			String preferredStorageKey,
			String preferredOwnerPath,
			int variantIndex) {
		if (readableCovers == null || readableCovers.isEmpty()) {
			return null;
		}
		int chosenPos = findChosenCoverPosition(readableCovers, preferredStorageKey, preferredOwnerPath);
		return selectCover(readableCovers, chosenPos, variantIndex);
	}

	public static int findChosenCoverPosition(
			List<CoverMedia> readableCovers,
			String preferredStorageKey,
			String preferredOwnerPath) {
		if (readableCovers == null || readableCovers.isEmpty()) {
			return 0;
		}
		if (preferredOwnerPath != null && !preferredOwnerPath.isBlank()) {
			for (int i = 0; i < readableCovers.size(); i++) {
				CoverMedia c = readableCovers.get(i);
				if (Objects.equals(c.storageKey(), preferredStorageKey)
						&& Objects.equals(c.ownerPath(), preferredOwnerPath)) {
					return i;
				}
			}
		}
		if (preferredStorageKey != null && !preferredStorageKey.isBlank()) {
			for (int i = 0; i < readableCovers.size(); i++) {
				if (Objects.equals(readableCovers.get(i).storageKey(), preferredStorageKey)) {
					return i;
				}
			}
		}
		return 0;
	}

	/**
	 * Selects up to {@value #MAX_INTERIOR_PAGES} interior pages for the given variant.
	 * <ul>
	 *   <li>If n &gt; 8: picks k = 8 pages in a strided window starting at
	 *       {@code offset = round(variant * n / 10) mod n} with {@code step = max(1, (n - 1) / k)}
	 *       (avoiding full-ring stride collisions when k divides n), then sorts indices ascending.</li>
	 *   <li>If n &lt;= 8: uses all n pages rotated to start at {@code variant mod n}.</li>
	 * </ul>
	 */
	public static <T> List<T> selectPages(List<T> usablePages, int variantIndex) {
		if (usablePages == null || usablePages.isEmpty()) {
			return List.of();
		}
		int n = usablePages.size();
		int v = Math.max(0, variantIndex);
		if (n <= MAX_INTERIOR_PAGES) {
			int start = Math.floorMod(v, n);
			List<T> rotated = new ArrayList<>(n);
			for (int i = 0; i < n; i++) {
				rotated.add(usablePages.get((start + i) % n));
			}
			return List.copyOf(rotated);
		}
		int k = MAX_INTERIOR_PAGES;
		int offset = Math.floorMod((int) Math.round((double) v * n / BATCH_SIZE), n);
		int step = Math.max(1, (n - 1) / k);
		List<Integer> indices = new ArrayList<>(k);
		for (int j = 0; j < k; j++) {
			indices.add((offset + j * step) % n);
		}
		Collections.sort(indices);
		List<T> picked = new ArrayList<>(k);
		for (int idx : indices) {
			picked.add(usablePages.get(idx));
		}
		return List.copyOf(picked);
	}

	/**
	 * Orders cover + selected interior pages into the display sequence:
	 * cover first for even variants, cover last for odd variants.
	 */
	public static <T> List<T> orderSequence(T cover, List<T> selectedPages, int variantIndex) {
		List<T> pages = selectedPages == null ? List.of() : selectedPages;
		if (cover == null) {
			return List.copyOf(pages);
		}
		List<T> ordered = new ArrayList<>(pages.size() + 1);
		if (isCoverLast(variantIndex)) {
			ordered.addAll(pages);
			ordered.add(cover);
		}
		else {
			ordered.add(cover);
			ordered.addAll(pages);
		}
		return List.copyOf(ordered);
	}
}
