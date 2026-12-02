package com.bencodez.votingplugin.webapi;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

public final class StatsWebApiServer {

	private static final int MAX_NAME_LENGTH = 32;

	private final StatsWebApiSettings settings;
	private final Supplier<StatsSnapshot> snapshots;
	private final Logger logger;
	private HttpServer server;
	private ThreadPoolExecutor executor;

	public StatsWebApiServer(StatsWebApiSettings settings, Supplier<StatsSnapshot> snapshots, Logger logger) {
		this.settings = settings;
		this.snapshots = snapshots;
		this.logger = logger;
	}

	public synchronized void start() throws IOException {
		if (server != null) {
			return;
		}
		HttpServer created = HttpServer.create(new InetSocketAddress(settings.getHost(), settings.getPort()), 16);
		AtomicInteger ids = new AtomicInteger();
		ThreadPoolExecutor pool = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64),
				r -> {
					Thread t = new Thread(r, "VotingPlugin-WebApi-" + ids.incrementAndGet());
					t.setDaemon(true);
					return t;
				}, new ThreadPoolExecutor.CallerRunsPolicy());
		pool.allowCoreThreadTimeOut(true);
		created.setExecutor(pool);
		created.createContext("/", this::handle);
		created.start();
		server = created;
		executor = pool;
	}

	public synchronized void stop() {
		HttpServer current = server;
		server = null;
		if (current != null) {
			current.stop(0);
		}
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
	}

	public synchronized int getBoundPort() {
		return server == null ? -1 : server.getAddress().getPort();
	}

	private static final class Response {
		final int status;
		final JsonObject body;

		Response(int status, JsonObject body) {
			this.status = status;
			this.body = body;
		}
	}

	private void handle(HttpExchange exchange) throws IOException {
		try {
			applyCors(exchange);
			String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
			if ("OPTIONS".equals(method)) {
				send(exchange, new Response(204, null));
				return;
			}
			if (!"GET".equals(method) && !"HEAD".equals(method)) {
				exchange.getResponseHeaders().set("Allow", "GET, HEAD, OPTIONS");
				send(exchange, new Response(405, error("method not allowed")));
				return;
			}
			if (!authorized(exchange)) {
				send(exchange, new Response(401, error("unauthorized")));
				return;
			}
			StatsSnapshot snapshot = snapshots.get();
			send(exchange, route(exchange.getRequestURI(), snapshot == null ? StatsSnapshot.empty() : snapshot));
		} catch (RuntimeException e) {
			logger.log(Level.WARNING, "Web API request failed: " + e.getClass().getName());
			try {
				send(exchange, new Response(500, error("internal error")));
			} catch (IOException | RuntimeException ignored) {
			}
		} finally {
			exchange.close();
		}
	}

	Response route(URI uri, StatsSnapshot snapshot) {
		String path = uri.getRawPath();
		if (path.length() > 1 && path.endsWith("/")) {
			path = path.substring(0, path.length() - 1);
		}

		if ("/api/health".equals(path)) {
			JsonObject o = base(snapshot);
			o.addProperty("status", "ok");
			return new Response(200, o);
		}
		if ("/api/stats".equals(path)) {
			return new Response(200, stats(snapshot));
		}
		if ("/api/top".equals(path)) {
			Integer limit = limit(uri.getRawQuery());
			if (limit == null) {
				return new Response(400, error("invalid limit"));
			}
			JsonObject o = base(snapshot);
			JsonObject tops = new JsonObject();
			snapshot.getTops().forEach((k, rows) -> tops.add(k, rows(rows, limit)));
			o.add("tops", tops);
			return new Response(200, o);
		}
		if (path.startsWith("/api/top/")) {
			String type = path.substring("/api/top/".length()).toLowerCase(Locale.ROOT);
			List<StatsSnapshot.Entry> rows = snapshot.getTops().get(type);
			if (rows == null) {
				return new Response(404, error("ranking not found or not loaded"));
			}
			Integer limit = limit(uri.getRawQuery());
			if (limit == null) {
				return new Response(400, error("invalid limit"));
			}
			JsonObject o = base(snapshot);
			o.addProperty("type", type);
			o.addProperty("totalRanked", rows.size());
			o.add("entries", rows(rows, limit));
			return new Response(200, o);
		}
		if (path.startsWith("/api/player/")) {
			String name = decode(path.substring("/api/player/".length()));
			if (name == null || name.isEmpty() || name.length() > MAX_NAME_LENGTH || hasControlOrSlash(name)) {
				return new Response(400, error("invalid player name"));
			}
			return player(snapshot, name);
		}
		if ("/api/voteparty".equals(path)) {
			StatsSnapshot.VotePartyStatus vp = snapshot.getVoteParty();
			if (vp == null) {
				return new Response(404, error("vote party not available"));
			}
			JsonObject o = base(snapshot);
			o.add("voteParty", voteParty(vp));
			return new Response(200, o);
		}
		return new Response(404, error("not found"));
	}

	private static Response player(StatsSnapshot snapshot, String name) {
		JsonObject ranks = new JsonObject();
		String foundName = null;
		String foundUuid = null;
		for (Map.Entry<String, List<StatsSnapshot.Entry>> top : snapshot.getTops().entrySet()) {
			for (StatsSnapshot.Entry e : top.getValue()) {
				if (e.getName() != null && e.getName().equalsIgnoreCase(name)) {
					JsonObject r = new JsonObject();
					r.addProperty("rank", e.getRank());
					r.addProperty("votes", e.getVotes());
					ranks.add(top.getKey(), r);
					foundName = e.getName();
					foundUuid = e.getUuid() == null ? null : e.getUuid().toString();
					break;
				}
			}
		}
		if (foundName == null) {
			return new Response(404, error("player not ranked"));
		}
		JsonObject o = base(snapshot);
		o.addProperty("name", foundName);
		o.addProperty("uuid", foundUuid);
		o.add("ranks", ranks);
		return new Response(200, o);
	}

	private static JsonObject stats(StatsSnapshot snapshot) {
		JsonObject o = base(snapshot);
		JsonObject tops = new JsonObject();
		snapshot.getTops().forEach((k, rows) -> {
			JsonObject t = new JsonObject();
			long total = 0;
			for (StatsSnapshot.Entry e : rows) {
				total += e.getVotes();
			}
			t.addProperty("rankedPlayers", rows.size());
			t.addProperty("totalVotes", total);
			t.add("leader", rows.isEmpty() ? null : entry(rows.get(0)));
			tops.add(k, t);
		});
		o.add("tops", tops);
		if (snapshot.getVoteParty() != null) {
			o.add("voteParty", voteParty(snapshot.getVoteParty()));
		}
		return o;
	}

	private static JsonObject base(StatsSnapshot snapshot) {
		JsonObject o = new JsonObject();
		o.addProperty("generatedAt", snapshot.getGeneratedAt());
		return o;
	}

	private static JsonObject voteParty(StatsSnapshot.VotePartyStatus vp) {
		JsonObject o = new JsonObject();
		o.addProperty("current", vp.getCurrent());
		o.addProperty("required", vp.getRequired());
		o.addProperty("needed", vp.getNeeded());
		return o;
	}

	private static JsonArray rows(List<StatsSnapshot.Entry> rows, int limit) {
		JsonArray a = new JsonArray();
		for (int i = 0; i < rows.size() && i < limit; i++) {
			a.add(entry(rows.get(i)));
		}
		return a;
	}

	private static JsonObject entry(StatsSnapshot.Entry e) {
		JsonObject o = new JsonObject();
		o.addProperty("rank", e.getRank());
		o.addProperty("name", e.getName());
		o.addProperty("uuid", e.getUuid() == null ? null : e.getUuid().toString());
		o.addProperty("votes", e.getVotes());
		return o;
	}

	private static JsonObject error(String message) {
		JsonObject o = new JsonObject();
		o.addProperty("error", message);
		return o;
	}

	Integer limit(String rawQuery) {
		if (rawQuery == null || rawQuery.isEmpty()) {
			return settings.getDefaultLimit();
		}
		for (String part : rawQuery.split("&")) {
			if (part.startsWith("limit=")) {
				try {
					int value = Integer.parseInt(part.substring(6));
					return value < 1 ? null : Math.min(value, settings.getMaxLimit());
				} catch (NumberFormatException e) {
					return null;
				}
			}
		}
		return settings.getDefaultLimit();
	}

	private boolean authorized(HttpExchange exchange) {
		String expected = settings.getToken();
		if (expected.isEmpty()) {
			return true;
		}
		String header = exchange.getRequestHeaders().getFirst("Authorization");
		if (header == null || header.length() < 7 || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
			return false;
		}
		return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
				header.substring(7).trim().getBytes(StandardCharsets.UTF_8));
	}

	private void applyCors(HttpExchange exchange) {
		List<String> allowed = settings.getCorsOrigins();
		if (allowed.isEmpty()) {
			return;
		}
		String origin = exchange.getRequestHeaders().getFirst("Origin");
		if (allowed.contains("*")) {
			exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
		} else if (origin != null && allowed.contains(origin)) {
			exchange.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
			exchange.getResponseHeaders().set("Vary", "Origin");
		} else {
			return;
		}
		exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
		exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Authorization");
	}

	private static String decode(String raw) {
		try {
			return URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static boolean hasControlOrSlash(String s) {
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (Character.isISOControl(c) || c == '/') {
				return true;
			}
		}
		return false;
	}

	private static void send(HttpExchange exchange, Response response) throws IOException {
		exchange.getResponseHeaders().set("Cache-Control", "no-store");
		exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
		if (response.body == null || response.status == 204) {
			exchange.sendResponseHeaders(response.status, -1);
			return;
		}
		byte[] bytes = response.body.toString().getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		boolean head = "HEAD".equalsIgnoreCase(exchange.getRequestMethod());
		exchange.sendResponseHeaders(response.status, head ? -1 : bytes.length);
		if (!head) {
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(bytes);
			}
		}
	}
}
