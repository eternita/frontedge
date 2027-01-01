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

import java.util.List;
import java.util.Map;

/**
 * What {@code guard-suggest} found - the {@code --json} output as it is. Versioned as {@link ReplayReport} is.
 *
 * @param match   the requests measured - a guard rule's predicates
 * @param key     what a client is, as {@code rate:}'s {@code key=} has it
 * @param counts  {@code requests}, {@code miss} or {@code origin-time} (its limits are milliseconds)
 * @param nodes   one for each {@code --log}
 * @param largest the largest limit over the nodes for each window, when there is more than one
 */
record SuggestReport(int version, String command, String match, String key, String counts, String approximate,
		List<String> notes, List<Node> nodes, List<Largest> largest, List<String> notSimulated) {

	static final int VERSION = 1;

	/**
	 * @param matched   top-level requests the predicates matched
	 * @param refused   those of them the node's guard answered: they arrived, so they count
	 * @param undecided lines too old to hold what the predicates read - not matched
	 * @param untracked requests of clients past the most this tracks - in no number below
	 */
	record Node(List<String> logs, LabLog.Summary log, long outOfOrder, long clients, long matched, long refused, long undecided,
			long untracked, List<Curve> windows) {
	}

	/**
	 * @param peaks      of the clients' busiest windows: {@code p50}, {@code p90}, {@code p99}, {@code p99.9}, {@code max}
	 * @param suggestion null when nothing matched
	 */
	record Curve(String window, long windowMillis, List<Row> rows, Map<String, Long> peaks, Suggestion suggestion) {
	}

	/**
	 * One candidate limit. The ranges are over the window alignments.
	 *
	 * @param byVisitorType the clients over, by the visitor type of their latest request
	 */
	record Row(long limit, ReplayReport.Range clientsOver, ReplayReport.Range requestsRefused, Map<String, Long> byVisitorType) {
	}

	/** @param guessed false for the operator's own {@code --limit} */
	record Suggestion(long limit, boolean guessed, String rule) {
	}

	record Largest(String window, long limit, List<String> logs, String rule) {
	}
}
