package com.bencodez.votingplugin.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.bencodez.votingplugin.webapi.StatsSnapshot;
import com.bencodez.votingplugin.webapi.StatsWebApiServer;
import com.bencodez.votingplugin.webapi.StatsWebApiService;
import com.bencodez.votingplugin.webapi.StatsWebApiSettings;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

class StatsWebApiServerTest {

	private static final Logger LOG = Logger.getLogger("StatsWebApiServerTest");
	private final HttpClient client = HttpClient.newHttpClient();
	private StatsWebApiServer server;

	@AfterEach
	void tearDown() {
		if (server != null) server.stop();
	}

	private static StatsWebApiSettings settings(String token, List<String> cors) {
		return new StatsWebApiSettings(true, "127.0.0.1", 0, token, cors, 3, 5, 30, true);
	}

	private static StatsSnapshot snapshot(int monthlyRows) {
		Map<String, List<StatsSnapshot.Entry>> tops = new LinkedHashMap<>();
		List<StatsSnapshot.Entry> monthly = new ArrayList<>();
		for (int i = 1; i <= monthlyRows; i++) {
			monthly.add(new StatsSnapshot.Entry(i, new UUID(0, i), "Player" + i, 100 - i));
		}
		tops.put("monthly", monthly);
		tops.put("alltime", List.of(new StatsSnapshot.Entry(1, new UUID(0, 2), "Player2", 500)));
		return new StatsSnapshot(1234L, tops, new StatsSnapshot.VotePartyStatus(40, 50));
	}

	private int start(StatsWebApiSettings s, StatsSnapshot snap) throws Exception {
		server = new StatsWebApiServer(s, () -> snap, LOG);
		server.start();
		return server.getBoundPort();
	}

	private HttpResponse<String> get(int port, String path, String... headers) throws Exception {
		HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
		for (int i = 0; i < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
		return client.send(b.GET().build(), HttpResponse.BodyHandlers.ofString());
	}

	private static JsonObject json(HttpResponse<String> r) {
		return JsonParser.parseString(r.body()).getAsJsonObject();
	}

	@Test
	void topUsesDefaultLimitAndCapsAtMax() throws Exception {
		int port = start(settings("", List.of()), snapshot(20));
		JsonObject def = json(get(port, "/api/top/monthly"));
		assertEquals(3, def.getAsJsonArray("entries").size());
		assertEquals(20, def.get("totalRanked").getAsInt());
		JsonObject first = def.getAsJsonArray("entries").get(0).getAsJsonObject();
		assertEquals("Player1", first.get("name").getAsString());
		assertEquals(99, first.get("votes").getAsInt());
		assertEquals(1, first.get("rank").getAsInt());
		assertEquals(5, json(get(port, "/api/top/MONTHLY?limit=999")).getAsJsonArray("entries").size());
		assertEquals(400, get(port, "/api/top/monthly?limit=0").statusCode());
		assertEquals(400, get(port, "/api/top/monthly?limit=abc").statusCode());
	}

	@Test
	void unloadedRankingAndUnknownRoutesAre404() throws Exception {
		int port = start(settings("", List.of()), snapshot(2));
		assertEquals(404, get(port, "/api/top/weekly").statusCode());
		assertEquals(404, get(port, "/nope").statusCode());
		assertEquals(404, get(port, "/api/player/Nobody").statusCode());
	}

	@Test
	void playerLookupIsExactAndCaseInsensitiveAcrossRankings() throws Exception {
		int port = start(settings("", List.of()), snapshot(3));
		JsonObject p = json(get(port, "/api/player/player2"));
		assertEquals("Player2", p.get("name").getAsString());
		assertEquals(2, p.getAsJsonObject("ranks").getAsJsonObject("monthly").get("rank").getAsInt());
		assertEquals(500, p.getAsJsonObject("ranks").getAsJsonObject("alltime").get("votes").getAsInt());
		assertEquals(404, get(port, "/api/player/Player").statusCode());
		assertEquals(400, get(port, "/api/player/" + "a".repeat(33)).statusCode());
	}

	@Test
	void statsAndVotePartySummaries() throws Exception {
		int port = start(settings("", List.of()), snapshot(3));
		JsonObject s = json(get(port, "/api/stats"));
		JsonObject monthly = s.getAsJsonObject("tops").getAsJsonObject("monthly");
		assertEquals(3, monthly.get("rankedPlayers").getAsInt());
		assertEquals(99 + 98 + 97, monthly.get("totalVotes").getAsInt());
		assertEquals("Player1", monthly.getAsJsonObject("leader").get("name").getAsString());
		JsonObject vp = json(get(port, "/api/voteparty")).getAsJsonObject("voteParty");
		assertEquals(10, vp.get("needed").getAsInt());
		assertEquals(1234L, s.get("generatedAt").getAsLong());
	}

	@Test
	void tokenIsRequiredWhenConfigured() throws Exception {
		int port = start(settings("s3cret", List.of()), snapshot(1));
		assertEquals(401, get(port, "/api/stats").statusCode());
		assertEquals(401, get(port, "/api/stats", "Authorization", "Bearer wrong").statusCode());
		assertEquals(200, get(port, "/api/stats", "Authorization", "Bearer s3cret").statusCode());
	}

	@Test
	void onlyReadMethodsAreAllowed() throws Exception {
		int port = start(settings("", List.of()), snapshot(1));
		HttpResponse<String> r = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/stats"))
				.POST(HttpRequest.BodyPublishers.ofString("x")).build(), HttpResponse.BodyHandlers.ofString());
		assertEquals(405, r.statusCode());
	}

	@Test
	void corsOnlyEchoesAllowedOrigins() throws Exception {
		int port = start(settings("", List.of("https://site.example")), snapshot(1));
		assertEquals("https://site.example", get(port, "/api/stats", "Origin", "https://site.example").headers()
				.firstValue("Access-Control-Allow-Origin").orElse(null));
		assertFalse(get(port, "/api/stats", "Origin", "https://evil.example").headers()
				.firstValue("Access-Control-Allow-Origin").isPresent());
	}

	@Test
	void missingConfigSectionKeepsApiDisabled() {
		assertFalse(StatsWebApiSettings.from(null).isEnabled());
		YamlConfiguration yaml = new YamlConfiguration();
		yaml.set("WebApi.Enabled", true);
		StatsWebApiSettings s = StatsWebApiSettings.from(yaml.getConfigurationSection("WebApi"));
		assertTrue(s.isEnabled());
		assertEquals("127.0.0.1", s.getHost());
		assertEquals(8085, s.getPort());
		assertEquals("", s.getToken());
		assertEquals(StatsWebApiSettings.MAX_LIMIT, s.getMaxLimit());
	}

	@Test
	void serviceStopsListenerAndRefreshFailureKeepsLastSnapshot() throws Exception {
		AtomicInteger calls = new AtomicInteger();
		CountDownLatch built = new CountDownLatch(1);
		StatsWebApiService service = new StatsWebApiService(LOG, () -> {
			if (calls.incrementAndGet() > 1) throw new IllegalStateException("boom");
			built.countDown();
			return snapshot(1);
		});
		try {
			service.apply(settings("", List.of()));
			assertTrue(built.await(5, TimeUnit.SECONDS));
			int port = service.getBoundPort();
			assertEquals(200, get(port, "/api/top/monthly").statusCode());
			service.apply(StatsWebApiSettings.disabled());
			assertEquals(-1, service.getBoundPort());
		} finally {
			service.stop();
		}
	}

	@Test
	void invalidPortDoesNotStart() {
		StatsWebApiService service = new StatsWebApiService(LOG, () -> null);
		service.apply(new StatsWebApiSettings(true, null, 70000, "", List.of(), 10, 100, 30, true));
		assertEquals(-1, service.getBoundPort());
	}
}
