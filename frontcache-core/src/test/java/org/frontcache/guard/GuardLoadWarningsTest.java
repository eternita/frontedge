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
package org.frontcache.guard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import org.frontcache.core.RequestContext;
import org.frontcache.guard.lab.LabTestHome;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * What a load says at WARN is what a check of the same file returns, word for word - and a condition that backtracks holds
 * neither.
 */
public class GuardLoadWarningsTest {

	/** 40 characters, each of which belongs to any of three nested loops: the matcher never comes back */
	private static final String BACKTRACKS = "uri~^/((([a-z])+)+)+=$ | redirect:302 http://www.example.com/" + "a".repeat(40);

	@Rule
	public LabTestHome home = new LabTestHome();

	@Before
	public void redirectsHere() {
		home.set("front-cache.guard-rules.allowed-redirect-hosts", "www.example.com");
	}

	private static List<String> warned(Runnable load) {
		Logger logger = (Logger) LoggerFactory.getLogger(GuardRuleEngine.class);
		ListAppender<ILoggingEvent> captured = new ListAppender<>();
		captured.start();
		logger.addAppender(captured);
		try {
			load.run();
		} finally {
			logger.detachAppender(captured);
		}
		List<String> warnings = new ArrayList<>();
		for (ILoggingEvent event : captured.list)
			if (Level.WARN == event.getLevel())
				warnings.add(event.getFormattedMessage());
		return warnings;
	}

	/** A warning added to the load as a logger.warn of its own fails this: whoever writes the file would never see it. */
	@Test
	public void theLoadLogsExactlyWhatACheckReturns() throws Exception {
		String rules = """
				odd name  | header:X-Odd | reject:403
				by-ip     | host:ip ; !uri~^/fc-ping | redirect:301 https://${host}/
				fast      | rate:10/1m | reject:429
				slow      | uri~^/fc-metrics | pace:1/1s
				lane      | uri~^/hystrix | delay:2s
				signal    | !header:User-Agent | score bot +2
				honeypot  | uri~^/no-crawl/ | reject:404 @pages/trap.html | trap
				all       | uri~^/front | reject:403
				""";
		home.conf("pages/trap.html", "<html><img src=\"/logo.png\">${nothing}</html>");
		home.conf("guard-rules.conf", rules);

		GuardRuleEngine[] engine = new GuardRuleEngine[1];
		List<String> logged = warned(() -> engine[0] = new GuardRuleEngine(4096));
		assertEquals(logged, engine[0].check(rules).warnings());

		String all = String.join("\n", logged);
		for (String said : List.of("'odd name' is written as 'odd_name'", "'slow' would pace", "'lane' would delay",
				"'all' would reject:403", "trusted-proxies is empty", "Guard score 'bot'", "'honeypot' is a trap", "/logo.png", "${nothing}"))
			assertTrue(said + " in " + all, all.contains(said));
		assertEquals("a check says it again and logs nothing", List.of(), warned(() -> engine[0].check(rules)));
	}

	@Test
	public void aConditionThatBacktracksIsOneRefusedLineInTime() {
		GuardRuleEngine engine = new GuardRuleEngine(4096);
		long started = System.nanoTime();
		RulesCheck check = engine.check("ok | uri~^/fc- | allow\n"
				+ "bad | " + BACKTRACKS + "\nfine | uri~^/x | reject:403\n");
		long millis = (System.nanoTime() - started) / 1_000_000;
		assertEquals(check.errors().toString(), 1, check.errors().size());
		assertTrue(check.errors().get(0), check.errors().get(0).startsWith("line 2: its condition did not finish on a 41-character probe"));
		assertEquals(2, check.rules().size());
		assertTrue(millis + " ms", 3 * GuardProbe.LIMIT_MILLIS > millis);
	}

	/** What an operator wrote is not dropped at a start for being slow: the node comes up, runs it, and says so. */
	@Test
	public void aLoadKeepsTheRuleAndSaysSo() throws Exception {
		home.conf("guard-rules.conf", "bad | " + BACKTRACKS + "\n");
		GuardRuleEngine[] engine = new GuardRuleEngine[1];
		List<String> logged = warned(() -> engine[0] = new GuardRuleEngine(4096));
		assertTrue(engine[0].getRules().stream().anyMatch(rule -> "bad".equals(rule.getName())));
		assertTrue(logged.toString(), logged.stream().anyMatch(w -> w.startsWith("Guard rule 'bad': its condition did not finish")));
		assertEquals(List.of(), engine[0].getLoadProblems());
	}

	@Test
	public void aProbeOfAManagementPathHasTheSameDeadline() {
		RulesCheck check = new GuardRuleEngine(4096).check("bad | url~^http://((([a-z0-9.:/-])+)+)+=$ | reject:403\nfine | uri~^/x | reject:403\n");
		assertEquals(check.toString(), 1, check.errors().size());
		assertTrue(check.errors().get(0), check.errors().get(0).startsWith("line 1: its condition did not finish"));
		assertEquals(1, check.rules().size());
	}

	/** Each costs half a second: a file of thousands is not half an hour of this thread. */
	@Test
	public void afterAFewNoMoreAreProbed() {
		StringBuilder rules = new StringBuilder();
		for (int i = 0; i < 40; i++)
			rules.append("bad").append(i).append(" | ").append(BACKTRACKS).append("\n");
		long started = System.nanoTime();
		RulesCheck check = new GuardRuleEngine(4096).check(rules.toString());
		assertEquals(GuardProbe.MAX_STALLED, check.errors().size());
		assertTrue(check.notChecked().toString(), check.notChecked().toString().contains("the rules below the first " + GuardProbe.MAX_STALLED));
		assertTrue((GuardProbe.MAX_STALLED + 2) * GuardProbe.LIMIT_MILLIS > (System.nanoTime() - started) / 1_000_000);
	}

	@Test
	public void aRequestIsMatchedOnItsOwnText() {
		String text = "/a";
		assertSame(text, GuardProbe.subject(new RequestContext(), text));
		assertTrue(GuardProbe.subject(GuardRuleEngine.probeContext("http://127.0.0.1/a"), text) != (CharSequence) text);
	}

	/** An operator's half-written list must not reach the live rules because somebody checked a file naming it. */
	@Test
	public void aCheckPublishesNoList() throws Exception {
		home.conf("guard-rules.conf", "listed | client-ip:@lists/banned.txt | reject:403\n");
		GuardRuleEngine engine = new GuardRuleEngine(4096);
		GuardPredicate live = engine.getRules().get(2).getPredicates().get(0);
		assertTrue(live.namesAddress("203.0.113.7"));

		home.conf("lists/banned.txt", "198.51.100.1\n198.51.100.2\n");
		assertEquals(List.of(), engine.check("listed | client-ip:@lists/banned.txt | reject:403\nping | uri~^/fc- | allow\n").errors());
		assertTrue("the live rule reads what it read", live.namesAddress("203.0.113.7"));
		engine.reload();
		assertTrue("a load publishes it", live.namesAddress("198.51.100.1"));
	}

	@Test
	public void unreadScoresAreAFunctionOfTheRules() {
		GuardRuleParser parser = new GuardRuleParser(null);
		List<GuardRule> rules = new ArrayList<>(List.of(parser.parse("a | uri~^/a | score bot")));
		List<String> warnings = new ArrayList<>();
		GuardLoadWarnings.unreadScores(rules, warnings);
		assertEquals(1, warnings.size());
		rules.add(parser.parse("b | score:bot>=1 | reject:403"));
		warnings.clear();
		GuardLoadWarnings.unreadScores(rules, warnings);
		assertEquals(List.of(), warnings);
		assertEquals(List.of(), new GuardRuleEngine(4096).loadWarnings(List.of(), new LinkedHashMap<>(), true));
	}
}
