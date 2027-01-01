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
package org.frontcache.tests.standalone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.frontcache.cli.FrontcacheCli;
import org.frontcache.guard.GuardRuleEntry;
import org.frontcache.io.ActionResponse;
import org.frontcache.tests.TestConfig;
import org.frontcache.tests.base.TestsBase;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * <b>Replay against the node</b> (2.18.0): the standalone node serves a scripted run of requests under a rules file, and
 * {@code guard-replay} runs the same file over that node's own request log. Every rule the log can decide matched as
 * often as the node's hit counter says, and the guard column it computes is the one the node wrote, line for line. That
 * the rule lab and the engine are one thing is what this holds.
 */
public class StandaloneRuleLabTests extends TestsBase {

	// windows of an hour, so the run is inside one; every rule asks for the run's own query parameter
	private static final String RULES = """
			lab-pass   | query~lab=[^&]*-pass$ | allow
			lab-mark   | query~lab= ; uri~^/common/html-pages/ | mark
			lab-tool   | query~lab= ; ua-contains:lab-tool | score lab +2
			lab-score  | query~lab= ; uri~^/common/static-read/ ; score:lab>=2 | reject:403
			lab-dry    | query~lab= ; uri~^/common/html-pages/ ; rate:2/1h key=prefix | reject:429 | dry-run
			lab-agent  | query~lab= ; uri~^/common/html-pages/ ; rate:3/1h key=ip-ua | reject:429
			lab-404    | query~lab= ; uri~^/common/rate-status/ ; rate:2/1h count-if=status:404 | reject:429
			lab-miss   | query~lab= ; uri~^/common/rate-miss/cached ; rate:2/1h count-if=miss | reject:429
			lab-window | query~lab= ; uri~^/common/score-window/ ; rate:5/1h cost=score:lab | reject:429
			lab-slow   | query~lab= ; uri~^/common/slow-dry/ | delay:200ms
			lab-away   | query~lab= ; uri~^/common/redirect/ | redirect:302 /common/html-pages/a.jsp
			lab-post   | query~lab= ; method:POST | reject:405
			lab-header | query~lab= ; header:X-Lab | reject:403
			""";

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private Path home;
	private Path guardRules;
	private byte[] guardRulesBefore;
	private final String run = UUID.randomUUID().toString();
	private int sent;

	@Before
	public void setUp() throws Exception {
		super.setUp();
		home = Path.of(System.getProperty(TestConfig.FRONTCACHE_TEST_PROJECT_DIR_KEY), "FRONTCACHE_HOME_STANDALONE");
		guardRules = home.resolve("conf/guard-rules.conf");
		guardRulesBefore = Files.readAllBytes(guardRules);
		install(RULES.getBytes(StandardCharsets.UTF_8));
	}

	@After
	public void tearDown() throws Exception {
		install(guardRulesBefore);
		super.tearDown();
	}

	/**
	 * By way of an empty file: the buckets of the file before are released once the new one is loaded, so until then both
	 * count against max-total-slots - and this home's own rules nearly fill it, so some of the new ones would be skipped.
	 */
	private void install(byte[] rules) throws Exception {
		for (byte[] content : new byte[][] { new byte[0], rules }) {
			Files.write(guardRules, content);
			frontcacheClientStandalone.call(Map.of("action", "reload-guard-rules"), ActionResponse.class);
		}
	}

	private int send(CloseableHttpClient client, String method, String path, String agent, String suffix, String... header)
			throws Exception {
		HttpUriRequestBase request = new HttpUriRequestBase(method, java.net.URI.create(
				TestConfig.FRONTCACHE_STANDALONE_TEST_BASE_URI_LOCALHOST + path + "?lab=" + run + "-" + sent++ + suffix));
		request.addHeader("User-Agent", agent);
		if (0 < header.length)
			request.addHeader(header[0], header[1]);
		try (ClassicHttpResponse response = client.executeOpen(null, request, null)) {
			EntityUtils.consume(response.getEntity());
			return response.getCode();
		}
	}

	@Test
	public void replayingTheNodesOwnLogGivesWhatTheNodeDid() throws Exception {
		// no retries: the client would wait out a 429's Retry-After, here up to an hour
		try (CloseableHttpClient client = HttpClients.custom().disableRedirectHandling().disableAutomaticRetries().build()) {
			for (int i = 0; i < 10; i++)
				send(client, "GET", "common/html-pages/a.jsp", (0 == i % 2) ? "one" : "two", "");
			for (int i = 0; i < 4; i++)
				send(client, "GET", "common/html-pages/a.jsp", "one", "-pass");
			for (int i = 0; i < 4; i++)
				send(client, "GET", "common/rate-status/missing.jsp", "one", "");
			for (int i = 0; i < 4; i++)
				send(client, "GET", "common/rate-miss/cached.jsp", "one", "");
			for (int i = 0; i < 4; i++)
				send(client, "GET", "common/score-window/a.jsp", (3 == i) ? "one" : "lab-tool", "");
			for (String agent : new String[] { "lab-tool", "one" })
				send(client, "GET", "common/static-read/a.txt", agent, "");
			send(client, "GET", "common/slow-dry/a.jsp", "one", "");
			assertEquals(302, send(client, "GET", "common/redirect/a.jsp", "one", ""));
			assertEquals(405, send(client, "POST", "common/methods/a.jsp", "one", ""));
			assertEquals(403, send(client, "GET", "common/static-read/a.txt", "one", "", "X-Lab", "1"));
			send(client, "GET", "common/deep-include/a.jsp", "one", "");
		}

		Map<String, Long> hits = new HashMap<>();
		for (GuardRuleEntry entry : frontcacheClientStandalone.getGuardRules())
			hits.put(entry.getName(), entry.getHits());

		for (String line : RULES.strip().split("\n"))
			assertTrue("the node runs " + line, hits.containsKey(line.substring(0, line.indexOf('|')).trim()));

		JsonNode report = replay();
		assertEquals(0, report.get("refusedLines").size());
		assertEquals(report.toString(), 0, report.get("log").get("unreadable").asLong());
		for (JsonNode rule : report.get("rules")) {
			String name = rule.get("name").asText();
			if (!name.startsWith("lab-"))
				continue;
			if ("lab-header".equals(name)) {
				assertTrue("a header is in no log", 0 < rule.get("undecided").asLong());
				assertEquals(0, rule.get("matched").asLong());
				assertEquals(1L, (long) hits.get(name));
				continue;
			}
			assertEquals("decided: " + rule, 0, rule.get("undecided").asLong());
			assertEquals("the node's hits of " + name, (long) hits.get(name), rule.get("matched").asLong());
			assertTrue("the run reaches " + name, 0 < rule.get("matched").asLong());
		}

		// where the header rule was asked and could not be, the lines are left out - the rest are the node's, every one
		JsonNode column = report.get("guardColumn");
		assertTrue(column.toString(), 15 < column.get("compared").asLong());
		assertEquals("the guard column, line for line", column.get("compared"), column.get("same"));
		assertEquals(1, report.get("noLongerRefused").get("requests").asLong()); // what lab-header refused
		assertEquals(report.get("newlyRefused").toString(), 0, report.get("newlyRefused").get("requests").asLong());
	}

	/** The run's lines, as a file of their own, replayed in a process of its own - as the command always is. */
	private JsonNode replay() throws Exception {
		File log = new File(home.toFile(), "logs/frontcache-requests.log");
		List<String> lines = new ArrayList<>();
		for (long deadline = System.currentTimeMillis() + 15_000; lines.stream().filter(l -> l.contains(" toplevel ")).count() < sent
				&& System.currentTimeMillis() < deadline; Thread.sleep(100)) {
			lines.clear();
			for (String line : Files.readAllLines(log.toPath(), StandardCharsets.UTF_8))
				if (line.contains(run))
					lines.add(line);
		}
		Path own = folder.newFile("frontcache-requests.log").toPath();
		Files.write(own, lines);
		Path rules = folder.newFile("rules.conf").toPath();
		Files.writeString(rules, RULES);

		File err = folder.newFile("err");
		Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp",
				System.getProperty("java.class.path"), FrontcacheCli.class.getName(), "guard-replay", "--rules", rules.toString(),
				"--log", own.toString(), "--home", home.toString(), "--alignments", "1", "--json").redirectError(err).start();
		byte[] out = process.getInputStream().readAllBytes();
		assertTrue(process.waitFor(60, TimeUnit.SECONDS));
		assertEquals(Files.readString(err.toPath()), 0, process.exitValue());
		return new ObjectMapper().readTree(out);
	}
}
