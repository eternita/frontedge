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

import java.io.PrintStream;
import java.util.List;

/** The rule lab's commands by name: {@code guard-replay} and {@code guard-suggest}. */
public final class LabCommands {

	public static final List<String> NAMES = List.of(GuardReplay.NAME, GuardSuggest.NAME);

	private static final int FAILED = 1;
	private static final int USAGE = 64;

	private LabCommands() {
	}

	/** @return the exit status */
	public static int run(String command, List<String> arguments, PrintStream out, PrintStream err) {
		boolean replay = GuardReplay.NAME.equals(command);
		if (arguments.contains("--help") || arguments.contains("-h")) {
			out.print(replay ? GuardReplay.USAGE : GuardSuggest.USAGE);
			return 0;
		}
		if (arguments.isEmpty()) {
			err.print(replay ? GuardReplay.USAGE : GuardSuggest.USAGE);
			return USAGE;
		}
		try {
			return replay ? GuardReplay.run(arguments, out) : GuardSuggest.run(arguments, out);
		} catch (LabException e) {
			err.println(command + ": " + e.getMessage());
			return FAILED;
		}
	}
}
