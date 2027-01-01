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

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

import org.frontcache.reqlog.LogFiles;
import org.frontcache.reqlog.LogLineTokens;
import org.frontcache.reqlog.RequestLogLine;
import org.frontcache.reqlog.RequestLogLine.Layout;
import org.frontcache.reqlog.RequestLogReader;
import org.frontcache.warmer.WarmRequest;

/**
 * One node's request log: the files of a {@code --log}, oldest first, and the days of them asked for. Every line read is
 * accounted for - unreadable, outside the days, one the guard never saw, or handed on - and the four add up to the
 * lines read ({@link Summary}).
 */
final class LabLog {

	/** What the files of a request log are called - the shipped logging config's, or pulled off a host and prefixed. */
	private static final String NAME = "frontcache-requests";

	static final int DEFAULT_SCAN_MIB = 16384;

	/**
	 * @param lines      the lines read, blank ones left out
	 * @param unreadable those that fit no layout
	 * @param layouts    the lines read by the release that first wrote their layout
	 * @param error      why the file could not be read to its end, or null
	 */
	record FileSummary(String name, long lines, long unreadable, Map<String, Long> layouts, String error) {
	}

	/**
	 * What was read. {@code linesRead = unreadable + outsideDays + notGuarded + used}.
	 *
	 * @param skipped      files left unread, and why
	 * @param notGuarded   lines of requests the guard never evaluated: the cache warmer's, and (in a log since 2.18.0)
	 *                     includes resolved for their page
	 * @param includes     the includes among {@code used}
	 * @param maybeNotGuarded the includes among {@code used} from before 2.18.0, whose log does not say whether the guard
	 *                     saw them
	 * @param address      {@code resolved}, {@code header-derived} (before 2.18.0), or {@code mixed}
	 * @param notRecorded  what these files do not hold
	 * @param nodes        the node ids the lines name - more than one is more than one node's log
	 * @param stoppedEarly the read budget ran out: what was not read is not "did not happen"
	 */
	record Summary(List<FileSummary> files, List<String> skipped, String firstDay, String lastDay, long linesRead,
			long unreadable, long outsideDays, long notGuarded, long used, long includes, long maybeNotGuarded, String address,
			List<String> notRecorded, List<String> nodes, boolean stoppedEarly) {
	}

	private record Source(File file, String firstDay, String firstLine, String lastDay) {
	}

	private static final int MAX_NODES = 16;

	private final List<Source> sources = new ArrayList<>();
	private final List<String> skipped = new ArrayList<>();
	private final List<FileSummary> files = new ArrayList<>();
	private final Set<Layout> layouts = new TreeSet<>();
	private final Set<String> nodes = new TreeSet<>();
	private final String from;
	private final String to;
	private long linesRead;
	private long unreadable;
	private long outsideDays;
	private long notGuarded;
	private long used;
	private long includes;
	private long maybeNotGuarded;
	private String firstDay;
	private String lastDay;
	private boolean stoppedEarly;

	/**
	 * @param paths files and directories; of a directory, the request logs in it
	 * @param days  the last so many days of the log, or 0
	 * @param from  the first day, or null
	 * @param to    the last day, or null
	 */
	LabLog(List<String> paths, int days, String from, String to) {
		Set<String> firstLines = new HashSet<>();
		for (File file : files(paths)) {
			Source source;
			try {
				source = describe(file);
			} catch (IOException e) {
				skipped.add(file.getName() + ": " + e.getMessage());
				continue;
			}
			if (null == source)
				skipped.add(file.getName() + ": no line of a request log at its start");
			else if (!firstLines.add(source.firstLine()))
				skipped.add(file.getName() + ": starts with the line another file starts with - the same log twice");
			else
				sources.add(source);
		}
		if (sources.isEmpty())
			throw new LabException("no request log to read in " + paths + (skipped.isEmpty()
					? " - files named *" + NAME + "*.log, .log.zip or .log.gz are" : ": " + String.join("; ", skipped)));
		sources.sort(Comparator.comparingLong((Source s) -> LogLineTokens.parseTime(s.firstLine().substring(0, 28)))
				.thenComparing(s -> s.file().getName()));

		if (0 < days) {
			String newest = sources.stream().map(Source::lastDay).max(Comparator.naturalOrder()).get();
			this.from = LocalDate.parse(newest).minusDays(days - 1L).toString();
			this.to = null;
		} else {
			this.from = from;
			this.to = to;
		}
	}

	static LabLog of(LabArgs args, List<String> paths) {
		String from = day(args, "--from");
		String to = day(args, "--to");
		if (args.has("--days") && (null != from || null != to))
			throw new LabException("--days is the last days of the log - give it, or --from and --to");
		return new LabLog(paths, args.number("--days", 0, 1, 3660), from, to);
	}

	private static String day(LabArgs args, String name) {
		String day = args.one(name, null);
		if (null == day)
			return null;
		try {
			return LocalDate.parse(day).toString();
		} catch (DateTimeParseException e) {
			throw new LabException(name + " is a day, yyyy-MM-dd, not '" + day + "'");
		}
	}

	private static List<File> files(List<String> paths) {
		List<File> files = new ArrayList<>();
		for (String path : paths) {
			File file = new File(path);
			if (file.isDirectory()) {
				File[] inside = file.listFiles(f -> f.isFile() && isRequestLog(f.getName()));
				if (null != inside)
					files.addAll(Arrays.asList(inside));
			} else if (file.isFile())
				files.add(file);
			else
				throw new LabException("no such file or directory: " + path);
		}
		return files;
	}

	private static boolean isRequestLog(String name) {
		return name.contains(NAME) && (name.endsWith(".log") || name.endsWith(".log.zip") || name.endsWith(".log.gz"));
	}

	/** The days a file holds, from its first line and - of an unpacked file - its last; null when it starts with no line. */
	private static Source describe(File file) throws IOException {
		try (RequestLogReader reader = new RequestLogReader(file, new RequestLogReader.Budget(1 << 20))) {
			RequestLogLine first = reader.next();
			if (null == first)
				return null;
			String key = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss,SSSZ")
					.format(java.time.Instant.ofEpochMilli(first.time()).atOffset(java.time.ZoneOffset.UTC)) + " " + first.requestId()
					+ " " + first.url();
			String last = LogFiles.isCompressed(file.getName()) ? null : lastDay(file);
			return new Source(file, first.day(), key, (null != last && last.compareTo(first.day()) > 0) ? last : first.day());
		}
	}

	private static String lastDay(File file) throws IOException {
		try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
			byte[] tail = new byte[(int) Math.min(in.length(), 2 * RequestLogReader.MAX_LINE)];
			in.seek(in.length() - tail.length);
			in.readFully(tail);
			String[] lines = new String(tail, StandardCharsets.UTF_8).split("\n");
			for (int i = lines.length - 1; 0 <= i; i--) {
				RequestLogLine line = RequestLogLine.newestFit(lines[i].stripTrailing());
				if (null != line)
					return line.day();
			}
			return null;
		}
	}

	/** Reads the log, handing each line of a request the guard evaluated to {@code sink}. */
	void read(RequestLogReader.Budget budget, Consumer<RequestLogLine> sink) {
		for (int i = 0; i < sources.size(); i++) {
			Source source = sources.get(i);
			String name = source.file().getName();
			if (stoppedEarly) {
				skipped.add(name + ": the read budget ran out before it");
				continue;
			}
			// a file is its first line's day up to the next file's first
			boolean before = null != from && i + 1 < sources.size() && sources.get(i + 1).firstDay().compareTo(from) < 0;
			if (before || (null != to && source.firstDay().compareTo(to) > 0)) {
				skipped.add(name + ": outside the days asked for");
				continue;
			}
			read(source, budget, sink);
		}
	}

	private void read(Source source, RequestLogReader.Budget budget, Consumer<RequestLogLine> sink) {
		String error = null;
		RequestLogReader reader = null;
		try (RequestLogReader open = new RequestLogReader(source.file(), budget)) {
			reader = open;
			for (RequestLogLine line = open.next(); null != line; line = open.next())
				take(line, sink);
		} catch (IOException e) {
			error = e.getClass().getSimpleName() + ": " + e.getMessage();
		}
		if (null == reader) {
			files.add(new FileSummary(source.file().getName(), 0, 0, Map.of(), error));
			return;
		}
		Map<String, Long> byRelease = new LinkedHashMap<>();
		reader.layouts().forEach((layout, lines) -> byRelease.put(layout.since(), lines));
		files.add(new FileSummary(source.file().getName(), reader.read(), reader.unreadable(), byRelease, error));
		linesRead += reader.read();
		unreadable += reader.unreadable();
		stoppedEarly |= reader.isStoppedEarly();
	}

	private void take(RequestLogLine line, Consumer<RequestLogLine> sink) {
		if ((null != from && line.day().compareTo(from) < 0) || (null != to && line.day().compareTo(to) > 0)) {
			outsideDays++;
			return;
		}
		layouts.add(line.layout());
		if (nodes.size() < MAX_NODES)
			nodes.add(line.frontcacheId());
		if (WarmRequest.CLIENT_TYPE_RULE.equals(line.clientTypeRule())
				|| (!line.isTopLevel() && line.layout().isReplayable() && null == line.resolvedAddress())) {
			notGuarded++;
			return;
		}
		if (null == firstDay || line.day().compareTo(firstDay) < 0)
			firstDay = line.day();
		if (null == lastDay || line.day().compareTo(lastDay) > 0)
			lastDay = line.day();
		used++;
		if (!line.isTopLevel()) {
			includes++;
			if (!line.layout().isReplayable())
				maybeNotGuarded++;
		}
		sink.accept(line);
	}

	/** After {@link #read}. */
	Summary summary() {
		boolean anyNew = layouts.stream().anyMatch(Layout::isReplayable);
		boolean anyOld = layouts.stream().anyMatch(l -> !l.isReplayable());
		List<String> missing = new ArrayList<>();
		if (anyOld)
			missing.add("the response's status (since 2.18.0)");
		if (layouts.stream().anyMatch(l -> !l.hasFingerprint()))
			missing.add("the TLS fingerprint (since 2.16.0)");
		if (layouts.stream().anyMatch(l -> !l.hasGuard()))
			missing.add("requests a guard rule answered, and what the guard did (since 2.14.0)");
		missing.add("cookies");
		missing.add("headers other than the user agent");
		missing.add("the edge token");
		missing.add("the host and scheme of a request passed to the origin past the cache (direct)");
		return new Summary(List.copyOf(files), List.copyOf(skipped), firstDay, lastDay, linesRead, unreadable, outsideDays,
				notGuarded, used, includes, maybeNotGuarded, anyNew && anyOld ? "mixed" : anyOld ? "header-derived" : "resolved",
				missing, List.copyOf(nodes), stoppedEarly);
	}
}
