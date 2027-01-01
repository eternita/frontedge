/*
 * Copyright 2018 Eternita
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.frontcache.guard.lab;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;

/**
 * How far each client gets into a window, for every window and alignment asked at once, and so what each of a list of
 * limits would refuse. A request is refused when its client's count <i>before</i> it has reached the limit - the
 * limiter's own rule, for a count of arrivals and for one of answers.
 *
 * <p>Bounded as {@link ClientTally} is: a client past {@link #MAX_CLIENTS} is not tracked, and its requests are counted
 * apart ({@link #untracked()}).
 */
final class WindowCurve {

	static final int MAX_CLIENTS = 1_000_000;

	private static final class Client {
		String type;
		final int[] window;
		final int[] count;
		final int[] highest;      // the most in one window
		final int[] highestBefore; // the most a request of it found there, -1 for none

		Client(int cells) {
			window = new int[cells];
			count = new int[cells];
			highest = new int[cells];
			highestBefore = new int[cells];
			Arrays.fill(window, -1);
			Arrays.fill(highestBefore, -1);
		}
	}

	private record Later(long at, long number, Client client, int amount) {
	}

	private final long[] windows;
	private final int alignments;
	private final long[] limits;
	private final int maxClients;
	private final Map<String, Client> clients = new HashMap<>();
	private final long[][] reached; // [cell][i] - requests that found limits[0..i-1] reached and limits[i] not
	private final PriorityQueue<Later> later = new PriorityQueue<>(
			Comparator.comparingLong(Later::at).thenComparingLong(Later::number));
	private long number;
	private long untracked;
	private long latest;

	/** @param limits ascending */
	WindowCurve(long[] windows, int alignments, long[] limits) {
		this(windows, alignments, limits, MAX_CLIENTS);
	}

	WindowCurve(long[] windows, int alignments, long[] limits, int maxClients) {
		this.windows = windows;
		this.alignments = alignments;
		this.limits = limits;
		this.maxClients = maxClients;
		this.reached = new long[windows.length * alignments][limits.length + 1];
	}

	/**
	 * A request, in the order of arrival.
	 *
	 * @param at     when it arrived, milliseconds from the log's start
	 * @param amount what it adds to its client's count
	 * @param doneAt when that is added: on arrival, or once it was answered
	 */
	void add(String key, String visitorType, long at, int amount, long doneAt) {
		while (!later.isEmpty() && later.peek().at() <= at)
			count(later.poll());
		latest = Math.max(latest, at);

		Client client = clients.get(key);
		if (null == client) {
			if (clients.size() >= maxClients) {
				untracked++;
				return;
			}
			client = new Client(windows.length * alignments);
			clients.put(key, client);
		}
		client.type = visitorType;
		for (int cell = 0; cell < reached.length; cell++) {
			roll(client, cell, latest);
			int before = client.count[cell];
			client.highestBefore[cell] = Math.max(client.highestBefore[cell], before);
			reached[cell][reachedBy(before)]++;
		}
		if (0 >= amount)
			return;
		if (doneAt <= at)
			count(new Later(latest, 0, client, amount));
		else
			later.add(new Later(doneAt, number++, client, amount));
	}

	private void count(Later counted) {
		latest = Math.max(latest, counted.at());
		Client client = counted.client();
		for (int cell = 0; cell < reached.length; cell++) {
			roll(client, cell, latest);
			client.count[cell] = (int) Math.min(Integer.MAX_VALUE, (long) client.count[cell] + counted.amount());
			client.highest[cell] = Math.max(client.highest[cell], client.count[cell]);
		}
	}

	private void roll(Client client, int cell, long at) {
		long length = windows[cell / alignments];
		int window = (int) ((at + length * (cell % alignments) / alignments) / length);
		if (window != client.window[cell]) {
			client.window[cell] = window;
			client.count[cell] = 0;
		}
	}

	/** How many of the limits a count has reached. */
	private int reachedBy(long count) {
		int found = Arrays.binarySearch(limits, count);
		return (0 <= found) ? found + 1 : -found - 1;
	}

	void end() {
		while (!later.isEmpty())
			count(later.poll());
	}

	long clients() {
		return clients.size();
	}

	long untracked() {
		return untracked;
	}

	/** Every limit's row, for one window. */
	List<SuggestReport.Row> rows(int window) {
		List<SuggestReport.Row> rows = new ArrayList<>();
		for (int l = 0; l < limits.length; l++) {
			long[] over = new long[alignments];
			long[] refused = new long[alignments];
			Map<String, Long> types = new TreeMap<>();
			for (int a = 0; a < alignments; a++) {
				int cell = window * alignments + a;
				for (Client client : clients.values())
					if (client.highestBefore[cell] >= limits[l]) {
						over[a]++;
						if (0 == a)
							types.merge(client.type, 1L, Long::sum);
					}
				for (int i = l + 1; i < reached[cell].length; i++)
					refused[a] += reached[cell][i];
			}
			rows.add(new SuggestReport.Row(limits[l], range(over), range(refused), types));
		}
		return rows;
	}

	private static ReplayReport.Range range(long[] values) {
		return new ReplayReport.Range(Arrays.stream(values).min().getAsLong(), Arrays.stream(values).max().getAsLong());
	}

	/** Of the clients' busiest windows, at the first alignment. */
	Map<String, Long> peaks(int window) {
		int[] highest = clients.values().stream().mapToInt(c -> c.highest[window * alignments]).sorted().toArray();
		Map<String, Long> peaks = new LinkedHashMap<>();
		if (0 == highest.length)
			return peaks;
		for (double p : new double[] { 50, 90, 99, 99.9 })
			peaks.put("p" + ((p == Math.rint(p)) ? String.valueOf((int) p) : String.valueOf(p)),
					(long) highest[(int) Math.min(highest.length - 1, Math.ceil(highest.length * p / 100) - 1)]);
		peaks.put("max", (long) highest[highest.length - 1]);
		return peaks;
	}
}
