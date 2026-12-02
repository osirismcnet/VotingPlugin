package com.bencodez.votingplugin.webapi;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class StatsWebApiService {

	private final Logger logger;
	private final Supplier<StatsSnapshot> snapshotBuilder;
	private volatile StatsSnapshot snapshot = StatsSnapshot.empty();
	private StatsWebApiSettings settings = StatsWebApiSettings.disabled();
	private StatsWebApiServer server;
	private ScheduledExecutorService refresher;

	public StatsWebApiService(Logger logger, Supplier<StatsSnapshot> snapshotBuilder) {
		this.logger = logger;
		this.snapshotBuilder = snapshotBuilder;
	}

	public synchronized void apply(StatsWebApiSettings next) {
		stop();
		settings = next == null ? StatsWebApiSettings.disabled() : next;
		if (!settings.isEnabled()) {
			return;
		}
		if (!settings.isValidPort()) {
			logger.warning("WebApi.Port must be between 0 and 65535; web API stays disabled");
			return;
		}
		ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread t = new Thread(r, "VotingPlugin-WebApi-Refresh");
			t.setDaemon(true);
			return t;
		});
		exec.scheduleWithFixedDelay(this::refresh, 0, settings.getRefreshSeconds(), TimeUnit.SECONDS);
		refresher = exec;
		StatsWebApiServer created = new StatsWebApiServer(settings, () -> snapshot, logger);
		try {
			created.start();
			server = created;
			logger.info("Web API listening on " + settings.getHost() + ":" + created.getBoundPort()
					+ (settings.getToken().isEmpty() ? " (no token)" : " (token required)"));
		} catch (Exception e) {
			logger.warning("Could not start web API on " + settings.getHost() + ":" + settings.getPort() + ": "
					+ e.getClass().getSimpleName());
			stop();
		}
	}

	public synchronized void stop() {
		if (server != null) {
			server.stop();
			server = null;
		}
		if (refresher != null) {
			refresher.shutdownNow();
			refresher = null;
		}
	}

	void refresh() {
		try {
			StatsSnapshot next = snapshotBuilder.get();
			if (next != null) {
				snapshot = next;
			}
		} catch (Throwable t) {
			logger.log(Level.FINE, "Web API snapshot refresh failed", t);
			logger.warning("Web API snapshot refresh failed: " + t.getClass().getName());
		}
	}

	public synchronized int getBoundPort() {
		return server == null ? -1 : server.getBoundPort();
	}

	StatsSnapshot getSnapshot() {
		return snapshot;
	}

}
