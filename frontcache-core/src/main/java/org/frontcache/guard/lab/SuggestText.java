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
import java.util.List;
import java.util.stream.Collectors;

import org.frontcache.guard.ratelimit.RateLimitSpec;

/** {@link SuggestReport} as text. */
final class SuggestText {

	private SuggestText() {
	}

	static void write(SuggestReport report, PrintStream out) {
		boolean time = RateLimitSpec.COST_ORIGIN_TIME.equals(report.counts());
		out.println("match: " + report.match() + " - key=" + report.key() + ", counts=" + report.counts() + ", top-level only");
		if (null != report.approximate())
			out.println("approximate: " + report.approximate());
		for (String note : report.notes())
			out.println("note: " + note);

		for (SuggestReport.Node node : report.nodes()) {
			out.println();
			if (1 < report.nodes().size())
				out.println("== " + String.join(", ", node.logs()) + " ==");
			ReplayText.log(node.log(), node.outOfOrder(), out);
			out.println(ReplayText.number(node.clients()) + " clients, " + ReplayText.number(node.matched()) + " requests"
					+ (0 == node.refused() ? "" : " - " + ReplayText.number(node.refused()) + " of them the node refused")
					+ (0 == node.undecided() ? "" : "; " + ReplayText.number(node.undecided())
							+ " more could not be matched: their lines do not hold what --match reads")
					+ (0 == node.untracked() ? "" : "; " + ReplayText.number(node.untracked())
							+ " of them of clients past the most this tracks, in no number below"));
			for (SuggestReport.Curve curve : node.windows())
				curve(curve, time, out);
		}

		if (!report.largest().isEmpty()) {
			out.println();
			out.println("the largest over the " + report.nodes().size() + " nodes - a limit is per node, and the busiest decides it:");
			for (SuggestReport.Largest largest : report.largest())
				out.println("  " + largest.window() + "  " + String.join(", ", largest.logs()) + "  " + largest.rule());
		}
		out.println();
		out.println("What this does not say:");
		for (String line : report.notSimulated())
			out.println("  - " + line);
	}

	private static void curve(SuggestReport.Curve curve, boolean time, PrintStream out) {
		out.println();
		out.println("window " + curve.window());
		if (null == curve.suggestion()) {
			out.println("  nothing matched");
			return;
		}
		List<String> types = GuardSuggest.types(curve);
		List<String[]> rows = new ArrayList<>();
		rows.add(new String[] { "limit", "clients over", "requests refused", "of those clients: " + String.join(" · ", types) });
		for (SuggestReport.Row row : curve.rows())
			rows.add(new String[] { GuardSuggest.formatLimit(row.limit(), time), range(row.clientsOver()), range(row.requestsRefused()),
					(0 == row.clientsOver().max()) ? "-"
							: types.stream().map(type -> ReplayText.number(row.byVisitorType().getOrDefault(type, 0L)))
									.collect(Collectors.joining(" · ")) });
		ReplayText.table(rows, 0, 2, out);
		out.println("per-client peak per window: " + curve.peaks().entrySet().stream()
				.map(e -> e.getKey() + " " + ReplayText.number(e.getValue()) + (time ? "ms" : "")).collect(Collectors.joining(" · ")));
		out.println();
		out.println(curve.suggestion().rule());
		if (curve.suggestion().guessed())
			out.println("  " + GuardSuggest.formatLimit(curve.suggestion().limit(), time)
					+ " is a guess - where the number of clients over stops falling. " + beside(curve, time));
	}

	private static String beside(SuggestReport.Curve curve, boolean time) {
		for (int i = 0; i < curve.rows().size(); i++)
			if (curve.rows().get(i).limit() == curve.suggestion().limit()) {
				String here = over(curve.rows().get(i), time);
				return (i + 1 < curve.rows().size()) ? here + "; the next, " + over(curve.rows().get(i + 1), time) + "." : here + ".";
			}
		return "";
	}

	private static String over(SuggestReport.Row row, boolean time) {
		return GuardSuggest.formatLimit(row.limit(), time) + ": " + range(row.clientsOver()) + " clients, "
				+ range(row.requestsRefused()) + " requests";
	}

	private static String range(ReplayReport.Range range) {
		return ReplayText.range(range.min(), range.max());
	}
}
