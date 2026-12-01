package com.expnai.relay.features.product.ingest;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Service;

import com.expnai.relay.domain.entity.RelayPassage;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.enums.RelayProductType;
import com.expnai.relay.features.product.ingest.SourceQualityService.SourceMass;

import lombok.RequiredArgsConstructor;

/**
 * Scales structure section count and per-section manuscript word bands to the indexed source mass
 * so short or single-talk sources produce tight, honest products instead of padded 11k-word ebooks.
 */
@Service
@RequiredArgsConstructor
public class ManuscriptBudgetService {

	private final SourceQualityService sourceQualityService;

	public record ManuscriptBudget(
			int effectiveSourceWords,
			double mediaMinutes,
			int targetSections,
			int minWordsPerSection,
			int maxWordsPerSection,
			int maxTotalWords,
			boolean scaledDown
	) {
		public String shortSourceLabel() {
			int roundedMinutes = (int) Math.round(mediaMinutes);
			if (roundedMinutes >= 2) {
				return "~" + roundedMinutes + " min of source";
			}
			return "~" + NumberFormat.getIntegerInstance(Locale.US).format(Math.max(0, effectiveSourceWords))
					+ " words of source";
		}
	}

	public ManuscriptBudget budgetFor(
			List<RelaySource> sources,
			List<RelayPassage> passages,
			RelayProductType type) {
		SourceMass mass = sourceQualityService.measureMass(sources, passages);
		return computeBudget(mass, type);
	}

	public static ManuscriptBudget computeBudget(SourceMass mass, RelayProductType type) {
		double mediaSeconds = mass != null ? Math.max(0.0, mass.mediaSeconds()) : 0.0;
		double mediaMinutes = mediaSeconds / 60.0;
		int indexedWords = mass != null ? Math.max(0, mass.wordCount()) : 0;
		int effectiveWords = Math.max(indexedWords, (int) Math.round(mediaMinutes * SourceQualityService.WORDS_PER_MINUTE));

		int typeTarget = RelayProductType.targetSectionCount(type);
		int[] typeBand = defaultSectionWordBand(type);
		int typeMin = typeBand[0];
		int typeMax = typeBand[1];
		int typeDefaultTotal = typeTarget * typeMax;

		int targetSections;
		int minWords;
		int maxWords;
		boolean scaledDown;

		if (effectiveWords < 1200) {
			targetSections = Math.min(typeTarget, 3);
			minWords = 220;
			maxWords = 380;
			scaledDown = true;
		}
		else if (effectiveWords < 2500) {
			targetSections = Math.min(typeTarget, 4);
			minWords = 280;
			maxWords = 450;
			scaledDown = true;
		}
		else if (effectiveWords < 4500) {
			targetSections = Math.min(typeTarget, 5);
			minWords = 350;
			maxWords = 550;
			scaledDown = true;
		}
		else if (effectiveWords < 7500) {
			targetSections = Math.min(typeTarget, 7);
			minWords = (int) Math.round(typeMin * 0.75);
			maxWords = (int) Math.round(typeMax * 0.75);
			scaledDown = targetSections < typeTarget || maxWords < typeMax;
		}
		else {
			targetSections = typeTarget;
			minWords = typeMin;
			maxWords = typeMax;
			scaledDown = false;
		}

		targetSections = Math.max(3, targetSections);
		int maxTotalWords = Math.min(typeDefaultTotal, Math.max(800, (int) Math.round(effectiveWords * 1.25)));
		if (!scaledDown) {
			maxTotalWords = Math.max(maxTotalWords, typeTarget * typeMin);
		}
		int perSectionCap = Math.max(220, maxTotalWords / targetSections);
		if (maxWords > perSectionCap && scaledDown) {
			maxWords = perSectionCap;
			minWords = Math.min(minWords, Math.max(180, (int) Math.round(maxWords * 0.65)));
		}

		return new ManuscriptBudget(
				effectiveWords,
				mediaMinutes,
				targetSections,
				minWords,
				maxWords,
				maxTotalWords,
				scaledDown);
	}

	private static int[] defaultSectionWordBand(RelayProductType type) {
		if (type == null) {
			return new int[] { 500, 800 };
		}
		return switch (type) {
			case EBOOK -> new int[] { 700, 1050 };
			case WORKBOOK -> new int[] { 500, 800 };
			case PLANNER -> new int[] { 300, 550 };
			case CHECKLIST -> new int[] { 250, 450 };
			case TEMPLATES -> new int[] { 400, 700 };
			case MINICOURSE -> new int[] { 500, 800 };
		};
	}
}

