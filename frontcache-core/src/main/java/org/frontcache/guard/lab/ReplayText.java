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
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** {@link ReplayReport} as text. */
final class ReplayText {

	private ReplayText() {
	}

	static void write(ReplayReport report, PrintStream out) {
		long loaded = report.rules().size();
		out.println("rules: " + report.rulesFile() + " - " + loaded + " loaded, the built-in ones included"
				+ (report.refusedLines().isEmpty() ? "" : "; " + report.refusedLines().size() + " refused:"));
		refusals(report.refusedLines(), out);
		if (null != report.baselineFile()) {
			out.println("baseline: " + report.baselineFile()
					+ (report.refusedBaselineLines().isEmpty() ? "" : " - " + report.refusedBaselineLines().size() + " refused:"));
			refusals(report.refusedBaselineLines(), out);
		}
		log(report.log(), report.outOfOrder(), out);
		report.assumed().forEach((predicate, answer) -> out.println("assumed: " + predicate + " is " + answer));
		for (String note : report.notes())
			out.println("note: " + note);
		out.println();

		rules(report, out);
		change("would newly refuse", report.newlyRefused(), "would be", out);
		change("would no longer refuse", report.noLongerRefused(), "were", out);
		if (0 < report.answersNotInTheLog())
			out.println(number(report.answersNotInTheLog()) + " requests the node refused would be served; what they would have been"
					+ " answered is not in the log, so no count-if= or cost=origin-time rule counted them");
		if (null != report.windows())
			windows(report.windows(), out);
		if (!report.goneRules().isEmpty())
			out.println("in the log's guard column, and no rule of this file: " + String.join(", ", report.goneRules()));
		if (0 < report.guardColumn().compared())
			out.println("guard column: " + number(report.guardColumn().same()) + " of " + number(report.guardColumn().compared())
					+ " as the node logged it");
		out.println();
		out.println("What this does not say:");
		for (String line : report.notSimulated())
			out.println("  - " + line);
	}

	private static void refusals(List<ReplayReport.Refusal> refusals, PrintStream out) {
		for (ReplayReport.Refusal refusal : refusals)
			out.println("  line " + refusal.line() + ": " + refusal.reason());
	}

	static void log(LabLog.Summary log, long outOfOrder, PrintStream out) {
		out.println("log:   " + log.files().size() + (1 == log.files().size() ? " file" : " files")
				+ (null == log.firstDay() ? "" : ", " + log.firstDay() + " .. " + log.lastDay()) + ", " + number(log.linesRead())
				+ " lines read, " + number(log.unreadable()) + " unreadable");
		out.println("       " + number(log.used()) + " used (" + number(log.includes()) + " includes) · "
				+ number(log.notGuarded()) + " the guard never saw · " + number(log.outsideDays()) + " outside the days"
				+ (0 == outOfOrder ? "" : " · " + number(outOfOrder) + " more than a minute out of order"));
		out.println("       address: " + switch (log.address()) {
			case "resolved" -> "resolved - what the rules used";
			case "mixed" -> "header-derived for the lines before 2.18.0 - a client can write it - and resolved after";
			default -> "header-derived - a client can write it (these files have no resolved-address column)";
		});
		out.println("       not in this log: " + String.join(", ", log.notRecorded()));
		if (log.stoppedEarly())
			out.println("       STOPPED EARLY: the read budget (--scan-mib) ran out - what was not read is not \"did not happen\"");
		for (LabLog.FileSummary file : log.files())
			if (null != file.error())
				out.println("       " + file.name() + " could not be read to its end: " + file.error());
		for (String skipped : log.skipped())
			out.println("       skipped " + skipped);
	}

	private static void rules(ReplayReport report, PrintStream out) {
		boolean baseline = null != report.baselineFile();
		List<String[]> rows = new ArrayList<>();
		rows.add(new String[] { "rule", "action", "matched", "clients", "undecided",
				baseline ? "of the matched, the baseline" : "of the matched, the node had" });
		for (ReplayReport.RuleReport rule : report.rules())
			rows.add(new String[] { rule.name(), cut(rule.action(), 34) + (rule.dryRun() ? " (dry-run)" : ""), number(rule.matched()),
					number(rule.clients()) + (rule.clientsApproximate() ? "+" : ""), number(rule.undecided()),
					(0 == rule.matched()) ? "-" : counts(Replayer.largestFirst(rule.had())) });
		table(rows, 2, 4, out);
		out.println();
		for (ReplayReport.RuleReport rule : report.rules()) {
			List<String> more = new ArrayList<>();
			if (0 < rule.undecided())
				more.add("undecided on " + counts(Replayer.largestFirst(rule.undecidedOn())));
			if (0 < rule.held())
				more.add("would have held " + number(rule.held()) + " requests, " + number(rule.heldMillis() / 1000) + " s in all");
			if (0 < rule.ofIncludes())
				more.add(number(rule.ofIncludes()) + " of the matched are includes");
			if (0 < rule.belowUndecidedAllow())
				more.add(number(rule.belowUndecidedAllow()) + " of the matched reached only if the allow above did not apply");
			if (null != rule.approximate() && 0 < rule.matched() + rule.undecided())
				more.add("approximate: " + rule.approximate());
			if (!more.isEmpty())
				out.println(rule.name() + ": " + String.join("; ", more));
		}
		out.println();
	}

	private static void change(String what, ReplayReport.Change change, String as, PrintStream out) {
		out.println(what + ": " + number(change.requests()) + " requests of " + number(change.clients())
				+ (change.clientsApproximate() ? "+" : "") + " clients"
				+ (0 == change.requests() ? "" : " - " + as + " " + counts(Replayer.largestFirst(change.as())))
				+ (0 == change.includes() ? "" : " (and " + number(change.includes()) + " includes)"));
		if (0 == change.requests())
			return;
		out.println("  by recorded visitor type:  " + change.byVisitorType().entrySet().stream()
				.map(e -> e.getKey() + " " + number(e.getValue().requests()) + " (" + first(e.getValue().byRule(), 3) + ")")
				.collect(Collectors.joining(" · ")));
		if (!change.topClients().isEmpty())
			out.println("  top clients" + (change.clientsApproximate() ? " (approximate - more clients than were kept)" : "") + ":");
		for (ReplayReport.TopClient client : change.topClients())
			out.println("    " + client.client() + "  " + number(client.requests()) + " req  "
					+ (null == client.userAgent() ? "no user agent" : '"' + cut(client.userAgent(), 60) + '"') + "  first "
					+ client.firstRequestId() + "  last " + client.lastRequestId());
	}

	private static void windows(ReplayReport.Windows windows, PrintStream out) {
		out.println("windows: " + windows.alignments() + " alignments - would newly refuse " + range(windows.newlyRefused().min(),
				windows.newlyRefused().max()) + " requests"
				+ windows.clientsOver().stream().map(r -> "; clients over '" + r.rule() + "' " + range(r.min(), r.max()))
						.collect(Collectors.joining()));
	}

	static String range(long min, long max) {
		return (min == max) ? number(min) : number(min) + " .. " + number(max);
	}

	/** {@code "googlebot" 27, "bingbot" 3, 2 more} */
	private static String first(Map<String, Long> counts, int n) {
		String shown = counts.entrySet().stream().limit(n).map(e -> '"' + e.getKey() + "\" " + number(e.getValue()))
				.collect(Collectors.joining(", "));
		return (counts.size() <= n) ? shown : shown + ", " + (counts.size() - n) + " more";
	}

	private static String counts(Map<String, Long> counts) {
		return counts.entrySet().stream().map(e -> e.getKey() + " " + number(e.getValue())).collect(Collectors.joining(" · "));
	}

	/** Columns padded to their widest cell; {@code from} to {@code to} are numbers, aligned right. The last is not padded. */
	static void table(List<String[]> rows, int from, int to, PrintStream out) {
		int columns = rows.get(0).length;
		int[] widths = new int[columns];
		for (String[] row : rows)
			for (int i = 0; i < columns; i++)
				widths[i] = Math.max(widths[i], row[i].length());
		for (String[] row : rows) {
			StringBuilder line = new StringBuilder();
			for (int i = 0; i < columns; i++) {
				String pad = " ".repeat(widths[i] - row[i].length());
				boolean right = from <= i && i <= to;
				line.append(right ? pad + row[i] : (i == columns - 1) ? row[i] : row[i] + pad);
				if (i < columns - 1)
					line.append("  ");
			}
			out.println(line.toString().stripTrailing());
		}
	}

	static String number(long value) {
		return String.format(Locale.ROOT, "%,d", value);
	}

	private static String cut(String text, int max) {
		// a user agent is a client's: no control character of it reaches a terminal
		String plain = text.replaceAll("\\p{Cntrl}", "?");
		return (plain.length() <= max) ? plain : plain.substring(0, max - 1) + "…";
	}
}
