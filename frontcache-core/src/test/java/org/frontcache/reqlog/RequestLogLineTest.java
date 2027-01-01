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
package org.frontcache.reqlog;

import static org.frontcache.reqlog.RequestLoggerClientTypeRuleTest.context;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.frontcache.core.ClientIpResolver;
import org.frontcache.core.FCHeaders;
import org.frontcache.core.RequestContext;
import org.frontcache.core.TlsFingerprint.Resolved;
import org.frontcache.core.TlsFingerprint.State;
import org.frontcache.reqlog.RequestLogLine.Layout;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * The reader of the request log is the writer's twin: every kind of line {@link RequestLogger} writes is read back here,
 * field for field. A column added to the writer fails this test until {@link RequestLogLine} knows it - otherwise every
 * field to its right shifts, and a replay counts confidently by the wrong one.
 */
public class RequestLogLineTest {

	private static final String CHROME = "t13d1516h2_8daaf6152771_02713d6af862";
	private static final String AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64)";
	private static final String URL = "https://www.example-site.com/en/coins.htm?a=b c";
	private static final String ID = "1649b11f-8acf-4718-8e0b-abdcf7356212";

	/** real lines' shape, one per layout - what follows the user agent is all that differs */
	private static final String HEAD = "2026-09-21T09:14:02,118-0600 " + ID + " example.com GET success toplevel cacheable"
			+ " dynamic 12 50874 \"https://www.example.com/index.htm\" \"203.0.113.7, 10.0.0.1\" fc-1 bot \"Yahoo! Slurp\" ";
	private static final String[] TAILS = {
			"",
			" \"bot-whitelisted\"",
			" \"bot-whitelisted\" \"seen:marked,presence-gate:dry-run\"",
			" \"bot-whitelisted\" \"-\" \"" + CHROME + "\"",
			" \"bot-whitelisted\" \"-\" \"-\" \"2001:db8:0:0:0:0:0:1\" 404" };

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private Logger requestLog;
	private ListAppender<ILoggingEvent> appender;
	private Level previousLevel;

	@Before
	public void captureLog() {
		ClientIpResolver.install(new ClientIpResolver("", "X-Forwarded-For"));
		requestLog = (Logger) LoggerFactory.getLogger(RequestLogger.class);
		previousLevel = requestLog.getLevel();
		appender = new ListAppender<ILoggingEvent>();
		appender.start();
		requestLog.setLevel(Level.TRACE);
		requestLog.addAppender(appender);
	}

	@After
	public void releaseLog() {
		requestLog.detachAppender(appender);
		requestLog.setLevel(previousLevel);
		ClientIpResolver.install(null);
	}

	private RequestLogLine onlyLineReadBack() {
		assertEquals(1, appender.list.size());
		String line = appender.list.get(0).getFormattedMessage();
		appender.list.clear();
		RequestLogLine read = RequestLogLine.newestFit(line);
		assertNotNull(line, read);
		assertEquals("a line of this release is this release's layout: " + line, Layout.values()[Layout.values().length - 1],
				read.layout());
		return read;
	}

	private static RequestContext visitor() {
		RequestContext context = context("guest", "default", AGENT);
		context.setVisitorType("customer", "guest");
		context.setGuardSummary("seen:marked,presence-gate:dry-run");
		context.setTlsFingerprint(new Resolved(State.PRESENT, CHROME));
		return context;
	}

	private static void assertVisitor(RequestLogLine line) {
		assertEquals(ID, line.requestId());
		assertEquals("GET", line.method());
		assertEquals("203.0.113.7", line.clientIp());
		assertEquals("guest", line.clientType());
		assertEquals("default", line.clientTypeRule());
		assertEquals(AGENT, line.userAgent());
		assertEquals("customer", line.visitorType());
		assertEquals("seen:marked,presence-gate:dry-run", line.guard());
	}

	@Test
	public void aRequestLineIsReadBackFieldForField() {
		long before = System.currentTimeMillis();
		RequestContext context = visitor();
		context.put("rateLimitKey", "198.51.100.9"); // what the resolver memoizes - not the forged client IP
		RequestLogger.logRequest(URL, true, false, 12, 50874, 404, context);

		RequestLogLine line = onlyLineReadBack();
		assertVisitor(line);
		assertTrue(line.time() >= before && line.time() <= System.currentTimeMillis());
		assertEquals(line.time() - 12, line.arrival());
		assertTrue(line.success());
		assertTrue(line.isTopLevel());
		assertTrue(line.cacheable());
		assertEquals("dynamic", line.disposition());
		assertEquals(12, line.runtimeMillis());
		assertEquals(50874, line.lengthBytes());
		assertEquals(URL, line.url());
		assertEquals(CHROME, line.tlsFingerprint());
		assertEquals("198.51.100.9", line.resolvedAddress());
		assertEquals(404, line.status());
	}

	@Test
	public void aStatusTheCallerDoesNotKnowIsNone() {
		RequestLogger.logRequest(URL, true, true, 1, -1, visitor());
		RequestLogLine line = onlyLineReadBack();
		assertEquals(0, line.status());
		assertEquals(-1, line.lengthBytes());
		assertEquals("from-cache", line.disposition());
	}

	/** The guard never saw a fragment logged under its page's context - which is how a replay knows to leave it alone. */
	@Test
	public void anIncludeLoggedForItsPageNamesNoResolvedAddress() {
		RequestContext page = visitor();
		page.put("rateLimitKey", "198.51.100.9");
		RequestLogger.logRequest(URL, true, true, 0, 1581, 200, page.forInclude(FCHeaders.COMPONENT_INCLUDE));

		RequestLogLine line = onlyLineReadBack();
		assertEquals("include", line.requestType());
		assertFalse(line.isTopLevel());
		assertEquals("203.0.113.7", line.clientIp());
		assertNull(line.resolvedAddress());
		assertNull(line.guard());
		assertNull(line.tlsFingerprint());
		assertEquals(200, line.status());
	}

	@Test
	public void aPluginServedLineAndAGuardAnswerAreReadBack() {
		RequestLogger.logServedRequest("www.example-site.com/fc-x/debug/", "plugin:debug", 200, 3, 10, visitor());
		RequestLogLine plugin = onlyLineReadBack();
		assertVisitor(plugin);
		assertEquals("plugin:debug", plugin.disposition());
		assertEquals(200, plugin.status());
		assertFalse(plugin.isGuardAnswer());

		RequestLogger.logGuardedRequest("www.example-site.com/search", "listed", 403, "rejected", true, visitor(), 1500);
		RequestLogLine refused = onlyLineReadBack();
		assertVisitor(refused);
		assertTrue(refused.isGuardAnswer());
		assertFalse(refused.success());
		assertEquals(1500, refused.runtimeMillis());
		assertEquals("www.example-site.com/search", refused.url());
		assertEquals(403, refused.status());
	}

	@Test
	public void aFallbackLineIsReadBackAsAnError() {
		RequestContext context = visitor();
		context.setFallbackUsed("timeout");
		RequestLogger.logRequest(URL, true, false, 1000, -1, 200, context);
		assertFalse(onlyLineReadBack().success());
	}

	@Test
	public void everyLayoutIsReadAsItself() {
		for (Layout layout : Layout.values()) {
			RequestLogLine line = RequestLogLine.newestFit(HEAD + "\"" + AGENT + "\"" + TAILS[layout.ordinal()]);
			assertEquals(layout, line.layout());
			assertEquals("Yahoo! Slurp", line.clientTypeRule());
			assertEquals("203.0.113.7, 10.0.0.1", line.clientIp());
			assertEquals(AGENT, line.userAgent());
			assertEquals(layout.hasVisitorType() ? "bot-whitelisted" : null, line.visitorType());
			assertEquals(Layout.V2_14 == layout ? "seen:marked,presence-gate:dry-run" : null, line.guard());
			assertEquals(Layout.V2_16 == layout ? CHROME : null, line.tlsFingerprint());
			assertEquals(Layout.V2_18 == layout ? "2001:db8:0:0:0:0:0:1" : null, line.resolvedAddress());
			assertEquals(Layout.V2_18 == layout ? 404 : 0, line.status());
		}
	}

	@Test
	public void whateverAClientPutsInItsUserAgentStaysInIt() {
		for (String agent : new String[] { "Evil\" \"agent", "\" \"guest\" \"-\" \"-\" \"198.51.100.1\" 200", "\"", "a \"b\" c" })
			for (Layout layout : Layout.values()) {
				RequestLogLine line = RequestLogLine.parse(HEAD + "\"" + agent + "\"" + TAILS[layout.ordinal()], layout);
				assertNotNull(layout + " " + agent, line);
				assertEquals(agent, line.userAgent());
				assertEquals(layout.isReplayable() ? 404 : 0, line.status());
			}
	}

	@Test
	public void anAbsentUserAgentIsNone() {
		assertNull(RequestLogLine.newestFit(HEAD + "\"null\"" + TAILS[4]).userAgent());
	}

	@Test
	public void aQuotedUrlACutLineAndANonLineAreNotGuessed() {
		String line = HEAD + "\"" + AGENT + "\"" + TAILS[4];
		assertNull(RequestLogLine.newestFit(line.replace("/index.htm\"", "/index.htm?q=\" \"x\"")));
		assertNull(RequestLogLine.newestFit(HEAD));
		assertNull(RequestLogLine.newestFit(line.substring(0, 60)));
		assertNull("the time", RequestLogLine.newestFit("x" + line));
		assertNull(RequestLogLine.newestFit(""));
		assertNull(RequestLogLine.newestFit("not a line"));
		// cut inside the user agent: it ends in no quote
		assertNull(RequestLogLine.newestFit(HEAD + "\"Mozilla/5.0 (Win"));
	}

	@Test
	public void theTimeIsReadAsTheWritersFormatterMeansIt() {
		DateTimeFormatter format = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss,SSSZ");
		for (String text : new String[] { "2026-12-18T14:03:12,118-0600", "2024-02-29T00:00:00,000+0000",
				"1999-12-31T23:59:59,999+0530", "2000-03-01T12:00:00,001-1130", "2100-01-01T00:00:00,000+1400" })
			assertEquals(text, OffsetDateTime.parse(text, format).toInstant().toEpochMilli(), LogLineTokens.parseTime(text));
		for (String text : new String[] { "2026-02-29T14:03:12,118-0600", "2026-13-18T14:03:12,118-0600", "2026-12-18",
				"2026-12-18T14:03:12.118-0600", "2026-12-18T24:03:12,118-0600" })
			assertEquals(text, 0, LogLineTokens.parseTime(text));
	}

	// ---- the file ---------------------------------------------------------------

	private static String lines(Layout layout, String agent, int count) {
		return (HEAD + "\"" + agent + "\"" + TAILS[layout.ordinal()] + "\n").repeat(count);
	}

	private static RequestLogReader reader(String content) {
		return new RequestLogReader(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)),
				new RequestLogReader.Budget(Long.MAX_VALUE));
	}

	private static List<RequestLogLine> all(RequestLogReader reader) throws IOException {
		List<RequestLogLine> lines = new ArrayList<>();
		for (RequestLogLine line = reader.next(); null != line; line = reader.next())
			lines.add(line);
		return lines;
	}

	/** One line whose user agent forges the newer columns is read as the lines around it are. */
	@Test
	public void theLayoutIsTheFilesNotTheLines() throws IOException {
		String forged = "curl\" \"bot-whitelisted\" \"-\" \"-\" \"198.51.100.1\" 200";
		// the writer closes the user agent's quote, so a forger ends on a quoted column: the 2.16.0 layout
		String forged16 = "curl\" \"bot-whitelisted\" \"-\" \"-";
		assertEquals(Layout.V2_16, RequestLogLine.newestFit(HEAD + "\"" + forged16 + "\"").layout());

		RequestLogReader reader = reader(lines(Layout.V2_10, AGENT, 30) + lines(Layout.V2_10, forged16, 2)
				+ lines(Layout.V2_10, forged, 1) + lines(Layout.V2_10, AGENT, 30) + lines(Layout.V2_10, forged16, 1));
		List<RequestLogLine> lines = all(reader);
		assertEquals(64, lines.size());
		assertEquals(0, reader.unreadable());
		assertEquals(forged16, lines.get(30).userAgent());
		assertEquals(forged, lines.get(32).userAgent());
		assertEquals(forged16, lines.get(63).userAgent());
		assertNull(lines.get(30).visitorType());
		assertEquals(java.util.Map.of(Layout.V2_10, 64L), reader.layouts());
	}

	@Test
	public void aFileOfTheDayOfAnUpgradeIsReadInTwoParts() throws IOException {
		RequestLogReader reader = reader(lines(Layout.V2_16, AGENT, 100) + lines(Layout.V2_18, AGENT, 100));
		List<RequestLogLine> lines = all(reader);
		assertEquals(Layout.V2_16, lines.get(99).layout());
		assertEquals(Layout.V2_18, lines.get(100).layout());
		assertEquals(404, lines.get(100).status());
		assertEquals(java.util.Map.of(Layout.V2_16, 100L, Layout.V2_18, 100L), reader.layouts());
	}

	@Test
	public void whatCannotBeReadIsCountedAndTheTotalsAddUp() throws IOException {
		RequestLogReader reader = reader("garbage\n\n" + lines(Layout.V2_18, AGENT, 3) + "x".repeat(RequestLogReader.MAX_LINE + 1)
				+ "\n" + lines(Layout.V2_18, AGENT, 2).stripTrailing());
		assertEquals(5, all(reader).size());
		assertEquals(2, reader.unreadable());
		assertEquals("a blank line is none", 7, reader.read());
		assertFalse(reader.isStoppedEarly());
	}

	@Test
	public void aBudgetThatRunsOutSaysSoAndOneThatEndsWithTheFileDoesNot() throws IOException {
		String content = lines(Layout.V2_18, AGENT, 10);
		RequestLogReader cut = new RequestLogReader(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)),
				new RequestLogReader.Budget(content.length() / 2 + 7));
		assertEquals("the line the budget cut is not one", 5, all(cut).size());
		assertTrue(cut.isStoppedEarly());
		assertEquals(0, cut.unreadable());

		RequestLogReader whole = new RequestLogReader(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)),
				new RequestLogReader.Budget(content.length()));
		assertEquals(10, all(whole).size());
		assertFalse(whole.isStoppedEarly());
	}

	@Test
	public void aRolledArchiveIsReadAsTheFile() throws IOException {
		File archive = folder.newFile("frontcache-requests-2026-09-21.log.zip");
		try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive))) {
			zip.putNextEntry(new ZipEntry("frontcache-requests-2026-09-21.log"));
			zip.write(lines(Layout.V2_18, AGENT, 4).getBytes(StandardCharsets.UTF_8));
		}
		try (RequestLogReader reader = new RequestLogReader(archive, new RequestLogReader.Budget(Long.MAX_VALUE))) {
			assertEquals(4, all(reader).size());
		}
	}
}
