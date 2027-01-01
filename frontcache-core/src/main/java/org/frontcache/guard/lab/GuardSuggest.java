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

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.frontcache.guard.GuardConfigException;
import org.frontcache.guard.GuardPredicate;
import org.frontcache.guard.GuardRule;
import org.frontcache.guard.GuardRuleParser;
import org.frontcache.guard.PredicateUndecided;
import org.frontcache.guard.ratelimit.PaceSpec;
import org.frontcache.guard.ratelimit.RateKey;
import org.frontcache.guard.ratelimit.RateLimitPredicate;
import org.frontcache.guard.ratelimit.RateLimitSpec;
import org.frontcache.guard.ratelimit.WindowLimiter;
import org.frontcache.reqlog.RequestLogLine;

/**
 * {@code frontcache guard-suggest}: for a set of requests, what each of a row of {@code rate:} limits would have refused,
 * and of whom - the curve a limit is chosen from.
 *
 * <p><b>It prints the curve, and never one number without it</b>: the question is how many real visitors a limit would
 * have refused, and a percentile of a week that holds an attack is the attack's. The rule it ends with is always
 * {@code | dry-run}; its limit is the operator's, or said to be a guess.
 */
public final class GuardSuggest {

	public static final String NAME = "guard-suggest";

	public static final String USAGE = """
			guard-suggest --log <file|dir>... --match '<predicates>'

			For the requests a guard rule's predicates match, what each of a row of rate: limits would have refused, and of whom.
			Reads; writes nothing. Run it on a node, or on a copy of its conf/ and logs/.

			  --match '<predicates>'  as in a guard rule, without rate:, e.g. 'uri~^/search ; method:GET'
			  --log <file|dir>...     one node's request log; give --log once per node for several
			  --key <key>             ip (default), prefix, prefix:<v4>,<v6>, ip-ua or ja4
			  --counts <what>         requests (default), miss or origin-time
			  --window <w>,...        windows to try (default 10s,1m,10m)
			  --limit <n>             the limit for the rule it ends with (origin-time: a time, e.g. 20s)
			  --days <n>, --from <day>, --to <day>, --home <dir>, --lists now, --alignments <n>, --scan-mib <n>, --json
			                          as guard-replay has them
			""";

	private static final Set<String> ONE = Set.of("--match", "--key", "--counts", "--window", "--limit", "--days", "--from", "--to",
			"--home", "--lists", "--alignments", "--scan-mib");

	private static final long[] REQUEST_LIMITS = { 1, 2, 3, 5, 10, 20, 30, 60, 120, 300, 600, 1200, 3000, 6000, 12_000, 30_000,
			60_000, 120_000, 300_000, 600_000 };
	private static final long[] TIME_LIMITS = { 100, 200, 500, 1000, 2000, 5000, 10_000, 20_000, 30_000, 60_000, 120_000, 300_000,
			600_000 };

	/** A step that frees fewer than this share of the clients over the lowest limit no longer separates two kinds of client. */
	private static final double STILL_FALLING = 0.05;

	private static final String MISS = "miss";

	private final List<GuardPredicate> predicates;
	private final String match;
	private final RateKey key;
	private final String counts;
	private final LabHome home;
	private final boolean listsNow;

	private GuardSuggest(String match, String key, String counts, LabHome home, boolean listsNow) {
		this.match = match;
		this.counts = counts;
		this.home = home;
		this.listsNow = listsNow;
		if (!List.of(RateLimitSpec.COUNTS_REQUESTS, MISS, RateLimitSpec.COST_ORIGIN_TIME).contains(counts))
			throw new LabException("--counts is requests, miss or origin-time, not '" + counts + "'");
		try {
			GuardRule rule = new GuardRuleParser(Set.of()).parse("match | " + match + " | mark");
			if (rule.getPredicates().stream().anyMatch(p -> p instanceof RateLimitPredicate))
				throw new LabException("--match is the rest of the rule - the rate: is what this command looks for");
			this.predicates = rule.getPredicates();
			this.key = RateKey.parse(key, "--key " + key);
			if (RateKey.HEADER.equals(this.key.kind()) || RateKey.COOKIE.equals(this.key.kind()))
				throw new LabException("--key " + key + ": the request log holds no " + this.key.kind() + "s");
			rule(1, 1000); // the whole rule, checked before a log is read: key=ja4 needs a ja4 predicate beside it
		} catch (GuardConfigException e) {
			throw new LabException(e.getMessage());
		}
		refuseWhatNoLogHolds();
	}

	/** Asks each predicate about a line that holds everything a log can: one with no answer would match nothing, ever. */
	private void refuseWhatNoLogHolds() {
		RequestLogLine whole = RequestLogLine.parse("2026-01-01T00:00:00,000+0000 id example.com GET success toplevel cacheable"
				+ " dynamic 1 1 \"https://www.example.com/a?b=c\" \"192.0.2.1\" fc guest \"default\" \"curl\" \"guest\" \"-\""
				+ " \"t13d1516h2_8daaf6152771_02713d6af862\" \"192.0.2.1\" 200", RequestLogLine.Layout.V2_18);
		for (GuardPredicate predicate : predicates)
			try {
				predicate.test(new ReplayContext(whole, home, listsNow));
			} catch (PredicateUndecided e) {
				throw new LabException("--match '" + predicate.describe() + "' cannot be answered from a request log"
						+ (predicate.describe().contains("@lists/") ? " - unless the list is read as it is now: --lists now" : ""));
			}
	}

	/** @return the exit status */
	public static int run(List<String> arguments, PrintStream out) {
		LabArgs args = new LabArgs(arguments, ONE, Set.of("--log"), Set.of("--json"));
		String match = args.required("--match");
		if (args.groups("--log").isEmpty())
			throw new LabException("--log is required");
		String lists = args.one("--lists", null);
		if (null != lists && !"now".equals(lists))
			throw new LabException("--lists takes 'now' - the lists of then are in no log");
		int alignments = args.number("--alignments", GuardReplay.DEFAULT_ALIGNMENTS, 1, 20);
		long[] windows = windows(args.list("--window", "10s,1m,10m"));

		LabHome home = GuardReplay.openHome(args);
		GuardSuggest suggest = new GuardSuggest(match, args.one("--key", RateKey.IP),
				args.one("--counts", RateLimitSpec.COUNTS_REQUESTS), home, null != lists);
		SuggestReport report = suggest.report(args, windows, alignments, suggest.limit(args.one("--limit", null)));
		if (args.has("--json"))
			out.println(GuardReplay.json(report));
		else
			SuggestText.write(report, out);
		return GuardReplay.OK;
	}

	private static long[] windows(List<String> given) {
		try {
			long[] windows = given.stream().mapToLong(w -> RateLimitSpec.parseWindow(w, "--window " + w, "rate")).distinct().sorted()
					.toArray();
			if (0 == windows.length)
				throw new LabException("--window needs a window, e.g. 1m");
			return windows;
		} catch (GuardConfigException e) {
			throw new LabException(e.getMessage());
		}
	}

	private boolean isTime() {
		return RateLimitSpec.COST_ORIGIN_TIME.equals(counts);
	}

	/** The operator's limit, read as {@code rate:} reads one; 0 for none. */
	private long limit(String given) {
		if (null == given)
			return 0;
		try {
			return RateLimitSpec.parse(given + "/1m" + (isTime() ? " cost=origin-time" : ""), "--limit " + given).getLimit();
		} catch (GuardConfigException e) {
			throw new LabException(e.getMessage());
		}
	}

	private SuggestReport report(LabArgs args, long[] windows, int alignments, long limit) {
		long[] limits = Arrays.stream(isTime() ? TIME_LIMITS : REQUEST_LIMITS).toArray();
		if (0 < limit)
			limits = java.util.stream.LongStream.concat(Arrays.stream(limits), java.util.stream.LongStream.of(limit)).distinct()
					.sorted().toArray();

		List<SuggestReport.Node> nodes = new ArrayList<>();
		Set<String> several = new TreeSet<>();
		for (List<String> logs : args.groups("--log")) {
			SuggestReport.Node node = measure(logs, args, windows, alignments, limits, limit);
			nodes.add(node);
			if (1 < node.log().nodes().size())
				several.add(logs + " names " + String.join(", ", node.log().nodes())
						+ " - a limit is a node's: give --log once for each node");
		}

		List<String> notes = new ArrayList<>(several);
		if (listsNow)
			notes.add("conf/lists/ is read as it is now - not as it was when these requests were made");
		String approximate = isTime() ? "origin-time is read from the line's runtime, the node's whole time on the request"
				: MISS.equals(counts) ? "miss counts every dynamic line, pages the cache never keeps included - an upper bound" : null;
		return new SuggestReport(SuggestReport.VERSION, NAME, match, key.toString(), counts, approximate, notes, nodes,
				(1 < nodes.size()) ? largest(nodes, windows) : List.of(), GuardReplay.NOT_SIMULATED);
	}

	private SuggestReport.Node measure(List<String> logs, LabArgs args, long[] windows, int alignments, long[] limits, long limit) {
		LabLog log = LabLog.of(args, logs);
		WindowCurve curve = new WindowCurve(windows, alignments, limits);
		long[] seen = new long[4]; // matched, refused by the node, undecided, the log's start
		ArrivalOrder arrivals = new ArrivalOrder(line -> {
			if (!line.isTopLevel())
				return; // a rate: counts a client's own requests
			if (0 == seen[3])
				seen[3] = line.arrival();
			ReplayContext request = new ReplayContext(line, home, listsNow);
			String client;
			try {
				if (!matches(request))
					return;
				client = key.keyOf(request);
			} catch (PredicateUndecided e) {
				if (PredicateUndecided.NO_VALUE != e)
					seen[2]++;
				return;
			}
			if (null == client)
				return; // no address: the node counts it nowhere either
			seen[0]++;
			if (line.isGuardAnswer())
				seen[1]++;
			long at = Math.max(0, line.arrival() - seen[3]);
			boolean answered = !line.isGuardAnswer() && line.success();
			int amount = isTime() ? (answered ? (int) Math.min(WindowLimiter.MAX_LIMIT, request.closeOriginTime()) : 0)
					: MISS.equals(counts) ? (answered && request.isToplevelMiss() ? 1 : 0) : 1;
			String type = (null != line.visitorType()) ? line.visitorType() : (null != line.clientType()) ? line.clientType() : "-";
			curve.add(client, type, at, amount, RateLimitSpec.COUNTS_REQUESTS.equals(counts) ? at : line.time() - seen[3]);
		});
		log.read(GuardReplay.budget(args), arrivals::add);
		arrivals.end();
		curve.end();

		List<SuggestReport.Curve> curves = new ArrayList<>();
		for (int w = 0; w < windows.length; w++) {
			Map<String, Long> peaks = curve.peaks(w);
			List<SuggestReport.Row> rows = worthShowing(curve.rows(w), peaks, limit);
			curves.add(new SuggestReport.Curve(PaceSpec.formatWindow(windows[w]), windows[w], rows, peaks,
					(0 == curve.clients()) ? null : suggestion(rows, windows[w], limit)));
		}
		return new SuggestReport.Node(logs, log.summary(), arrivals.outOfOrder(), curve.clients(), seen[0], seen[1], seen[2],
				curve.untracked(), curves);
	}

	private boolean matches(ReplayContext request) {
		for (GuardPredicate predicate : predicates)
			if (!predicate.test(request))
				return false;
		return true;
	}

	/** From the limit half the clients never reach, to the first nobody does. */
	private static List<SuggestReport.Row> worthShowing(List<SuggestReport.Row> rows, Map<String, Long> peaks, long limit) {
		long typical = peaks.getOrDefault("p50", 0L);
		List<SuggestReport.Row> shown = new ArrayList<>();
		boolean nobody = false;
		for (SuggestReport.Row row : rows) {
			boolean asked = row.limit() == limit;
			if (asked || (!nobody && row.limit() >= typical))
				shown.add(row);
			nobody |= row.limit() >= typical && 0 == row.clientsOver().max();
		}
		return shown;
	}

	private SuggestReport.Suggestion suggestion(List<SuggestReport.Row> rows, long window, long limit) {
		if (0 < limit)
			return new SuggestReport.Suggestion(limit, false, rule(limit, window));
		long guess = guess(rows);
		return new SuggestReport.Suggestion(guess, true, rule(guess, window));
	}

	/**
	 * The row the curve flattens at: the first reached by a step that freed few of the clients over the lowest limit - and
	 * on from there while as many clients are over, since the higher limit refuses the same ones and is further from
	 * everyone else.
	 */
	static long guess(List<SuggestReport.Row> rows) {
		long lowest = over(rows, 0);
		int i = 1;
		while (i < rows.size() && over(rows, i - 1) - over(rows, i) >= STILL_FALLING * lowest)
			i++;
		if (i >= rows.size())
			return rows.get(rows.size() - 1).limit();
		while (i + 1 < rows.size() && over(rows, i + 1) == over(rows, i))
			i++;
		return rows.get(i).limit();
	}

	private static long over(List<SuggestReport.Row> rows, int i) {
		return rows.get(i).clientsOver().max();
	}

	/** The rule, through the parser: what is printed is what a node loads. Always a dry run. */
	private String rule(long limit, long window) {
		String rate = "rate:" + formatLimit(limit, isTime()) + "/" + PaceSpec.formatWindow(window)
				+ (key.isAddress() ? "" : " key=" + key) + (MISS.equals(counts) ? " count-if=miss" : "")
				+ (isTime() ? " cost=origin-time" : "");
		String rule = "suggested | " + match.trim() + " ; " + rate + " | reject:429 | dry-run";
		new GuardRuleParser(Set.of()).parse(rule);
		return rule;
	}

	static String formatLimit(long limit, boolean time) {
		return !time ? Long.toString(limit) : (0 == limit % 1000) ? limit / 1000 + "s" : limit + "ms";
	}

	private List<SuggestReport.Largest> largest(List<SuggestReport.Node> nodes, long[] windows) {
		List<SuggestReport.Largest> largest = new ArrayList<>();
		for (int w = 0; w < windows.length; w++) {
			SuggestReport.Node most = null;
			for (SuggestReport.Node node : nodes) {
				SuggestReport.Suggestion suggestion = node.windows().get(w).suggestion();
				if (null != suggestion && (null == most || suggestion.limit() > most.windows().get(w).suggestion().limit()))
					most = node;
			}
			if (null != most) {
				SuggestReport.Curve curve = most.windows().get(w);
				largest.add(new SuggestReport.Largest(curve.window(), curve.suggestion().limit(), most.logs(), curve.suggestion().rule()));
			}
		}
		return largest;
	}

	/** The visitor types of a curve, the most clients first - the columns of its table. */
	static List<String> types(SuggestReport.Curve curve) {
		Map<String, Long> all = new TreeMap<>();
		curve.rows().forEach(row -> row.byVisitorType().forEach((type, n) -> all.merge(type, n, Long::sum)));
		return new ArrayList<>(new LinkedHashMap<>(Replayer.largestFirst(all)).keySet());
	}
}
