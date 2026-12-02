package com.bencodez.votingplugin.webapi;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class StatsSnapshot {

	public static final class Entry {
		private final int rank;
		private final UUID uuid;
		private final String name;
		private final int votes;

		public Entry(int rank, UUID uuid, String name, int votes) {
			this.rank = rank;
			this.uuid = uuid;
			this.name = name;
			this.votes = votes;
		}

		public int getRank() { return rank; }
		public UUID getUuid() { return uuid; }
		public String getName() { return name; }
		public int getVotes() { return votes; }
	}

	public static final class VotePartyStatus {
		private final int current;
		private final int required;

		public VotePartyStatus(int current, int required) {
			this.current = current;
			this.required = required;
		}

		public int getCurrent() { return current; }
		public int getRequired() { return required; }
		public int getNeeded() { return Math.max(0, required - current); }
	}

	private final long generatedAt;
	private final Map<String, List<Entry>> tops;
	private final VotePartyStatus voteParty;

	public StatsSnapshot(long generatedAt, Map<String, List<Entry>> tops, VotePartyStatus voteParty) {
		this.generatedAt = generatedAt;
		LinkedHashMap<String, List<Entry>> copy = new LinkedHashMap<>();
		tops.forEach((k, v) -> copy.put(k, List.copyOf(v)));
		this.tops = Collections.unmodifiableMap(copy);
		this.voteParty = voteParty;
	}

	public static StatsSnapshot empty() {
		return new StatsSnapshot(0L, Map.of(), null);
	}

	public long getGeneratedAt() { return generatedAt; }
	public Map<String, List<Entry>> getTops() { return tops; }
	public VotePartyStatus getVoteParty() { return voteParty; }
}
