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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.frontcache.FCConfig;
import org.frontcache.core.TlsFingerprint;
import org.frontcache.guard.RulesCheck;
import org.frontcache.guard.lab.LabTestHome;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

/**
 * A config file checked with no node: with a home it is that node's answer, without one it is the lines alone - and then
 * <b>whatever only a node knows is said not to be checked</b>, never passed in silence.
 */
public class ConfigFileCheckTest {

	private static final File PAGE = new File("../docs/guard-grammar.md");

	/** decided by the line itself, whatever node it is for */
	private static final String DECIDED = "";

	/** example condition of docs/guard-grammar.md -> what notChecked says of it with no home */
	private static final Map<String, String> ASKS_A_NODE = new LinkedHashMap<>();
	static {
		ASKS_A_NODE.put("host:ip", DECIDED);
		ASKS_A_NODE.put("host~^static\\.", DECIDED);
		ASKS_A_NODE.put("uri~^/admin/", DECIDED);
		ASKS_A_NODE.put("query~[?&]debug=", DECIDED);
		ASKS_A_NODE.put("url~^https?://[^/]+/feed", DECIDED);
		ASKS_A_NODE.put("method:POST", DECIDED);
		ASKS_A_NODE.put("ua~(?i)python-requests", DECIDED);
		ASKS_A_NODE.put("ua-contains:curl/", DECIDED);
		ASKS_A_NODE.put("header:Sec-Fetch-Mode", "front-cache.tls-fingerprint.header");
		ASKS_A_NODE.put("cookie:JSESSIONID", DECIDED);
		ASKS_A_NODE.put("cookie-hmac:fc_pass", "front-cache.visitor.cookie-secret");
		ASKS_A_NODE.put("client-ip:10.0.0.0/8,192.0.2.7", DECIDED);
		ASKS_A_NODE.put("client-ip:@office.txt", "conf/office.txt");
		ASKS_A_NODE.put("client-ip:@lists/banned.txt", "conf/lists/banned.txt");
		ASKS_A_NODE.put("client-type:bot", DECIDED);
		ASKS_A_NODE.put("client-type:customer", "client-type:customer");
		ASKS_A_NODE.put("request-type:toplevel", DECIDED);
		ASKS_A_NODE.put("!edge-token", "front-cache.edge-token");
		ASKS_A_NODE.put("ext:geo:country=DE", "a plugin on the node answers ext:geo");
		ASKS_A_NODE.put("ja4:t12*", DECIDED);
		ASKS_A_NODE.put("ja4:@ja4-tools.txt", "conf/ja4-tools.txt");
		ASKS_A_NODE.put("ja4~^t12", DECIDED);
		ASKS_A_NODE.put("rate:100/10s", "front-cache.client-ip.trusted-proxies");
		ASKS_A_NODE.put("score:suspicion>=3", DECIDED);
	}

	@Rule
	public LabTestHome home = new LabTestHome();

	@Before
	public void rememberWhatACheckWithoutAHomeSets() {
		home.set(TlsFingerprint.HEADER_PROPERTY, "");
	}

	private RulesCheck withHome(ConfigFile file, String content) {
		return ConfigFileCheck.withHome(home.home).check(file, content);
	}

	private static RulesCheck withoutHome(ConfigFile file, String content) {
		return ConfigFileCheck.withoutHome(null).check(file, content);
	}

	/** A condition added to the parser fails here until somebody says whether a line with it can be judged off a node. */
	@Test
	public void everyConditionIsDecidedOrSaidNotToBe() throws Exception {
		String page = Files.readString(PAGE.toPath(), StandardCharsets.UTF_8);
		String section = page.substring(page.indexOf("\n## 2. "), page.indexOf("\n## 3. "));
		int forms = 0;
		for (String row : section.lines().filter(l -> l.startsWith("| `")).toList()) {
			String[] cells = row.split("(?<!\\\\)\\|");
			Matcher code = Pattern.compile("`([^`]*)`").matcher(cells[4]);
			assertTrue(row, code.find());
			String condition = code.group(1).replace("\\|", "|");
			String says = ASKS_A_NODE.get(condition);
			assertNotNull("decided by the line, or asked of a node? " + row, says);
			forms++;

			String rules = "feed | uri~^/ | score suspicion\nt | " + condition + " | reject:429\n";
			said(condition, says, withoutHome(ConfigFile.GUARD_RULES, rules));
			if ("both".equals(cells[3].trim()) && !condition.startsWith("client-ip:10."))
				said(condition, says, withoutHome(ConfigFile.BOTS, "t | " + condition + " | bot\n"));
		}
		assertEquals("every entry has its row", ASKS_A_NODE.size(), forms);
	}

	private static void said(String condition, String says, RulesCheck check) {
		assertEquals(condition, List.of(), check.errors());
		if (says.equals(DECIDED))
			assertEquals(condition, List.of(), check.notChecked());
		else
			assertTrue(condition + ": " + check.notChecked(), check.notChecked().stream().anyMatch(each -> each.contains(says)));
	}

	@Test
	public void aHomeDecidesWhatItKnows() {
		String rules = """
				ping    | uri~^/fc- | allow
				vip     | client-type:customer | allow
				office  | client-ip:@office.txt | allow
				direct  | !edge-token | reject:403 | dry-run
				human   | uri~^/buy ; !cookie-hmac:fc_pass | challenge pow else reject:403 | dry-run
				""";
		RulesCheck check = withHome(ConfigFile.GUARD_RULES, rules);
		assertEquals(List.of(), check.errors());
		assertEquals(5, check.rules().size());
		assertEquals("a plugin never runs here, and the types are another file's", List.of(
				"line 5: whether a plugin on the node runs the challenge pow",
				"client-type:customer: declared by the bots.conf of this home, and a later one may not"), check.notChecked());

		for (String refused : List.of("a | client-type:custommer | allow", "a | client-ip:@none.txt | allow",
				"a | uri~^/ | reject:403 @pages/none.html", "a | uri~^/x | redirect:302 https://www.example.com/")) {
			assertEquals(refused, 1, withHome(ConfigFile.GUARD_RULES, refused).errors().size());
			assertEquals(refused, 0, withoutHome(ConfigFile.GUARD_RULES, refused).errors().size());
		}
	}

	@Test
	public void aHomesProxiesDecideTheWarningAboutThem() {
		String rate = "ping | uri~^/fc- | allow\nt | rate:10/1m | reject:429\n";
		assertTrue(withHome(ConfigFile.GUARD_RULES, rate).warnings().toString().contains("trusted-proxies is empty"));
		assertEquals("nobody knows them here", List.of(), withoutHome(ConfigFile.GUARD_RULES, rate).warnings());
	}

	/** A bots.conf that drops a type is accepted, and the guard rule naming it is refused at a later load of another file. */
	@Test
	public void aTypeTheGuardRulesNameAndTheFileDropsIsSaid() throws Exception {
		home.conf("guard-rules.conf", "vip | client-type:customer | allow\n# x | client-type:other | allow\n");
		List<String> notChecked = withHome(ConfigFile.BOTS, "Googlebot\n").notChecked();
		assertEquals(notChecked.toString(), 1, notChecked.size());
		assertTrue(notChecked.get(0), notChecked.get(0).startsWith("client-type:customer: a guard rule names it"));
		assertEquals(List.of(), withHome(ConfigFile.BOTS, "@type customer like guest\n").notChecked());
	}

	/** A key that may only read may name any file of conf/ in a rule. It is told which lines are no addresses, not what they are. */
	@Test
	public void whatIsInAFileIsNeverSaid() throws Exception {
		home.conf("frontcache.properties", "front-cache.api-key=s3cret-of-the-node\n10.0.0.1\n");
		home.conf("lists/mixed.txt", "s3cret-in-a-list\n203.0.113.9\n");
		RulesCheck check = withHome(ConfigFile.GUARD_RULES, "ping | uri~^/fc- | allow\na | client-ip:@frontcache.properties | reject:403\n"
				+ "b | client-ip:@lists/mixed.txt | reject:403\nc | client-ip:@lists/none.txt | reject:403\nd | ja4:@frontcache.properties | reject:403\n");
		assertFalse(check.toString(), check.toString().contains("s3cret"));
		assertTrue("the rule with an address in the file loads", check.warnings().contains(
				"conf/frontcache.properties: 1 line cannot be used and is ignored (line 1)"));
		assertEquals("one that is refused does not", List.of(), withHome(ConfigFile.GUARD_RULES,
				"d | ja4:@frontcache.properties | reject:403\n").warnings());
		assertTrue(check.warnings().toString(), check.warnings().contains(
				"conf/lists/mixed.txt: 1 line cannot be used and is ignored (line 1)"));
		assertTrue(check.warnings().stream().anyMatch(w -> w.contains("conf/lists/none.txt") && w.contains("does not exist")));
		assertTrue(check.notChecked().stream().anyMatch(n -> n.startsWith("conf/lists/mixed.txt: read as it is now")));
	}

	@Test
	public void aSwitchedOffFileIsSaid() {
		try {
			FCConfig.setProperty("front-cache.guard-rules.enabled", "false");
			FCConfig.setProperty("front-cache.bots.rules.enabled", "false");
			assertTrue(withHome(ConfigFile.GUARD_RULES, "a | uri~^/a | allow").notChecked().toString().contains("loads none"));
			assertTrue(withHome(ConfigFile.BOTS, "Googlebot").notChecked().toString().contains("none of its rules"));
		} finally {
			// not through the home, which puts an unset property back as "": off, for every test after this one
			FCConfig.setProperty("front-cache.guard-rules.enabled", "true");
			FCConfig.setProperty("front-cache.bots.rules.enabled", "true");
		}
	}

	@Test
	public void moreBucketsThanANodeHoldsIsSaid() {
		home.set("front-cache.guard-rules.rate-limit.max-total-slots", "2048");
		String rules = "a | uri~^/a ; rate:1/1m | reject:429\nb | uri~^/b ; rate:1/1m | reject:429\n";
		assertFalse(withHome(ConfigFile.GUARD_RULES, rules).warnings().toString().contains("slots"));
		assertTrue(withHome(ConfigFile.GUARD_RULES, rules + "c | uri~^/c | pace:1/1s\n").warnings().toString()
				.contains("over the 2048 allowed"));
	}
}
