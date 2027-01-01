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

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.Map;

import org.frontcache.reqlog.RequestLogLine.Layout;

/**
 * Reads one request-log file, deciding its layout.
 *
 * <p><b>The layout is the file's, not the line's</b> (see {@link RequestLogLine}): the one most of the first
 * {@value #WINDOW} lines fit, and it changes - an upgrade that day - only where most of the following lines fit another.
 * So one line whose user agent forges newer columns is read as the lines around it are, its forgery inside its user
 * agent. An upgrade with fewer than {@value #MIN_AGREEING} lines after it is not seen.
 *
 * <p>A line that fits the file's layout in no way is <b>unreadable</b>: counted ({@link #unreadable()}), never guessed.
 */
public final class RequestLogReader implements Closeable {

	static final int WINDOW = 64;
	static final int MIN_AGREEING = 3;

	/** The longest line read; a longer one is unreadable. */
	public static final int MAX_LINE = 32 * 1024;

	/** How many bytes may be read in all, over every file of a run - uncompressed. Shared, and counted down. */
	public static final class Budget {
		private long left;

		public Budget(long bytes) {
			this.left = bytes;
		}

		public boolean isSpent() {
			return 0 >= left;
		}
	}

	/** A line read ahead, and as the newest layout it fits - null for none. */
	private record Ahead(String line, RequestLogLine newest) {

		Layout fit() {
			return (null == newest) ? null : newest.layout();
		}
	}

	private final InputStream in;
	private final Budget budget;
	private final byte[] buffer = new byte[64 * 1024];
	private int at;
	private int filled;
	private final byte[] line = new byte[MAX_LINE];
	private boolean ended;
	private boolean stoppedEarly;

	private final ArrayDeque<Ahead> ahead = new ArrayDeque<>();
	private Layout current;
	private long read;
	private long unreadable;
	private final Map<Layout, Long> layouts = new EnumMap<>(Layout.class);

	public RequestLogReader(File file, Budget budget) throws IOException {
		this(LogFiles.open(file), budget);
	}

	public RequestLogReader(InputStream in, Budget budget) {
		this.in = in;
		this.budget = budget;
	}

	/** @return the next line that could be read, or null at the end - of the file, or of the budget */
	public RequestLogLine next() throws IOException {
		while (true) {
			while (ahead.size() < WINDOW && !ended) {
				String text = readLine();
				if (null == text)
					break;
				if (!text.isEmpty())
					ahead.add(new Ahead(text, RequestLogLine.newestFit(text)));
			}
			if (ahead.isEmpty())
				return null;

			decideLayout();
			Ahead head = ahead.poll();
			read++;
			RequestLogLine parsed = (null == head.fit() || null == current) ? null
					: (current == head.fit()) ? head.newest() : RequestLogLine.parse(head.line(), current);
			if (null != parsed) {
				layouts.merge(current, 1L, Long::sum);
				return parsed;
			}
			unreadable++;
		}
	}

	/** Changes {@link #current} when most of the lines ahead - the next one among them - fit another layout. */
	private void decideLayout() {
		Layout next = ahead.peek().fit();
		if (next == current || (null == next && null != current))
			return;
		int[] votes = new int[Layout.values().length];
		int voters = 0;
		for (Ahead a : ahead)
			if (null != a.fit()) {
				votes[a.fit().ordinal()]++;
				voters++;
			}
		if (null == current) {
			int most = -1;
			for (Layout layout : Layout.values())
				if (0 < votes[layout.ordinal()] && (-1 == most || votes[layout.ordinal()] > votes[most]))
					most = layout.ordinal();
			if (-1 < most)
				current = Layout.values()[most];
			return;
		}
		int agreeing = votes[next.ordinal()];
		if (MIN_AGREEING <= agreeing && agreeing * 2 > voters)
			current = next;
	}

	/** @return the next line, "" for a blank one, null at the end */
	private String readLine() throws IOException {
		int length = 0;
		boolean any = false;
		boolean tooLong = false;
		while (true) {
			if (at == filled) {
				if (budget.isSpent()) {
					stoppedEarly = -1 != in.read(); // ending exactly at the file's end is the end, not a stop
					ended = true;
					// what was read of a line the budget cut is not a line
					return stoppedEarly || !any ? null : text(length, tooLong);
				}
				int got = in.read(buffer, 0, (int) Math.min(buffer.length, budget.left));
				if (-1 == got) {
					ended = true;
					return any ? text(length, tooLong) : null;
				}
				budget.left -= got;
				at = 0;
				filled = got;
				continue;
			}
			byte b = buffer[at++];
			any = true;
			if ('\n' == b)
				return text(length, tooLong);
			if (length < MAX_LINE)
				line[length++] = b;
			else
				tooLong = true;
		}
	}

	private String text(int length, boolean tooLong) {
		if (tooLong)
			return "\0"; // fits no layout: unreadable, and counted as one line
		if (0 < length && '\r' == line[length - 1])
			length--;
		return new String(line, 0, length, StandardCharsets.UTF_8);
	}

	/** The lines read so far, blank ones left out. */
	public long read() {
		return read;
	}

	/** Those that fit no layout, or not the file's. */
	public long unreadable() {
		return unreadable;
	}

	/** The lines read in each layout - two entries for a file of the day of an upgrade. */
	public Map<Layout, Long> layouts() {
		return layouts;
	}

	/** Whether the budget ran out before the file did. */
	public boolean isStoppedEarly() {
		return stoppedEarly;
	}

	@Override
	public void close() throws IOException {
		in.close();
	}
}
