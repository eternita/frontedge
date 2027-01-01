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
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.frontcache.guard.GuardClockAccess;
import org.frontcache.guard.GuardRuleParser;
import org.junit.Rule;
import org.junit.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** {@code guard-suggest}: the curve on logs whose answers are known - and held to what {@code guard-replay} says of a limit. */
public class GuardSuggestTest {

	@Rule
	public LabTestHome home = new LabTestHome();

	private File log(String name, LogBuilder log) throws IOException {
		return home.write(new File(home.getRoot(), name + "/frontcache-requests.log"), log.toString());
	}

	private String text(String... args) {
		List<String> all = new ArrayList<>(List.of("--home", home.home.getPath()));
		all.addAll(Arrays.asList(args));
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		assertEquals(0, GuardSuggest.run(all, new PrintStream(out, true, StandardCharsets.UTF_8)));
		return out.toString(StandardCharsets.UTF_8);
	}

	private JsonNode suggest(String... args) throws IOException {
		List<String> all = new ArrayList<>(Arrays.asList(args));
		all.add("--json");
		return new ObjectMapper().readTree(text(all.toArray(new String[0])));
	}

	/** 40 readers of 3 requests and one scraper of 200, in one minute; a crawler among the readers. */
	private static LogBuilder traffic() {
		LogBuilder log = new LogBuilder();
		for (int i = 0; i < 200; i++) {
			log.at(i * 250).address("198.51.100.1").agent("python-requests").add();
			if (i < 120)
				log.at(i * 250 + 1).address("203.0.113." + (i % 40))
						.visitor((0 == i % 40) ? "bot-whitelisted" : "guest", (0 == i % 40) ? "bot" : "guest", "r").add();
		}
		return log;
	}

	private static JsonNode row(JsonNode curve, long limit) {
		for (JsonNode row : curve.get("rows"))
			if (limit == row.get("limit").asLong())
				return row;
		throw new AssertionError("no row " + limit + " in " + curve.get("rows"));
	}

	@Test
	public void theCurveSaysWhoEachLimitWouldRefuse() throws IOException {
		String log = log("node", traffic()).getPath();
		JsonNode node = suggest("--log", log, "--match", "uri~^/search", "--window", "1h", "--alignments", "1").get("nodes").get(0);
		assertEquals(41, node.get("clients").asLong());
		assertEquals(320, node.get("matched").asLong());
		JsonNode curve = node.get("windows").get(0);
		assertEquals("at the limit nobody is over", 1, row(curve, 3).get("clientsOver").get("max").asLong());
		assertEquals(190, row(curve, 10).get("requestsRefused").get("max").asLong());
		assertEquals(1, row(curve, 10).get("byVisitorType").get("guest").asLong());
		assertEquals(3, curve.get("peaks").get("p50").asLong());
		assertEquals(200, curve.get("peaks").get("max").asLong());
		assertEquals("rows end where nobody is over", 300, curve.get("rows").get(curve.get("rows").size() - 1).get("limit").asLong());
	}

	/** One limiter's arithmetic, two implementations: the curve's row is what replaying that limit refuses. */
	@Test
	public void theCurveIsWhatReplayingTheLimitSays() throws IOException {
		File log = log("node", traffic());
		for (String[] counts : new String[][] { { "requests", "" }, { "miss", " count-if=miss" }, { "origin-time", " cost=origin-time" } }) {
			boolean time = "origin-time".equals(counts[0]);
			if (time) {
				LogBuilder slow = new LogBuilder();
				for (int i = 0; i < 60; i++)
					slow.at(i * 900).runtime(100 + i).address((0 == i % 3) ? "203.0.113.5" : "198.51.100.1").add();
				log = log("slow", slow);
			}
			for (String window : new String[] { "10s", "1m" }) {
				String limit = time ? "1s" : "5";
				JsonNode curve = suggest("--log", log.getPath(), "--match", "uri~^/search", "--counts", counts[0], "--window", window,
						"--limit", limit, "--alignments", "3").get("nodes").get(0).get("windows").get(0);
				JsonNode row = row(curve, time ? 1000 : 5);

				File rules = home.write(new File(home.getRoot(), "r.conf"),
						"r | uri~^/search ; rate:" + limit + "/" + window + counts[1] + " | reject:429\n");
				GuardClockAccess.reset();
				ByteArrayOutputStream out = new ByteArrayOutputStream();
				GuardReplay.run(List.of("--rules", rules.getPath(), "--log", log.getPath(), "--home", home.home.getPath(), "--json"),
						new PrintStream(out, true, StandardCharsets.UTF_8));
				JsonNode windows = new ObjectMapper().readTree(out.toString(StandardCharsets.UTF_8)).get("windows");
				String said = counts[0] + " per " + window;
				if (!"requests".equals(counts[0])) {
					// a refused request is not served, so on the node it adds nothing more: clients agree, requests may not
					assertEquals(said, windows.get("clientsOver").get(0).get("max"), row.get("clientsOver").get("max"));
					continue;
				}
				assertEquals(said, windows.get("newlyRefused").get("max"), row.get("requestsRefused").get("max"));
				assertEquals(said, windows.get("newlyRefused").get("min"), row.get("requestsRefused").get("min"));
				assertEquals(said, windows.get("clientsOver").get(0).get("min"), row.get("clientsOver").get("min"));
			}
		}
	}

	@Test
	public void itEndsInADryRunThatParsesAndSaysWhenTheLimitIsAGuess() throws IOException {
		String log = log("node", traffic()).getPath();
		String text = text("--log", log, "--match", "uri~^/search", "--window", "1m");
		assertTrue(text, text.contains("is a guess"));
		assertTrue(text, text.contains("clients over"));
		for (String line : text.split("\n"))
			if (line.startsWith("suggested | ")) {
				assertTrue(line, line.endsWith(" | dry-run"));
				assertTrue(new GuardRuleParser(java.util.Set.of()).parse(line).isDryRun());
			}

		JsonNode own = suggest("--log", log, "--match", "uri~^/search", "--window", "1m", "--limit", "45").get("nodes").get(0)
				.get("windows").get(0);
		assertEquals("suggested | uri~^/search ; rate:45/1m | reject:429 | dry-run", own.get("suggestion").get("rule").asText());
		assertEquals(false, own.get("suggestion").get("guessed").asBoolean());
		row(own, 45);
	}

	@Test
	public void theGuessIsWhereTheCurveFlattens() {
		assertEquals(120, guess(new long[][] { { 10, 412 }, { 30, 88 }, { 60, 31 }, { 120, 19 }, { 300, 7 } }));
		assertEquals("the same four clients, as far from everyone else as it goes", 10,
				guess(new long[][] { { 1, 151 }, { 2, 4 }, { 3, 4 }, { 5, 4 }, { 10, 4 }, { 20, 0 } }));
		assertEquals("nobody is ever over", 5, guess(new long[][] { { 5, 0 } }));
	}

	private static long guess(long[][] curve) {
		List<SuggestReport.Row> rows = new ArrayList<>();
		for (long[] row : curve)
			rows.add(new SuggestReport.Row(row[0], new ReplayReport.Range(row[1], row[1]), new ReplayReport.Range(0, 0), java.util.Map.of()));
		return GuardSuggest.guess(rows);
	}

	@Test
	public void whatNoLogHoldsIsRefusedWithTheReason() throws IOException {
		String log = log("node", traffic()).getPath();
		for (String match : new String[] { "cookie:session", "!cookie:session", "header:X", "client-ip:@lists/banned.txt", "ext:geo:x",
				"edge-token", "uri~^/ ; rate:5/1m", "score:odd>=2", "nonsense" }) {
			LabException refused = assertThrows(match, LabException.class, () -> text("--log", log, "--match", match));
			assertTrue(match, !refused.getMessage().isBlank());
		}
		assertThrows(LabException.class, () -> text("--log", log, "--match", "uri~^/", "--key", "header:X"));
		assertThrows("a stack is shared by everyone on one browser", LabException.class,
				() -> text("--log", log, "--match", "uri~^/", "--key", "ja4"));
		assertThrows(LabException.class, () -> text("--log", log, "--match", "uri~^/", "--limit", "5s"));
		text("--log", log, "--match", "client-ip:@lists/banned.txt", "--lists", "now");
	}

	@Test
	public void severalNodesAreReportedEachAndTheLargest() throws IOException {
		String busy = log("busy", traffic()).getPath();
		LogBuilder quiet = new LogBuilder();
		for (int i = 0; i < 20; i++)
			quiet.at(i * 100).address("203.0.113." + i).add();
		String calm = log("calm", quiet).getPath();
		JsonNode report = suggest("--log", calm, "--log", busy, "--match", "uri~^/search", "--window", "1h", "--alignments", "1");
		assertEquals(2, report.get("nodes").size());
		assertEquals(busy, report.get("largest").get(0).get("logs").get(0).asText());
	}

	@Test
	public void nothingMatchedIsSaid() throws IOException {
		String text = text("--log", log("node", traffic()).getPath(), "--match", "uri~^/nowhere");
		assertTrue(text, text.contains("nothing matched"));
		assertTrue(text, !text.contains("suggested |"));
	}

	@Test
	public void clientsPastTheMostTrackedAreCountedApart() {
		WindowCurve curve = new WindowCurve(new long[] { 1000 }, 1, new long[] { 1 }, 2);
		for (int i = 0; i < 5; i++)
			curve.add("c" + i, "guest", i, 1, i);
		assertEquals(2, curve.clients());
		assertEquals(3, curve.untracked());
	}
}
