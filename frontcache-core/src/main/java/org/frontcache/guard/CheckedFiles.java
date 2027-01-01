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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

import org.slf4j.Logger;

/**
 * The {@code @file}s a candidate's rules name, read to check it. Loading reads them too, and does two things a check may
 * not: it publishes a list under {@code conf/lists/} to every live rule reading it, and it logs each entry it cannot use.
 *
 * <p><b>What is in a file is never said here, only which of its lines are unusable.</b> A rule may name any file under
 * {@code conf/}, {@code frontcache.properties} included, and a check is open to a key that may only read: quoting the
 * entries would hand it the node's secrets.
 */
public final class CheckedFiles {

	private static final ScopedValue<CheckedFiles> CURRENT = ScopedValue.newInstance();

	private static final int MAX_LINES_NAMED = 10;

	private final Map<String, LiveLists.LiveList> lists = new LinkedHashMap<>();
	private final Map<String, Set<Integer>> unusable = new LinkedHashMap<>();
	private final Set<String> said = new LinkedHashSet<>();

	/** of the line being parsed, until it has */
	private final Map<String, Set<Integer>> unusableOfLine = new LinkedHashMap<>();
	private final Set<String> saidOfLine = new LinkedHashSet<>();

	/** Parses, with every file read for this check alone. A refused line says nothing of its files: it does not load. */
	public <T> T reading(Supplier<T> parse) {
		saidOfLine.clear();
		unusableOfLine.clear();
		T parsed = ScopedValue.where(CURRENT, this).call(parse::get);
		said.addAll(saidOfLine);
		// a set: the same file named by another rule is read again
		unusableOfLine.forEach((name, lines) -> unusable.computeIfAbsent(name, file -> new TreeSet<>()).addAll(lines));
		return parsed;
	}

	/** What loading the file would log of the files its rules name. */
	public List<String> warnings() {
		List<String> warnings = new ArrayList<>(said);
		unusable.forEach((name, lines) -> warnings.add("conf/" + name + ": " + lines.size() + (1 == lines.size()
				? " line cannot be used and is ignored" : " lines cannot be used and are ignored") + " (line "
				+ String.join(", ", lines.stream().limit(MAX_LINES_NAMED).map(String::valueOf).toList())
				+ (MAX_LINES_NAMED < lines.size() ? ", …" : "") + ")"));
		return warnings;
	}

	/** The lists under {@code conf/lists/} it read, by name. */
	public Set<String> lists() {
		return lists.keySet();
	}

	/** @return the check this parse is for, or null for a load */
	static CheckedFiles current() {
		return CURRENT.isBound() ? CURRENT.get() : null;
	}

	LiveLists.LiveList list(String name) {
		return lists.get(name);
	}

	void list(String name, LiveLists.LiveList list) {
		lists.put(name, list);
	}

	/** An entry that cannot be used: an ERROR quoting it, or - checked - the line's number. */
	static void unusable(Logger logger, String name, int line, String error) {
		CheckedFiles check = current();
		if (null == check) {
			logger.error(error);
			return;
		}
		check.unusableOfLine.computeIfAbsent(name, file -> new LinkedHashSet<>()).add(line);
	}

	static void error(Logger logger, String text) {
		CheckedFiles check = current();
		if (null == check)
			logger.error(text);
		else
			check.saidOfLine.add(text);
	}

	static void warn(Logger logger, String text) {
		CheckedFiles check = current();
		if (null == check)
			logger.warn(text);
		else
			check.saidOfLine.add(text);
	}
}
