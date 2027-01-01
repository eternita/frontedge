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
package org.frontcache.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.frontcache.FCConfig;
import org.frontcache.FrontCacheEngine;
import org.frontcache.guard.GuardRule;
import org.frontcache.guard.GuardRuleEngine;
import org.frontcache.guard.lab.LabTestHome;
import org.frontcache.guard.ratelimit.GuardPaceRegistry;
import org.frontcache.guard.ratelimit.GuardRateLimiterRegistry;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * {@code set-config} and {@code validate-config} decide by one function. Two validators is the failure the action exists to
 * prevent, and it would show in no log: a file the check calls valid and the write refuses, or the reverse.
 */
public class SetConfigAgreesWithValidateConfigTest {

	private static final String BACKTRACKS = "a | uri~^/((([a-z])+)+)+=$ | redirect:302 http://www.example.com/" + "a".repeat(40) + "\n";

	@Rule
	public LabTestHome home = new LabTestHome();

	private Object previousEngine;
	private GuardRuleEngine rules;

	@Before
	public void anEngineRuns() throws Exception {
		FCConfig.setProperty(ConfigWriteAction.CONFIG_WRITE_PROPERTY, "true");
		home.set("front-cache.guard-rules.allowed-redirect-hosts", "www.example.com");
		home.conf("guard-rules.conf", "flood | uri~^/live ; rate:10/1m | reject:429\nslow | uri~^/live | pace:1/10s\n");
		rules = new GuardRuleEngine(4096);
		FrontCacheEngine engine = mock(FrontCacheEngine.class);
		when(engine.getGuardRuleEngine()).thenReturn(rules);
		previousEngine = engine(engine);
	}

	@After
	public void putBack() throws Exception {
		engine(previousEngine);
		FCConfig.setProperty(ConfigWriteAction.CONFIG_WRITE_PROPERTY, "true");
	}

	private static Object engine(Object engine) throws Exception {
		Field instance = FrontCacheEngine.class.getDeclaredField("instance");
		instance.setAccessible(true);
		Object previous = instance.get(null);
		instance.set(null, engine);
		return previous;
	}

	private static ValidateConfigActionResponse check(String file, String content) {
		return ConfigCheckAction.perform(file, content, true, "k");
	}

	/** Each file: valid, each kind of refused line, CRLF, empty. */
	private static Map<ConfigFile, List<String>> corpus() {
		Map<ConfigFile, List<String>> corpus = new LinkedHashMap<>();
		corpus.put(ConfigFile.GUARD_RULES, List.of(
				"# ours\nping | uri~^/fc- | allow\nlisted | client-ip:@lists/banned.txt | reject:403\n",
				"ping | uri~^/fc- | allow\r\nlisted | client-ip:@lists/banned.txt | reject:403\r\n",
				"a | uri- | allow\n", "a | uri~( | allow\n", "ok | uri~^/a | allow\n\nnot a rule\nb | client-type:nobody | allow\n",
				"a | uri~^/a | redirect:302 http://elsewhere.example.net/\n", "a | uri~^/p | reject:403 @pages/none.html\n",
				"a | client-ip:@none.txt | allow\n", "odd name, | uri~^/a | score bot\n",
				BACKTRACKS));
		corpus.put(ConfigFile.BOTS, List.of("Googlebot\n@type vip like guest\nv | cookie:vip | vip\n", "Googlebot\r\nbingbot\r\n",
				"x | ua~( | bot\n", "@type broken\n", "x | client-type:bot | bot\nGooglebot\ny | ua~x | nobody",
				"@type vip like guest\n@type vip like bot\n", "x | client-ip:10.0.0.0/8 | bot\n"));
		corpus.put(ConfigFile.DYNAMIC_URLS, List.of("^/a\n", "# x\r\n^/a\r\n", "^/a(\n^/b\n^/c["));
		corpus.put(ConfigFile.FALLBACKS, List.of("^/a a.html\n", "^/a\n", "^/a( a.html\n^/b b.html http://x/ more"));
		corpus.put(ConfigFile.RESILIENCE, List.of("a=b\n", "a=b\r\n", "a=\\u00zz\n"));
		return corpus;
	}

	@Test
	public void oneAnswerForOneContent() {
		int refused = 0;
		for (Map.Entry<ConfigFile, List<String>> each : corpus().entrySet()) {
			List<String> contents = new ArrayList<>(each.getValue());
			contents.add("");
			contents.add("# <fc-redacted>\n");
			for (String content : contents) {
				String said = each.getKey() + ": " + content;
				String id = each.getKey().getId();
				ValidateConfigActionResponse checked = check(id, content);
				SetConfigActionResponse written = ConfigWriteAction.perform(id, content, null, true, true, file -> List.of());

				assertEquals(said, ActionResponse.RESPONSE_STATUS_OK, checked.getResponseStatus());
				assertEquals(said, written.getValidationErrors(), checked.getValidationErrors());
				assertEquals(said, written.isApplied(), checked.isValid());
				assertEquals(said, checked.getValidationErrors().isEmpty(), checked.isValid());
				assertEquals(said, written.getFile(), checked.getFile());
				if (written.isApplied())
					assertTrue(said + written.getWarnings(), written.getWarnings().containsAll(checked.getWarnings()));
				refused += checked.isValid() ? 0 : 1;
			}
		}
		assertTrue("the corpus refuses something: " + refused, 15 < refused);
	}

	@Test
	public void theLoadsWarningsComeWithTheVerdict() {
		ValidateConfigActionResponse checked = check("guard-rules", "no-ua | !header:User-Agent | score bot +2\n");
		assertTrue(checked.isValid());
		assertEquals(1, checked.getWarnings().size());
		assertTrue(checked.getWarnings().get(0), checked.getWarnings().get(0).startsWith("Guard score 'bot' is added to"));
		assertEquals(Integer.valueOf(1), checked.getRules());
		assertNull("a file that holds no rules", check("fallbacks", "^/a a.html\n").getRules());
	}

	@Test
	public void whatIsNoVerdictIsNeverOne() throws Exception {
		List<ValidateConfigActionResponse> none = new ArrayList<>();
		none.add(ConfigCheckAction.perform("bots", "Googlebot\n", false, "none"));
		none.add(check("frontcache.properties", "a=b\n"));
		none.add(check(null, "a=b\n"));
		none.add(check("bots", null));
		engine(null);
		none.add(check("guard-rules", "x | uri~^/a | allow\n"));
		for (ValidateConfigActionResponse each : none) {
			assertEquals(ActionResponse.RESPONSE_STATUS_ERROR, each.getResponseStatus());
			assertFalse(each.isValid());
			assertFalse(each.getErrorDescription().isBlank());
		}
		assertFalse("as a ping is parsed", new ObjectMapper().readValue("{\"action\":\"ping\",\"responseStatus\":\"OK\"}",
				ValidateConfigActionResponse.class).isValid());
	}

	/** The second is answered at once, and the first one's answer is its own. */
	@Test
	public void oneCheckAtATime() throws Exception {
		List<ValidateConfigActionResponse> first = new ArrayList<>();
		Thread running = new Thread(() -> {
			ValidateConfigActionResponse answer;
			do
				answer = check("guard-rules", BACKTRACKS);
			while (null == answer.getRules()); // the other thread's was running
			first.add(answer);
		});
		running.start();
		String busy = null;
		while (running.isAlive() && null == busy)
			busy = check("bots", "Googlebot\n").getErrorDescription();
		running.join();
		assertTrue("" + busy, null != busy && busy.contains("already running"));
		assertFalse(first.get(0).isValid());
		assertTrue("and the lock is given back", check("bots", "Googlebot\n").isValid());
	}

	@Test
	public void aNodeWhoseFilesComeFromElsewhereStillChecks() {
		assertNull(check("bots", "Googlebot\n").getWriteRefusal());
		FCConfig.setProperty(ConfigWriteAction.CONFIG_WRITE_PROPERTY, "false");
		ValidateConfigActionResponse checked = check("bots", "Googlebot\n");
		assertTrue(checked.isValid());
		assertTrue(checked.getWriteRefusal(), checked.getWriteRefusal().contains("config-write=false"));
	}

	/** Nothing written, no rule swapped, no counter bound or moved. */
	@Test
	public void aCheckLeavesTheNodeAsItWas() throws Exception {
		List<GuardRule> live = rules.getRules();
		Object limiter = GuardRateLimiterRegistry.getLimiters().iterator().next();
		Map<String, Long> before = files();

		assertTrue(check("guard-rules", "flood | uri~^/ ; rate:99/10s | reject:429\nother | uri~^/b | pace:5/1s\n"
				+ "more | uri~^/c ; rate:1/1s | reject:429\n").isValid());
		assertTrue(check("bots", "@type other like bot\n").isValid());

		assertEquals(live, rules.getRules());
		for (GuardRule rule : live)
			assertEquals(rule.getName(), 0, rule.getHits());
		assertEquals(1, GuardRateLimiterRegistry.getLimiters().size());
		assertTrue(limiter == GuardRateLimiterRegistry.getLimiters().iterator().next());
		assertEquals(1, GuardPaceRegistry.getSchedules().size());
		assertEquals(before, files());
	}

	private Map<String, Long> files() throws Exception {
		Map<String, Long> files = new LinkedHashMap<>();
		try (Stream<java.nio.file.Path> paths = Files.walk(home.home.toPath())) {
			for (java.nio.file.Path path : paths.sorted().toList())
				files.put(path.toString(), path.toFile().isFile() ? new File(path.toString()).lastModified() : 0);
		}
		return files;
	}
}
