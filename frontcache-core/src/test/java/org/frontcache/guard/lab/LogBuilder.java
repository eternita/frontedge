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

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** Request-log lines of this release, written by hand for the lab's tests. Times are milliseconds after a fixed start. */
final class LogBuilder {

	static final long START = Instant.parse("2026-12-18T10:00:00Z").toEpochMilli();
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss,SSSZ").withZone(ZoneOffset.UTC);

	private final StringBuilder log = new StringBuilder();
	private int number;

	/** One line; change what differs, then {@link #add}. */
	final class Line {
		long arrival;
		long runtime;
		String address = "203.0.113.1";
		String path = "/search";
		String method = "GET";
		String type = "toplevel";
		String cached = "cacheable dynamic";
		String visitor = "guest";
		String clientType = "guest";
		String rule = "default";
		String agent = "Mozilla/5.0";
		String guard = "-";
		String status = "200";
		String success = "success";

		Line address(String address) { this.address = address; return this; }
		Line path(String path) { this.path = path; return this; }
		Line method(String method) { this.method = method; return this; }
		Line runtime(long runtime) { this.runtime = runtime; return this; }
		Line type(String type) { this.type = type; return this; }
		Line cached(String cached) { this.cached = cached; return this; }
		Line status(int status) { this.status = String.valueOf(status); return this; }
		Line guard(String guard) { this.guard = guard; return this; }
		Line agent(String agent) { this.agent = agent; return this; }
		Line visitor(String visitor, String clientType, String rule) {
			this.visitor = visitor;
			this.clientType = clientType;
			this.rule = rule;
			return this;
		}
		/** answered by a guard rule */
		Line refused(String rule, String disposition, int status) {
			this.cached = "direct " + disposition;
			this.guard = rule + ":" + disposition;
			this.status = String.valueOf(status);
			this.success = "error";
			return this;
		}

		LogBuilder add() {
			boolean answered = cached.startsWith("direct re") || cached.startsWith("direct ch");
			log.append(TIME.format(Instant.ofEpochMilli(START + arrival + runtime))).append(" id-").append(++number)
					.append(" example.com ").append(method).append(' ').append(success).append(' ').append(type).append(' ')
					.append(cached).append(' ').append(runtime).append(' ').append(answered ? -1 : 100).append(" \"")
					.append(answered ? "" : "https://").append("www.example.com").append(path).append("\" \"198.51.100.99\" fc-1 ")
					.append(clientType).append(" \"").append(rule).append("\" \"").append(agent).append("\" \"").append(visitor)
					.append("\" \"").append(guard).append("\" \"-\" \"").append(address).append("\" ").append(status).append('\n');
			return LogBuilder.this;
		}
	}

	/** A line of a request that arrived {@code arrival} ms after the start. */
	Line at(long arrival) {
		Line line = new Line();
		line.arrival = arrival;
		return line;
	}

	LogBuilder raw(String text) {
		log.append(text).append('\n');
		return this;
	}

	@Override
	public String toString() {
		return log.toString();
	}
}
