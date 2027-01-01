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

import java.util.regex.Pattern;

/**
 * One line of the request log, read back - {@link RequestLogger}'s twin, held to it by a round trip
 * ({@code RequestLogLineTest}): a column added to the writer fails that test until this class knows it. What
 * {@code guard-replay} and {@code guard-suggest} read.
 *
 * <p>How many columns follow the user agent depends on the release that wrote the line ({@link Layout}), and a line
 * cannot be trusted to say which: the user agent is the client's, written unescaped, and one holding
 * {@code " "guest" "-} makes an older line look like a newer one. So a layout is a <b>file's</b>, decided from its lines
 * ({@link RequestLogReader}), and {@link #parse} reads a line <i>as</i> a layout - or not at all: a line that does not
 * fit is null, never guessed.
 *
 * @param day             the day the line was written, {@code yyyy-MM-dd}, in the node's time zone
 * @param time            when the line was written - at completion - in epoch milliseconds
 * @param success         false when a fallback was served, or a guard rule answered
 * @param requestType     {@code toplevel}, {@code include} or {@code include-async}
 * @param disposition     {@code from-cache}, {@code dynamic}, {@code dynamic-soft}, {@code plugin:<id>}, or what a guard
 *                        rule answered: {@code rejected}, {@code redirected}, {@code challenged}
 * @param clientIp        the header-derived address, as the client may have written it
 * @param userAgent       null when the request had none
 * @param visitorType     null before 2.13.0
 * @param guard           the guard column; null when no rule matched, and before 2.14.0 ({@link Layout#hasGuard()})
 * @param tlsFingerprint  null when the request had none, and before 2.16.0
 * @param resolvedAddress what the guard used; null when the node resolved none or the guard never saw the request, and
 *                        before 2.18.0
 * @param status          the response's status; 0 when the line does not say
 */
public record RequestLogLine(Layout layout, String day, long time, String requestId, String domain, String method, boolean success,
		String requestType, boolean cacheable, String disposition, long runtimeMillis, long lengthBytes, String url,
		String clientIp, String frontcacheId, String clientType, String clientTypeRule, String userAgent, String visitorType,
		String guard, String tlsFingerprint, String resolvedAddress, int status) {

	/** The columns after the user agent, by the release that first wrote them. Each is the one before and more. */
	public enum Layout {
		/** 2.10.0 - 2.12: nothing after the user agent. */
		V2_10("2.10.0"),
		/** The visitor type. */
		V2_13("2.13.0"),
		/** The guard column. */
		V2_14("2.14.0"),
		/** The TLS fingerprint. */
		V2_16("2.16.0"),
		/** The resolved address and the status. */
		V2_18("2.18.0");

		private final String since;

		Layout(String since) {
			this.since = since;
		}

		/** The first release that wrote it. */
		public String since() {
			return since;
		}

		public boolean hasVisitorType() {
			return compareTo(V2_13) >= 0;
		}

		/** Whether a line says what the guard did - and whether a request it answered has a line at all. */
		public boolean hasGuard() {
			return compareTo(V2_14) >= 0;
		}

		public boolean hasFingerprint() {
			return compareTo(V2_16) >= 0;
		}

		/** Whether a line says which address the guard used, and the response's status. */
		public boolean isReplayable() {
			return compareTo(V2_18) >= 0;
		}
	}

	private static final Layout[] NEWEST_FIRST = { Layout.V2_18, Layout.V2_16, Layout.V2_14, Layout.V2_13, Layout.V2_10 };

	private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,31}");
	// a rule's log name holds no quote, comma, backslash or white space (GuardRule.getLogName)
	private static final Pattern GUARD = Pattern.compile("[^\",\\s]+:[a-z-]+(?:,[^\",\\s]+:[a-z-]+)*");
	private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-z]{1,16}_[0-9a-z]{1,16}_[0-9a-z]{1,16}");
	private static final Pattern ADDRESS = Pattern.compile("[0-9A-Fa-f:.]{2,45}(?:%[0-9A-Za-z._-]+)?");

	/**
	 * @return the line read as the newest layout it fits - which, for a hostile user agent, may be newer than the file's;
	 *         null when it fits none
	 */
	public static RequestLogLine newestFit(String line) {
		LogLineTokens tokens = tokens(line);
		if (null == tokens)
			return null;
		for (Layout layout : NEWEST_FIRST) {
			RequestLogLine parsed = parse(tokens, layout);
			if (null != parsed)
				return parsed;
		}
		return null;
	}

	/** @return the line read as {@code layout}, or null when it does not fit it */
	public static RequestLogLine parse(String line, Layout layout) {
		LogLineTokens tokens = tokens(line);
		return (null == tokens) ? null : parse(tokens, layout);
	}

	private static LogLineTokens tokens(String line) {
		LogLineTokens tokens = LogLineTokens.of(line);
		return (null != tokens && tokens.hasQuotedColumns()) ? tokens : null;
	}

	private static RequestLogLine parse(LogLineTokens tokens, Layout layout) {
		LogLineTokens.Right right = tokens.fromRight();

		int status = 0;
		String address = null;
		if (layout.isReplayable()) {
			String text = right.bare();
			if (null == text)
				return null;
			if (!"-".equals(text)) {
				if (3 != text.length() || -1 == (status = (int) number(text)))
					return null;
			}
			address = right.quoted();
			if (!fits(address, ADDRESS))
				return null;
		}
		String fingerprint = null;
		if (layout.hasFingerprint()) {
			fingerprint = right.quoted();
			if (!fits(fingerprint, FINGERPRINT))
				return null;
		}
		String guard = null;
		if (layout.hasGuard()) {
			guard = right.quoted();
			if (!fits(guard, GUARD))
				return null;
		}
		String visitorType = null;
		if (layout.hasVisitorType()) {
			visitorType = right.quoted();
			if (!fits(visitorType, NAME))
				return null;
		}
		String userAgent = right.userAgent();
		if (null == userAgent)
			return null;

		long time = LogLineTokens.parseTime(tokens.head(0));
		String success = tokens.head(4);
		String cacheable = tokens.head(6);
		long runtime = number(tokens.head(8));
		if (0 == time || -1 == runtime || !("success".equals(success) || "error".equals(success))
				|| !("cacheable".equals(cacheable) || "direct".equals(cacheable)))
			return null;
		String length = tokens.head(9);
		long lengthBytes = "-1".equals(length) ? -1 : number(length);
		if (-1 == lengthBytes && !"-1".equals(length))
			return null;

		return new RequestLogLine(layout, tokens.head(0).substring(0, 10), time, tokens.head(1), tokens.head(2), LogLineTokens.dash(tokens.head(3)),
				"success".equals(success), tokens.head(5), "cacheable".equals(cacheable), tokens.head(7), runtime, lengthBytes,
				tokens.url(), LogLineTokens.dash(tokens.clientIp()), tokens.frontcacheId(),
				LogLineTokens.dash(tokens.clientType()), LogLineTokens.dash(tokens.clientTypeRule()),
				LogLineTokens.dash(userAgent), LogLineTokens.dash(visitorType), LogLineTokens.dash(guard),
				LogLineTokens.dash(fingerprint), LogLineTokens.dash(address), status);
	}

	private static boolean fits(String value, Pattern shape) {
		return null != value && ("-".equals(value) || shape.matcher(value).matches());
	}

	/** @return a non-negative whole number, or -1 when it is not one */
	private static long number(String text) {
		int length = text.length();
		if (0 == length || 18 < length)
			return -1;
		long value = 0;
		for (int i = 0; i < length; i++) {
			int digit = text.charAt(i) - '0';
			if (0 > digit || 9 < digit)
				return -1;
			value = value * 10 + digit;
		}
		return value;
	}

	/** Whether a guard rule answered the request - it reached neither the cache nor the origin. */
	public boolean isGuardAnswer() {
		return "rejected".equals(disposition) || "redirected".equals(disposition) || "challenged".equals(disposition);
	}

	public boolean isTopLevel() {
		return "toplevel".equals(requestType);
	}

	/** When the request arrived: the line is written at completion, and the runtime is beside it. */
	public long arrival() {
		return time - runtimeMillis;
	}
}
