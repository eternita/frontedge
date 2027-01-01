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

/**
 * The tokenizer of both request logs ({@link RequestLogger}'s lines) - one, so the two readers
 * ({@link RequestLogLine} and {@code GuardLogSearch.parse}) cannot come to disagree about a quote.
 *
 * <p>The url and the user agent are written between quotes as they came, a quote in them included. So <b>the fixed
 * columns are read from the left</b>, up to and including the client-type rule, <b>the columns after the user agent from
 * the right</b> ({@link Right}), <b>and the user agent is what lies between</b>: whatever a client puts in its user
 * agent - {@code " "} and a whole forged tail included - stays inside the user agent. The url cannot be protected the
 * same way; a url holding {@code " "} makes its line one that is not read ({@link #hasQuotedColumns()} is false), never
 * one that is guessed.
 */
public final class LogLineTokens {

	/** The unquoted columns a line starts with: time, id, domain, method, success, type, cacheable, disposition, runtime, length. */
	public static final int HEAD = 10;

	private final String line;
	private final String[] head = new String[HEAD];
	private String url;
	private String clientIp;
	private String frontcacheId;
	private String clientType;
	private String clientTypeRule;
	private int tail = -1;

	private LogLineTokens(String line) {
		this.line = line;
	}

	/** @return the line's tokens, or null when it has not the {@link #HEAD} leading columns of one */
	public static LogLineTokens of(String line) {
		LogLineTokens tokens = new LogLineTokens(line);
		int at = 0;
		for (int i = 0; i < HEAD; i++) {
			int space = line.indexOf(' ', at);
			if (-1 == space || space == at)
				return null;
			tokens.head[i] = line.substring(at, space);
			at = space + 1;
		}
		tokens.quoted(at);
		return tokens;
	}

	/** {@code "url" "client-ip" frontcache-id client-type "client-type-rule" } - then the user agent and the rest. */
	private void quoted(int at) {
		int length = line.length();
		if (at >= length || '"' != line.charAt(at))
			return;
		int urlEnd = line.indexOf("\" \"", at + 1);
		if (-1 == urlEnd)
			return;
		int ip = urlEnd + 3;
		int ipEnd = line.indexOf('"', ip);
		if (-1 == ipEnd || ipEnd + 1 >= length || ' ' != line.charAt(ipEnd + 1))
			return;
		int id = ipEnd + 2;
		int idEnd = line.indexOf(' ', id);
		if (-1 == idEnd || idEnd == id || '"' == line.charAt(id))
			return;
		int type = idEnd + 1;
		int typeEnd = line.indexOf(' ', type);
		if (-1 == typeEnd || typeEnd == type || '"' == line.charAt(type))
			return;
		int rule = typeEnd + 1;
		if (rule >= length || '"' != line.charAt(rule))
			return;
		int ruleEnd = line.indexOf('"', rule + 1);
		if (-1 == ruleEnd || ruleEnd + 2 >= length || ' ' != line.charAt(ruleEnd + 1) || '"' != line.charAt(ruleEnd + 2))
			return;

		url = line.substring(at + 1, urlEnd);
		clientIp = line.substring(ip, ipEnd);
		frontcacheId = line.substring(id, idEnd);
		clientType = line.substring(type, typeEnd);
		clientTypeRule = line.substring(rule + 1, ruleEnd);
		tail = ruleEnd + 2;
	}

	/** Column {@code i} of the {@link #HEAD} leading ones, from 0. */
	public String head(int i) {
		return head[i];
	}

	/** Whether the quoted columns after the head were read - false for a line cut short, or a url holding {@code " "}. */
	public boolean hasQuotedColumns() {
		return -1 < tail;
	}

	public String url() {
		return url;
	}

	public String clientIp() {
		return clientIp;
	}

	public String frontcacheId() {
		return frontcacheId;
	}

	public String clientType() {
		return clientType;
	}

	public String clientTypeRule() {
		return clientTypeRule;
	}

	/** A cursor at the end of the line, to read the columns after the user agent from the right. */
	public Right fromRight() {
		if (!hasQuotedColumns())
			throw new IllegalStateException("the quoted columns were not read");
		return new Right();
	}

	/** Reads columns from the end of the line towards the user agent. */
	public final class Right {

		private int end = line.length();

		/** @return the quoted column that ends here, or null when none does - the cursor moves only when one was read */
		public String quoted() {
			if (end <= tail || '"' != line.charAt(end - 1))
				return null;
			int start = line.lastIndexOf('"', end - 2);
			if (start <= tail || ' ' != line.charAt(start - 1))
				return null;
			String value = line.substring(start + 1, end - 1);
			end = start - 1;
			return value;
		}

		/** @return the unquoted column that ends here, or null when none does */
		public String bare() {
			if (end <= tail || '"' == line.charAt(end - 1))
				return null;
			int start = line.lastIndexOf(' ', end - 1) + 1;
			if (start <= tail || start == end)
				return null;
			String value = line.substring(start, end);
			if (-1 < value.indexOf('"'))
				return null;
			end = start - 1;
			return value;
		}

		/** @return what is left - the user agent, quotes in it and all - or null when that is not one quoted column */
		public String userAgent() {
			if (end - tail < 2 || '"' != line.charAt(end - 1))
				return null;
			return line.substring(tail + 1, end - 1);
		}
	}

	/** The log writes {@code -} - and {@code null}, for a value the request never had - where there is none. */
	public static String dash(String value) {
		return (null == value || "-".equals(value) || "null".equals(value) || value.isEmpty()) ? null : value;
	}

	/**
	 * {@link RequestLogger}'s timestamp, {@code 2026-12-18T14:03:12,118-0600}, as epoch milliseconds - 0 when it is not
	 * one. Read by position rather than through a DateTimeFormatter: a replay reads one per line of a week's log.
	 */
	public static long parseTime(String text) {
		if (28 != text.length() || '-' != text.charAt(4) || '-' != text.charAt(7) || 'T' != text.charAt(10)
				|| ':' != text.charAt(13) || ':' != text.charAt(16) || ',' != text.charAt(19))
			return 0;
		char sign = text.charAt(23);
		if ('+' != sign && '-' != sign)
			return 0;
		int year = number(text, 0, 4);
		int month = number(text, 5, 7);
		int day = number(text, 8, 10);
		int hour = number(text, 11, 13);
		int minute = number(text, 14, 16);
		int second = number(text, 17, 19);
		int millis = number(text, 20, 23);
		int offsetHours = number(text, 24, 26);
		int offsetMinutes = number(text, 26, 28);
		if (0 > year || 1 > month || 12 < month || 1 > day || 0 > hour || 23 < hour || 0 > minute || 59 < minute
				|| 0 > second || 59 < second || 0 > millis || 0 > offsetHours || 18 < offsetHours || 0 > offsetMinutes
				|| 59 < offsetMinutes || java.time.YearMonth.of(year, month).lengthOfMonth() < day)
			return 0;
		long seconds = epochDay(year, month, day) * 86400L + hour * 3600L + minute * 60L + second;
		long offset = offsetHours * 3600L + offsetMinutes * 60L;
		return ('-' == sign ? seconds + offset : seconds - offset) * 1000L + millis;
	}

	/** Days since 1970-01-01 of a proleptic Gregorian date. */
	private static long epochDay(int year, int month, int day) {
		long y = (2 < month) ? year : year - 1;
		long era = Math.floorDiv(y, 400);
		long yearOfEra = y - era * 400;
		long dayOfYear = (153L * (month + (2 < month ? -3 : 9)) + 2) / 5 + day - 1;
		long dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear;
		return era * 146097 + dayOfEra - 719468;
	}

	private static int number(String text, int from, int to) {
		int value = 0;
		for (int i = from; i < to; i++) {
			int digit = text.charAt(i) - '0';
			if (0 > digit || 9 < digit)
				return -1;
			value = value * 10 + digit;
		}
		return value;
	}
}
