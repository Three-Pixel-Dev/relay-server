package com.expnai.relay.features.product.ingest;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.contentstream.operator.OperatorName;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.expnai.relay.common.logging.RelayTrace;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.enums.RelaySourceKind;
import com.expnai.relay.features.ai.AiProviderException;
import com.expnai.relay.features.ai.GeminiAudioTranscribeClient;
import com.expnai.relay.features.ai.GeminiPdfOcrClient;
import com.expnai.relay.features.ai.GeminiUrlContextFetchService;
import com.expnai.relay.features.ai.GeminiVideoNotesClient;
import com.expnai.relay.features.ai.GeminiVideoNotesClient.SceneImage;
import com.expnai.relay.features.product.ingest.FfmpegAudioService.SampledFrame;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SourceParserService {

	private static final Logger log = LoggerFactory.getLogger(SourceParserService.class);

	private static final int CHUNK_TARGET_CHARS = 2200; // ~550 tokens
	private static final int CHUNK_OVERLAP_CHARS = 220;
	private static final int MAX_YOUTUBE_VIDEOS = 30;
	private static final int YOUTUBE_CAPTIONS_MIN_WORDS = 60;
	private static final int DEFAULT_CHANNEL_MAX_TRANSCRIBE_VIDEOS = 10;
	private static final int MIN_USABLE_TEXT_CHARS = 40;
	static final int DEFAULT_SINGLE_VIDEO_MAX_DURATION_SECONDS = 3600;
	static final int DEFAULT_CHANNEL_VIDEO_MAX_DURATION_SECONDS = 1800;
	private static final int DEFAULT_BOT_BLOCK_ABORT_THRESHOLD = 3;
	private static final int PDF_OCR_MIN_CHARS = 40;
	private static final float PDF_OCR_DPI = 150f;
	private static final int PDF_OCR_MAX_PAGES = 40;

	private static final Pattern SRT_TIME_PATTERN = Pattern.compile(
			"(\\d{2}):(\\d{2}):(\\d{2})[,.]\\d{3}\\s*-->\\s*\\d{2}:\\d{2}:\\d{2}[,.]\\d{3}");
	private static final Pattern YT_VIDEO_ID_PATTERN = Pattern.compile(
			"(?:v=|youtu\\.be/|/shorts/|/embed/)([A-Za-z0-9_-]{11})");
	private static final Pattern YT_CHANNEL_ID_META = Pattern.compile(
			"(?:\"externalId\"|\"channelId\"|itemprop=\"channelId\"\\s+content)\\s*[:=]\\s*\"(UC[A-Za-z0-9_-]{20,})\"");
	private static final Pattern YT_CAPTION_BASE_URL = Pattern.compile(
			"\"captionTracks\":\\[\\{[^\\]]*?\"baseUrl\":\"([^\"]+)\"");
	private static final Pattern YT_LENGTH_SECONDS_PATTERN = Pattern.compile(
			"\"lengthSeconds\"\\s*:\\s*\"(\\d+)\"");

	private final FileStorageService fileStorageService;
	private final PlaywrightWebFetchService playwrightWebFetchService;
	private final InstagramSourceReader instagramSourceReader;
	private final GeminiUrlContextFetchService geminiUrlContextFetchService;
	private final GeminiPdfOcrClient geminiPdfOcrClient;
	private final GeminiAudioTranscribeClient geminiAudioTranscribeClient;
	private final GeminiVideoNotesClient geminiVideoNotesClient;
	private final FfmpegAudioService ffmpegAudioService;
	private final VideoSceneSelector videoSceneSelector;
	private final VideoLinkExtractClient videoLinkExtractClient;
	private final ObjectMapper objectMapper;

	@Value("${youtube.api.key:}")
	private String youtubeApiKey;

	@Value("${relay.youtube.channel-max-transcribe-videos:10}")
	private int channelMaxTranscribeVideos = DEFAULT_CHANNEL_MAX_TRANSCRIBE_VIDEOS;

	@Value("${relay.youtube.bot-block-abort-threshold:3}")
	private int botBlockAbortThreshold = DEFAULT_BOT_BLOCK_ABORT_THRESHOLD;

	@Value("${relay.youtube.single-video-max-duration-seconds:3600}")
	private int singleVideoMaxDurationSeconds = DEFAULT_SINGLE_VIDEO_MAX_DURATION_SECONDS;

	@Value("${relay.youtube.channel-video-max-duration-seconds:1800}")
	private int channelVideoMaxDurationSeconds = DEFAULT_CHANNEL_VIDEO_MAX_DURATION_SECONDS;

	void setChannelMaxTranscribeVideos(int channelMaxTranscribeVideos) {
		this.channelMaxTranscribeVideos = channelMaxTranscribeVideos;
	}

	void setBotBlockAbortThreshold(int botBlockAbortThreshold) {
		this.botBlockAbortThreshold = botBlockAbortThreshold;
	}

	void setSingleVideoMaxDurationSeconds(int singleVideoMaxDurationSeconds) {
		this.singleVideoMaxDurationSeconds = singleVideoMaxDurationSeconds;
	}

	void setChannelVideoMaxDurationSeconds(int channelVideoMaxDurationSeconds) {
		this.channelVideoMaxDurationSeconds = channelVideoMaxDurationSeconds;
	}

	public record PassageChunk(String text, String locator, String contentOrigin) {
		public PassageChunk(String text, String locator) {
			this(text, locator, null);
		}
	}

	public record ParseResult(
			List<PassageChunk> chunks,
			int videosRead,
			int docsRead,
			int postsRead,
			Double durationSeconds,
			YoutubeSourceCoverage youtubeCoverage,
			Integer instagramPostCaptionsRead
	) {
		public ParseResult(List<PassageChunk> chunks, int videosRead, int docsRead) {
			this(chunks, videosRead, docsRead, 0, null, null, null);
		}

		public ParseResult(List<PassageChunk> chunks, int videosRead, int docsRead, Double durationSeconds) {
			this(chunks, videosRead, docsRead, 0, durationSeconds, null, null);
		}

		public ParseResult(List<PassageChunk> chunks, int videosRead, int docsRead, int postsRead, Double durationSeconds) {
			this(chunks, videosRead, docsRead, postsRead, durationSeconds, null, null);
		}

		public ParseResult(
				List<PassageChunk> chunks,
				int videosRead,
				int docsRead,
				int postsRead,
				Double durationSeconds,
				YoutubeSourceCoverage youtubeCoverage) {
			this(chunks, videosRead, docsRead, postsRead, durationSeconds, youtubeCoverage, null);
		}
	}

	public static boolean isYoutubeSingleVideoUrl(String rawUrl) {
		if (rawUrl == null || rawUrl.isBlank()) {
			return false;
		}
		return YT_VIDEO_ID_PATTERN.matcher(rawUrl.trim()).find();
	}

	public ParseResult parseSource(RelaySource source) {
		return parseSource(source, null, null);
	}

	public ParseResult parseSource(RelaySource source, String chatApiKey) {
		return parseSource(source, chatApiKey, null);
	}

	public ParseResult parseSource(RelaySource source, String chatApiKey, Consumer<String> progressCallback) {
		Long productId = source != null && source.getProduct() != null ? source.getProduct().getId() : null;
		return parseSource(source, chatApiKey, progressCallback, productId, null);
	}

	public ParseResult parseSource(
			RelaySource source,
			String chatApiKey,
			Consumer<String> progressCallback,
			Long productId) {
		return parseSource(source, chatApiKey, progressCallback, productId, null);
	}

	public ParseResult parseSource(
			RelaySource source,
			String chatApiKey,
			Consumer<String> progressCallback,
			Long productId,
			BooleanSupplier cancelledCheck) {
		RelaySourceKind kind = source.getKind();
		String label = source.getName() != null ? source.getName() : source.getUrl();
		RelayTrace.extract("parse start product={} sourceId={} kind={} name={}",
				productId, source.getId(), kind, RelayTrace.truncate(label, 120));
		ParseResult result;
		if (kind == RelaySourceKind.FILE) {
			result = parseFileSource(source, chatApiKey, progressCallback, productId, cancelledCheck);
		}
		else if (kind == RelaySourceKind.WEB) {
			result = parseWebSource(source, chatApiKey, progressCallback, productId);
		}
		else if (kind == RelaySourceKind.YOUTUBE) {
			result = parseYoutubeSource(source, chatApiKey, progressCallback, productId, cancelledCheck);
		}
		else if (kind == RelaySourceKind.INSTAGRAM) {
			String target = source.getUrl() != null && !source.getUrl().isBlank() ? source.getUrl() : source.getName();
			InstagramSourceReader.ReadResult ig = instagramSourceReader.read(target, progressCallback);
			result = new ParseResult(
					tagOrigin(ig.chunks(), YoutubeSourceCoverage.ORIGIN_INSTAGRAM),
					0, 0, ig.pageCaptionCount(), null, null, ig.pageCaptionCount());
		}
		else {
			result = new ParseResult(List.of(), 0, 0);
		}
		RelayTrace.extract("parse done product={} sourceId={} kind={} chunks={} videos={} docs={}",
				productId, source.getId(), kind,
				result.chunks() != null ? result.chunks().size() : 0,
				result.videosRead(), result.docsRead());
		return result;
	}

	private ParseResult parseFileSource(
			RelaySource source,
			String chatApiKey,
			Consumer<String> progressCallback,
			Long productId,
			BooleanSupplier cancelledCheck) {
		String name = source.getName() != null ? source.getName() : "document.txt";
		String lower = name.toLowerCase(Locale.ROOT);

		Path path = fileStorageService.resolvePath(source.getStorageKey());
		if (!Files.exists(path)) {
			throw new IllegalArgumentException("Stored file not found for " + name);
		}

		if (FfmpegAudioService.isMediaFilename(name)) {
			return parseMediaSource(path, name, chatApiKey, progressCallback, productId, cancelledCheck);
		}

		try {
			byte[] header = readHeaderBytes(path, 8);
			if (lower.endsWith(".pdf") && isPdfMagic(header)) {
				List<PassageChunk> chunks = tagOrigin(
						parsePdf(path, name, chatApiKey, progressCallback, productId),
						YoutubeSourceCoverage.ORIGIN_DOCUMENT);
				return new ParseResult(chunks, 0, 1);
			}
			if (lower.endsWith(".docx") && isZipMagic(header)) {
				List<PassageChunk> chunks = tagOrigin(
						parseDocx(path, name),
						YoutubeSourceCoverage.ORIGIN_DOCUMENT);
				return new ParseResult(chunks, 0, 1);
			}
			String rawText = Files.readString(path, StandardCharsets.UTF_8);
			if (lower.endsWith(".srt")) {
				List<PassageChunk> chunks = tagOrigin(
						parseSrt(rawText, name),
						YoutubeSourceCoverage.ORIGIN_DOCUMENT);
				return new ParseResult(chunks, 0, 1);
			}
			List<PassageChunk> chunks = tagOrigin(
					chunkTextWithPageLocators(rawText, name),
					YoutubeSourceCoverage.ORIGIN_DOCUMENT);
			return new ParseResult(chunks, 0, 1);
		}
		catch (IllegalArgumentException ex) {
			throw ex;
		}
		catch (Exception ex) {
			throw new IllegalArgumentException("Failed to read file " + name + ": " + ex.getMessage(), ex);
		}
	}

	private ParseResult parseMediaSource(
			Path path,
			String sourceName,
			String chatApiKey,
			Consumer<String> progressCallback,
			Long productId,
			BooleanSupplier cancelledCheck) {
		if (progressCallback != null) {
			progressCallback.accept("Transcribing audio from " + sourceName);
		}
		Path workDir = path.getParent().resolve("ffmpeg-" + System.nanoTime());
		try {
			String combined = transcribeAudioSegments(
					path, sourceName, chatApiKey, progressCallback, productId, workDir, cancelledCheck, null);

			if (FfmpegAudioService.isVideoFilename(sourceName)) {
				combined = mergeVideoScenes(
						path, sourceName, chatApiKey, progressCallback, productId, workDir, combined);
			}

			List<String> windows = splitTextIntoWindows(combined);
			List<PassageChunk> chunks = new ArrayList<>(windows.size());
			for (int i = 0; i < windows.size(); i++) {
				String locator = FfmpegAudioService.isVideoFilename(sourceName)
						? sourceName + ", video " + (i + 1)
						: sourceName + ", audio " + (i + 1);
				chunks.add(new PassageChunk(windows.get(i), locator, YoutubeSourceCoverage.ORIGIN_AUDIO_TRANSCRIPT));
			}
			return new ParseResult(chunks, 0, 1);
		}
		catch (IngestionCancelledException | AiProviderException | IllegalArgumentException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("Audio transcription failed for {}: {}", sourceName, ex.getMessage());
			throw new IllegalArgumentException(
					GeminiAudioTranscribeClient.toFriendlyTranscribeError(ex), ex);
		}
		finally {
			ffmpegAudioService.deleteQuietly(workDir);
		}
	}

	private String transcribeAudioSegments(
			Path path,
			String sourceName,
			String chatApiKey,
			Consumer<String> progressCallback,
			Long productId,
			Path workDir,
			BooleanSupplier cancelledCheck,
			Integer maxDurationSeconds) throws IOException {
		if (cancelledCheck != null && cancelledCheck.getAsBoolean()) {
			throw new IngestionCancelledException();
		}
		List<Path> wavs = maxDurationSeconds != null
				? ffmpegAudioService.transcodeForTranscription(path, workDir, maxDurationSeconds)
				: ffmpegAudioService.transcodeForTranscription(path, workDir);
		if (wavs == null || wavs.isEmpty()) {
			throw new IllegalArgumentException("Audio conversion produced no segments for " + sourceName + ".");
		}
		StringBuilder transcript = new StringBuilder();
		int totalSegments = wavs.size();
		int segmentIndex = 0;
		for (Path wav : wavs) {
			if (cancelledCheck != null && cancelledCheck.getAsBoolean()) {
				throw new IngestionCancelledException();
			}
			segmentIndex++;
			if (progressCallback != null && totalSegments > 1) {
				progressCallback.accept(
						"Transcribing audio from " + sourceName + " (" + segmentIndex + "/" + totalSegments + ")");
			}
			byte[] wavBytes = Files.readAllBytes(wav);
			if (wavBytes.length == 0) {
				throw new IllegalArgumentException(
						"Audio segment " + segmentIndex + " of " + totalSegments + " was empty for " + sourceName + ".");
			}
			String part = geminiAudioTranscribeClient.transcribeWav(
					chatApiKey, wavBytes, productId, sourceName);
			if (part == null || part.isBlank()) {
				if (totalSegments > 1) {
					throw new IllegalArgumentException(
							"Audio transcription was incomplete (segment " + segmentIndex + " of " + totalSegments
									+ " returned no text for " + sourceName + ").");
				}
				continue;
			}
			if (!transcript.isEmpty()) {
				transcript.append("\n\n");
			}
			transcript.append(part.strip());
		}
		String combined = transcript.toString().strip();
		if (combined.length() < MIN_USABLE_TEXT_CHARS) {
			throw new IllegalArgumentException(
					"No speech could be transcribed from " + sourceName + ". Try a clearer recording.");
		}
		return combined;
	}

	private String mergeVideoScenes(
			Path path,
			String sourceName,
			String chatApiKey,
			Consumer<String> progressCallback,
			Long productId,
			Path workDir,
			String transcript) {
		if (chatApiKey == null || chatApiKey.isBlank() || chatApiKey.trim().startsWith("sk-")) {
			return transcript;
		}
		if (progressCallback != null) {
			progressCallback.accept("Selecting unique scenes from " + sourceName);
		}
		try {
			Path frameDir = workDir.resolve("frames");
			List<SampledFrame> sampled = ffmpegAudioService.extractSampledFrames(
					path, frameDir, videoSceneSelector.frameIntervalSeconds());
			List<SampledFrame> scenes = videoSceneSelector.select(sampled);
			if (scenes.size() < 2) {
				return transcript;
			}
			List<SceneImage> images = new ArrayList<>();
			for (SampledFrame scene : scenes) {
				images.add(GeminiVideoNotesClient.fromFrame(scene, Files.readAllBytes(scene.path())));
			}
			if (progressCallback != null) {
				progressCallback.accept("Reading " + images.size() + " on-screen scenes from " + sourceName);
			}
			return geminiVideoNotesClient.combineTranscriptAndScenes(
					chatApiKey, transcript, images, productId, sourceName);
		}
		catch (Exception ex) {
			log.warn("Video scene notes skipped for {}: {}", sourceName, ex.getMessage());
			return transcript;
		}
	}

	private List<PassageChunk> parsePdf(
			Path path,
			String sourceName,
			String chatApiKey,
			Consumer<String> progressCallback,
			Long productId) throws IOException {
		List<PassageChunk> chunks = new ArrayList<>();
		boolean missingKeyForOcr = false;
		int skippedScannedPagesNoKey = 0;
		int ocrPagesDone = 0;
		int ocrPagesFailed = 0;
		String lastOcrError = null;
		boolean announcedOcrCap = false;

		try (PDDocument doc = Loader.loadPDF(path.toFile())) {
			PDFTextStripper stripper = new PDFTextStripper();
			PDFRenderer renderer = null;
			int totalPages = doc.getNumberOfPages();

			// Document-level pre-check: if the entire PDF already has sufficient extractable text,
			// skip per-page OCR entirely. This prevents unnecessary OCR on generated PDFs that
			// contain embedded images (cover art, branding) alongside real text content.
			String fullDocText = normalizeWhitespace(stripper.getText(doc));
			boolean docHasSufficientText = fullDocText.length() >= PDF_OCR_MIN_CHARS * 3;

			for (int page = 1; page <= totalPages; page++) {
				stripper.setStartPage(page);
				stripper.setEndPage(page);
				String pageText = normalizeWhitespace(stripper.getText(doc));

				if (!docHasSufficientText && pageText.length() < PDF_OCR_MIN_CHARS && pdfPageHasImages(doc.getPage(page - 1))) {
					if (ocrPagesDone >= PDF_OCR_MAX_PAGES) {
						if (!announcedOcrCap) {
							announcedOcrCap = true;
							log.info("Reached {}-page OCR cap for {} (total pages={})",
									PDF_OCR_MAX_PAGES, sourceName, totalPages);
							if (progressCallback != null) {
								progressCallback.accept(
										"Reached " + PDF_OCR_MAX_PAGES + "-page OCR limit for " + sourceName
												+ "; keeping extracted pages");
							}
						}
					}
					else if (chatApiKey == null || chatApiKey.isBlank()) {
						missingKeyForOcr = true;
						skippedScannedPagesNoKey++;
					}
					else {
						if (progressCallback != null) {
							progressCallback.accept("OCR page " + page + "/" + totalPages + " of " + sourceName + "…");
						}
						try {
							if (renderer == null) {
								renderer = new PDFRenderer(doc);
							}
							BufferedImage image = renderer.renderImageWithDPI(page - 1, PDF_OCR_DPI);
							ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
							ImageIO.write(image, "png", pngOut);
							String ocrText = normalizeWhitespace(
									geminiPdfOcrClient.extractPageText(
											chatApiKey, pngOut.toByteArray(), page, productId));
							ocrPagesDone++;
							if (ocrText.length() > pageText.length()) {
								pageText = ocrText;
							}
						}
						catch (Exception ocrEx) {
							ocrPagesDone++;
							ocrPagesFailed++;
							lastOcrError = ocrEx.getMessage();
							log.warn("Gemini OCR failed on page {}/{} of {}: {}",
									page, totalPages, sourceName, ocrEx.getMessage());
						}
					}
				}

				if (pageText.isBlank()) {
					continue;
				}
				String locator = sourceName + ", p. " + page;
				for (String part : splitTextIntoWindows(pageText)) {
					chunks.add(new PassageChunk(part, locator));
				}
			}
		}
		if (chunks.isEmpty()) {
			if (missingKeyForOcr) {
				throw new IllegalArgumentException(
						"Scanned PDF " + sourceName + " requires a Google Gemini API key (AIza…) for OCR.");
			}
			if (ocrPagesFailed > 0) {
				throw new IllegalArgumentException("Couldn't read the scanned pages of " + sourceName
						+ ": the AI text reader failed" + friendlyOcrReason(lastOcrError)
						+ ". Check your Google Gemini API key and quota, then try again.");
			}
			throw new IllegalArgumentException("No extractable text found in PDF " + sourceName);
		}
		if (ocrPagesFailed > 0 && progressCallback != null) {
			progressCallback.accept("Couldn't read " + ocrPagesFailed + " scanned page(s) in " + sourceName
					+ friendlyOcrReason(lastOcrError) + "; kept the rest of the document.");
		}
		if (skippedScannedPagesNoKey > 0 && progressCallback != null) {
			progressCallback.accept("Skipped OCR on " + skippedScannedPagesNoKey
					+ " scanned page(s) in " + sourceName
					+ " — connect a Google Gemini API key to read scanned pages.");
		}
		return chunks;
	}

	private static String friendlyOcrReason(String error) {
		if (error == null || error.isBlank()) {
			return "";
		}
		String e = error.toLowerCase(java.util.Locale.ROOT);
		if (e.contains("api key") || e.contains("api_key") || e.contains("permission") || e.contains("401")
				|| e.contains("403")) {
			return " (the Gemini API key was rejected)";
		}
		if (e.contains("429") || e.contains("quota") || e.contains("resource_exhausted")) {
			return " (Gemini quota or rate limit reached)";
		}
		return "";
	}

	private static final int MAX_PDF_XOBJECT_DEPTH = 10;

	/** True when the page draws an image. On a malformed page, assumes yes so a sparse page still gets OCR. */
	static boolean pdfPageHasImages(PDPage page) {
		try {
			return pdfPageHasImagesUnchecked(page);
		}
		catch (RuntimeException | StackOverflowError ex) {
			log.debug("Image detection failed on a PDF page; assuming it may be scanned: {}", ex.toString());
			return true;
		}
	}

	private static boolean pdfPageHasImagesUnchecked(PDPage page) {
		if (page == null) {
			return false;
		}
		Set<COSBase> visited = Collections.newSetFromMap(new IdentityHashMap<>());
		if (pdfResourcesHaveImage(page.getResources(), visited, 0)) {
			return true;
		}
		try {
			PDFStreamParser parser = new PDFStreamParser(page);
			Object token;
			while ((token = parser.parseNextToken()) != null) {
				if (token instanceof Operator op && OperatorName.BEGIN_INLINE_IMAGE.equals(op.getName())) {
					return true;
				}
			}
		}
		catch (IOException ignored) {
		}
		return false;
	}

	private static boolean pdfResourcesHaveImage(PDResources resources, Set<COSBase> visited, int depth) {
		if (resources == null || depth > MAX_PDF_XOBJECT_DEPTH) {
			return false;
		}
		for (COSName name : resources.getXObjectNames()) {
			try {
				PDXObject xobj = resources.getXObject(name);
				if (xobj == null) {
					continue;
				}
				if (xobj instanceof PDImageXObject) {
					return true;
				}
				if (xobj instanceof PDFormXObject form && visited.add(form.getCOSObject())) {
					if (pdfResourcesHaveImage(form.getResources(), visited, depth + 1)) {
						return true;
					}
					PDFStreamParser parser = new PDFStreamParser(form);
					Object token;
					while ((token = parser.parseNextToken()) != null) {
						if (token instanceof Operator op && OperatorName.BEGIN_INLINE_IMAGE.equals(op.getName())) {
							return true;
						}
					}
				}
			}
			catch (IOException ignored) {
			}
		}
		return false;
	}

	private List<PassageChunk> parseDocx(Path path, String sourceName) throws IOException {
		StringBuilder sb = new StringBuilder();
		try (InputStream in = Files.newInputStream(path); XWPFDocument doc = new XWPFDocument(in)) {
			for (XWPFParagraph p : doc.getParagraphs()) {
				String text = p.getText();
				if (text != null && !text.isBlank()) {
					sb.append(text.trim()).append("\n\n");
				}
			}
			for (XWPFTable table : doc.getTables()) {
				for (XWPFTableRow row : table.getRows()) {
					List<String> cells = new ArrayList<>();
					for (XWPFTableCell cell : row.getTableCells()) {
						String cellText = cell.getText();
						if (cellText != null && !cellText.isBlank()) {
							cells.add(cellText.trim());
						}
					}
					if (!cells.isEmpty()) {
						sb.append(String.join(" | ", cells)).append("\n");
					}
				}
			}
		}
		List<PassageChunk> chunks = chunkTextWithPageLocators(sb.toString(), sourceName);
		if (chunks.isEmpty()) {
			throw new IllegalArgumentException("No extractable text found in DOCX " + sourceName);
		}
		return chunks;
	}

	private List<PassageChunk> parseSrt(String rawSrt, String sourceName) {
		String[] blocks = rawSrt.split("\\r?\\n\\r?\\n");
		List<PassageChunk> chunks = new ArrayList<>();
		StringBuilder currentText = new StringBuilder();
		String currentTimestamp = "0:00";

		for (String block : blocks) {
			String[] lines = block.trim().split("\\r?\\n");
			String blockTime = null;
			StringBuilder blockLines = new StringBuilder();
			for (String line : lines) {
				String trimmed = line.trim();
				if (trimmed.matches("^\\d+$")) {
					continue;
				}
				Matcher m = SRT_TIME_PATTERN.matcher(trimmed);
				if (m.find()) {
					int hours = Integer.parseInt(m.group(1));
					int mins = Integer.parseInt(m.group(2));
					int secs = Integer.parseInt(m.group(3));
					int totalMins = hours * 60 + mins;
					blockTime = totalMins + ":" + String.format("%02d", secs);
					continue;
				}
				if (!trimmed.isEmpty()) {
					if (blockLines.length() > 0) {
						blockLines.append(' ');
					}
					blockLines.append(trimmed);
				}
			}
			if (blockLines.length() == 0) {
				continue;
			}
			if (currentText.length() == 0 && blockTime != null) {
				currentTimestamp = blockTime;
			}
			if (currentText.length() > 0) {
				currentText.append(' ');
			}
			currentText.append(blockLines);

			if (currentText.length() >= CHUNK_TARGET_CHARS) {
				chunks.add(new PassageChunk(currentText.toString().trim(), sourceName + " at " + currentTimestamp));
				currentText.setLength(0);
			}
		}
		if (currentText.length() > 0) {
			chunks.add(new PassageChunk(currentText.toString().trim(), sourceName + " at " + currentTimestamp));
		}
		if (chunks.isEmpty()) {
			return chunkTextWithPageLocators(rawSrt, sourceName);
		}
		return chunks;
	}

	private ParseResult parseWebSource(
			RelaySource source,
			String chatApiKey,
			Consumer<String> progressCallback,
			Long productId) {
		String rawUrl = source.getUrl() != null ? source.getUrl().trim() : "";
		if (rawUrl.isEmpty()) {
			throw new IllegalArgumentException("Missing URL for web source " + source.getName());
		}
		String fullUrl = normalizeHttpUrl(rawUrl);
		URI uri = URI.create(fullUrl);
		if (!isAllowedByRobotsTxt(uri)) {
			throw new IllegalArgumentException("Page disallowed by site's robots.txt: " + fullUrl);
		}

		String displayName = (source.getName() != null && !source.getName().isBlank())
				? source.getName()
				: uri.getHost();

		String combined = null;
		String playwrightFailureReason = null;

		try {
			String html = playwrightWebFetchService.fetchRenderedHtml(fullUrl);
			Document doc = Jsoup.parse(html, fullUrl);
			doc.select("script, style, noscript, iframe, svg, nav, footer, header, aside").remove();

			Element mainEl = doc.selectFirst("article, main, [role=main]");
			String bodyText = normalizeWhitespace(
					mainEl != null ? mainEl.text() : doc.body() != null ? doc.body().text() : "");
			String title = doc.title() != null ? doc.title().trim() : "";
			String candidate = (title.isEmpty() ? "" : title + "\n\n") + bodyText;
			if (!candidate.isBlank()) {
				combined = candidate;
			}
			else {
				playwrightFailureReason = "No readable text content found in rendered HTML";
			}
		}
		catch (Exception pwEx) {
			playwrightFailureReason = pwEx.getMessage() != null ? pwEx.getMessage() : "Browser render failed";
		}

		if (combined == null || combined.isBlank()) {
			log.warn("Playwright could not read {} ({}); falling back to Gemini URL Context",
					fullUrl, playwrightFailureReason);
			if (progressCallback != null) {
				progressCallback.accept("Browser could not read " + displayName + "; trying Gemini URL read");
			}
			try {
				Long resolvedProductId = productId != null
						? productId
						: (source.getProduct() != null ? source.getProduct().getId() : null);
				String geminiText = geminiUrlContextFetchService.extractPageText(chatApiKey, fullUrl, resolvedProductId, 0);
				combined = normalizeWhitespace(geminiText);
			}
			catch (Exception geminiEx) {
				String geminiReason = geminiEx.getMessage() != null ? geminiEx.getMessage() : "Gemini URL read failed";
				throw new IllegalArgumentException(
						"Could not read web page " + fullUrl + " (Browser: " + playwrightFailureReason
								+ "; Gemini fallback: " + geminiReason
								+ "). You can save the page as a document and upload it instead.",
						geminiEx);
			}
		}

		if (combined == null || combined.isBlank()) {
			throw new IllegalArgumentException("No readable text content found at " + fullUrl);
		}

		List<String> windows = splitTextIntoWindows(combined);
		List<PassageChunk> chunks = new ArrayList<>(windows.size());
		for (String w : windows) {
			chunks.add(new PassageChunk(w, displayName, YoutubeSourceCoverage.ORIGIN_WEB));
		}
		return new ParseResult(chunks, 0, 1);
	}

	private ParseResult parseYoutubeSource(
			RelaySource source,
			String chatApiKey,
			Consumer<String> progressCallback,
			Long productId,
			BooleanSupplier cancelledCheck) {
		String rawUrl = source.getUrl() != null ? source.getUrl().trim() : (source.getName() != null ? source.getName().trim() : "");
		if (rawUrl.isEmpty()) {
			throw new IllegalArgumentException("Missing YouTube URL or handle");
		}
		String sourceLabel = source.getName() != null && !source.getName().isBlank() ? source.getName() : rawUrl;
		HttpClient http = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(15))
				.followRedirects(HttpClient.Redirect.NORMAL)
				.build();

		String singleVideoId = extractYoutubeVideoId(rawUrl);
		if (singleVideoId != null) {
			return parseSingleYoutubeVideo(
					http, source, sourceLabel, singleVideoId, chatApiKey, progressCallback, productId, cancelledCheck);
		}

		List<VideoMeta> discovered = fetchChannelVideos(http, rawUrl);
		if (discovered.isEmpty()) {
			throw new IllegalArgumentException(
					"Could not find public YouTube videos for " + sourceLabel + ". Check the link or YOUTUBE_API_KEY.");
		}
		List<VideoMeta> videos = discovered.size() > MAX_YOUTUBE_VIDEOS
				? discovered.subList(0, MAX_YOUTUBE_VIDEOS)
				: discovered;
		int videosChecked = videos.size();

		List<PassageChunk> allChunks = new ArrayList<>();
		List<YoutubeSourceCoverage.MissingVideo> missingVideos = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		int captionedVideos = 0;
		int transcribedVideos = 0;
		double totalDurationSeconds = 0.0;
		YoutubeFallbackBudget budget = new YoutubeFallbackBudget(
				channelMaxTranscribeVideos > 0 ? channelMaxTranscribeVideos : MAX_YOUTUBE_VIDEOS,
				botBlockAbortThreshold > 0 ? botBlockAbortThreshold : DEFAULT_BOT_BLOCK_ABORT_THRESHOLD);

		for (int i = 0; i < videos.size(); i++) {
			if (cancelledCheck != null && cancelledCheck.getAsBoolean()) {
				throw new IngestionCancelledException();
			}
			VideoMeta video = videos.get(i);
			int videoIdx = i + 1;
			VideoProcessOutcome outcome = processYoutubeVideo(
					http, sourceLabel, video, videoIdx, videosChecked, true,
					chatApiKey, progressCallback, productId, cancelledCheck, budget);

			if (outcome.outcomeType() == VideoOutcomeType.CAPTIONS) {
				allChunks.addAll(outcome.chunks());
				captionedVideos++;
				if (outcome.durationSeconds() != null && outcome.durationSeconds() > 0) {
					totalDurationSeconds += outcome.durationSeconds();
				}
				if (outcome.warning() != null && !outcome.warning().isBlank()) {
					warnings.add(outcome.warning());
				}
			}
			else if (outcome.outcomeType() == VideoOutcomeType.TRANSCRIBED) {
				allChunks.addAll(outcome.chunks());
				transcribedVideos++;
				if (outcome.durationSeconds() != null && outcome.durationSeconds() > 0) {
					totalDurationSeconds += outcome.durationSeconds();
				}
			}
			else if (outcome.missingVideo() != null) {
				missingVideos.add(outcome.missingVideo());
			}
		}

		int videosWithText = captionedVideos + transcribedVideos;
		YoutubeSourceCoverage coverage = new YoutubeSourceCoverage(
				true,
				videosChecked,
				videosWithText,
				captionedVideos,
				transcribedVideos,
				missingVideos,
				warnings);

		if (allChunks.isEmpty()) {
			throw new YoutubeIngestionException(buildZeroUsableYoutubeMessage(sourceLabel, coverage), coverage);
		}
		Double resolvedDuration = totalDurationSeconds > 0 ? totalDurationSeconds : null;
		if (resolvedDuration != null) {
			source.setDurationSeconds(resolvedDuration);
		}
		return new ParseResult(allChunks, videosWithText, 0, 0, resolvedDuration, coverage);
	}

	private ParseResult parseSingleYoutubeVideo(
			HttpClient http,
			RelaySource source,
			String sourceLabel,
			String videoId,
			String chatApiKey,
			Consumer<String> progressCallback,
			Long productId,
			BooleanSupplier cancelledCheck) {
		if (cancelledCheck != null && cancelledCheck.getAsBoolean()) {
			throw new IngestionCancelledException();
		}
		VideoMeta meta = fetchSingleVideoMeta(http, videoId);

		YoutubeFallbackBudget budget = new YoutubeFallbackBudget(1, 1);
		VideoProcessOutcome outcome = processYoutubeVideo(
				http, sourceLabel, meta, 1, 1, false,
				chatApiKey, progressCallback, productId, cancelledCheck, budget);

		int captionedVideos = outcome.outcomeType() == VideoOutcomeType.CAPTIONS ? 1 : 0;
		int transcribedVideos = outcome.outcomeType() == VideoOutcomeType.TRANSCRIBED ? 1 : 0;
		int videosWithText = captionedVideos + transcribedVideos;
		List<YoutubeSourceCoverage.MissingVideo> missingVideos = outcome.missingVideo() != null
				? List.of(outcome.missingVideo())
				: List.of();
		List<String> warnings = (outcome.warning() != null && !outcome.warning().isBlank())
				? List.of(outcome.warning())
				: List.of();

		YoutubeSourceCoverage coverage = new YoutubeSourceCoverage(
				false,
				1,
				videosWithText,
				captionedVideos,
				transcribedVideos,
				missingVideos,
				warnings);

		if (outcome.chunks().isEmpty()) {
			throw new YoutubeIngestionException(buildZeroUsableYoutubeMessage(sourceLabel, coverage), coverage);
		}

		Double resolvedDuration = outcome.durationSeconds();
		if (resolvedDuration != null && resolvedDuration > 0) {
			source.setDurationSeconds(resolvedDuration);
		}
		return new ParseResult(outcome.chunks(), videosWithText, 0, 0, resolvedDuration, coverage);
	}

	private enum VideoOutcomeType {
		CAPTIONS,
		TRANSCRIBED,
		MISSING
	}

	private record VideoProcessOutcome(
			VideoOutcomeType outcomeType,
			List<PassageChunk> chunks,
			Double durationSeconds,
			String warning,
			YoutubeSourceCoverage.MissingVideo missingVideo
	) {
	}

	private static final class YoutubeFallbackBudget {
		final int maxTranscribeAttempts;
		final int botBlockAbortThreshold;
		int transcribeAttempts = 0;
		int consecutiveBotBlocks = 0;
		String providerAbortedReason = null;

		YoutubeFallbackBudget(int maxTranscribeAttempts, int botBlockAbortThreshold) {
			this.maxTranscribeAttempts = maxTranscribeAttempts;
			this.botBlockAbortThreshold = botBlockAbortThreshold;
		}
	}

	private VideoProcessOutcome processYoutubeVideo(
			HttpClient http,
			String sourceLabel,
			VideoMeta video,
			int videoIdx,
			int totalVideos,
			boolean isChannel,
			String chatApiKey,
			Consumer<String> progressCallback,
			Long productId,
			BooleanSupplier cancelledCheck,
			YoutubeFallbackBudget budget) {
		if (cancelledCheck != null && cancelledCheck.getAsBoolean()) {
			throw new IngestionCancelledException();
		}
		String safeTitle = safeVideoTitle(video);
		Double resolvedDuration = video.durationSeconds();
		String watchUrl = "https://www.youtube.com/watch?v=" + video.videoId();

		if (progressCallback != null && totalVideos > 0) {
			progressCallback.accept(sourceLabel + ": video " + videoIdx + " / " + totalVideos + " (captions)");
		}

		List<PassageChunk> captionChunks = fetchSidecarCaptions(
				sourceLabel, video, videoIdx, isChannel, watchUrl, cancelledCheck);
		if (captionChunks.isEmpty()) {
			captionChunks = tagOrigin(
					fetchTimedCaptions(http, sourceLabel, video, videoIdx),
					YoutubeSourceCoverage.ORIGIN_YOUTUBE_CAPTIONS);
		}
		int captionWords = countWords(captionChunks);
		boolean captionsUsable = hasUsableText(captionChunks);
		boolean captionsSufficient = captionWords >= YOUTUBE_CAPTIONS_MIN_WORDS;

		if (captionsSufficient) {
			RelayTrace.extract("youtube video={}/{} id={} captions=OK words={}",
					videoIdx, totalVideos, video.videoId(), captionWords);
			return new VideoProcessOutcome(VideoOutcomeType.CAPTIONS, captionChunks, resolvedDuration, null, null);
		}

		// Captions are missing or shorter than YOUTUBE_CAPTIONS_MIN_WORDS: attempt shared audio extraction + transcription.
		String transcriptionFailureReason = null;
		int maxDurationSec = resolveYoutubeAudioLimitSeconds(isChannel);

		if (videoLinkExtractClient == null || !videoLinkExtractClient.isConfigured()) {
			transcriptionFailureReason = "Audio transcription sidecar is not configured.";
		}
		else if (chatApiKey == null || chatApiKey.isBlank() || chatApiKey.trim().startsWith("sk-")) {
			transcriptionFailureReason = "Audio transcription requires a connected Google Gemini API key.";
		}
		else if (ffmpegAudioService == null) {
			transcriptionFailureReason = "FFmpeg audio conversion is unavailable on the server.";
		}
		else if (resolvedDuration != null && resolvedDuration > maxDurationSec) {
			transcriptionFailureReason = formatYoutubeDurationLimitMessage(isChannel, maxDurationSec);
		}
		else if (isChannel && budget.providerAbortedReason != null) {
			transcriptionFailureReason = budget.providerAbortedReason;
		}
		else if (isChannel && budget.consecutiveBotBlocks >= budget.botBlockAbortThreshold) {
			transcriptionFailureReason = "YouTube blocked automated audio downloads for multiple videos on this channel.";
		}
		else if (budget.transcribeAttempts >= budget.maxTranscribeAttempts) {
			transcriptionFailureReason = "Reached the " + budget.maxTranscribeAttempts
					+ "-video audio transcription limit for this run.";
		}
		else {
			budget.transcribeAttempts++;
			if (progressCallback != null && totalVideos > 0) {
				progressCallback.accept(
						sourceLabel + ": video " + videoIdx + " / " + totalVideos + " (transcribing audio)");
			}
			Path extractedFile = null;
			Path workDir = null;
			try {
				if (cancelledCheck != null && cancelledCheck.getAsBoolean()) {
					throw new IngestionCancelledException();
				}
				VideoLinkExtractClient.ExtractedAudio extracted = videoLinkExtractClient.extractAudio(
						watchUrl, maxDurationSec, cancelledCheck);
				extractedFile = extracted.audioFile();
				if (extracted.durationSeconds() > 0) {
					resolvedDuration = extracted.durationSeconds();
				}
				if (resolvedDuration != null && resolvedDuration > maxDurationSec) {
					throw new IllegalArgumentException(formatYoutubeDurationLimitMessage(isChannel, maxDurationSec));
				}
				// Verify extracted audio duration via FFmpeg probe when metadata lacked duration
				// (or always check probed length against the applicable cap before transcription).
				double probedDuration = ffmpegAudioService.probeDurationSeconds(extractedFile);
				if (probedDuration > 0 && !Double.isNaN(probedDuration) && !Double.isInfinite(probedDuration)) {
					if (probedDuration > maxDurationSec) {
						throw new IllegalArgumentException(
								formatYoutubeDurationLimitMessage(isChannel, maxDurationSec));
					}
					if (resolvedDuration == null || resolvedDuration <= 0) {
						resolvedDuration = probedDuration;
					}
				}
				else if (resolvedDuration == null || resolvedDuration <= 0) {
					throw new IllegalArgumentException(
							"Could not verify audio duration before transcription (limit is "
									+ FfmpegAudioService.formatDurationLimit(maxDurationSec) + ").");
				}
				String audioTitle = (extracted.title() != null && !extracted.title().isBlank())
						? extracted.title().trim()
						: safeTitle;
				workDir = extractedFile.getParent().resolve("ffmpeg-yt-" + System.nanoTime());
				String transcript = transcribeAudioSegments(
						extractedFile,
						audioTitle + ".mp3",
						chatApiKey,
						progressCallback,
						productId,
						workDir,
						cancelledCheck,
						maxDurationSec);
				List<String> windows = splitTextIntoWindows(transcript);
				List<PassageChunk> sttChunks = new ArrayList<>(windows.size());
				for (int i = 0; i < windows.size(); i++) {
					String locator = formatYoutubeLocator(
							sourceLabel, audioTitle, videoIdx, isChannel, "audio transcript, part " + (i + 1));
					sttChunks.add(new PassageChunk(
							windows.get(i), locator, YoutubeSourceCoverage.ORIGIN_AUDIO_TRANSCRIPT));
				}
				if (!sttChunks.isEmpty()) {
					budget.consecutiveBotBlocks = 0;
					RelayTrace.extract("youtube video={}/{} id={} captions={} transcribe=OK chunks={}",
							videoIdx, totalVideos, video.videoId(),
							captionsUsable ? "SHORT(" + captionWords + "w)" : "NONE", sttChunks.size());
					return new VideoProcessOutcome(
							VideoOutcomeType.TRANSCRIBED, sttChunks, resolvedDuration, null, null);
				}
				transcriptionFailureReason = "Audio transcription produced no usable text.";
			}
			catch (IngestionCancelledException ex) {
				throw ex;
			}
			catch (AiProviderException aiEx) {
				String rawMsg = aiEx.getMessage() != null && !aiEx.getMessage().isBlank()
						? aiEx.getMessage().trim()
						: "Audio transcription provider failed.";
				String code = aiEx.getErrorCode() != null ? aiEx.getErrorCode().trim().toUpperCase(Locale.ROOT) : "";
				if (isChannel && ("AUTH".equals(code) || "QUOTA".equals(code))) {
					budget.providerAbortedReason = rawMsg;
				}
				budget.consecutiveBotBlocks = 0;
				transcriptionFailureReason = rawMsg;
				log.warn("YouTube audio transcription provider failed for {} ({}): [{}] {}",
						video.videoId(), safeTitle, code, rawMsg);
			}
			catch (Exception ex) {
				String rawMsg = ex.getMessage() != null && !ex.getMessage().isBlank()
						? ex.getMessage().trim()
						: "Audio extraction or transcription failed.";
				if (isYoutubeBotBlockMessage(rawMsg)) {
					budget.consecutiveBotBlocks++;
				}
				else {
					budget.consecutiveBotBlocks = 0;
				}
				transcriptionFailureReason = rawMsg;
				log.warn("YouTube audio extract/STT fallback failed for {} ({}): {}",
						video.videoId(), safeTitle, rawMsg);
			}
			finally {
				if (workDir != null && ffmpegAudioService != null) {
					ffmpegAudioService.deleteQuietly(workDir);
				}
				if (extractedFile != null) {
					try {
						Files.deleteIfExists(extractedFile);
					}
					catch (IOException ignored) {
					}
				}
			}
		}

		if (captionsUsable) {
			RelayTrace.extract("youtube video={}/{} id={} captions=SHORT({}w) transcribe=FAIL reason={}",
					videoIdx, totalVideos, video.videoId(), captionWords, RelayTrace.truncate(transcriptionFailureReason, 120));
			String warning = "Kept short YouTube captions (" + captionWords + " words) for \"" + safeTitle
					+ "\" because audio transcription did not succeed (" + transcriptionFailureReason
					+ "). Captions may be incomplete.";
			return new VideoProcessOutcome(VideoOutcomeType.CAPTIONS, captionChunks, resolvedDuration, warning, null);
		}

		String reason = (transcriptionFailureReason != null && !transcriptionFailureReason.isBlank())
				? "Captions unavailable; " + transcriptionFailureReason
				: "Captions and audio transcription unavailable.";
		RelayTrace.extract("youtube video={}/{} id={} captions=NONE transcribe=FAIL reason={}",
				videoIdx, totalVideos, video.videoId(), RelayTrace.truncate(reason, 120));
		return new VideoProcessOutcome(
				VideoOutcomeType.MISSING,
				List.of(),
				resolvedDuration,
				null,
				new YoutubeSourceCoverage.MissingVideo(video.videoId(), safeTitle, reason));
	}

	int resolveYoutubeAudioLimitSeconds(boolean isChannel) {
		int defaultLimit = isChannel
				? DEFAULT_CHANNEL_VIDEO_MAX_DURATION_SECONDS
				: DEFAULT_SINGLE_VIDEO_MAX_DURATION_SECONDS;
		int configured = isChannel ? channelVideoMaxDurationSeconds : singleVideoMaxDurationSeconds;
		int clamped = Math.min(
				FfmpegAudioService.HARD_MAX_DURATION_SECONDS,
				configured > 0 ? configured : defaultLimit);
		int ffmpegCap = ffmpegAudioService != null
				? ffmpegAudioService.getMaxDurationSeconds()
				: FfmpegAudioService.HARD_MAX_DURATION_SECONDS;
		return Math.min(clamped, ffmpegCap);
	}

	private static String formatYoutubeDurationLimitMessage(boolean isChannel, int maxDurationSec) {
		String scope = isChannel ? "channel-video" : "single-video";
		return "Video exceeds the " + FfmpegAudioService.formatDurationLimit(maxDurationSec) + " " + scope
				+ " audio transcription limit.";
	}

	private static boolean isYoutubeBotBlockMessage(String message) {
		if (message == null || message.isBlank()) {
			return false;
		}
		String lower = message.toLowerCase(Locale.ROOT);
		return lower.contains("youtube blocked")
				|| lower.contains("not a bot")
				|| lower.contains("cookies")
				|| lower.contains("http error 403");
	}

	static String formatYoutubeCoverageProgress(String sourceLabel, YoutubeSourceCoverage coverage) {
		return "YouTube (" + sourceLabel + "): Videos with text: "
				+ coverage.videosWithText() + " / " + coverage.videosChecked()
				+ " · YouTube captions: " + coverage.captionedVideos()
				+ " · Audio transcribed: " + coverage.transcribedVideos();
	}

	static String buildZeroUsableYoutubeMessage(String sourceLabel, YoutubeSourceCoverage coverage) {
		StringBuilder sb = new StringBuilder();
		if (coverage.isChannel()) {
			sb.append("Could not retrieve usable YouTube captions or audio transcripts from any of the ")
					.append(coverage.videosChecked())
					.append(" checked video")
					.append(coverage.videosChecked() == 1 ? "" : "s")
					.append(" for **")
					.append(sourceLabel)
					.append("** (Videos with text: 0 / ")
					.append(coverage.videosChecked())
					.append(").");
		}
		else {
			String title = !coverage.missingVideos().isEmpty()
					? coverage.missingVideos().get(0).title()
					: sourceLabel;
			sb.append("Could not retrieve usable YouTube captions or an audio transcript for **")
					.append(title)
					.append("** (Videos with text: 0 / 1).");
		}
		if (!coverage.missingVideos().isEmpty()) {
			int shown = Math.min(3, coverage.missingVideos().size());
			sb.append("\n\nMissing:");
			for (int i = 0; i < shown; i++) {
				YoutubeSourceCoverage.MissingVideo mv = coverage.missingVideos().get(i);
				String reason = mv.reason() != null
						? mv.reason().replaceFirst("(?i)^Captions unavailable;\\s*", "").trim()
						: "Unavailable";
				sb.append("\n- **").append(mv.title()).append("** — ").append(reason);
			}
			if (coverage.missingVideos().size() > shown) {
				sb.append("\n- …and ").append(coverage.missingVideos().size() - shown).append(" more");
			}
		}
		sb.append("\n\nUpload the video, audio (.mp3/.m4a/.wav), or transcript (.srt/.txt) directly using **Add sources**.");
		return sb.toString();
	}

	private static String safeVideoTitle(VideoMeta video) {
		if (video != null && video.title() != null && !video.title().isBlank()) {
			return video.title().trim();
		}
		return (video != null && video.videoId() != null && !video.videoId().isBlank())
				? "Video " + video.videoId()
				: "Untitled video";
	}

	private static String truncateTitle(String title, int maxChars) {
		if (title == null || title.length() <= maxChars) {
			return title != null ? title : "";
		}
		return title.substring(0, Math.max(1, maxChars - 1)).trim() + "…";
	}

	private static String formatYoutubeLocator(
			String sourceLabel,
			String videoTitle,
			int videoIdx,
			boolean isChannel,
			String position) {
		String shortTitle = truncateTitle(videoTitle, 70);
		if (isChannel) {
			return sourceLabel + ", video " + videoIdx + " (" + shortTitle + ") — " + position;
		}
		return sourceLabel + " (" + shortTitle + ") — " + position;
	}

	private static List<PassageChunk> tagOrigin(List<PassageChunk> chunks, String origin) {
		if (chunks == null || chunks.isEmpty()) {
			return List.of();
		}
		List<PassageChunk> tagged = new ArrayList<>(chunks.size());
		for (PassageChunk chunk : chunks) {
			if (chunk == null || chunk.text() == null || chunk.text().isBlank()) {
				continue;
			}
			String resolvedOrigin = (chunk.contentOrigin() != null && !chunk.contentOrigin().isBlank())
					? chunk.contentOrigin()
					: origin;
			tagged.add(new PassageChunk(chunk.text(), chunk.locator(), resolvedOrigin));
		}
		return tagged;
	}

	private static boolean hasUsableText(List<PassageChunk> chunks) {
		if (chunks == null || chunks.isEmpty()) {
			return false;
		}
		int chars = 0;
		for (PassageChunk chunk : chunks) {
			if (chunk != null && chunk.text() != null) {
				chars += chunk.text().trim().length();
				if (chars >= MIN_USABLE_TEXT_CHARS) {
					return true;
				}
			}
		}
		return false;
	}

	record VideoMeta(String videoId, String title, String description, Double durationSeconds) {
	}

	VideoMeta fetchSingleVideoMeta(HttpClient http, String videoId) {
		if (youtubeApiKey != null && !youtubeApiKey.isBlank()) {
			try {
				String apiUrl = "https://www.googleapis.com/youtube/v3/videos?part=snippet,contentDetails&id="
						+ URLEncoder.encode(videoId, StandardCharsets.UTF_8)
						+ "&key=" + URLEncoder.encode(youtubeApiKey.trim(), StandardCharsets.UTF_8);
				JsonNode root = getJson(http, apiUrl);
				JsonNode items = root.path("items");
				if (items.isArray() && !items.isEmpty()) {
					JsonNode item = items.get(0);
					JsonNode snippet = item.path("snippet");
					String isoDuration = item.path("contentDetails").path("duration").asText("");
					return new VideoMeta(
							videoId,
							snippet.path("title").asText("Video"),
							snippet.path("description").asText(""),
							parseIso8601DurationSeconds(isoDuration));
				}
			}
			catch (Exception ex) {
				log.warn("YouTube Data API single video lookup failed for {}: {}", videoId, ex.getMessage());
			}
		}
		try {
			String watchUrl = "https://www.youtube.com/watch?v=" + videoId;
			Document doc = Jsoup.connect(watchUrl).userAgent("Mozilla/5.0").timeout(12000).get();
			String title = doc.title().replace(" - YouTube", "").trim();
			Element descMeta = doc.selectFirst("meta[name=description]");
			String desc = descMeta != null ? descMeta.attr("content") : "";
			Double duration = null;
			Element durMeta = doc.selectFirst("meta[itemprop=duration]");
			if (durMeta != null) {
				duration = parseIso8601DurationSeconds(durMeta.attr("content"));
			}
			if (duration == null) {
				Matcher m = YT_LENGTH_SECONDS_PATTERN.matcher(doc.html());
				if (m.find()) {
					try {
						double secs = Double.parseDouble(m.group(1));
						if (secs > 0) {
							duration = secs;
						}
					}
					catch (NumberFormatException ignored) {
					}
				}
			}
			return new VideoMeta(videoId, title.isEmpty() ? "Video " + videoId : title, desc, duration);
		}
		catch (Exception ex) {
			return new VideoMeta(videoId, "Video " + videoId, "", null);
		}
	}

	static Double parseIso8601DurationSeconds(String iso) {
		if (iso == null || iso.isBlank()) {
			return null;
		}
		try {
			long secs = Duration.parse(iso.trim()).toSeconds();
			return secs > 0 ? (double) secs : null;
		}
		catch (Exception ex) {
			return null;
		}
	}

	private static int countWords(List<PassageChunk> chunks) {
		if (chunks == null || chunks.isEmpty()) {
			return 0;
		}
		int total = 0;
		for (PassageChunk chunk : chunks) {
			if (chunk == null || chunk.text() == null) {
				continue;
			}
			String trimmed = chunk.text().trim();
			if (!trimmed.isEmpty()) {
				total += trimmed.split("\\s+").length;
			}
		}
		return total;
	}

	List<VideoMeta> fetchChannelVideos(HttpClient http, String rawUrl) {
		List<VideoMeta> result = new ArrayList<>();
		String handleOrName = extractHandleOrChannelToken(rawUrl);

		if (youtubeApiKey != null && !youtubeApiKey.isBlank()) {
			try {
				String keyParam = "&key=" + URLEncoder.encode(youtubeApiKey.trim(), StandardCharsets.UTF_8);
				String uploadsPlaylistId = null;

				if (handleOrName.startsWith("UC") && handleOrName.length() >= 22) {
					String chUrl = "https://www.googleapis.com/youtube/v3/channels?part=contentDetails&id="
							+ URLEncoder.encode(handleOrName, StandardCharsets.UTF_8) + keyParam;
					JsonNode chRoot = getJson(http, chUrl);
					uploadsPlaylistId = chRoot.path("items").path(0).path("contentDetails")
							.path("relatedPlaylists").path("uploads").asText(null);
				}
				else {
					String handle = handleOrName.startsWith("@") ? handleOrName : "@" + handleOrName;
					String chUrl = "https://www.googleapis.com/youtube/v3/channels?part=contentDetails&forHandle="
							+ URLEncoder.encode(handle, StandardCharsets.UTF_8) + keyParam;
					JsonNode chRoot = getJson(http, chUrl);
					uploadsPlaylistId = chRoot.path("items").path(0).path("contentDetails")
							.path("relatedPlaylists").path("uploads").asText(null);

					if (uploadsPlaylistId == null || uploadsPlaylistId.isBlank()) {
						String searchUrl = "https://www.googleapis.com/youtube/v3/search?part=snippet&type=channel&maxResults=1&q="
								+ URLEncoder.encode(handleOrName, StandardCharsets.UTF_8) + keyParam;
						JsonNode sRoot = getJson(http, searchUrl);
						String channelId = sRoot.path("items").path(0).path("snippet").path("channelId").asText(null);
						if (channelId != null && !channelId.isBlank()) {
							String byIdUrl = "https://www.googleapis.com/youtube/v3/channels?part=contentDetails&id="
									+ URLEncoder.encode(channelId, StandardCharsets.UTF_8) + keyParam;
							JsonNode byIdRoot = getJson(http, byIdUrl);
							uploadsPlaylistId = byIdRoot.path("items").path(0).path("contentDetails")
									.path("relatedPlaylists").path("uploads").asText(null);
						}
					}
				}

				if (uploadsPlaylistId != null && !uploadsPlaylistId.isBlank()) {
					String plUrl = "https://www.googleapis.com/youtube/v3/playlistItems?part=snippet&maxResults="
							+ MAX_YOUTUBE_VIDEOS + "&playlistId="
							+ URLEncoder.encode(uploadsPlaylistId, StandardCharsets.UTF_8) + keyParam;
					JsonNode plRoot = getJson(http, plUrl);
					for (JsonNode item : plRoot.path("items")) {
						JsonNode snippet = item.path("snippet");
						String vid = snippet.path("resourceId").path("videoId").asText("");
						String title = snippet.path("title").asText("");
						String desc = snippet.path("description").asText("");
						if (!vid.isBlank()) {
							result.add(new VideoMeta(vid, title, desc, null));
						}
					}
				}
			}
			catch (Exception ex) {
				log.warn("YouTube Data API channel fetch failed for {}: {}", rawUrl, ex.getMessage());
			}
		}

		if (!result.isEmpty()) {
			return result;
		}

		// Public Atom feed fallback if YOUTUBE_API_KEY is not set
		try {
			String channelId = (handleOrName.startsWith("UC") && handleOrName.length() >= 22)
					? handleOrName
					: resolveChannelIdFromWebPage(http, rawUrl, handleOrName);
			if (channelId != null && !channelId.isBlank()) {
				String feedUrl = "https://www.youtube.com/feeds/videos.xml?channel_id=" + channelId;
				HttpRequest req = HttpRequest.newBuilder()
						.uri(URI.create(feedUrl))
						.timeout(Duration.ofSeconds(12))
						.header("User-Agent", "Mozilla/5.0")
						.GET()
						.build();
				HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
				if (resp.statusCode() == 200) {
					Document xml = Jsoup.parse(resp.body(), "", Parser.xmlParser());
					for (Element entry : xml.select("entry")) {
						if (result.size() >= MAX_YOUTUBE_VIDEOS) {
							break;
						}
						String vid = entry.selectFirst("yt\\:videoId, videoId") != null
								? entry.selectFirst("yt\\:videoId, videoId").text()
								: "";
						String title = entry.selectFirst("title") != null ? entry.selectFirst("title").text() : "";
						String desc = entry.selectFirst("media\\:description, description") != null
								? entry.selectFirst("media\\:description, description").text()
								: "";
						if (!vid.isBlank()) {
							result.add(new VideoMeta(vid, title, desc, null));
						}
					}
				}
			}
		}
		catch (Exception ex) {
			log.warn("YouTube public feed fallback failed for {}: {}", rawUrl, ex.getMessage());
		}

		return result;
	}

	private String resolveChannelIdFromWebPage(HttpClient http, String rawUrl, String handleOrName) {
		try {
			String pageUrl = rawUrl.startsWith("http")
					? rawUrl
					: "https://www.youtube.com/" + (handleOrName.startsWith("@") ? handleOrName : "@" + handleOrName);
			HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create(pageUrl))
					.timeout(Duration.ofSeconds(12))
					.header("User-Agent", "Mozilla/5.0")
					.GET()
					.build();
			HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (resp.statusCode() == 200) {
				Matcher m = YT_CHANNEL_ID_META.matcher(resp.body());
				if (m.find()) {
					return m.group(1);
				}
			}
		}
		catch (Exception ignored) {
		}
		return null;
	}

	List<PassageChunk> fetchTimedCaptions(
			HttpClient http,
			String sourceLabel,
			VideoMeta video,
			int videoIdx) {
		List<PassageChunk> chunks = new ArrayList<>();
		String safeTitle = safeVideoTitle(video);

		// Try fetching timed captions for the video
		try {
			String watchUrl = "https://www.youtube.com/watch?v=" + video.videoId();
			HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create(watchUrl))
					.timeout(Duration.ofSeconds(12))
					.header("User-Agent", "Mozilla/5.0")
					.GET()
					.build();
			HttpResponse<String> watchResp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (watchResp.statusCode() == 200) {
				Matcher m = YT_CAPTION_BASE_URL.matcher(watchResp.body());
				if (m.find()) {
					String captionUrl = m.group(1).replace("\\u0026", "&");
					HttpRequest capReq = HttpRequest.newBuilder()
							.uri(URI.create(captionUrl))
							.timeout(Duration.ofSeconds(12))
							.header("User-Agent", "Mozilla/5.0")
							.GET()
							.build();
					HttpResponse<String> capResp = http.send(capReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
					if (capResp.statusCode() == 200 && !capResp.body().isBlank()) {
						Document capXml = Jsoup.parse(capResp.body(), "", Parser.xmlParser());
						StringBuilder buf = new StringBuilder();
						String startMmSs = "0:00";
						for (Element textEl : capXml.select("text")) {
							String piece = Jsoup.parse(textEl.text()).text().trim();
							if (piece.isEmpty()) {
								continue;
							}
							if (buf.length() == 0) {
								startMmSs = formatSeconds(textEl.attr("start"));
							}
							buf.append(piece).append(' ');
							if (buf.length() >= CHUNK_TARGET_CHARS) {
								String locator = sourceLabel + ", video " + videoIdx
										+ " (" + truncateTitle(safeTitle, 70) + ") at " + startMmSs;
								chunks.add(new PassageChunk(
										buf.toString().trim(), locator, YoutubeSourceCoverage.ORIGIN_YOUTUBE_CAPTIONS));
								buf.setLength(0);
							}
						}
						if (buf.length() > 0) {
							String locator = sourceLabel + ", video " + videoIdx
									+ " (" + truncateTitle(safeTitle, 70) + ") at " + startMmSs;
							chunks.add(new PassageChunk(
									buf.toString().trim(), locator, YoutubeSourceCoverage.ORIGIN_YOUTUBE_CAPTIONS));
						}
					}
				}
			}
		}
		catch (Exception ex) {
			log.warn("Could not fetch timed captions for video {}: {}", video.videoId(), ex.getMessage());
		}

		return chunks;
	}

	private List<PassageChunk> fetchSidecarCaptions(
			String sourceLabel,
			VideoMeta video,
			int videoIdx,
			boolean isChannel,
			String watchUrl,
			BooleanSupplier cancelledCheck) {
		if (videoLinkExtractClient == null || !videoLinkExtractClient.isConfigured()) {
			return List.of();
		}
		VideoLinkExtractClient.ExtractedCaptions extracted = videoLinkExtractClient.fetchCaptions(watchUrl, cancelledCheck);
		if (extracted == null || extracted.text() == null || extracted.text().isBlank()) {
			return List.of();
		}
		String safeTitle = (extracted.title() != null && !extracted.title().isBlank() && !"Untitled".equals(extracted.title()))
				? extracted.title().trim()
				: safeVideoTitle(video);
		List<String> windows = splitTextIntoWindows(extracted.text());
		List<PassageChunk> chunks = new ArrayList<>(windows.size());
		for (int i = 0; i < windows.size(); i++) {
			String locator = formatYoutubeLocator(
					sourceLabel, safeTitle, videoIdx, isChannel, "captions, part " + (i + 1));
			chunks.add(new PassageChunk(windows.get(i), locator, YoutubeSourceCoverage.ORIGIN_YOUTUBE_CAPTIONS));
		}
		return chunks;
	}

	private String formatSeconds(String startAttr) {
		try {
			int totalSecs = (int) Math.floor(Double.parseDouble(startAttr));
			int mins = totalSecs / 60;
			int secs = totalSecs % 60;
			return mins + ":" + String.format("%02d", secs);
		}
		catch (Exception ex) {
			return "0:00";
		}
	}

	private String extractYoutubeVideoId(String url) {
		Matcher m = YT_VIDEO_ID_PATTERN.matcher(url);
		return m.find() ? m.group(1) : null;
	}

	private String extractHandleOrChannelToken(String url) {
		String trimmed = url.replaceFirst("^https?://(www\\.)?", "").replaceFirst("/+$", "");
		if (trimmed.contains("youtube.com/channel/")) {
			return trimmed.substring(trimmed.indexOf("youtube.com/channel/") + "youtube.com/channel/".length())
					.split("[/?#]")[0];
		}
		String[] parts = trimmed.split("/");
		for (String p : parts) {
			if (p.startsWith("@")) {
				return p.split("[?#]")[0];
			}
		}
		String last = parts[parts.length - 1].split("[?#]")[0];
		return last.isBlank() ? trimmed : last;
	}

	private JsonNode getJson(HttpClient http, String url) throws IOException, InterruptedException {
		HttpRequest req = HttpRequest.newBuilder()
				.uri(URI.create(url))
				.timeout(Duration.ofSeconds(15))
				.GET()
				.build();
		HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (resp.statusCode() >= 400) {
			throw new IllegalArgumentException("YouTube API returned HTTP " + resp.statusCode());
		}
		return objectMapper.readTree(resp.body());
	}

	private boolean isAllowedByRobotsTxt(URI targetUri) {
		try {
			URI robotsUri = new URI(targetUri.getScheme(), targetUri.getUserInfo(), targetUri.getHost(),
					targetUri.getPort(), "/robots.txt", null, null);
			HttpClient http = HttpClient.newBuilder()
					.connectTimeout(Duration.ofSeconds(4))
					.followRedirects(HttpClient.Redirect.NORMAL)
					.build();
			HttpRequest req = HttpRequest.newBuilder()
					.uri(robotsUri)
					.timeout(Duration.ofSeconds(4))
					.header("User-Agent", "RelayBot/1.0")
					.GET()
					.build();
			HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (resp.statusCode() != 200 || resp.body() == null) {
				return true;
			}
			String path = (targetUri.getRawPath() == null || targetUri.getRawPath().isEmpty())
					? "/"
					: targetUri.getRawPath();
			boolean matchingAgent = false;
			for (String rawLine : resp.body().split("\\r?\\n")) {
				String line = rawLine.split("#", 2)[0].trim();
				if (line.isEmpty()) {
					continue;
				}
				String lower = line.toLowerCase(Locale.ROOT);
				if (lower.startsWith("user-agent:")) {
					String ua = lower.substring("user-agent:".length()).trim();
					matchingAgent = "*".equals(ua) || ua.contains("relaybot");
				}
				else if (matchingAgent && lower.startsWith("disallow:")) {
					String disallow = line.substring("disallow:".length()).trim();
					if (!disallow.isEmpty() && path.startsWith(disallow)) {
						return false;
					}
				}
			}
			return true;
		}
		catch (Exception ignored) {
			return true;
		}
	}

	private String normalizeHttpUrl(String rawUrl) {
		if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
			return rawUrl;
		}
		return "https://" + rawUrl;
	}

	private List<PassageChunk> chunkTextWithPageLocators(String rawText, String sourceName) {
		String normalized = normalizeWhitespace(rawText);
		if (normalized.isBlank()) {
			return List.of();
		}
		List<String> windows = splitTextIntoWindows(normalized);
		List<PassageChunk> chunks = new ArrayList<>(windows.size());
		for (int i = 0; i < windows.size(); i++) {
			chunks.add(new PassageChunk(windows.get(i), sourceName + ", p. " + (i + 1)));
		}
		return chunks;
	}

	private List<String> splitTextIntoWindows(String text) {
		String cleaned = text.trim();
		if (cleaned.isEmpty()) {
			return List.of();
		}
		if (cleaned.length() <= CHUNK_TARGET_CHARS) {
			return List.of(cleaned);
		}
		List<String> windows = new ArrayList<>();
		int start = 0;
		int len = cleaned.length();
		while (start < len) {
			int end = Math.min(len, start + CHUNK_TARGET_CHARS);
			if (end < len) {
				int lastBreak = findNaturalBreak(cleaned, start + (CHUNK_TARGET_CHARS / 2), end);
				if (lastBreak > start) {
					end = lastBreak;
				}
			}
			String slice = cleaned.substring(start, end).trim();
			if (!slice.isEmpty()) {
				windows.add(slice);
			}
			if (end >= len) {
				break;
			}
			start = Math.max(start + 1, end - CHUNK_OVERLAP_CHARS);
		}
		return windows;
	}

	private int findNaturalBreak(String text, int minPos, int maxPos) {
		for (int i = maxPos; i > minPos; i--) {
			char c = text.charAt(i - 1);
			if (c == '\n' || c == '.' || c == '!' || c == '?') {
				return i;
			}
		}
		for (int i = maxPos; i > minPos; i--) {
			if (Character.isWhitespace(text.charAt(i - 1))) {
				return i;
			}
		}
		return maxPos;
	}

	private String normalizeWhitespace(String input) {
		if (input == null) {
			return "";
		}
		return input.replace("\r\n", "\n")
				.replaceAll("[ \\t]+", " ")
				.replaceAll("\\n{3,}", "\n\n")
				.trim();
	}

	private byte[] readHeaderBytes(Path path, int count) throws IOException {
		try (InputStream in = Files.newInputStream(path)) {
			return in.readNBytes(count);
		}
	}

	private boolean isPdfMagic(byte[] b) {
		return b.length >= 4 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F';
	}

	private boolean isZipMagic(byte[] b) {
		return b.length >= 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4;
	}
}

