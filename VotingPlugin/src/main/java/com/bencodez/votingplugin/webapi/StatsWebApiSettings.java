package com.bencodez.votingplugin.webapi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.bukkit.configuration.ConfigurationSection;

public final class StatsWebApiSettings {

	public static final int MAX_LIMIT = 100;

	private final boolean enabled;
	private final String host;
	private final int port;
	private final String token;
	private final List<String> corsOrigins;
	private final int defaultLimit;
	private final int maxLimit;
	private final int refreshSeconds;
	private final boolean exposeVoteParty;

	public StatsWebApiSettings(boolean enabled, String host, int port, String token, List<String> corsOrigins,
			int defaultLimit, int maxLimit, int refreshSeconds, boolean exposeVoteParty) {
		this.enabled = enabled;
		this.host = host == null || host.isBlank() ? "127.0.0.1" : host.trim();
		this.port = port;
		this.token = token == null ? "" : token.trim();
		this.corsOrigins = Collections.unmodifiableList(new ArrayList<>(corsOrigins == null ? List.of() : corsOrigins));
		this.maxLimit = clamp(maxLimit, 1, MAX_LIMIT);
		this.defaultLimit = clamp(defaultLimit, 1, this.maxLimit);
		this.refreshSeconds = clamp(refreshSeconds, 5, 3600);
		this.exposeVoteParty = exposeVoteParty;
	}

	public static StatsWebApiSettings disabled() {
		return new StatsWebApiSettings(false, null, 8085, "", List.of(), 10, MAX_LIMIT, 30, true);
	}

	public static StatsWebApiSettings from(ConfigurationSection section) {
		if (section == null) {
			return disabled();
		}
		return new StatsWebApiSettings(section.getBoolean("Enabled", false), section.getString("Host", "127.0.0.1"),
				section.getInt("Port", 8085), section.getString("Token", ""), section.getStringList("CorsOrigins"),
				section.getInt("DefaultLimit", 10), section.getInt("MaxLimit", MAX_LIMIT),
				section.getInt("RefreshSeconds", 30), section.getBoolean("ExposeVoteParty", true));
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	public boolean isValidPort() {
		return port >= 0 && port <= 65535;
	}

	public boolean isEnabled() { return enabled; }
	public String getHost() { return host; }
	public int getPort() { return port; }
	public String getToken() { return token; }
	public List<String> getCorsOrigins() { return corsOrigins; }
	public int getDefaultLimit() { return defaultLimit; }
	public int getMaxLimit() { return maxLimit; }
	public int getRefreshSeconds() { return refreshSeconds; }
	public boolean isExposeVoteParty() { return exposeVoteParty; }

	boolean sameBinding(StatsWebApiSettings other) {
		return other != null && enabled == other.enabled && port == other.port && host.equals(other.host);
	}
}
