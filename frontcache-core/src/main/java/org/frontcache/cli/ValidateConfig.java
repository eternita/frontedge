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
package org.frontcache.cli;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.frontcache.FCConfig;
import org.frontcache.guard.RulesCheck;
import org.frontcache.io.ConfigFile;
import org.frontcache.io.ConfigFileCheck;
import org.frontcache.io.ConfigFileStore;
import org.frontcache.io.ConfigRedaction;
import org.frontcache.io.ConfigWriteAction;
import org.frontcache.license.BuildInfo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * {@code validate-config}: the management action of that name with a directory instead of a node. What a deployment runs
 * over the {@code conf/} it is about to install - starts nothing, contacts nothing, writes nothing.
 */
final class ValidateConfig {

	static final String NAME = "validate-config";

	static final int VALID = 0;
	static final int REFUSED = 1;
	/** Nothing was checked - never to be read as either of the others. */
	static final int NO_CHECK = 2;

	/** Of the {@code --json} report's shape. */
	private static final int VERSION = 1;

	static final String USAGE = """
			validate-config [--home <dir>] [--file <name>,...] [<candidate>] [--json]

			Would a node accept this config file, and what would it say while loading it? Reads; writes and contacts nothing.

			  validate-config --file guard-rules new-rules.conf     a candidate, as the node of this home would read it
			  validate-config --file bots -                         from standard input
			  validate-config --home staged/FRONTCACHE_HOME         every config file of that conf/, each against the others

			  --file <name>,...   guard-rules, bots, dynamic-urls, fallbacks, resilience. One of them with a candidate; without
			                      one, which files of the home to check (default: all it has)
			  --home <dir>        a FRONTCACHE_HOME, or a copy of one's conf/: its properties, bots.conf, lists and pages decide
			                      how a file is read (default: this one)
			  --no-home           no node's: the candidate's lines alone, and what only a node knows is listed as not checked
			  --json              the report as data

			Exit: 0 when every file is valid; 1 when a line is refused; 2 when there was no check.
			""";

	/** @param files one for each file checked */
	record Report(int version, boolean valid, String release, String home, List<Checked> files) {
	}

	record Checked(String file, boolean valid, List<String> validationErrors, List<String> warnings, List<String> notChecked,
			@JsonInclude(JsonInclude.Include.NON_NULL) Integer rules) {
	}

	@SuppressWarnings("serial")
	private static final class NoCheck extends RuntimeException {
		NoCheck(String message) {
			super(message);
		}
	}

	private Set<ConfigFile> files;
	private String candidate;
	private String home;
	private boolean noHome;
	private boolean json;

	private ValidateConfig() {
	}

	/** @return the exit status */
	static int run(List<String> arguments, InputStream in, PrintStream out, PrintStream err) {
		if (arguments.contains("--help") || arguments.contains("-h")) {
			out.print(USAGE);
			return VALID;
		}
		try {
			ValidateConfig command = new ValidateConfig();
			command.read(arguments);
			Report report = command.report(in);
			if (command.json)
				out.println(new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValueAsString(report));
			else
				write(report, out);
			return report.valid() ? VALID : REFUSED;
		} catch (NoCheck | IllegalArgumentException | IllegalStateException | IOException e) {
			err.println(NAME + ": " + e.getMessage());
			return NO_CHECK;
		}
	}

	private void read(List<String> arguments) {
		for (int i = 0; i < arguments.size(); i++) {
			String argument = arguments.get(i);
			switch (argument) {
			case "--json" -> json = true;
			case "--no-home" -> noHome = true;
			case "--home" -> home = value(arguments, ++i, argument, home);
			case "--file" -> files = named(value(arguments, ++i, argument, null == files ? null : ""));
			default -> {
				if (argument.startsWith("-") && !"-".equals(argument))
					throw new NoCheck("unknown option " + argument);
				if (null != candidate)
					throw new NoCheck("one candidate at a time: " + candidate + ", " + argument);
				candidate = argument;
			}
			}
		}
		if (null != candidate && (null == files || 1 != files.size()))
			throw new NoCheck("--file says which config file " + candidate + " is: one of " + ConfigFile.ids());
		if (noHome && null != home)
			throw new NoCheck("--home and --no-home");
		if (noHome && null == candidate)
			throw new NoCheck("--no-home checks a candidate: name it, or - for standard input");
	}

	private static String value(List<String> arguments, int at, String option, String given) {
		if (null != given)
			throw new NoCheck(option + " is given twice");
		if (arguments.size() <= at)
			throw new NoCheck(option + " needs a value");
		return arguments.get(at);
	}

	private static Set<ConfigFile> named(String names) {
		Set<ConfigFile> files = EnumSet.noneOf(ConfigFile.class);
		for (String name : names.split(",")) {
			if (ConfigWriteAction.isPluginFile(name))
				throw new NoCheck(name.trim() + ": a plugin checks its own file, and only a node runs plugins");
			ConfigFile file = ConfigFile.byId(name);
			if (null == file)
				throw new NoCheck("no config file '" + name.trim() + "' - one of " + ConfigFile.ids());
			files.add(file);
		}
		return files;
	}

	private Report report(InputStream in) throws IOException {
		if (noHome) {
			// the core reads a home's properties as it loads, and refuses to without any
			Path none = Files.createTempDirectory("frontcache-no-home-");
			try {
				Files.createDirectory(none.resolve("conf"));
				Files.createFile(none.resolve("conf/frontcache.properties"));
				System.setProperty(FCConfig.FRONT_CACHE_HOME_SYSTEM_KEY, none.toString());
				return report(null, List.of(check(ConfigFileCheck.withoutHome(null), files.iterator().next(), candidate(in))));
			} finally {
				delete(none);
			}
		}

		String directory = null != home ? home : System.getProperty(FCConfig.FRONT_CACHE_HOME_SYSTEM_KEY,
				System.getenv(FCConfig.FRONT_CACHE_HOME_ENVIRONMENT_KEY));
		if (null == directory)
			throw new NoCheck("--home is required - no FRONTCACHE_HOME is set");
		String text = null == candidate ? null : candidate(in);
		ConfigFileCheck check = ConfigFileCheck.withHome(new File(directory));
		if (null != text)
			return report(directory, List.of(check(check, files.iterator().next(), text)));

		List<Checked> checked = new ArrayList<>();
		for (ConfigFile file : ConfigFile.values()) {
			if (null != files && !files.contains(file))
				continue;
			File there = new File(directory, "conf/" + file.getFileName());
			if (there.isFile())
				checked.add(check(check, file, Files.readString(there.toPath(), StandardCharsets.UTF_8)));
			else if (null != files)
				throw new NoCheck("no conf/" + file.getFileName() + " under " + directory);
		}
		if (checked.isEmpty())
			throw new NoCheck("no config file under " + directory + "/conf");
		return report(directory, checked);
	}

	private static Report report(String home, List<Checked> files) {
		return new Report(VERSION, files.stream().allMatch(Checked::valid), BuildInfo.current().getVersion(), home, files);
	}

	private String candidate(InputStream in) throws IOException {
		try {
			return "-".equals(candidate) ? new String(in.readAllBytes(), StandardCharsets.UTF_8)
					: Files.readString(Path.of(candidate), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new NoCheck("can't read " + candidate + ": " + e.getClass().getSimpleName());
		}
	}

	private static Checked check(ConfigFileCheck check, ConfigFile file, String text) {
		String normalized = ConfigFileStore.normalize(text);
		// as the node's own check: a masked view is refused before it is read as the file
		List<String> markers = ConfigRedaction.markerErrors(normalized);
		RulesCheck found = markers.isEmpty() ? check.check(file, normalized)
				: new RulesCheck(markers, List.of(), List.of(), List.of());
		return new Checked(file.getFileName(), found.errors().isEmpty(), found.errors(), found.warnings(), found.notChecked(),
				ConfigFile.GUARD_RULES == file || ConfigFile.BOTS == file ? found.rules().size() : null);
	}

	private static void write(Report report, PrintStream out) {
		for (Checked file : report.files()) {
			out.println(file.file() + ": " + (file.valid() ? "valid" : "REFUSED")
					+ (null == file.rules() ? "" : ", " + file.rules() + (1 == file.rules() ? " rule" : " rules")));
			list(out, "refused", file.validationErrors());
			list(out, "loading it, the node would log", file.warnings());
			list(out, "not checked", file.notChecked());
		}
	}

	private static void list(PrintStream out, String title, List<String> messages) {
		if (messages.isEmpty())
			return;
		out.println("  " + title + ":");
		for (String message : messages)
			out.println("    " + message);
	}

	private static void delete(Path directory) throws IOException {
		try (Stream<Path> paths = Files.walk(directory)) {
			for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
				Files.delete(path);
		}
	}
}
