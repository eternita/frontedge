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

import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;

import org.frontcache.guard.lab.LabCommands;

/**
 * {@code bin/frontcache <subcommand>}: what the distribution runs besides the server. The launcher
 * ({@code FrontcacheJettyServer}'s sibling, outside the war) unpacks the war's libraries and calls {@link #run} over them.
 *
 * <p><b>stdout is the command's output</b> - a {@code --json} report is piped into something - and the core prints to it
 * as it loads ({@code FCConfig}), so {@link #run} points {@code System.out} at stderr before any other class of the core
 * is touched. <b>Logging is this command's own</b>, to stderr: under the node's {@code fc-logback.xml} it would append to
 * the very request log it reads.
 */
public final class FrontcacheCli {

	private static final String LOGBACK_CONFIG = "logback.configurationFile";
	private static final String CLI_LOGBACK = "org/frontcache/cli/fc-cli-logback.xml";

	public static final int USAGE = 64;

	private FrontcacheCli() {
	}

	public static void main(String[] args) {
		System.exit(run(args));
	}

	/** @return the exit status */
	public static int run(String[] args) {
		PrintStream out = System.out;
		System.setOut(System.err);
		System.setProperty(LOGBACK_CONFIG, CLI_LOGBACK);
		try {
			return run(args, out, System.err);
		} finally {
			out.flush();
			System.setOut(out);
		}
	}

	private static int run(String[] args, PrintStream out, PrintStream err) {
		List<String> arguments = Arrays.asList(args);
		String command = arguments.isEmpty() ? "--help" : arguments.get(0);
		if (List.of("help", "--help", "-h").contains(command)) {
			usage(out);
			return 0;
		}
		if (ValidateConfig.NAME.equals(command))
			return ValidateConfig.run(arguments.subList(1, arguments.size()), System.in, out, err);
		if (!LabCommands.NAMES.contains(command)) {
			err.println("unknown command '" + command + "'");
			usage(err);
			return USAGE;
		}
		return LabCommands.run(command, arguments.subList(1, arguments.size()), out, err);
	}

	private static void usage(PrintStream to) {
		to.println("frontcache                     starts the server");
		to.println("frontcache validate-config ... a config file checked before it is installed");
		to.println("frontcache guard-replay ...    a rules file tried on recorded requests");
		to.println("frontcache guard-suggest ...   a rate limit sized from them");
		to.println();
		to.println("frontcache <command> --help says what a command takes.");
	}
}
