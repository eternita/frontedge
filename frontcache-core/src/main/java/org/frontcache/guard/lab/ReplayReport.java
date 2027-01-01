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
 * What {@code guard-replay} found - the {@code --json} output as it is, and what the text is written from. A consumer
 * reads {@link #version}: a field is added without a new one, and none changes its meaning or goes away under the same.
 *
 * @param assumed          {@code --assume}: the predicates answered as the operator said, where the log has no answer
 * @param notes            what the reader must know before the numbers
 * @param rules            the candidate's rules in evaluation order, the built-in ones first
 * @param comparedWith     {@code the log} - what the node did - or the {@code --baseline} file, replayed
 * @param newlyRefused     requests the candidate answers that were served
 * @param noLongerRefused  requests it serves that were refused
 * @param windows          the range over the window alignments; null when nothing counts
 * @param goneRules        names in the log's guard column no rule of the candidate has
 * @param guardColumn      how often the replay's guard column is the log's - near all, for the file the node ran
 * @param notSimulated     what no replay says - printed with every report
 */
record ReplayReport(int version, String command, String rulesFile, String baselineFile, String home, List<Refusal> refusedLines,
		List<Refusal> refusedBaselineLines, Map<String, Boolean> assumed, List<String> notes, LabLog.Summary log, long outOfOrder,
		List<RuleReport> rules, String comparedWith, Change newlyRefused, Change noLongerRefused, Windows windows,
		List<String> goneRules, GuardColumn guardColumn, long answersNotInTheLog, List<String> notSimulated) {

	static final int VERSION = 1;

	record Refusal(int line, String reason) {
	}

	/**
	 * @param matched             requests the rule matched - what its hit counter would read
	 * @param ofIncludes          those of them that are includes
	 * @param clients             distinct clients - at least, when {@code clientsApproximate}
	 * @param undecided           requests the rule could not be decided on, and so did not match
	 * @param undecidedOn         on what
	 * @param had                 what the matched requests had: {@code served}, {@code rejected}, ...
	 * @param belowUndecidedAllow matched requests an {@code allow} rule above could not be decided on - they would not
	 *                            have reached this rule if it applied
	 * @param held                requests a {@code delay:} or a {@code pace:} held
	 * @param heldMillis          for how long in all
	 * @param approximate         why the count is not the node's, or null
	 */
	record RuleReport(String name, String condition, String action, boolean dryRun, long matched, long ofIncludes,
			long clients, boolean clientsApproximate, long undecided, Map<String, Long> undecidedOn, Map<String, Long> had,
			long belowUndecidedAllow, long held, long heldMillis, String approximate) {
	}

	/**
	 * @param requests      client requests - includes apart
	 * @param as            by what the request would be (or was) answered: {@code rejected}, {@code redirected}, ...
	 * @param byVisitorType by the visitor type the node recorded, and within it by the {@code bots.conf} rule
	 */
	record Change(long requests, long includes, long clients, boolean clientsApproximate, Map<String, Long> as,
			Map<String, TypeShare> byVisitorType, List<TopClient> topClients) {
	}

	record TypeShare(long requests, Map<String, Long> byRule) {
	}

	record TopClient(String client, long requests, String userAgent, String firstRequestId, String lastRequestId) {
	}

	/** The range over {@code alignments} starts of the node: fixed windows begin when it did, which no log records. */
	record Windows(int alignments, List<RuleRange> clientsOver, Range newlyRefused) {
	}

	record RuleRange(String rule, long min, long max) {
	}

	record Range(long min, long max) {
	}

	/** @param compared lines whose log has a guard column and whose request the candidate decided whole */
	record GuardColumn(long compared, long same) {
	}
}
