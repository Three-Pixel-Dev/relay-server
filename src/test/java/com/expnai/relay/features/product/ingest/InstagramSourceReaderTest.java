package com.expnai.relay.features.product.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.partners.scout.CreatorPageFetcher;
import com.expnai.relay.features.partners.scout.InstagramProfilePageParser;
import com.expnai.relay.features.partners.scout.InstagramProfileParser;
import com.expnai.relay.features.partners.scout.WebSearchHit;
import com.expnai.relay.features.partners.scout.YahooSearchParser;
import com.expnai.relay.features.product.ingest.InstagramSourceReader.ReadResult;
import com.expnai.relay.features.product.ingest.SourceParserService.PassageChunk;

class InstagramSourceReaderTest {

	private static final String PROFILE_SNIPPET = "1,815 Followers, 980 Following, 2,338 Posts - Collar Club (@winklercollarclub) "
			+ "on Instagram: \"Play Stay Belong Like Family. Doggie Daycare and Boarding\"";
	private static final String POST_SNIPPET = "192 likes, 12 comments - winklercollarclub el June 29, 2026: "
			+ "\"A New Chapter Begins at The Winkler Collar Club. The same commitment to loving your dog.\"";

	@Test
	void parsesHandlesFromProfileAndPostLinks() {
		assertEquals("someone", InstagramSourceReader.parseTarget("@someone").handle());
		assertEquals("someone", InstagramSourceReader.parseTarget("instagram.com/someone").handle());
		assertEquals("some.one_1", InstagramSourceReader.parseTarget("https://www.instagram.com/some.one_1/?hl=en").handle());
		assertEquals("someone", InstagramSourceReader.parseTarget("https://instagram.com/someone/reels/").handle());
		assertEquals("ABC123xyz", InstagramSourceReader.parseTarget("https://www.instagram.com/p/ABC123xyz/").postCode());
		assertNull(InstagramSourceReader.parseTarget("https://www.instagram.com/p/ABC123xyz/").handle());
		assertNull(InstagramSourceReader.parseTarget("https://example.com/someone"));
		assertNull(InstagramSourceReader.parseTarget("https://www.instagram.com/"));
		assertNull(InstagramSourceReader.parseTarget(""));
	}

	@Test
	void extractsCaptionAndDateFromAPostSnippet() {
		Optional<InstagramSourceReader.Post> post = InstagramSourceReader.parsePost(
				new WebSearchHit("https://www.instagram.com/p/DaLY2QSCQwK/", "Instagram", POST_SNIPPET),
				"winklercollarclub");

		assertTrue(post.isPresent());
		assertEquals("June 29, 2026", post.get().date());
		assertEquals("A New Chapter Begins at The Winkler Collar Club. The same commitment to loving your dog.",
				post.get().caption());
	}

	@Test
	void ignoresPostsFromOtherAccountsAndEmptyCaptions() {
		assertTrue(InstagramSourceReader.parsePost(
				new WebSearchHit("https://www.instagram.com/p/AAA111/", "Instagram", POST_SNIPPET), "someoneelse").isEmpty());
		assertTrue(InstagramSourceReader.parsePost(
				new WebSearchHit("https://www.instagram.com/p/AAA111/", "Instagram",
						"6 likes, 0 comments - winklercollarclub on July 24, 2026: \" \"."),
				"winklercollarclub").isEmpty());
		assertTrue(InstagramSourceReader.parsePost(
				new WebSearchHit("https://www.winklercollarclub.com/about", "About", POST_SNIPPET), "winklercollarclub").isEmpty());
	}

	@Test
	void readsProfileAndTwoPostsIntoSeparateChunksWithOgCaptions() {
		CreatorPageFetcher fetcher = mock(CreatorPageFetcher.class);
		String secondPostSnippet = "88 likes, 4 comments - winklercollarclub on July 12, 2026: "
				+ "\"Truncated Yahoo snippet for our summer boarding tips...\"";
		String searchHtml = resultsPage(
				result("https://www.instagram.com/winklercollarclub/", "Collar Club (@winklercollarclub) - Instagram", PROFILE_SNIPPET),
				result("https://www.instagram.com/p/DaLY2QSCQwK/", "Instagram", POST_SNIPPET),
				result("https://www.instagram.com/reel/DbMZ3RTDXxL/", "Instagram", secondPostSnippet));

		String ogPost1 = "<html><head>"
				+ "<meta property=\"og:title\" content=\"Collar Club on Instagram: &quot;Full OG caption for chapter one.&quot;\">"
				+ "<meta property=\"og:description\" content=\"192 likes, 12 comments - winklercollarclub on June 29, 2026: &quot;Full OG caption for A New Chapter Begins at The Winkler Collar Club with every detail.&quot;\">"
				+ "</head><body></body></html>";
		String ogPost2 = "<html><head>"
				+ "<meta property=\"og:description\" content=\"88 likes, 4 comments - winklercollarclub on July 12, 2026: &quot;Complete OG summer boarding checklist for nervous pups and first-time boarders.&quot;\">"
				+ "</head><body></body></html>";

		when(fetcher.fetch(anyString())).thenAnswer(inv -> {
			String url = inv.getArgument(0, String.class);
			if (url.contains("search.yahoo.com")) {
				return searchHtml;
			}
			if (url.contains("/p/DaLY2QSCQwK/")) {
				return ogPost1;
			}
			if (url.contains("/reel/DbMZ3RTDXxL/")) {
				return ogPost2;
			}
			return "";
		});

		List<String> progress = new ArrayList<>();
		ReadResult result = reader(fetcher).read("instagram.com/winklercollarclub", progress::add);
		List<PassageChunk> chunks = result.chunks();

		assertEquals(2, result.postsRead());
		assertEquals(3, chunks.size()); // 1 bio chunk + 2 separate post chunks
		assertEquals("@winklercollarclub on Instagram", chunks.get(0).locator());
		assertTrue(chunks.get(0).text().contains("Instagram profile @winklercollarclub (Collar Club), 1,815 followers."));
		assertTrue(chunks.get(0).text().contains("Bio: Play Stay Belong"));

		assertEquals("@winklercollarclub, post from June 29, 2026", chunks.get(1).locator());
		assertTrue(chunks.get(1).text().contains("Full OG caption for A New Chapter Begins"));

		assertEquals("@winklercollarclub, post from July 12, 2026", chunks.get(2).locator());
		assertTrue(chunks.get(2).text().contains("Complete OG summer boarding checklist"));
		assertNotEquals(chunks.get(1).locator(), chunks.get(2).locator());

		assertTrue(progress.stream().anyMatch(p -> p.contains("reading post 1/2 for @winklercollarclub")));
		assertTrue(progress.stream().anyMatch(p -> p.contains("read 2 public posts for @winklercollarclub")));
	}

	@Test
	void skipsLoginWalledPostAndCountsOnlyKeptPosts() {
		CreatorPageFetcher fetcher = mock(CreatorPageFetcher.class);
		String secondPostSnippet = "88 likes, 4 comments - winklercollarclub on July 12, 2026: "
				+ "\"Summer boarding tips for first-time dog owners.\"";
		String searchHtml = resultsPage(
				result("https://www.instagram.com/winklercollarclub/", "Collar Club (@winklercollarclub) - Instagram", PROFILE_SNIPPET),
				result("https://www.instagram.com/p/DaLY2QSCQwK/", "Instagram", POST_SNIPPET),
				result("https://www.instagram.com/p/BlockedPost1/", "Instagram", secondPostSnippet));

		String ogPost1 = "<html><head>"
				+ "<meta property=\"og:description\" content=\"192 likes, 12 comments - winklercollarclub on June 29, 2026: &quot;Public post caption visible in Open Graph metadata.&quot;\">"
				+ "</head><body></body></html>";
		String loginWallHtml = "<html><head><title>Login • Instagram</title>"
				+ "<meta property=\"og:description\" content=\"Create an account or log in to Instagram - Share what you're into with the people who get you.\">"
				+ "</head><body>Log in to Instagram</body></html>";

		when(fetcher.fetch(anyString())).thenAnswer(inv -> {
			String url = inv.getArgument(0, String.class);
			if (url.contains("search.yahoo.com")) {
				return searchHtml;
			}
			if (url.contains("/p/DaLY2QSCQwK/")) {
				return ogPost1;
			}
			if (url.contains("/p/BlockedPost1/")) {
				return loginWallHtml;
			}
			return "";
		});

		ReadResult result = reader(fetcher).read("instagram.com/winklercollarclub", null);

		assertEquals(1, result.postsRead());
		assertEquals(2, result.chunks().size()); // 1 bio + 1 kept post (login-walled post skipped)
		assertEquals("@winklercollarclub, post from June 29, 2026", result.chunks().get(1).locator());
	}

	@Test
	void explainsWhenNothingPublicIsFound() {
		CreatorPageFetcher fetcher = mock(CreatorPageFetcher.class);
		when(fetcher.fetch(anyString())).thenReturn(resultsPage());

		IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
				() -> reader(fetcher).read("@ghost_account", null));

		assertTrue(error.getMessage().contains("@ghost_account"));
	}

	@Test
	void reportsSearchOutageWhenNoResultsPageComesBack() {
		CreatorPageFetcher fetcher = mock(CreatorPageFetcher.class);
		when(fetcher.fetch(anyString())).thenThrow(new IllegalStateException("browser down"));

		IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
				() -> reader(fetcher).read("@ghost_account", null));

		assertTrue(error.getMessage().contains("temporarily unavailable"));
	}

	@Test
	void rejectsLinksThatAreNotInstagramProfiles() {
		assertThrows(IllegalArgumentException.class,
				() -> reader(mock(CreatorPageFetcher.class)).read("https://example.com/x", null));
	}

	private static InstagramSourceReader reader(CreatorPageFetcher fetcher) {
		return new InstagramSourceReader(fetcher, new YahooSearchParser(), new InstagramProfileParser(),
				new InstagramProfilePageParser());
	}

	private static String result(String url, String title, String snippet) {
		return "<div class=\"algo\"><h3><a href=\"" + url + "\">" + title + "</a></h3>"
				+ "<div class=\"compText\"><p>" + snippet.replace("\"", "&quot;") + "</p></div></div>";
	}

	private static String resultsPage(String... results) {
		return "<html><body><div id=\"web\">" + String.join("", results) + "</div></body></html>";
	}
}
