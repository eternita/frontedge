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

import org.frontcache.core.RequestContext;

/**
 * The time a load gives a rule's condition on a URL the load makes up: the rule's own redirect target, the health check,
 * the management paths. Both sides are the file's, an expression that backtracks can take minutes on forty characters, and
 * a Java {@code Matcher} cannot be interrupted - so it is handed a text that stops answering.
 *
 * <p>For a probe only ({@link RequestContext#isGuardProbe()}): a request's text is matched as the {@code String} it is.
 */
final class GuardProbe {

	static final long LIMIT_MILLIS = 500;

	/** After this many rules that did not finish, no more are probed: a check answers before its caller gives up on it. */
	static final int MAX_STALLED = 5;

	private GuardProbe() {
	}

	static CharSequence subject(RequestContext context, String value) {
		return context.isGuardProbe() ? new Timed(value) : value;
	}

	/** @return why the probe has no answer, or null when {@code e} is some other failure */
	static String stalled(Throwable e) {
		if (e instanceof OutOfTime outOfTime)
			return "its condition did not finish on a " + outOfTime.length + "-character probe in " + LIMIT_MILLIS
					+ " ms - an expression that backtracks; the node would spend that on a request";
		if (e instanceof StackOverflowError)
			return "its condition ran out of stack on a short probe - an expression that recurses; it would on a request";
		return null;
	}

	@SuppressWarnings("serial")
	private static final class OutOfTime extends RuntimeException {

		private final int length;

		OutOfTime(int length) {
			super(null, null, false, false);
			this.length = length;
		}
	}

	private static final class Timed implements CharSequence {

		private static final int READS_BETWEEN_LOOKS = 1024;

		private final String text;
		private final long started = System.nanoTime();
		private int reads;

		Timed(String text) {
			this.text = text;
		}

		@Override
		public char charAt(int index) {
			if (READS_BETWEEN_LOOKS == ++reads) {
				reads = 0;
				if (LIMIT_MILLIS * 1_000_000L < System.nanoTime() - started)
					throw new OutOfTime(text.length());
			}
			return text.charAt(index);
		}

		@Override
		public int length() {
			return text.length();
		}

		@Override
		public CharSequence subSequence(int start, int end) {
			return text.subSequence(start, end);
		}

		@Override
		public String toString() {
			return text;
		}
	}
}
