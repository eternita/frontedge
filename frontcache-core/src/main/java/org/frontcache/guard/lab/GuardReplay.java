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

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

import org.frontcache.FrontCacheEngine;
import org.frontcache.guard.GuardAction;
import org.frontcache.plugin.host.ClientKeyHash;
import org.frontcache.reqlog.RequestLogReader;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * {@code frontcache guard-replay}: a candidate guard-rules.conf run over a node's request log - the engine's parser, its
 * evaluation and its limiter, on the log's clock - and what it would have done differently.
 *
 * <p><b>A process of its own, never a node's.</b> The guard's counters, schedules and events are process-wide: inside a
 * serving node a replay would count in the live limiter and publish {@code ratelimit.exceeded} to a plugin that bans,
 * and the addresses it would ban are the log's. So it refuses a JVM with an engine, starts none, starts no plugin, and
 * writes nothing under the home.
 */
public final class GuardReplay {

	public static final String NAME = "guard-replay";

	public static final int OK = 0;
	/** The rules file has a line that did not load. */
	public static final int REFUSED_RULE = 2;
	/** {@code --fail-on-new-refusals}: the candidate newly refuses that type. */
	public static final int NEW_REFUSALS = 3;

	static final int DEFAULT_ALIGNMENTS = 3;
	static final int DEFAULT_TOP = 10;

	public static final String USAGE = """
			guard-replay --rules <file> --log <file|dir>...

			Runs a candidate guard-rules.conf over recorded requests and reports, per rule, what it would have done, and how
			that differs from what the node did. Reads; writes nothing. Run it on a node, or on a copy of its conf/ and logs/.

			  --rules <file>         the candidate
			  --log <file|dir>...    one node's request log: files (.log, .zip, .gz), or the directory holding them
			  --days <n>             only the last n days of the log
			  --from <day>, --to <day>   only these days, yyyy-MM-dd
			  --home <dir>           the node's FRONTCACHE_HOME - its conf/ decides how the candidate parses (default: this one)
			  --baseline <file>      compare with this rules file, replayed, instead of with what the node did
			  --assume '<predicate>=true|false'...
			                         what the log does not say, e.g. 'cookie-hmac:fc_human=false'. Nothing is assumed otherwise
			  --lists now            read conf/lists/ as they are today; otherwise a rule reading one is undecided
			  --alignments <n>       starts of the node to try for rate: windows, 1-20 (default 3); their range is reported
			  --fail-on-new-refusals <visitor type>...
			                         exit 3 when the candidate newly refuses a request of this type
			  --top <n>              clients to name (default 10)
			  --hash-addresses       name clients by a hash, for a report that leaves the team
			  --scan-mib <n>         stop after reading this much, uncompressed (default 16384)
			  --json                 the report as data

			Exit: 0; 2 when a line of the candidate did not load; 3 with --fail-on-new-refusals; 1 when it could not run.
			""";

	/** What no replay says - with every report, whatever it found. */
	static final List<String> NOT_SIMULATED = List.of(
			"The log is traffic under the old rules. A client refused at its hundredth request went away or retried; this runs"
					+ " the new rules over what clients did then, not over what they would do.",
			"Nothing a plugin does: no ban, no escalation, no presence pass, no ext: answer. Whether a challenged visitor would"
					+ " pass - or already held a pass, and would not be challenged - is in no log.",
			"Other nodes. A log is one node's, and so is a limit: replay each node's log.",
			"A candidate bots.conf. Visitor types are the ones the node recorded.",
			"Lines the node never wrote: a logging config that drops them under load, or - before 2.14.0 - a request a guard rule"
					+ " answered.");

	private static final Set<String> ONE = Set.of("--rules", "--days", "--from", "--to", "--home", "--baseline", "--lists",
			"--alignments", "--top", "--scan-mib");
	private static final Set<String> SEVERAL = Set.of("--log", "--assume", "--fail-on-new-refusals");
	private static final Set<String> FLAGS = Set.of("--hash-addresses", "--json");

	private GuardReplay() {
	}

	/** @return the exit status */
	public static int run(List<String> arguments, PrintStream out) {
		LabArgs args = new LabArgs(arguments, ONE, SEVERAL, FLAGS);
		String rulesFile = args.required("--rules");
		String rules = read(rulesFile);
		String baselineFile = args.one("--baseline", null);
		String baseline = (null == baselineFile) ? null : read(baselineFile);
		if (args.all("--log").isEmpty())
			throw new LabException("--log is required");
		String lists = args.one("--lists", null);
		if (null != lists && !"now".equals(lists))
			throw new LabException("--lists takes 'now' - the lists of then are in no log");
		int alignments = args.number("--alignments", DEFAULT_ALIGNMENTS, 1, 20);
		int top = args.number("--top", DEFAULT_TOP, 0, 10_000);

		LabHome home = openHome(args);
		for (String type : args.all("--fail-on-new-refusals"))
			if (!org.frontcache.bots.VisitorTypes.active().isKnown(type))
				throw new LabException("--fail-on-new-refusals '" + type + "' is no visitor type of this home");
		LabLog log = LabLog.of(args, args.all("--log"));
		LabRules.Assumptions assumptions = new LabRules.Assumptions(args.all("--assume"));
		Replayer replayer = new Replayer(home, rules, baseline, assumptions, alignments, null != lists);

		ArrivalOrder arrivals = new ArrivalOrder(replayer::accept);
		log.read(budget(args), arrivals::add);
		arrivals.end();

		ReplayReport report = report(rulesFile, baselineFile, home, assumptions, replayer, log, arrivals.outOfOrder(), top,
				args.has("--hash-addresses"), null != lists);
		if (args.has("--json"))
			out.println(json(report));
		else
			ReplayText.write(report, out);

		if (!report.refusedLines().isEmpty())
			return REFUSED_RULE;
		for (String type : args.all("--fail-on-new-refusals"))
			if (replayer.newlyRefuses(type))
				return NEW_REFUSALS;
		return OK;
	}

	static LabHome openHome(LabArgs args) {
		if (null != FrontCacheEngine.existingInstance())
			throw new LabException("a Frontcache engine runs in this process - a replay would count in its limits");
		String home = args.one("--home", System.getProperty(org.frontcache.FCConfig.FRONT_CACHE_HOME_SYSTEM_KEY,
				System.getenv(org.frontcache.FCConfig.FRONT_CACHE_HOME_ENVIRONMENT_KEY)));
		if (null == home)
			throw new LabException("--home is required - no FRONTCACHE_HOME is set");
		return LabHome.use(new File(home));
	}

	static RequestLogReader.Budget budget(LabArgs args) {
		return new RequestLogReader.Budget(args.number("--scan-mib", LabLog.DEFAULT_SCAN_MIB, 1, Integer.MAX_VALUE) * 1024L * 1024L);
	}

	static UnaryOperator<String> addresses(boolean hashed) {
		return hashed ? address -> "-".equals(address) ? address : ClientKeyHash.of(address) : address -> address;
	}

	private static String read(String file) {
		try {
			return Files.readString(new File(file).toPath(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new LabException("can't read " + file + ": " + e.getClass().getSimpleName());
		}
	}

	static String json(Object report) {
		try {
			return new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValueAsString(report);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static ReplayReport report(String rulesFile, String baselineFile, LabHome home, LabRules.Assumptions assumptions,
			Replayer replayer, LabLog log, long outOfOrder, int top, boolean hashed, boolean listsNow) {
		LabLog.Summary read = log.summary();
		LabRules rules = replayer.rules();
		LabRules base = replayer.baselineRules();

		List<String> notes = new ArrayList<>(home.switches());
		notes.addAll(rules.warnings());
		for (String predicate : assumptions.unread())
			notes.add("--assume '" + predicate + "': no rule asks it");
		if (listsNow)
			notes.add("conf/lists/ is read as it is now - not as it was when these requests were made");
		if (1 < read.nodes().size())
			notes.add("these lines name " + read.nodes().size() + " nodes (" + String.join(", ", read.nodes())
					+ ") - a limit is a node's, so replay each node's log on its own");
		if (0 < read.maybeNotGuarded())
			notes.add(read.maybeNotGuarded() + " includes are from before 2.18.0, whose log does not say which of them the guard"
					+ " saw - a rule that matches includes may have matched fewer on the node");
		if (!home.signsPasses() && rules.rules().stream().anyMatch(r -> GuardAction.Type.CHALLENGE == r.rule.getAction().getType()))
			notes.add(org.frontcache.core.EvidenceCookies.SECRET_PROPERTY + " is not set in this home, so no pass can be signed: a"
					+ " challenge rule acts as its else, or as a dry run - here as on the node");

		UnaryOperator<String> address = addresses(hashed);
		return new ReplayReport(ReplayReport.VERSION, NAME, rulesFile, baselineFile, home.directory().getPath(),
				refusals(rules), (null == base) ? List.of() : refusals(base), Map.copyOf(assumptions.answers()), notes, read,
				outOfOrder, replayer.ruleReports(), (null == baselineFile) ? "the log" : baselineFile,
				replayer.newlyRefused(top, address), replayer.noLongerRefused(top, address), replayer.windows(),
				replayer.goneRules(), replayer.guardColumn(), replayer.answersNotInTheLog(), NOT_SIMULATED);
	}

	private static List<ReplayReport.Refusal> refusals(LabRules rules) {
		return rules.refused().stream().map(r -> new ReplayReport.Refusal(r.line(), r.reason())).toList();
	}
}
