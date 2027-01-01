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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A command's options: {@code --name value}, {@code --name value value ...} for the ones that take several, and flags. */
final class LabArgs {

	private final Map<String, List<List<String>>> given = new LinkedHashMap<>();

	/**
	 * @param one     the options that take one value, each time they are given
	 * @param several those that take every value up to the next option
	 * @param flags   those that take none
	 */
	LabArgs(List<String> args, Set<String> one, Set<String> several, Set<String> flags) {
		for (int i = 0; i < args.size(); i++) {
			String name = args.get(i);
			List<String> values = new ArrayList<>();
			if (one.contains(name)) {
				if (i + 1 == args.size())
					throw new LabException(name + " needs a value");
				values.add(args.get(++i));
			} else if (several.contains(name)) {
				while (i + 1 < args.size() && !args.get(i + 1).startsWith("--"))
					values.add(args.get(++i));
				if (values.isEmpty())
					throw new LabException(name + " needs a value");
			} else if (!flags.contains(name))
				throw new LabException("unknown option " + name);
			given.computeIfAbsent(name, n -> new ArrayList<>()).add(values);
		}
	}

	boolean has(String name) {
		return given.containsKey(name);
	}

	/** The option's one value, or {@code otherwise}; given twice it is refused. */
	String one(String name, String otherwise) {
		List<List<String>> all = given.get(name);
		if (null == all)
			return otherwise;
		if (1 < all.size())
			throw new LabException(name + " is given twice");
		return all.get(0).get(0);
	}

	String required(String name) {
		String value = one(name, null);
		if (null == value)
			throw new LabException(name + " is required");
		return value;
	}

	/** Every value of every time it is given. */
	List<String> all(String name) {
		List<String> values = new ArrayList<>();
		for (List<String> each : given.getOrDefault(name, List.of()))
			values.addAll(each);
		return values;
	}

	/** The values, one list for each time the option is given. */
	List<List<String>> groups(String name) {
		return given.getOrDefault(name, List.of());
	}

	/** A comma-separated value. */
	List<String> list(String name, String otherwise) {
		return Arrays.stream(one(name, otherwise).split(",")).map(String::trim).filter(v -> !v.isEmpty()).toList();
	}

	int number(String name, int otherwise, int min, int max) {
		String value = one(name, null);
		if (null == value)
			return otherwise;
		try {
			int number = Integer.parseInt(value.trim());
			if (min <= number && number <= max)
				return number;
		} catch (NumberFormatException e) {
			// said below
		}
		throw new LabException(name + " is a whole number, " + min + " to " + max + ", not '" + value + "'");
	}
}
