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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.frontcache.core.EvidenceCookies;
import org.frontcache.guard.GuardClockAccess;
import org.junit.Rule;
import org.junit.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** {@code guard-replay} over hand-written logs whose answers are known. */
public class GuardReplayTest {

	@Rule
	public LabTestHome home = new LabTestHome();

	private int exit;

	private String text(LogBuilder log, String rules, String... more) throws IOException {
		File rulesFile = home.write(new File(home.getRoot(), "candidate.conf"), rules);
		File logFile = home.write(new File(home.getRoot(), "logs/frontcache-requests.log"), log.toString());
		List<String> args = new ArrayList<>(List.of("--rules", rulesFile.getPath(), "--log", logFile.getPath(), "--home",
				home.home.getPath()));
		args.addAll(Arrays.asList(more));
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		exit = GuardReplay.run(args, new PrintStream(out, true, StandardCharsets.UTF_8));
		return out.toString(StandardCharsets.UTF_8);
	}

	private JsonNode replay(LogBuilder log, String rules, String... more) throws IOException {
		List<String> args = new ArrayList<>(Arrays.asList(more));
		args.add("--json");
		JsonNode report = new ObjectMapper().readTree(text(log, rules, args.toArray(new String[0])));
		JsonNode read = report.get("log");
		assertEquals("every line read is accounted for", read.get("linesRead").asLong(), read.get("unreadable").asLong()
				+ read.get("outsideDays").asLong() + read.get("notGuarded").asLong() + read.get("used").asLong());
		return report;
	}

	private static JsonNode rule(JsonNode report, String name) {
		for (JsonNode rule : report.get("rules"))
			if (name.equals(rule.get("name").asText()))
				return rule;
		throw new AssertionError("no rule " + name + " in " + report.get("rules"));
	}

	private static long matched(JsonNode report, String rule) {
		return rule(report, rule).get("matched").asLong();
	}

	// ---- what a rule would have done --------------------------------------------------------------------------------

	@Test
	public void whatWasServedAndWouldBeRefusedIsNamedByVisitorType() throws IOException {
		LogBuilder log = new LogBuilder();
		for (int i = 0; i < 3; i++)
			log.at(i * 1000).address("203.0.113.1").agent("python-requests/2.31").add();
		log.at(4000).address("66.249.66.1").visitor("bot-whitelisted", "bot", "googlebot").agent("Googlebot").add();
		log.at(5000).path("/other").add();
		log.at(6000).address("203.0.113.9").refused("old", "rejected", 403).add();
		log.at(7000).path("/other").address("203.0.113.9").refused("old", "rejected", 403).add();

		JsonNode report = replay(log, "scraper | uri~^/search | reject:429\n");
		assertEquals(0, exit);
		assertEquals(5, matched(report, "scraper"));
		assertEquals(3, rule(report, "scraper").get("clients").asLong());
		assertEquals(4, rule(report, "scraper").get("had").get("served").asLong());
		assertEquals(1, rule(report, "scraper").get("had").get("rejected").asLong());

		JsonNode newly = report.get("newlyRefused");
		assertEquals(4, newly.get("requests").asLong());
		assertEquals(2, newly.get("clients").asLong());
		assertEquals(3, newly.get("byVisitorType").get("guest").get("requests").asLong());
		assertEquals(1, newly.get("byVisitorType").get("bot-whitelisted").get("byRule").get("googlebot").asLong());
		JsonNode top = newly.get("topClients").get(0);
		assertEquals("203.0.113.1", top.get("client").asText());
		assertEquals("python-requests/2.31", top.get("userAgent").asText());
		assertEquals("id-1", top.get("firstRequestId").asText());
		assertEquals("id-3", top.get("lastRequestId").asText());

		assertEquals("refused under the old rule, and by none of these", 1, report.get("noLongerRefused").get("requests").asLong());
		assertEquals("old", report.get("goneRules").get(0).asText());
		assertEquals("resolved", report.get("log").get("address").asText());
	}

	@Test
	public void aDryRunMatchesAndRefusesNothing() throws IOException {
		JsonNode report = replay(new LogBuilder().at(0).add(), "scraper | uri~^/search | reject:429 | dry-run\n");
		assertEquals(1, matched(report, "scraper"));
		assertEquals(0, report.get("newlyRefused").get("requests").asLong());
	}

	@Test
	public void aRateCountsOnTheLogsClockAndReportsTheRangeOverItsWindowsStarts() throws IOException {
		LogBuilder log = new LogBuilder();
		// 11 requests in 5 s, one every half second: over a limit of 10 only in a window that holds them all
		for (int i = 0; i <= 10; i++)
			log.at(i * 500).add();
		// and a client that is over in any window
		for (int i = 0; i < 100; i++)
			log.at(i * 100).address("203.0.113.2").add();

		JsonNode report = replay(log, "search | uri~^/search ; rate:10/10s | reject:429\n");
		JsonNode windows = report.get("windows");
		assertEquals(3, windows.get("alignments").asInt());
		assertEquals("search", windows.get("clientsOver").get(0).get("rule").asText());
		assertEquals(1, windows.get("clientsOver").get(0).get("min").asLong());
		assertEquals(2, windows.get("clientsOver").get(0).get("max").asLong());
		assertTrue(windows.get("newlyRefused").get("min").asLong() < windows.get("newlyRefused").get("max").asLong());

		GuardClockAccess.reset();
		assertTrue(replay(log, "search | uri~^/search ; rate:10/10s | reject:429\n", "--alignments", "1").get("windows").isNull());
	}

	@Test
	public void everyWindowIsShiftedByItsShare() {
		long[] windows = { 10_000, 60_000, 600_000 };
		for (int n : new int[] { 2, 3, 5 })
			for (long window : windows) {
				Set<Long> phases = new HashSet<>();
				for (int i = 0; i < n; i++) {
					long phase = Math.floorMod(Replayer.shift(windows, i, n), window);
					phases.add(phase);
					assertTrue("window " + window + ", start " + i + " of " + n + ": " + phase,
							Math.abs(phase - window * i / n) <= window / 5 || 0 == i);
				}
				assertEquals(n, phases.size());
			}
	}

	/** count-if=: counted by the answer, once it was sent - so a request that arrived before it is not refused by it. */
	@Test
	public void aDeferredCountIsAddedWhenTheAnswerWas() throws IOException {
		LogBuilder log = new LogBuilder();
		log.at(0).status(404).runtime(2000).add();
		log.at(1000).status(200).add();  // the 404 is still being served
		log.at(3000).status(200).add();  // over
		log.at(4000).address("203.0.113.2").status(200).add();
		log.at(5000).address("203.0.113.2").status(200).add();

		JsonNode report = replay(log, "probe | uri~^/ ; rate:1/10m count-if=status:404 | reject:429\n", "--alignments", "1");
		assertEquals(1, matched(report, "probe"));
		assertEquals("id-3", report.get("newlyRefused").get("topClients").get(0).get("firstRequestId").asText());
	}

	@Test
	public void aMissIsADynamicLineOfACacheableRequestAndIsSaidToBeApproximate() throws IOException {
		LogBuilder log = new LogBuilder();
		log.at(0).cached("cacheable from-cache").add();
		log.at(1000).cached("direct dynamic").add();
		log.at(2000).add();
		log.at(3000).add();

		JsonNode report = replay(log, "misses | uri~^/ ; rate:1/10m count-if=miss | reject:429\n", "--alignments", "1");
		assertEquals("the miss at 2 s, then the request at 3 s", 1, matched(report, "misses"));
		assertTrue(rule(report, "misses").get("approximate").asText().contains("upper bound"));
	}

	@Test
	public void originTimeIsTheRuntimeOfWhatWentToTheOrigin() throws IOException {
		LogBuilder log = new LogBuilder();
		log.at(0).runtime(600).add();
		log.at(1000).runtime(900).cached("cacheable from-cache").add();
		log.at(2000).runtime(600).add();
		log.at(3000).runtime(5).add(); // 1.2 s spent: over
		JsonNode report = replay(log, "cost | uri~^/ ; rate:1s/10m cost=origin-time | reject:429\n", "--alignments", "1");
		assertEquals(1, matched(report, "cost"));
	}

	/** What the node refused was never answered by the origin: nothing is invented for a count to read. */
	@Test
	public void aRequestTheNodeRefusedHasNoAnswerToCount() throws IOException {
		LogBuilder log = new LogBuilder();
		log.at(0).refused("old", "rejected", 404).add();
		log.at(1000).add();
		JsonNode report = replay(log, "probe | uri~^/ ; rate:1/10m count-if=status:404 | reject:429\n", "--alignments", "1");
		assertEquals(0, matched(report, "probe"));
		assertEquals(1, report.get("answersNotInTheLog").asLong());
	}

	@Test
	public void scoresMarksAndAScoreWindowAreComputed() throws IOException {
		LogBuilder log = new LogBuilder();
		for (int i = 0; i < 3; i++)
			log.at(i * 100).agent("curl/8").guard("curl:scored,seen:marked").add();
		log.at(1000).agent("Mozilla/5.0").add();
		JsonNode report = replay(log, """
				seen  | uri~^/search | mark
				curl  | ua-contains:curl/ | score odd +2
				path  | uri~^/search | score odd +1
				pair  | score:odd>=3 | reject:403 | dry-run
				heavy | uri~^/search ; rate:7/1m cost=score:odd | reject:429
				""", "--alignments", "1");
		assertEquals(4, matched(report, "seen"));
		assertEquals(3, matched(report, "curl"));
		assertEquals(4, matched(report, "path"));
		assertEquals(3, matched(report, "pair"));
		assertEquals("3 + 3 + 3 > 7 on the third, and the client stays over", 2, matched(report, "heavy"));
	}

	@Test
	public void holdsAreAddedUp() throws IOException {
		LogBuilder log = new LogBuilder();
		for (int i = 0; i < 4; i++)
			log.at(i * 10).add();
		JsonNode report = replay(log, "slow | uri~^/search | delay:2s\n");
		assertEquals(4, rule(report, "slow").get("held").asLong());
		assertEquals(8000, rule(report, "slow").get("heldMillis").asLong());
		assertEquals(0, report.get("newlyRefused").get("requests").asLong());

		GuardClockAccess.reset();
		// one a second: the first at once, then 1, 2 s of wait, and the fourth past max-wait
		JsonNode pace = replay(log, "pace | uri~^/search | pace:1/1s burst=0 max-wait=2s else reject:429\n");
		assertEquals(3, matched(pace, "pace"));
		assertEquals(2, rule(pace, "pace").get("held").asLong());
		assertEquals(1, pace.get("newlyRefused").get("requests").asLong());
	}

	@Test
	public void aChallengeIsCountedAndNothingAfterItAssumed() throws IOException {
		LogBuilder log = new LogBuilder().at(0).add().at(1).method("POST").add().at(2).type("include").add();
		JsonNode report = replay(log, "gate | uri~^/search | challenge pow\n");
		assertEquals("an include is never challenged", 2, matched(report, "gate"));
		assertEquals(1, report.get("newlyRefused").get("as").get("challenged").asLong());
		assertEquals("a POST cannot be redirected", 1, report.get("newlyRefused").get("as").get("rejected").asLong());

		GuardClockAccess.reset();
		home.set(EvidenceCookies.SECRET_PROPERTY, "");
		report = replay(log, "gate | uri~^/search | challenge pow\n");
		assertEquals("a node that can sign no pass challenges nobody", 0, report.get("newlyRefused").get("requests").asLong());
		assertTrue(report.get("notes").toString().contains(EvidenceCookies.SECRET_PROPERTY));
	}

	// ---- undecided ----------------------------------------------------------------------------------------------------

	@Test
	public void whatTheLogDoesNotHoldIsUndecidedAndNamed() throws IOException {
		LogBuilder log = new LogBuilder().at(0).add().at(1000).path("/other").add();
		JsonNode report = replay(log, """
				member  | !cookie:session ; uri~^/search | reject:403
				keyed   | uri~^/search ; rate:1/1m key=header:X-Api-Key | reject:429
				paced   | uri~^/search | pace:1/1s key=cookie:sid
				below   | uri~^/ | reject:410
				""");
		assertEquals(0, matched(report, "member"));
		assertEquals("the other request is decided: its path is not this rule's", 1, rule(report, "member").get("undecided").asLong());
		assertEquals(1, rule(report, "member").get("undecidedOn").get("!cookie:session").asLong());
		assertEquals(1, rule(report, "keyed").get("undecidedOn").get("key=header:X-Api-Key").asLong());
		assertEquals(1, rule(report, "paced").get("undecidedOn").get("key=cookie:sid").asLong());
		assertEquals("skipped as the engine skips it: the rules below see the request", 2, matched(report, "below"));
	}

	@Test
	public void aMatchBelowAnUndecidedAllowIsSaidToBe() throws IOException {
		LogBuilder log = new LogBuilder().at(0).add().at(1000).path("/other").add();
		JsonNode report = replay(log, "member | uri~^/search ; cookie:session | allow\nall | uri~^/ | reject:403\n");
		assertEquals(2, matched(report, "all"));
		assertEquals(1, rule(report, "all").get("belowUndecidedAllow").asLong());
	}

	@Test
	public void anAssumptionAnswersWhatTheLogCannotAndNothingElse() throws IOException {
		LogBuilder log = new LogBuilder().at(0).add();
		String rules = "gate | !cookie-hmac:fc_human ; uri~^/search | challenge presence\n";
		assertEquals(1, matched(replay(log, rules, "--assume", "cookie-hmac:fc_human=false"), "gate"));
		GuardClockAccess.reset();
		assertEquals(0, matched(replay(log, rules, "--assume", "!cookie-hmac:fc_human=false"), "gate"));
		GuardClockAccess.reset();
		JsonNode report = replay(log, "p | uri~^/other | reject:403\n", "--assume", "uri~^/other=true", "cookie:x=true");
		assertEquals("the log says: it is not", 0, matched(report, "p"));
		assertTrue(report.get("notes").toString(), report.get("notes").toString().contains("cookie:x"));
		assertTrue(report.get("assumed").get("cookie:x").asBoolean());
	}

	@Test
	public void aListIsReadAsItIsNowOnlyWhenAsked() throws IOException {
		LogBuilder log = new LogBuilder().at(0).address("203.0.113.7").add();
		String rules = "listed | client-ip:@lists/banned.txt | reject:403\n";
		assertEquals(1, rule(replay(log, rules), "listed").get("undecided").asLong());
		GuardClockAccess.reset();
		assertEquals(1, matched(replay(log, rules, "--lists", "now"), "listed"));
	}

	// ---- what is not replayed -------------------------------------------------------------------------------------------

	@Test
	public void whatTheGuardNeverSawIsLeftAlone() throws IOException {
		LogBuilder log = new LogBuilder();
		log.at(0).add();
		log.at(1).type("include").address("-").add();                            // resolved for its page
		log.at(2).type("include").address("203.0.113.1").add();                  // came back into the engine
		log.at(3).visitor("guest", "guest", "warmer").address("127.0.0.1").add(); // the cache warmer's
		log.raw("garbage");

		JsonNode report = replay(log, "all | uri~^/search | reject:403\n");
		assertEquals(2, report.get("log").get("notGuarded").asLong());
		assertEquals(1, report.get("log").get("unreadable").asLong());
		assertEquals(2, matched(report, "all"));
		assertEquals(1, rule(report, "all").get("ofIncludes").asLong());
		assertEquals(1, report.get("newlyRefused").get("requests").asLong());
		assertEquals(1, report.get("newlyRefused").get("includes").asLong());
	}

	@Test
	public void linesAreTakenInTheOrderTheirRequestsArrived() throws IOException {
		LogBuilder log = new LogBuilder();
		// the slow request is logged last and arrived first: it is not the one over the limit
		log.at(100).add();
		log.at(200).add();
		log.at(0).runtime(5000).add();
		JsonNode report = replay(log, "two | uri~^/ ; rate:2/10m | reject:429\n", "--alignments", "1");
		assertEquals("id-2", report.get("newlyRefused").get("topClients").get(0).get("firstRequestId").asText());
		assertEquals(0, report.get("outOfOrder").asLong());

		GuardClockAccess.reset();
		log = new LogBuilder().at(0).add().at(200_000).add().at(300_000).add().at(10_000).add();
		assertEquals("more than a minute late: where it stands, and counted", 1,
				replay(log, "two | uri~^/ ; rate:2/10m | reject:429\n").get("outOfOrder").asLong());
	}

	@Test
	public void onlyTheDaysAskedForAreReplayed() throws IOException {
		LogBuilder log = new LogBuilder();
		for (int day = 0; day < 4; day++)
			log.at(day * 86_400_000L).add();
		JsonNode report = replay(log, "all | uri~^/ | reject:403\n", "--days", "2");
		assertEquals(2, matched(report, "all"));
		assertEquals(2, report.get("log").get("outsideDays").asLong());
		assertEquals("2026-12-20", report.get("log").get("firstDay").asText());

		GuardClockAccess.reset();
		assertEquals(1, matched(replay(log, "all | uri~^/ | reject:403\n", "--from", "2026-12-19", "--to", "2026-12-19"), "all"));
	}

	@Test
	public void aDirectoryIsItsRequestLogsInOrderAndTheSameLogTwiceIsReadOnce() throws IOException {
		File logs = new File(home.getRoot(), "node-logs");
		home.write(new File(logs, "frontcache-requests.log"), new LogBuilder().at(86_400_000L).add().toString());
		home.write(new File(logs, "frontcache-requests-2026-12-18.log"), new LogBuilder().at(0).add().at(5).add().toString());
		home.write(new File(logs, "copy-frontcache-requests-2026-12-18.log"), new LogBuilder().at(0).add().at(5).add().toString());
		home.write(new File(logs, "frontcache-failed-requests.log"), new LogBuilder().at(0).add().toString());
		home.write(new File(logs, "error.log"), "x");
		File rules = home.write(new File(home.getRoot(), "r.conf"), "all | uri~^/ | reject:403\n");

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		GuardReplay.run(List.of("--rules", rules.getPath(), "--log", logs.getPath(), "--home", home.home.getPath(), "--json"),
				new PrintStream(out, true, StandardCharsets.UTF_8));
		JsonNode report = new ObjectMapper().readTree(out.toString(StandardCharsets.UTF_8));
		assertEquals(3, matched(report, "all"));
		assertEquals(2, report.get("log").get("files").size());
		assertEquals(1, report.get("log").get("skipped").size());
		assertEquals("2026-12-18", report.get("log").get("firstDay").asText());
		assertEquals("2026-12-19", report.get("log").get("lastDay").asText());
	}

	// ---- the file, the baseline, the exit status ---------------------------------------------------------------------------

	@Test
	public void aRefusedLineLeadsTheReportAndTheExitStatus() throws IOException {
		String text = text(new LogBuilder().at(0).add(), "# a comment\nbad | nonsense:x | reject:403\ngood | uri~^/ | reject:403\n");
		assertEquals(GuardReplay.REFUSED_RULE, exit);
		assertTrue(text, text.startsWith("rules: "));
		assertTrue(text, text.contains("1 refused:\n  line 2: "));
	}

	@Test
	public void aBaselineIsReplayedAndComparedWith() throws IOException {
		LogBuilder log = new LogBuilder().at(0).refused("whatever", "rejected", 403).add().at(1).path("/b").add();
		File old = home.write(new File(home.getRoot(), "old.conf"), "b | uri~^/b | reject:403\n");
		JsonNode report = replay(log, "a | uri~^/search | reject:403\n", "--baseline", old.getPath());
		assertEquals("served by the old file, whatever the node did", 1, report.get("newlyRefused").get("requests").asLong());
		assertEquals(1, report.get("noLongerRefused").get("requests").asLong());
		assertEquals(old.getPath(), report.get("comparedWith").asText());
	}

	@Test
	public void aPipelineCanRefuseAFileThatRefusesAVisitorType() throws IOException {
		LogBuilder log = new LogBuilder().at(0).visitor("bot-whitelisted", "bot", "googlebot").add();
		String rules = "all | uri~^/ | reject:403\n";
		text(log, rules, "--fail-on-new-refusals", "bot-whitelisted");
		assertEquals(GuardReplay.NEW_REFUSALS, exit);
		GuardClockAccess.reset();
		text(log, rules, "--fail-on-new-refusals", "bot");
		assertEquals("a type is its root too", GuardReplay.NEW_REFUSALS, exit);
		GuardClockAccess.reset();
		text(log, rules, "--fail-on-new-refusals", "guest");
		assertEquals(0, exit);
		GuardClockAccess.reset();
		assertThrows(LabException.class, () -> text(log, rules, "--fail-on-new-refusals", "robot"));
	}

	@Test
	public void theNodesOwnFileReproducesItsGuardColumn() throws IOException {
		LogBuilder log = new LogBuilder();
		log.at(0).guard("seen:marked,slow:dry-run").add();
		log.at(1).path("/x").refused("x", "rejected", 403).add();
		log.at(2).path("/y").guard("other:dry-run").add();
		JsonNode column = replay(log, "seen | uri~^/search | mark\nslow | uri~^/search | delay:1s | dry-run\nx | uri~^/x | reject:403\n")
				.get("guardColumn");
		assertEquals(3, column.get("compared").asLong());
		assertEquals(2, column.get("same").asLong());
	}

	// ---- the text ------------------------------------------------------------------------------------------------------------

	@Test
	public void theTextSaysWhatItReadAndWhatItCannotSay() throws IOException {
		LogBuilder log = new LogBuilder().at(0).agent("evil\u001b[2J").add();
		String text = text(log, "gate | cookie:a | reject:403\nall | uri~^/ | reject:403\n");
		assertTrue(text, text.contains("address: resolved - what the rules used"));
		assertTrue(text, text.contains("not in this log: cookies"));
		assertTrue(text, text.contains("gate: undecided on cookie:a 1"));
		assertTrue(text, text.contains("would newly refuse: 1 requests of 1 clients"));
		for (String line : GuardReplay.NOT_SIMULATED)
			assertTrue(text.contains(line));
		assertFalse("a user agent is a client's: no escape sequence of it reaches the terminal", text.contains("\u001b"));
	}

	/** docs/guard-replay-howto.md §5 is the report's own list, word for word - the reason the dry run stays the next step. */
	@Test
	public void theHowToSaysWhatEveryReportSays() throws IOException {
		String page = plain(java.nio.file.Files.readString(new File("../docs/guard-replay-howto.md").toPath()));
		for (String line : GuardReplay.NOT_SIMULATED)
			assertTrue(line, page.contains(plain(line)));
	}

	private static String plain(String text) {
		return text.replaceAll("[*`]", "").replaceAll("\\s+", " ");
	}

	@Test
	public void addressesAreHashedWhenAsked() throws IOException {
		String text = text(new LogBuilder().at(0).add(), "all | uri~^/ | reject:403\n", "--hash-addresses");
		assertFalse(text, text.contains("203.0.113.1"));
		assertTrue(text, text.contains("would newly refuse: 1 requests"));
	}

	/** It reads: no log, no list, no counter file - nothing under the home. */
	@Test
	public void nothingIsWrittenUnderTheHome() throws IOException {
		Set<String> before = tree(home.home);
		text(new LogBuilder().at(0).add(), "listed | client-ip:@lists/new.txt ; rate:1/1m | reject:403\n", "--lists", "now");
		assertEquals(before, tree(home.home));
	}

	private static Set<String> tree(File directory) throws IOException {
		try (var paths = java.nio.file.Files.walk(directory.toPath())) {
			Set<String> tree = new TreeSet<>();
			paths.forEach(path -> tree.add(path + " " + path.toFile().length()));
			return tree;
		}
	}

	@Test
	public void aCommandThatCannotRunSaysWhy() {
		for (String[] args : new String[][] { { "--log", "x" }, { "--rules", "/no/such/file", "--log", "x" }, { "--frobnicate" },
				{ "--rules" } })
			assertThrows(Arrays.toString(args), LabException.class, () -> GuardReplay.run(List.of(args), System.err));
		ByteArrayOutputStream err = new ByteArrayOutputStream();
		assertEquals(1, LabCommands.run(GuardReplay.NAME, List.of("--frobnicate"), System.err, new PrintStream(err)));
		assertTrue(err.toString(), err.toString().contains("unknown option --frobnicate"));
	}

	// ---- bounds ------------------------------------------------------------------------------------------------------------------

	@Test
	public void theClientsKeptAreTheBusiestAndTheReportSaysSo() {
		ClientTally tally = new ClientTally(10);
		LabHome lab = LabHome.use(home.home);
		for (int i = 0; i < 50; i++)
			for (int n = 0; n < (7 == i ? 20 : 1); n++)
				tally.add(new ReplayContext(org.frontcache.reqlog.RequestLogLine.newestFit(
						new LogBuilder().at(0).address("203.0.113." + i).add().toString().strip()), lab, false));
		assertTrue(tally.isApproximate());
		assertTrue(tally.count() >= 10);
		assertEquals("203.0.113.7", tally.top(1).get(0).address);
		assertEquals(20, tally.top(1).get(0).requests);
	}
}
