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
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Requests per client, bounded: the clients of a log are chosen by whoever sent the traffic. Past its capacity the
 * clients with the fewest requests are forgotten - so the busiest, which a report names, are kept, their counts short of
 * at most what was forgotten ({@link #isApproximate()}), and the number of clients is "at least".
 */
final class ClientTally {

	static final int MAX_CLIENTS = 1_000_000;

	/** One client, as the report names it. */
	static final class Client {
		final String address;
		long requests;
		String userAgent;
		String firstId;
		String lastId;

		Client(String address) {
			this.address = address;
		}
	}

	private final int capacity;
	private final Map<String, Client> clients = new HashMap<>();
	private long atLeast;
	private boolean approximate;

	ClientTally() {
		this(MAX_CLIENTS);
	}

	ClientTally(int capacity) {
		this.capacity = capacity;
	}

	void add(ReplayContext request) {
		Client client = clients.get(request.client());
		if (null == client) {
			if (clients.size() >= capacity)
				forgetTheQuietest();
			client = new Client(request.client());
			client.firstId = request.line().requestId();
			client.userAgent = request.line().userAgent();
			clients.put(client.address, client);
			if (!approximate)
				atLeast++;
		}
		client.requests++;
		client.lastId = request.line().requestId();
	}

	/** Drops the quieter half - amortized over the clients that filled it. */
	private void forgetTheQuietest() {
		long[] counts = clients.values().stream().mapToLong(c -> c.requests).sorted().toArray();
		long threshold = counts[counts.length / 2];
		int toDrop = counts.length / 2;
		for (var it = clients.values().iterator(); it.hasNext() && 0 < toDrop;)
			if (it.next().requests <= threshold) {
				it.remove();
				toDrop--;
			}
		approximate = true;
	}

	/** Distinct clients - at least, when {@link #isApproximate()}. */
	long count() {
		return Math.max(atLeast, clients.size());
	}

	boolean isApproximate() {
		return approximate;
	}

	List<Client> top(int n) {
		List<Client> top = new ArrayList<>(clients.values());
		top.sort(Comparator.comparingLong((Client c) -> c.requests).reversed().thenComparing(c -> c.address));
		return top.subList(0, Math.min(n, top.size()));
	}
}
