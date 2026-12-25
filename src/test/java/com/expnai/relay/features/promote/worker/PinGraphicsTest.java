package com.expnai.relay.features.promote.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import javax.imageio.ImageIO;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProductFile;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.ai.BrandingLlmService;
import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.render.runtime.BrandVisualTheme;
import com.expnai.relay.features.promote.render.runtime.ProductPdfPageExtractor;
import com.expnai.relay.features.promote.render.runtime.ProductPdfPageExtractor.ExtractedPage;
import com.expnai.relay.features.promote.worker.PinDraftBuilder.Draft;
import com.expnai.relay.features.promote.worker.PinDraftBuilder.Style;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@SuppressWarnings({ "unchecked", "rawtypes" })
class PinGraphicsTest {

	private final ObjectMapper objectMapper = new ObjectMapper();

	@TempDir
	Path tempDir;

	private static RelaySection section(String title, String text) {
		RelaySection s = new RelaySection();
		s.setTitle(title);
		s.setText(text);
		return s;
	}

	private static String prose(String... sentences) {
		return String.join(" ", sentences);
	}

	private static String richSectionText(String topic) {
		return prose(
				"When owners struggle with " + topic + ", the problem is rarely a lack of motivation or effort.",
				"Most advice tells beginners to change five habits at once without protecting their environment.",
				"Our field notes across dozens of client sessions show three repeatable rules that consistently work.")
				+ "\n\n"
				+ prose(
				"Start by deciding the plan and boundaries before the stressful moment arrives, never in the middle of it.",
				"A fifth sentence in a second paragraph should be capped by the four-sentence per-section limit.",
				"A sixth sentence in the same section must also stay outside the four-sentence per-section limit.")
				+ "\n\n1. Decide the plan and boundaries before the stressful moment arrives\n"
				+ "2. Protect the environment by removing triggers that make the habit harder to keep\n"
				+ "3. Review the results each week and adjust one small detail at a time\n"
				+ "4. Keep the routine short enough that you will actually repeat it every single day\n\n"
				+ "- Keep the leash short and steady during the first minutes of every walk\n"
				+ "- Reward calm behaviour immediately so the dog learns what earns attention\n"
				+ "- Pause and reset whenever the dog starts to pull toward a distraction\n"
				+ "- End the walk on a calm note so the next walk starts from a good place";
	}

	private static List<RelaySection> richSections(int count) {
		List<RelaySection> out = new ArrayList<>();
		for (int i = 1; i <= count; i++) {
			out.add(section("Section " + i + " " + topic(i), richSectionText(topic(i))));
		}
		return out;
	}

	private static String topic(int i) {
		return switch (i % 4) {
			case 1 -> "leash pulling";
			case 2 -> "morning routines";
			case 3 -> "evening wind-down";
			default -> "weekly planning";
		};
	}

	@Test
	void builderCapsFourSentencesPerSectionAcrossParagraphsAndKeepsSeparateLists() {
		RelaySection one = section("Morning Walk Reset", richSectionText("leash pulling"));
		List<Draft> drafts = PinDraftBuilder.build("Calm Walk Guide", List.of(one), List.of(), 0, 40, null);
		assertEquals(40, drafts.size());
		Set<String> distinctIdeas = new HashSet<>();
		for (Draft d : drafts) {
			if (d.style() == Style.IDEA && d.repeat() == 0) {
				distinctIdeas.add(d.body());
				assertTrue(d.body().length() >= 40 && d.body().length() <= 220, d.body());
				assertTrue(d.body().endsWith(".") || d.body().endsWith("!") || d.body().endsWith("?"), d.body());
			}
			assertEquals("Calm Walk Guide", d.productTitle());
		}
		assertEquals(4, distinctIdeas.size(), "must cap at 4 distinct sentences per section across paragraphs");
		assertTrue(drafts.stream().anyMatch(d -> d.style() == Style.STEPS && "Step by step".equals(d.label())));
		assertTrue(drafts.stream().anyMatch(d -> d.style() == Style.STEPS && "Checklist".equals(d.label())));
	}

	@Test
	void builderNumberedRunMustStartAtOneCountUpAndStopAtLongItem() {
		RelaySection startsAtTwo = section("Starts At Two",
				"2. Second step first in list.\n3. Third step in list.\n4. Fourth step in list.");
		List<Draft> twoDrafts = PinDraftBuilder.build("Guide", List.of(startsAtTwo), List.of(), 0, 40, null);
		assertTrue(twoDrafts.stream().noneMatch(d -> d.style() == Style.STEPS),
				"numbered list not starting at 1 must not become STEPS");

		RelaySection skipsNumber = section("Skips Three",
				"1. First step here.\n2. Second step here.\n4. Fourth step skips three.\n5. Fifth step here.");
		List<Draft> skipDrafts = PinDraftBuilder.build("Guide", List.of(skipsNumber), List.of(), 0, 40, null);
		assertTrue(skipDrafts.stream().noneMatch(d -> d.style() == Style.STEPS),
				"numbered list with gap before 3 items must not become STEPS");

		String longItem = "x".repeat(120);
		RelaySection longMid = section("Long Steps", "1. First useful step here.\n2. Second useful step here.\n3. " + longItem
				+ "\n4. Fourth useful step here.\n5. Fifth useful step here.");
		List<Draft> longDrafts = PinDraftBuilder.build("Guide", List.of(longMid), List.of(), 0, 40, null);
		assertTrue(longDrafts.stream().noneMatch(d -> d.style() == Style.STEPS),
				"run of 2 before a long item must not become STEPS");

		RelaySection ok = section("Good Steps", "1. First useful step here.\n2. Second useful step here.\n3. Third useful step here.");
		List<Draft> okDrafts = PinDraftBuilder.build("Guide", List.of(ok), List.of(), 0, 40, null);
		assertTrue(okDrafts.stream().anyMatch(d -> d.style() == Style.STEPS && d.items().size() == 3));

		RelaySection checklistWithLong = section("Check",
				"- First short check item\n- " + longItem + "\n- Third short check item\n- Fourth short check item");
		List<Draft> checkDrafts = PinDraftBuilder.build("Guide", List.of(checklistWithLong), List.of(), 0, 40, null);
		assertTrue(checkDrafts.stream().anyMatch(d -> d.style() == Style.STEPS
				&& "Checklist".equals(d.label()) && d.items().size() == 3));
	}

	@Test
	void builderNoListsMeansNoStepsAndIgnoresCodeAndTables() {
		String text = "# Subheading\n\n| Col A | Col B |\n| --- | --- |\n| val1 | val2 |\n\n"
				+ "```\nThis fenced code block sentence is long enough to look like prose but must be skipped.\n```\n\n"
				+ prose(
						"When owners struggle with leash pulling, the problem is rarely a lack of motivation or effort.",
						"Most advice tells beginners to change five habits at once without protecting their environment.");
		RelaySection s = section("Prose Only", text);
		List<Draft> drafts = PinDraftBuilder.build("Guide", List.of(s), List.of(), 0, 40, null);
		assertEquals(40, drafts.size());
		assertTrue(drafts.stream().noneMatch(d -> d.style() == Style.STEPS));
		assertTrue(drafts.stream().noneMatch(d -> d.body().contains("fenced code")));
		assertTrue(drafts.stream().noneMatch(d -> d.body().contains("val1")));
	}

	@Test
	void builderCreatesOneCoverPerReadableCoverAndTracksRepeatNumbers() {
		List<Draft> drafts = PinDraftBuilder.build("Calm Walk Guide", richSections(2), List.of(), 3, 40,
				"Calm walks, every single day.");
		assertEquals(40, drafts.size());
		Set<Integer> coverIndices = new HashSet<>();
		for (Draft d : drafts) {
			if (d.style() == Style.COVER && d.repeat() == 0) {
				coverIndices.add(d.coverIndex());
				assertEquals("Calm walks, every single day.", d.body());
				assertTrue(d.caption().startsWith("Calm walks, every single day."));
				assertTrue(d.caption().endsWith("From Calm Walk Guide."));
			}
		}
		assertEquals(Set.of(0, 1, 2), coverIndices, "expected one distinct COVER draft per readable cover");
		assertTrue(drafts.stream().anyMatch(d -> d.repeat() == 0));
		assertTrue(drafts.stream().anyMatch(d -> d.repeat() == 1));
	}

	@Test
	void builderStepsCaptionAddsFullStopWhenMissingAndNeverDoublePunctuates() {
		RelaySection s = section("Distance",
				"1. Set the distance before the dog reacts\n"
						+ "2. Hold the leash with a relaxed wrist\n"
						+ "3. Reward calm eye contact immediately");
		List<Draft> drafts = PinDraftBuilder.build("Calm Walk Guide", List.of(s), List.of(), 0, 10, null);
		Draft steps = drafts.stream().filter(d -> d.style() == Style.STEPS).findFirst().orElseThrow();
		assertEquals("Set the distance before the dog reacts. From Calm Walk Guide.", steps.caption());
		assertFalse(steps.caption().contains(".."));
		assertFalse(steps.caption().contains("utm"));
	}

	@Test
	void builderFirstSixVariedAndNoDuplicatesWhileDistinctRemain() {
		List<Draft> drafts = PinDraftBuilder.build("Calm Walk Guide", richSections(6), List.of(), 2, 40, "Calm walks, every day.");
		assertEquals(40, drafts.size());
		Set<Style> firstSix = new HashSet<>();
		for (int i = 0; i < 6; i++) {
			firstSix.add(drafts.get(i).style());
		}
		assertTrue(firstSix.size() >= 3, "first six should vary: " + firstSix);
		Set<String> keys = new HashSet<>();
		for (Draft d : drafts) {
			if (!keys.add(d.contentKey())) {
				assertTrue(d.repeat() >= 1, "repeated contentKey must have repeat >= 1");
				break;
			}
			assertEquals(0, d.repeat());
		}
		assertTrue(keys.size() >= 12, "expected at least 12 distinct drafts before repeats, got " + keys.size());
		for (Draft d : drafts) {
			assertFalse(d.title().contains("utm"));
			assertFalse(d.caption().contains("utm"));
			assertFalse(d.caption().contains(".."));
			assertTrue(d.caption().endsWith("From Calm Walk Guide."), d.caption());
			assertTrue(d.caption().length() <= 340, d.caption());
		}
	}

	@Test
	void builderPageDraftsMatchExtractedPageHeadlinesAndSpreadAcrossPages() {
		List<ExtractedPage> pages = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			pages.add(new ExtractedPage(new BufferedImage(100, 140, BufferedImage.TYPE_INT_RGB), "Section " + (i + 1)));
		}
		List<Draft> drafts = PinDraftBuilder.build("Guide", richSections(5), pages, 0, 40, null);
		List<Draft> pageDrafts = drafts.stream().filter(d -> d.style() == Style.PAGE && d.repeat() == 0).toList();
		assertEquals(12, pageDrafts.size());
		Set<Integer> indices = new HashSet<>();
		for (Draft d : pageDrafts) {
			assertTrue(d.pageIndex() >= 0 && d.pageIndex() < pages.size());
			assertEquals(pages.get(d.pageIndex()).sectionTitle(), d.sectionTitle());
			assertEquals(pages.get(d.pageIndex()).sectionTitle(), d.title());
			indices.add(d.pageIndex());
		}
		assertTrue(indices.contains(0), "should include first page");
		assertTrue(indices.contains(19), "should spread to last page");
	}

	@Test
	void rendererChecksContrastForLightDarkAndMidPalettesAndDimensions() throws Exception {
		BrandPalette light = new BrandPalette("Light", List.of("#FFFFFF", "#F0F2F5", "#D9E2EC", "#F7FAFC", "#BCCCDC"), "Inter", "Inter");
		BrandPalette dark = new BrandPalette("Dark", List.of("#F5F3EF", "#14181F", "#C85A32", "#E6DCD1", "#667085"), "Inter", "Inter");
		BrandPalette mid = new BrandPalette("Mid", List.of("#EDEAE4", "#556070", "#7D8597", "#D8DDE6", "#6B7280"), "Inter", "Inter");

		for (BrandPalette palette : List.of(light, dark, mid)) {
			BrandVisualTheme theme = BrandVisualTheme.fromPalette(palette);
			Color text = PinGraphicRenderer.readableOnGradient(theme.bgTop(), theme.bgBottom(), theme.textColor(), Color.WHITE, Color.BLACK);
			assertTrue(BrandVisualTheme.contrastRatio(text, theme.bgTop()) >= 4.5);
			assertTrue(BrandVisualTheme.contrastRatio(text, theme.bgBottom()) >= 4.5);

			Color label = PinGraphicRenderer.readableOnGradient(theme.bgTop(), theme.bgBottom(), theme.accentBar(), theme.accent(), text);
			assertTrue(BrandVisualTheme.contrastRatio(label, theme.bgTop()) >= 4.5);
			assertTrue(BrandVisualTheme.contrastRatio(label, theme.bgBottom()) >= 4.5);

			Color onAccent = PinGraphicRenderer.readableOn(label, Color.WHITE, Color.BLACK);
			assertTrue(BrandVisualTheme.contrastRatio(onAccent, label) >= 4.5);
		}

		// Also verify contrast helper directly on light, mid, and dark gradient stops
		Color[][] pairs = {
				{ new Color(245, 245, 245), new Color(220, 225, 230) },
				{ new Color(110, 115, 125), new Color(130, 135, 145) },
				{ new Color(18, 22, 30), new Color(36, 44, 58) }
		};
		for (Color[] pair : pairs) {
			Color picked = PinGraphicRenderer.readableOnGradient(pair[0], pair[1], new Color(128, 128, 128));
			assertTrue(BrandVisualTheme.contrastRatio(picked, pair[0]) >= 4.5
					|| BrandVisualTheme.contrastRatio(picked, pair[1]) >= 4.5);
		}

		Draft idea = new Draft(Style.IDEA, "Key idea", "Morning Reset", "Morning Reset", "Calm Walk Guide",
				"Start by deciding the plan and boundaries before the stressful moment arrives.",
				List.of(), "Start by deciding the plan. From Calm Walk Guide.", "idea:1", -1, -1, 0);
		byte[] png0 = PinGraphicRenderer.render(idea, dark, 0, null, null);
		byte[] png1 = PinGraphicRenderer.render(idea.withRepeat(1), dark, 0, null, null);
		assertNotNull(png0);
		assertNotNull(png1);
		assertFalse(Arrays.equals(png0, png1), "repeat 1 must look visually different from repeat 0");
		BufferedImage img = ImageIO.read(new ByteArrayInputStream(png0));
		assertEquals(PinGraphicRenderer.WIDTH, img.getWidth());
		assertEquals(PinGraphicRenderer.HEIGHT, img.getHeight());
	}

	@Test
	void rendererChecksContrastForEveryLayoutAcrossLightDarkPastelAndSaturatedPalettes() throws Exception {
		BrandPalette light = new BrandPalette("Light", List.of("#FFFFFF", "#F0F2F5", "#D9E2EC", "#F7FAFC", "#BCCCDC"), "Inter", "Inter");
		BrandPalette dark = new BrandPalette("Dark", List.of("#1E222B", "#0E1117", "#3A4B63", "#272D3A", "#8B95A5"), "Inter", "Inter");
		BrandPalette pastel = new BrandPalette("Pastel", List.of("#FFF8F5", "#3D354B", "#F4B6C2", "#FCE4EC", "#9E8FA8"), "Inter", "Inter");
		BrandPalette saturated = new BrandPalette("Saturated", List.of("#FFFDF5", "#14121C", "#FFCF5A", "#FFE9B0", "#4B4563"), "Inter", "Inter");

		Draft sampleDraft = new Draft(Style.STEPS, "Step by step", "Morning Walk Warmup", "Morning Walk Warmup",
				"Calm Walk Guide", "", List.of(
						"Decide the route before clipping the leash.",
						"Pause at the doorway until your dog checks in.",
						"Reward every loose-leash step during warmup."),
				"Decide the route before clipping the leash. From Calm Walk Guide.",
				"steps:contrast", -1, -1, 0);

		for (BrandPalette palette : List.of(light, dark, pastel, saturated)) {
			BrandVisualTheme theme = BrandVisualTheme.fromPalette(palette);
			for (int layout = 0; layout < 4; layout++) {
				PinGraphicRenderer.LayoutColors c = PinGraphicRenderer.colorsFor(theme, layout);
				String ctx = palette.name() + " layout=" + layout;
				assertTrue(BrandVisualTheme.contrastRatio(c.text(), c.bg()) >= 4.5, ctx + " text/bg");
				assertTrue(BrandVisualTheme.contrastRatio(c.mutedText(), c.bg()) >= 4.5, ctx + " muted/bg");
				assertTrue(BrandVisualTheme.contrastRatio(c.headerText(), c.headerBg()) >= 4.5, ctx + " headerText/headerBg");
				assertTrue(BrandVisualTheme.contrastRatio(c.headerPillText(), c.headerPillBg()) >= 4.5, ctx + " headerPill");
				assertTrue(BrandVisualTheme.contrastRatio(c.tagText(), c.tagBg()) >= 4.5, ctx + " tag");
				assertTrue(BrandVisualTheme.contrastRatio(c.cardText(), c.cardBg()) >= 4.5, ctx + " card");
				assertTrue(BrandVisualTheme.contrastRatio(c.badgeText(), c.badgeBg()) >= 4.5, ctx + " badge");

				byte[] png = PinGraphicRenderer.render(sampleDraft.withRepeat(layout), palette, layout, null, null);
				assertNotNull(png, ctx);
				BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
				assertEquals(PinGraphicRenderer.WIDTH, img.getWidth());
				assertEquals(PinGraphicRenderer.HEIGHT, img.getHeight());
			}
		}
	}

	@Test
	void rendererDrawsAllSixLongItemsWithoutDroppingAny() throws Exception {
		List<String> sixLongItems = List.of(
				"Choose a quiet route with wide sidewalks so your dog can stay calm during the whole walk.",
				"Pause at the front doorway until your dog offers relaxed eye contact before stepping out.",
				"Hold a six-foot fixed leash with a soft wrist so tension never triggers pulling behavior.",
				"Scan corners ten seconds early and cross the street calmly before triggers get too close.",
				"Reward every loose-leash check-in with a soft pea-sized treat delivered right at your hip.",
				"Finish the last three minutes on a quiet grass strip so your dog settles before going in.");
		for (String item : sixLongItems) {
			assertTrue(item.length() >= 85 && item.length() <= 92, "expected ~90 char item, got " + item.length());
		}
		Draft sixDraft = new Draft(Style.STEPS, "Step by step", "Six-Step Calm Walk Routine",
				"Six-Step Calm Walk Routine", "Calm Walk Guide", "", sixLongItems,
				sixLongItems.get(0) + " From Calm Walk Guide.", "steps:six-long", -1, -1, 0);

		BufferedImage probe = new BufferedImage(PinGraphicRenderer.WIDTH, PinGraphicRenderer.HEIGHT, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = probe.createGraphics();
		PinGraphicRenderer.StepsLayout sl;
		try {
			sl = PinGraphicRenderer.computeStepsLayout(g, sixDraft);
		} finally {
			g.dispose();
		}
		assertEquals(6, sl.drawnCount(), "all 6 long items must be drawn");
		assertTrue(sl.lastCardBottom() <= 1370, "6th card must fit cleanly above footer, got " + sl.lastCardBottom());

		BrandPalette palette = BrandingLlmService.housePalette(0);
		byte[] png = PinGraphicRenderer.render(sixDraft, palette, 0, null, null);
		assertNotNull(png);
		BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
		assertEquals(PinGraphicRenderer.WIDTH, img.getWidth());
		assertEquals(PinGraphicRenderer.HEIGHT, img.getHeight());

		// Verify the 6th card's vertical band actually contains rendered badge/text pixels distinct from background
		int bgRgb = img.getRGB(10, PinGraphicRenderer.HEIGHT - 10);
		int sixthTop = sl.lastCardBottom() - sl.cardHeights().get(5);
		int nonBgPixels = 0;
		for (int y = Math.max(0, sixthTop + 10); y < Math.min(PinGraphicRenderer.HEIGHT, sl.lastCardBottom() - 10); y += 2) {
			for (int x = 80; x < PinGraphicRenderer.WIDTH - 80; x += 4) {
				if (img.getRGB(x, y) != bgRgb) {
					nonBgPixels++;
				}
			}
		}
		assertTrue(nonBgPixels > 500, "expected rendered pixels in 6th card band, found " + nonBgPixels);
	}

	@Test
	void rendererFirstSixPinsHaveAtLeastThreeBackgroundsIncludingLightAndAccent() throws Exception {
		List<ExtractedPage> pages = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			pages.add(new ExtractedPage(new BufferedImage(850, 1100, BufferedImage.TYPE_INT_RGB), "Section " + (i + 1)));
		}
		List<Draft> drafts = PinDraftBuilder.build("Calm Walk Guide", richSections(4), pages, 2, 40,
				"Calm walks, every day.");
		BrandPalette palette = BrandingLlmService.housePalette(0);
		Set<Integer> layouts = new HashSet<>();
		Set<Integer> bgColors = new HashSet<>();
		for (int i = 0; i < 6; i++) {
			Draft d = drafts.get(i);
			layouts.add(PinGraphicRenderer.layoutFor(d));
			byte[] png = PinGraphicRenderer.render(d, palette, i, pages.get(0).page(), null);
			BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
			bgColors.add(img.getRGB(10, PinGraphicRenderer.HEIGHT - 10));
		}
		assertTrue(layouts.size() >= 3, "expected >= 3 distinct layouts in first 6, got " + layouts);
		assertTrue(layouts.contains(PinGraphicRenderer.LAYOUT_LIGHT), "first 6 must include light layout A");
		assertTrue(layouts.contains(PinGraphicRenderer.LAYOUT_ACCENT), "first 6 must include accent layout B");
		assertTrue(bgColors.size() >= 3, "expected >= 3 distinct rendered backgrounds in first 6, got " + bgColors.size());
	}

	@Test
	void rendererCropsPageToTop57PercentSoLower40PercentNeverAppearsOnPageOrCover() throws Exception {
		BufferedImage page = new BufferedImage(850, 1100, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = page.createGraphics();
		try {
			g.setColor(Color.WHITE);
			g.fillRect(0, 0, 850, 1100);
			g.setColor(new Color(30, 35, 45));
			g.fillRect(60, 80, 730, 60);
			g.fillRect(60, 180, 620, 30);
			// Unique bright magenta block strictly in the lower 40% (y >= 660)
			g.setColor(new Color(255, 0, 255));
			g.fillRect(0, 660, 850, 440);
		} finally {
			g.dispose();
		}

		BrandPalette palette = BrandingLlmService.housePalette(0);
		Draft pageDraft = new Draft(Style.PAGE, "Inside the guide", "Chapter One", "Chapter One", "Calm Walk Guide",
				"A calm walk starts before you open the front door.", List.of(),
				"A calm walk starts before you open the front door. From Calm Walk Guide.", "page:0", 0, -1, 0);
		byte[] pagePng = PinGraphicRenderer.render(pageDraft, palette, 0, page, null);
		BufferedImage renderedPage = ImageIO.read(new ByteArrayInputStream(pagePng));
		assertFalse(containsMagenta(renderedPage), "lower 40% magenta block must never appear in PAGE pin");

		BufferedImage cover = createSampleCover("Calm Walk Guide", "A practical handbook");
		Draft coverDraft = new Draft(Style.COVER, "", "Calm Walk Guide", "Calm Walk Guide", "Calm Walk Guide",
				"Calm walks, every day.", List.of(), "Calm walks, every day. From Calm Walk Guide.", "cover:0", -1, 0, 0);
		byte[] coverPng = PinGraphicRenderer.render(coverDraft, palette, 0, page, cover);
		BufferedImage renderedCover = ImageIO.read(new ByteArrayInputStream(coverPng));
		assertFalse(containsMagenta(renderedCover), "lower 40% magenta block must never appear in COVER pin");
	}

	@Test
	void workerMatchesPageHeadlinesFromPdfAndStillGives40WhenPdfMissing() throws Exception {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		FileStorageService storage = new FileStorageService(tempDir.toString());
		ProductSseHub sseHub = mock(ProductSseHub.class);
		RelayProductFileRepository productFiles = mock(RelayProductFileRepository.class);

		RelayProduct product = productWithName("Calm Walk Guide");
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		List<RelaySection> secList = List.of(
				section("Threshold Distance Rules", richSectionText("leash pulling")),
				section("Morning Walk Warmup", richSectionText("morning routines")),
				section("Evening Decompression", richSectionText("evening wind-down")));
		when(sections.findByProductIdOrderBySortOrderAscIdAsc(5L)).thenReturn(secList);

		Path pdfPath = storage.resolvePath("products/5/exports/guide-letter.pdf");
		Files.createDirectories(pdfPath.getParent());
		writeSamplePdf(pdfPath);

		RelayProductFile pdfRow = new RelayProductFile();
		pdfRow.setFileType("pdf_letter");
		pdfRow.setVersion(1);
		pdfRow.setUrl("products/5/exports/guide-letter.pdf");
		when(productFiles.findByProductIdOrderByIdAsc(5L)).thenReturn(List.of(pdfRow));

		List<RelayPromoAsset> savedPins = new ArrayList<>();
		AtomicLong idGen = new AtomicLong(1);
		stubAssetStore(promoAssets, savedPins, idGen);

		PromotePinWorker worker = worker(products, brands, sections, promoAssets, threads, storage, sseHub, productFiles);
		int created = worker.generatePinsSync(5L, 7L);
		assertEquals(40, created);
		List<RelayPromoAsset> pageAssets = new ArrayList<>();
		for (RelayPromoAsset a : savedPins) {
			JsonNode meta = objectMapper.readTree(a.getSourceMediaJson());
			if ("PAGE".equals(meta.get("style").asText())) {
				pageAssets.add(a);
				assertEquals(meta.get("sectionTitle").asText(), a.getTitle());
			}
		}
		assertFalse(pageAssets.isEmpty(), "expected PAGE pins from real PDF");

		// Missing PDF still generates 40 DONE pins
		Files.deleteIfExists(pdfPath);
		int regenerated = worker.generatePinsSync(5L, 7L, true);
		assertEquals(40, regenerated);
		assertEquals(40, savedPins.size());
	}

	@Test
	void workerRegenerateKeepsOldPinsOnFailureAndSwapsOnSuccess() {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		FileStorageService storage = mock(FileStorageService.class);
		ProductSseHub sseHub = mock(ProductSseHub.class);
		RelayProductFileRepository productFiles = mock(RelayProductFileRepository.class);

		RelayProduct product = productWithName("Calm Walk Guide");
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		when(sections.findByProductIdOrderBySortOrderAscIdAsc(5L)).thenReturn(richSections(2));
		when(productFiles.findByProductIdOrderByIdAsc(5L)).thenReturn(List.of());

		List<RelayPromoAsset> savedPins = new ArrayList<>();
		AtomicLong idGen = new AtomicLong(1);
		stubAssetStore(promoAssets, savedPins, idGen);

		when(storage.storeGraphicBytes(anyLong(), anyString(), any())).thenReturn("products/5/graphics/old.png");
		PromotePinWorker worker = worker(products, brands, sections, promoAssets, threads, storage, sseHub, productFiles);
		assertEquals(40, worker.generatePinsSync(5L, 7L));
		List<Long> oldIds = savedPins.stream().map(RelayPromoAsset::getId).toList();

		// Regenerate failure keeps old 40 DONE pins and clears RUNNING marker
		assertTrue(worker.reserveGenerationSlot(product, true));
		when(storage.storeGraphicBytes(anyLong(), anyString(), any())).thenThrow(new RuntimeException("disk full"));
		assertEquals(0, worker.generatePinsSync(5L, 7L, true));
		assertEquals(40, savedPins.size());
		assertEquals(oldIds, savedPins.stream().map(RelayPromoAsset::getId).toList());
		assertTrue(savedPins.stream().allMatch(a -> a.getStatus() == RelayPromoAssetStatus.DONE));

		// Regenerate success swaps in 40 new DONE pins
		doReturn("products/5/graphics/new.png").when(storage).storeGraphicBytes(anyLong(), anyString(), any());
		assertEquals(40, worker.generatePinsSync(5L, 7L, true));
		assertEquals(40, savedPins.size());
		assertNotEquals(oldIds, savedPins.stream().map(RelayPromoAsset::getId).toList());
		assertTrue(savedPins.stream().allMatch(a -> "products/5/graphics/new.png".equals(a.getUrl())));
	}

	@Test
	void workerStaleMarkerReplacedAndFreshOrNullCreatedAtMarkerBlocks() {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		RelayPromoAssetRepository promoAssets = mock(RelayPromoAssetRepository.class);
		RelayThreadMessageRepository threads = mock(RelayThreadMessageRepository.class);
		FileStorageService storage = mock(FileStorageService.class);
		ProductSseHub sseHub = mock(ProductSseHub.class);
		RelayProductFileRepository productFiles = mock(RelayProductFileRepository.class);

		RelayProduct product = productWithName("Calm Walk Guide");
		List<RelayPromoAsset> savedPins = new ArrayList<>();
		AtomicLong idGen = new AtomicLong(1);
		stubAssetStore(promoAssets, savedPins, idGen);

		PromotePinWorker worker = worker(products, brands, sections, promoAssets, threads, storage, sseHub, productFiles);

		// Null createdAt counts as fresh -> blocks
		RelayPromoAsset nullMarker = new RelayPromoAsset();
		nullMarker.setId(idGen.getAndIncrement());
		nullMarker.setProduct(product);
		nullMarker.setAssetType(RelayPromoAssetType.IMAGE);
		nullMarker.setStatus(RelayPromoAssetStatus.RUNNING);
		ReflectionTestUtils.setField(nullMarker, "createdAt", null);
		savedPins.add(nullMarker);
		assertFalse(worker.reserveGenerationSlot(product));

		// Fresh marker (5 min ago) -> blocks
		ReflectionTestUtils.setField(nullMarker, "createdAt", Instant.now().minus(5, ChronoUnit.MINUTES));
		assertFalse(worker.reserveGenerationSlot(product));

		// Stale marker (45 min ago) -> replaced and returns true
		ReflectionTestUtils.setField(nullMarker, "createdAt", Instant.now().minus(45, ChronoUnit.MINUTES));
		assertTrue(worker.reserveGenerationSlot(product));
		assertEquals(1, savedPins.size());
		assertNotEquals(nullMarker.getId(), savedPins.get(0).getId());
		assertEquals(RelayPromoAssetStatus.RUNNING, savedPins.get(0).getStatus());
	}

	@Test
	void rendererWritesSamplePngsToTargetPinSamples() throws Exception {
		Path pdfPath = tempDir.resolve("sample-guide.pdf");
		writeSamplePdf(pdfPath);
		List<String> titles = List.of("Threshold Distance Rules", "Morning Walk Warmup", "Evening Decompression");
		List<ExtractedPage> extracted = ProductPdfPageExtractor.extractPages(pdfPath, titles, ProductPdfPageExtractor.DEFAULT_MAX_PAGES);
		assertFalse(extracted.isEmpty(), "expected extracted pages from sample PDF");
		BufferedImage samplePage = extracted.get(0).page();
		BufferedImage sampleCover = createSampleCover("Calm Walk Guide", "A practical handbook for relaxed daily walks");

		Path outDir = Path.of("target/pin-samples");
		Files.createDirectories(outDir);
		for (String legacy : List.of("cover.png", "page.png", "steps-numbered.png",
				"checklist.png", "idea.png", "long-title.png", "repeat-variation.png")) {
			Files.deleteIfExists(outDir.resolve(legacy));
		}

		Draft coverDraft = new Draft(Style.COVER, "", "Calm Walk Guide", "Calm Walk Guide", "Calm Walk Guide",
				"Relaxed daily walks without pulling or frustration.", List.of(),
				"Relaxed daily walks without pulling or frustration. From Calm Walk Guide.", "cover:0", -1, 0, 0);
		Draft pageDraft = new Draft(Style.PAGE, "Inside the guide", "Threshold Distance Rules", "Threshold Distance Rules",
				"Calm Walk Guide", "Give your dog enough space to stay below threshold during walks.", List.of(),
				"Give your dog enough space to stay below threshold during walks. From Calm Walk Guide.", "page:0", 0, -1, 0);
		Draft steps3Draft = new Draft(Style.STEPS, "Step by step", "Morning Walk Warmup", "Morning Walk Warmup",
				"Calm Walk Guide", "", List.of(
						"Decide the route and turnaround points before clipping the leash.",
						"Pause at the doorway until your dog checks in calmly.",
						"Reward every loose-leash step during the first five minutes."),
				"Decide the route and turnaround points before clipping the leash. From Calm Walk Guide.",
				"steps:warmup-3", -1, -1, 0);
		Draft steps6LongDraft = new Draft(Style.STEPS, "Step by step", "Six-Step Calm Walk Routine",
				"Six-Step Calm Walk Routine", "Calm Walk Guide", "", List.of(
						"Choose a quiet route with wide sidewalks so your dog can stay calm during the whole walk.",
						"Pause at the front doorway until your dog offers relaxed eye contact before stepping out.",
						"Hold a six-foot fixed leash with a soft wrist so tension never triggers pulling behavior.",
						"Scan corners ten seconds early and cross the street calmly before triggers get too close.",
						"Reward every loose-leash check-in with a soft pea-sized treat delivered right at your hip.",
						"Finish the last three minutes on a quiet grass strip so your dog settles before going in."),
				"Choose a quiet route with wide sidewalks. From Calm Walk Guide.",
				"steps:six-long", -1, -1, 0);
		Draft checklistDraft = new Draft(Style.STEPS, "Checklist", "Pre-Walk Gear Check", "Pre-Walk Gear Check",
				"Calm Walk Guide", "", List.of(
						"Six-foot fixed leash without retractable lock",
						"High-value soft treats cut into pea-sized pieces",
						"Well-fitted Y-front harness that clears the shoulders",
						"Quiet backup route picked in case the park is crowded"),
				"Six-foot fixed leash without retractable lock. From Calm Walk Guide.",
				"checklist:gear", -1, -1, 0);
		Draft ideaDraft = new Draft(Style.IDEA, "Key idea", "Threshold Distance Rules", "Threshold Distance Rules",
				"Calm Walk Guide",
				"Start by deciding the plan and boundaries before the stressful moment arrives, never in the middle of it.",
				List.of(),
				"Start by deciding the plan and boundaries before the stressful moment arrives, never in the middle of it. From Calm Walk Guide.",
				"idea:threshold", -1, -1, 0);
		Draft longTitleDraft = new Draft(Style.PAGE, "Inside the guide",
				"How to Rebuild Loose-Leash Focus Around Squirrels, Skateboards, and Crowded Neighborhood Sidewalks Without Losing Patience",
				"How to Rebuild Loose-Leash Focus Around Squirrels, Skateboards, and Crowded Neighborhood Sidewalks Without Losing Patience",
				"The Complete Everyday Calm Walk Guide for Reactive Rescue Dogs",
				"Consistent distance builds calm habits faster than corrections.", List.of(),
				"Consistent distance builds calm habits faster than corrections. From Calm Walk Guide.",
				"page:long", 0, -1, 0);
		Draft repeatDraft = ideaDraft.withRepeat(1);

		List<String> paletteNames = List.of("terracotta", "teal");
		List<BrandPalette> palettes = List.of(
				BrandingLlmService.housePalette(0),
				BrandingLlmService.housePalette(1));

		for (int i = 0; i < palettes.size(); i++) {
			String name = paletteNames.get(i);
			BrandPalette palette = palettes.get(i);
			writeAndCheckSample(outDir.resolve(name + "-cover.png"),
					PinGraphicRenderer.render(coverDraft, palette, 0, samplePage, sampleCover));
			writeAndCheckSample(outDir.resolve(name + "-page.png"),
					PinGraphicRenderer.render(pageDraft, palette, 1, samplePage, null));
			writeAndCheckSample(outDir.resolve(name + "-steps-3.png"),
					PinGraphicRenderer.render(steps3Draft, palette, 2, null, null));
			writeAndCheckSample(outDir.resolve(name + "-steps-6-long.png"),
					PinGraphicRenderer.render(steps6LongDraft, palette, 3, null, null));
			writeAndCheckSample(outDir.resolve(name + "-checklist.png"),
					PinGraphicRenderer.render(checklistDraft, palette, 4, null, null));
			writeAndCheckSample(outDir.resolve(name + "-idea.png"),
					PinGraphicRenderer.render(ideaDraft, palette, 5, null, null));
			writeAndCheckSample(outDir.resolve(name + "-long-title.png"),
					PinGraphicRenderer.render(longTitleDraft, palette, 6, samplePage, null));
			writeAndCheckSample(outDir.resolve(name + "-repeat.png"),
					PinGraphicRenderer.render(repeatDraft, palette, 7, null, null));
		}
	}

	private static void writeAndCheckSample(Path path, byte[] png) throws IOException {
		assertNotNull(png, "rendered png was null for " + path);
		Files.write(path, png);
		assertTrue(Files.exists(path));
		BufferedImage img = ImageIO.read(path.toFile());
		assertEquals(PinGraphicRenderer.WIDTH, img.getWidth());
		assertEquals(PinGraphicRenderer.HEIGHT, img.getHeight());
	}

	private static boolean containsMagenta(BufferedImage img) {
		for (int y = 0; y < img.getHeight(); y++) {
			for (int x = 0; x < img.getWidth(); x++) {
				int rgb = img.getRGB(x, y);
				int r = (rgb >> 16) & 0xFF;
				int g = (rgb >> 8) & 0xFF;
				int b = rgb & 0xFF;
				if (r > 220 && g < 35 && b > 220) {
					return true;
				}
			}
		}
		return false;
	}

	private static void writeSamplePdf(Path pdfPath) throws IOException {
		try (PDDocument doc = new PDDocument()) {
			addPdfPage(doc, "Threshold Distance Rules", List.of(
					"Every reactive dog has a distance where they can notice a trigger and still think.",
					"Your job on every walk is to keep your dog inside that green zone whenever possible.",
					"Step 1: Scan intersections ten seconds early before turning a blind corner.",
					"Step 2: Cross the street calmly instead of tightening the leash and waiting.",
					"Step 3: Mark and reward the first glance back toward you with a soft treat.",
					"Paid worksheet details below the fold should remain hidden from free previews.",
					"Detailed daily log table: Monday | Tuesday | Wednesday | Thursday | Friday."));
			addPdfPage(doc, "Morning Walk Warmup", List.of(
					"The first five minutes set the arousal level for the entire rest of the walk.",
					"Begin in the quietest direction from your front door so sniffing happens right away.",
					"Use a relaxed J-shaped leash and reward two calm check-ins before speeding up."));
			addPdfPage(doc, "Evening Decompression", List.of(
					"Evening walks work best when they are shorter, slower, and centered on sniffing.",
					"Let your dog choose the sniffing spots for ten minutes on a quiet grass strip.",
					"Finish with a calm water break so the nervous system settles before bedtime."));
			doc.save(pdfPath.toFile());
		}
	}

	private static void addPdfPage(PDDocument doc, String heading, List<String> lines) throws IOException {
		PDPage page = new PDPage(PDRectangle.LETTER);
		doc.addPage(page);
		try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
			cs.beginText();
			cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 22);
			cs.newLineAtOffset(56, 720);
			cs.showText(heading);
			cs.endText();

			float y = 670;
			for (String line : lines) {
				cs.beginText();
				cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 13);
				cs.newLineAtOffset(56, y);
				cs.showText(line);
				cs.endText();
				y -= 34;
			}
		}
	}

	private static BufferedImage createSampleCover(String title, String subtitle) {
		BufferedImage img = new BufferedImage(800, 1200, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = img.createGraphics();
		try {
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			g.setPaint(new GradientPaint(0, 0, new Color(0x1E, 0x35, 0x2F), 0, 1200, new Color(0x11, 0x1D, 0x1A)));
			g.fillRect(0, 0, 800, 1200);
			g.setColor(new Color(0xE0, 0x9F, 0x3E));
			g.fillRect(72, 110, 140, 10);
			g.setColor(new Color(0xF8, 0xF5, 0xEE));
			g.setFont(new Font(Font.SERIF, Font.BOLD, 74));
			g.drawString(title, 72, 240);
			g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 30));
			g.setColor(new Color(0xD8, 0xE2, 0xDC));
			g.drawString(subtitle, 72, 310);
			g.setColor(new Color(0xE0, 0x9F, 0x3E, 90));
			g.fillRoundRect(72, 420, 656, 620, 28, 28);
		} finally {
			g.dispose();
		}
		return img;
	}

	private static TransactionTemplate syncTx() {
		TransactionTemplate tx = mock(TransactionTemplate.class);
		when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback) inv.getArgument(0)).doInTransaction(null));
		doAnswer(inv -> {
			((Consumer<TransactionStatus>) inv.getArgument(0)).accept(null);
			return null;
		}).when(tx).executeWithoutResult(any());
		return tx;
	}

	private static PromotePinWorker worker(RelayProductRepository products, RelayBrandRepository brands,
			RelaySectionRepository sections, RelayPromoAssetRepository promoAssets,
			RelayThreadMessageRepository threads, FileStorageService storage, ProductSseHub sseHub,
			RelayProductFileRepository productFiles) {
		return new PromotePinWorker(products, brands, sections, promoAssets, threads, storage, sseHub,
				syncTx(), productFiles, new ObjectMapper());
	}

	private static RelayProduct productWithName(String name) {
		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getName()).thenReturn(name);
		return product;
	}

	private static void stubAssetStore(RelayPromoAssetRepository promoAssets, List<RelayPromoAsset> savedPins,
			AtomicLong idGen) {
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(5L, RelayPromoAssetType.IMAGE))
				.thenAnswer(inv -> List.copyOf(savedPins));
		when(promoAssets.save(any())).thenAnswer(inv -> {
			RelayPromoAsset a = inv.getArgument(0);
			if (a.getId() == null) {
				a.setId(idGen.getAndIncrement());
			}
			if (a.isEnable() && !savedPins.contains(a)) {
				savedPins.add(a);
			}
			if (!a.isEnable()) {
				savedPins.remove(a);
			}
			return a;
		});
		when(promoAssets.saveAndFlush(any())).thenAnswer(inv -> {
			RelayPromoAsset a = inv.getArgument(0);
			if (a.getId() == null) {
				a.setId(idGen.getAndIncrement());
			}
			if (a.isEnable() && !savedPins.contains(a)) {
				savedPins.add(a);
			}
			return a;
		});
	}
}
