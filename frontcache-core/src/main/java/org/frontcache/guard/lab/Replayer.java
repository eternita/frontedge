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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Set;

import org.frontcache.core.RequestContext;
import org.frontcache.guard.GuardClock;
import org.frontcache.guard.GuardMarks;
import org.frontcache.guard.GuardScores;
import org.frontcache.guard.ratelimit.OutcomeCounts;
import org.frontcache.guard.ratelimit.RateLimitSpec;
import org.frontcache.reqlog.RequestLogLine;

/**
 * Runs rules over the requests of a log, in the order they arrived, on the log's clock, and compares each answer with
 * what became of the request.
 *
 * <p>Several runs go through the log at once: the candidate at each alignment of its windows, and the baseline. They
 * share the JVM's clock, which is set for each as it is asked - one thread does it all.
 */
final class Replayer {

	/** One loaded file, and how long before the log's first request its node started. */
	private record Run(LabRules rules, long startedMillisBefore) {
	}

	/** A served request's counts ({@code count-if=}, {@code cost=origin-time}), added when it completed. */
	private record Settling(long at, long number, Run run, ReplayContext request, Object counts) {
	}

	private static final class Changed {
		long requests;
		long includes;
		final ClientTally clients = new ClientTally();
		final Map<String, Long> as = new TreeMap<>();
		final Map<String, Map<String, Long>> byType = new TreeMap<>();

		void add(ReplayContext request, String answer) {
			RequestLogLine line = request.line();
			if (!line.isTopLevel()) {
				includes++;
				return;
			}
			requests++;
			clients.add(request);
			as.merge(answer, 1L, Long::sum);
			String type = (null != line.visitorType()) ? line.visitorType() : (null != line.clientType()) ? line.clientType() : "-";
			byType.computeIfAbsent(type, t -> new TreeMap<>())
					.merge((null != line.clientTypeRule()) ? line.clientTypeRule() : "-", 1L, Long::sum);
		}
	}

	private static final int MAX_GONE = 1000;
	/** An hour: longer than any window, so no alignment's start is before 0. */
	private static final long FIRST_ARRIVAL_MILLIS = 3_600_000;

	private final LabHome home;
	private final boolean listsNow;
	private final List<Run> candidate = new ArrayList<>();
	private final Run baseline;
	private final long[] newlyRefusedBy; // one per alignment

	private final PriorityQueue<Settling> settling = new PriorityQueue<>(
			Comparator.comparingLong(Settling::at).thenComparingLong(Settling::number));
	private long settlingNumber;

	private long firstArrival = Long.MIN_VALUE;
	private long now; // the log's time, never going back
	private long clockMicros;

	private final Changed newlyRefused = new Changed();
	private final Changed noLongerRefused = new Changed();
	private final Set<String> ruleNames = new TreeSet<>();
	private final Set<String> gone = new TreeSet<>();
	private long guardColumns;
	private long sameGuardColumns;
	private long answersNotInTheLog;
	private final Set<String> typesRefused = new TreeSet<>();

	/**
	 * @param baselineRules the file to compare with, or null - with what the log says happened
	 * @param alignments    how many starts of the node to try when a rule counts in windows
	 */
	Replayer(LabHome home, String rules, String baselineRules, LabRules.Assumptions assumptions, int alignments,
			boolean listsNow) {
		GuardClock.replace(() -> clockMicros);
		this.home = home;
		this.listsNow = listsNow;
		LabRules first = new LabRules(rules, home, assumptions);
		candidate.add(new Run(first, 0));
		if (first.counts()) {
			long[] windows = first.rules().stream().map(LabRules.Watched::rate).filter(rate -> null != rate)
					.mapToLong(RateLimitSpec::getWindowMillis).distinct().sorted().toArray();
			for (int i = 1; i < alignments; i++)
				candidate.add(new Run(new LabRules(rules, home, assumptions), shift(windows, i, alignments)));
		}
		this.newlyRefusedBy = new long[candidate.size()];
		this.baseline = (null == baselineRules) ? null : new Run(new LabRules(baselineRules, home, assumptions), 0);
		for (LabRules.Watched rule : first.rules())
			ruleNames.add(rule.rule.getLogName());
	}

	/**
	 * How much earlier the node of alignment {@code i} of {@code n} started, so that every window begins about {@code i/n}
	 * of itself later: exact for the shortest, and off by the ratio of two windows for a longer one.
	 */
	static long shift(long[] windowsAscending, int i, int n) {
		long shift = 0;
		for (int w = windowsAscending.length - 1; 0 <= w; w--) {
			long window = windowsAscending[w];
			shift += Math.floorMod(window * i / n - shift, window);
		}
		return shift;
	}

	LabRules rules() {
		return candidate.get(0).rules();
	}

	LabRules baselineRules() {
		return (null == baseline) ? null : baseline.rules();
	}

	/** The next request of the log, in the order of arrival. */
	void accept(RequestLogLine line) {
		if (Long.MIN_VALUE == firstArrival)
			firstArrival = line.arrival();
		settleUntil(line.arrival());
		now = Math.max(now, line.arrival() - firstArrival);

		ReplayContext request = new ReplayContext(line, home, listsNow);
		String had = line.isGuardAnswer() ? line.disposition() : null;
		if (null != baseline)
			had = evaluate(baseline, request, line.disposition()).refusal();

		for (int i = 0; i < candidate.size(); i++) {
			LabRules.Answer answer = evaluate(candidate.get(i), request, (null == had) ? "served" : had);
			String refusal = answer.refusal();
			if (null == had && null != refusal && line.isTopLevel())
				newlyRefusedBy[i]++;
			if (0 < i)
				continue;
			if (null == had && null != refusal)
				newlyRefused.add(request, refusal);
			else if (null != had && null == refusal)
				noLongerRefused.add(request, had);
			if (null == had && null != refusal && line.isTopLevel())
				typesRefused.add(((null != line.visitorType()) ? line.visitorType() : line.clientType()) + "/" + line.clientType());
			compareGuardColumn(request, answer);
			if (line.isGuardAnswer() && null == refusal && null != answer.pendingCounts())
				answersNotInTheLog++;
		}
	}

	private LabRules.Answer evaluate(Run run, ReplayContext request, String had) {
		setClock(run);
		LabRules.Answer answer = run.rules().evaluate(request, had);
		// a request the node refused was never served, so the log has no answer to count
		if (null == answer.refusal() && null != answer.pendingCounts() && !request.line().isGuardAnswer())
			settling.add(new Settling(request.line().time(), settlingNumber++, run, request, answer.pendingCounts()));
		return answer;
	}

	private void setClock(Run run) {
		clockMicros = (FIRST_ARRIVAL_MILLIS + now + run.startedMillisBefore()) * 1000L;
	}

	private void settleUntil(long time) {
		while (!settling.isEmpty() && settling.peek().at() <= time) {
			Settling next = settling.poll();
			now = Math.max(now, next.at() - firstArrival);
			setClock(next.run());
			next.request().put(RequestContext.GUARD_PENDING_COUNTS, next.counts());
			OutcomeCounts.settle(next.request(), true);
		}
	}

	private void compareGuardColumn(ReplayContext request, LabRules.Answer answer) {
		RequestLogLine line = request.line();
		if (!line.layout().hasGuard())
			return;
		if (null != line.guard())
			for (String entry : line.guard().split(",")) {
				String name = entry.substring(0, entry.lastIndexOf(':'));
				if (!ruleNames.contains(name) && gone.size() < MAX_GONE)
					gone.add(name);
			}
		if (rules().isUndecided())
			return;
		guardColumns++;
		String column = GuardMarks.withMarks(request, GuardScores.withContributors(request, answer.outcome().logSummary()));
		if (java.util.Objects.equals(column, line.guard()))
			sameGuardColumns++;
	}

	// ---- the report -----------------------------------------------------------------

	/** Whether the candidate newly refused a request of a visitor type - or of a type like it. */
	boolean newlyRefuses(String type) {
		return typesRefused.stream().anyMatch(pair -> {
			int slash = pair.lastIndexOf('/');
			return org.frontcache.bots.VisitorTypes.isA(pair.substring(0, slash), pair.substring(slash + 1), type);
		});
	}

	ReplayReport.Change newlyRefused(int top, java.util.function.UnaryOperator<String> address) {
		return change(newlyRefused, top, address);
	}

	ReplayReport.Change noLongerRefused(int top, java.util.function.UnaryOperator<String> address) {
		return change(noLongerRefused, top, address);
	}

	private static ReplayReport.Change change(Changed changed, int top, java.util.function.UnaryOperator<String> address) {
		Map<String, ReplayReport.TypeShare> byType = new LinkedHashMap<>();
		changed.byType.entrySet().stream()
				.map(e -> Map.entry(e.getKey(), new ReplayReport.TypeShare(sum(e.getValue()), largestFirst(e.getValue()))))
				.sorted(Comparator.comparingLong((Map.Entry<String, ReplayReport.TypeShare> e) -> e.getValue().requests()).reversed())
				.forEach(e -> byType.put(e.getKey(), e.getValue()));
		List<ReplayReport.TopClient> topClients = changed.clients.top(top).stream().map(c -> new ReplayReport.TopClient(
				address.apply(c.address), c.requests, c.userAgent, c.firstId, c.lastId)).toList();
		return new ReplayReport.Change(changed.requests, changed.includes, changed.clients.count(),
				changed.clients.isApproximate(), changed.as, byType, topClients);
	}

	static long sum(Map<String, Long> counts) {
		return counts.values().stream().mapToLong(Long::longValue).sum();
	}

	static Map<String, Long> largestFirst(Map<String, Long> counts) {
		Map<String, Long> sorted = new LinkedHashMap<>();
		counts.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed())
				.forEach(e -> sorted.put(e.getKey(), e.getValue()));
		return sorted;
	}

	List<ReplayReport.RuleReport> ruleReports() {
		List<ReplayReport.RuleReport> reports = new ArrayList<>();
		for (LabRules.Watched w : rules().rules())
			reports.add(new ReplayReport.RuleReport(w.rule.getName(), condition(w), w.rule.getAction().toString(), w.rule.isDryRun(),
					w.rule.getHits(), w.ofIncludes, w.clients.count(), w.clients.isApproximate(), w.undecided, w.undecidedOn, w.had,
					w.belowUndecidedAllow, w.held, w.heldMillis, approximate(w.rate())));
		return reports;
	}

	/** As the file has it - a pace's key, which the lab asks as a condition, is in its action already. */
	private static String condition(LabRules.Watched watched) {
		return watched.source.getCondition();
	}

	private static String approximate(RateLimitSpec rate) {
		if (null == rate)
			return null;
		List<String> why = new ArrayList<>();
		if (rate.isOriginTime())
			why.add("cost=origin-time is read from the line's runtime, the node's whole time on the request");
		if (null != rate.getCountIf() && org.frontcache.guard.ratelimit.RateOutcome.MISS.equals(rate.getCountIf().kind()))
			why.add("count-if=miss counts every dynamic line, pages the cache never keeps included - an upper bound");
		return why.isEmpty() ? null : String.join("; ", why);
	}

	/** @return the ranges over the alignments, or null when there was one */
	ReplayReport.Windows windows() {
		if (1 == candidate.size())
			return null;
		List<ReplayReport.RuleRange> ranges = new ArrayList<>();
		for (int r = 0; r < rules().rules().size(); r++) {
			if (null == rules().rules().get(r).rate())
				continue;
			int rule = r;
			long[] clients = candidate.stream().mapToLong(run -> run.rules().rules().get(rule).clients.count()).sorted().toArray();
			ranges.add(new ReplayReport.RuleRange(rules().rules().get(r).rule.getName(), clients[0], clients[clients.length - 1]));
		}
		long[] refused = newlyRefusedBy.clone();
		Arrays.sort(refused);
		return new ReplayReport.Windows(candidate.size(), ranges, new ReplayReport.Range(refused[0], refused[refused.length - 1]));
	}

	List<String> goneRules() {
		return List.copyOf(gone);
	}

	ReplayReport.GuardColumn guardColumn() {
		return new ReplayReport.GuardColumn(guardColumns, sameGuardColumns);
	}

	long answersNotInTheLog() {
		return answersNotInTheLog;
	}
}
