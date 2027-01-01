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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.frontcache.bots.VisitorTypes;
import org.frontcache.guard.GuardPredicate;
import org.frontcache.guard.GuardPredicateFactory;
import org.frontcache.guard.GuardPredicateFactory.Scope;
import org.frontcache.guard.PredicateUndecided;
import org.frontcache.guard.ratelimit.RateKey;
import org.frontcache.guard.ratelimit.RateLimitPredicate;
import org.frontcache.guard.ratelimit.RateLimitSpec;
import org.frontcache.reqlog.RequestLogLine;
import org.frontcache.reqlog.RequestLogLine.Layout;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

/**
 * <b>What a log does not hold is undecided - never false, never guessed.</b> The test the rule lab stands on: a predicate
 * answering "absent" about a header no line ever held turns every {@code !cookie:} rule into "matches everyone", with a
 * confident number beside it.
 *
 * <p>Every condition form the parser has - docs/guard-grammar.md's table, which {@code GuardGrammarDocTest} holds to the
 * parser - is asked, as written and negated, about four lines that hold different things, and must answer exactly where
 * {@link #UNDECIDED} says the line holds what it reads. A form added to the parser fails here until it has an entry:
 * say where in a log line its answer comes from.
 */
public class ReplayUndecidedTest {

	private static final File PAGE = new File("../docs/guard-grammar.md");

	private enum Line {
		/** everything a 2.18.0 line holds: a page that went through the cache */
		WHOLE,
		/** passed to the origin past the cache: the url column is the origin's */
		DIRECT,
		/** answered by a guard rule: a host, no scheme */
		REFUSED,
		/** before 2.13.0 */
		OLD
	}

	private static final Set<Line> NOWHERE = EnumSet.allOf(Line.class);
	private static final Set<Line> EVERYWHERE = EnumSet.noneOf(Line.class);

	/** example condition -> the lines it has no answer about */
	private static final Map<String, Set<Line>> UNDECIDED = new LinkedHashMap<>();
	static {
		UNDECIDED.put("host:ip", EnumSet.of(Line.DIRECT));
		UNDECIDED.put("host~^static\\.", EnumSet.of(Line.DIRECT));
		UNDECIDED.put("uri~^/admin/", EVERYWHERE);
		UNDECIDED.put("query~[?&]debug=", EVERYWHERE);
		UNDECIDED.put("url~^https?://[^/]+/feed", EnumSet.of(Line.DIRECT, Line.REFUSED));
		UNDECIDED.put("method:POST", EVERYWHERE);
		UNDECIDED.put("ua~(?i)python-requests", EVERYWHERE);
		UNDECIDED.put("ua-contains:curl/", EVERYWHERE);
		UNDECIDED.put("header:Sec-Fetch-Mode", NOWHERE);
		UNDECIDED.put("cookie:JSESSIONID", NOWHERE);
		UNDECIDED.put("cookie-hmac:fc_pass", NOWHERE);
		UNDECIDED.put("client-ip:10.0.0.0/8,192.0.2.7", EVERYWHERE);
		UNDECIDED.put("client-ip:@office.txt", EVERYWHERE);
		UNDECIDED.put("client-ip:@lists/banned.txt", NOWHERE);
		UNDECIDED.put("client-type:bot", EVERYWHERE);
		UNDECIDED.put("client-type:customer", EVERYWHERE);
		UNDECIDED.put("request-type:toplevel", EVERYWHERE);
		UNDECIDED.put("!edge-token", NOWHERE);
		UNDECIDED.put("ext:geo:country=DE", NOWHERE);
		UNDECIDED.put("ja4:t12*", EnumSet.of(Line.OLD));
		UNDECIDED.put("ja4:@ja4-tools.txt", EnumSet.of(Line.OLD));
		UNDECIDED.put("ja4~^t12", EnumSet.of(Line.OLD));
		UNDECIDED.put("rate:100/10s", EVERYWHERE);
		UNDECIDED.put("score:suspicion>=3", EVERYWHERE);
	}

	@Rule
	public LabTestHome home = new LabTestHome();

	private LabHome lab;

	@Before
	public void useHome() {
		lab = LabHome.use(home.home);
	}

	static RequestLogLine line(String disposition, String url, Layout layout) {
		String tail = switch (layout) {
			case V2_10 -> "";
			case V2_13 -> " \"guest\"";
			case V2_14 -> " \"guest\" \"-\"";
			case V2_16 -> " \"guest\" \"-\" \"" + LabTestHome.CHROME + "\"";
			case V2_18 -> " \"guest\" \"-\" \"" + LabTestHome.CHROME + "\" \"203.0.113.7\" 200";
		};
		RequestLogLine line = RequestLogLine.parse("2026-12-18T14:03:12,118-0600 id-1 example.com GET success toplevel " + disposition
				+ " 5 100 \"" + url + "\" \"203.0.113.7\" fc-1 guest \"default\" \"Mozilla/5.0\"" + tail, layout);
		assertNotNull(line);
		return line;
	}

	private ReplayContext request(Line kind) {
		return new ReplayContext(switch (kind) {
			case WHOLE -> line("cacheable dynamic", "https://www.example.com/a?b=c", Layout.V2_18);
			case DIRECT -> line("direct dynamic", "http://origin.internal:8080/a?b=c", Layout.V2_18);
			case REFUSED -> line("direct rejected", "www.example.com/a?b=c", Layout.V2_18);
			case OLD -> line("cacheable dynamic", "https://www.example.com/a?b=c", Layout.V2_10);
		}, lab, false);
	}

	private static boolean isAnswered(GuardPredicate predicate, ReplayContext request) {
		try {
			predicate.test(request);
			return true;
		} catch (PredicateUndecided e) {
			return false;
		}
	}

	private static GuardPredicate parse(String condition, Scope scope) {
		GuardPredicate predicate = GuardPredicateFactory.parse(condition, scope, VisitorTypes.active());
		if (predicate instanceof RateLimitPredicate rate) {
			RateLimitPredicate named = rate.named("t");
			named.bindLimiter();
			return named;
		}
		return predicate;
	}

	@Test
	public void everyConditionFormIsUndecidedWhereTheLineDoesNotHoldWhatItReads() throws Exception {
		int forms = 0;
		for (String row : table()) {
			String[] cells = row.split("(?<!\\\\)\\|");
			String condition = code(cells[4]);
			Set<Line> undecided = UNDECIDED.get(condition);
			assertNotNull("a condition form with no entry in UNDECIDED - say where in a log line its answer comes from: " + row,
					undecided);
			forms++;

			for (Scope scope : "both".equals(cells[3].trim()) ? Scope.values() : new Scope[] { Scope.GUARD })
				for (Line kind : Line.values()) {
					String said = condition + " in " + scope.getFile() + " about " + kind;
					assertEquals(said, !undecided.contains(kind), isAnswered(parse(condition, scope), request(kind)));
					if (condition.startsWith("rate:"))
						continue;
					String negated = condition.startsWith("!") ? condition.substring(1) : "!" + condition;
					assertEquals("negated: " + said, !undecided.contains(kind), isAnswered(parse(negated, scope), request(kind)));
				}
		}
		assertEquals("every entry has its row", UNDECIDED.size(), forms);
	}

	private static java.util.List<String> table() throws Exception {
		String page = Files.readString(PAGE.toPath(), StandardCharsets.UTF_8);
		String section = page.substring(page.indexOf("\n## 2. "), page.indexOf("\n## 3. "));
		return section.lines().filter(l -> l.startsWith("| `")).toList();
	}

	private static String code(String cell) {
		Matcher code = Pattern.compile("`([^`]*)`").matcher(cell);
		assertTrue(cell, code.find());
		return code.group(1).replace("\\|", "|");
	}

	// ---- what the forms take -------------------------------------------------------------------------------------

	@Test
	public void everyRateKeyAndOutcomeIsUndecidedWhereTheLineDoesNotHoldIt() {
		Map<String, Set<Line>> undecided = new LinkedHashMap<>();
		undecided.put("key=ip", EVERYWHERE);
		undecided.put("key=prefix", EVERYWHERE);
		undecided.put("key=ip-ua", EVERYWHERE);
		undecided.put("key=header:X-Api-Key", NOWHERE);
		undecided.put("key=cookie:sid", NOWHERE);
		undecided.put("key=ja4", EnumSet.of(Line.OLD));
		undecided.put("count-if=miss", EVERYWHERE);
		undecided.put("count-if=status:404", EnumSet.of(Line.OLD));
		undecided.put("cost=origin-time", EVERYWHERE);
		undecided.forEach((attribute, lines) -> {
			for (Line kind : Line.values())
				assertEquals(attribute + " about " + kind, !lines.contains(kind),
						isAnswered(parse("rate:" + (attribute.startsWith("cost=") ? "1s" : "5") + "/1m " + attribute, Scope.GUARD),
								request(kind)));
		});
	}

	@Test
	public void aFingerprintListIsALiveListToo() throws Exception {
		home.conf("lists/ja4.txt", "t13*\n");
		assertFalse(isAnswered(parse("ja4:@lists/ja4.txt", Scope.GUARD), request(Line.WHOLE)));
		RequestLogLine whole = request(Line.WHOLE).line();
		assertTrue(parse("ja4:@lists/ja4.txt", Scope.GUARD).test(new ReplayContext(whole, lab, true)));
	}

	@Test
	public void aListAsItIsNowIsReadOnlyWhenAskedFor() {
		RequestLogLine whole = request(Line.WHOLE).line();
		assertTrue(parse("client-ip:@lists/banned.txt", Scope.GUARD).test(new ReplayContext(whole, lab, true)));
	}

	// ---- an answer is the line's -----------------------------------------------------------------------------------

	@Test
	public void whatIsAnsweredIsWhatTheLineHolds() {
		ReplayContext whole = request(Line.WHOLE);
		for (String holds : new String[] { "host~^www\\.example\\.com$", "uri~^/a$", "query~^\\?b=c$",
				"url~^https://www\\.example\\.com/a\\?b=c$", "method:GET", "ua~^Mozilla", "client-ip:203.0.113.0/24", "client-type:guest",
				"!client-type:customer", "request-type:toplevel", "ja4:t13*", "!host:ip" })
			assertTrue(holds, parse(holds, Scope.GUARD).test(whole));
		assertEquals("203.0.113.0/24", RateKey.parse("prefix", "t").networkOf(whole));
		assertTrue(parse("host~^www\\.example\\.com$", Scope.GUARD).test(request(Line.REFUSED)));
	}

	@Test
	public void aPortInTheUrlIsNotTheHost() {
		ReplayContext request = new ReplayContext(line("cacheable dynamic", "http://127.0.0.1:9080/a", Layout.V2_18), lab, false);
		assertEquals("127.0.0.1", request.getFrontCacheHost());
		assertEquals(9080, request.getRequest().getServerPort());
		assertTrue(parse("host:ip", Scope.GUARD).test(request));
	}

	/** The header-derived column is what an older log has; one that is no address is not "no address". */
	@Test
	public void anOlderLogsAddressIsTheHeadersAndAListOfThemIsNone() {
		RequestLogLine old = request(Line.OLD).line();
		assertEquals("203.0.113.7", new ReplayContext(old, lab, false).getResolvedClientIP());
		RequestLogLine forwarded = RequestLogLine.parse("2026-12-18T14:03:12,118-0600 id-1 example.com GET success toplevel cacheable"
				+ " dynamic 5 100 \"https://www.example.com/a\" \"203.0.113.7, 10.0.0.1\" fc-1 guest \"default\" \"x\"", Layout.V2_10);
		assertFalse(isAnswered(parse("!client-ip:10.0.0.0/8", Scope.GUARD), new ReplayContext(forwarded, lab, false)));
	}

	@Test
	public void noFingerprintIsTheEnginesOwnNoValue() {
		RequestLogLine none = RequestLogLine.parse("2026-12-18T14:03:12,118-0600 id-1 example.com GET success toplevel cacheable"
				+ " dynamic 5 100 \"https://www.example.com/a\" \"203.0.113.7\" fc-1 guest \"default\" \"x\" \"guest\" \"-\" \"-\" \"-\" 200",
				Layout.V2_18);
		try {
			parse("!ja4:t12*", Scope.GUARD).test(new ReplayContext(none, lab, false));
			throw new AssertionError("answered");
		} catch (PredicateUndecided e) {
			assertEquals(PredicateUndecided.NO_VALUE, e);
		}
		assertFalse("none resolved: in no block, as on the node", parse("client-ip:203.0.113.0/24", Scope.GUARD)
				.test(new ReplayContext(none, lab, false)));
		assertEquals(RateLimitSpec.COUNTS_REQUESTS, RateLimitSpec.parse("5/1m", "t").countsId());
	}
}
