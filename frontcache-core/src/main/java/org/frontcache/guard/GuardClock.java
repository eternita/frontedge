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

import java.util.function.LongSupplier;

/**
 * The guard's clock: what {@code rate:} windows and {@code pace:} schedules are measured on. Monotonic - never the wall
 * clock: an NTP step backwards on a wall-clock window id would reset - or refuse - every client at once, silently and
 * fleet-wide.
 *
 * <p><b>It can be replaced</b> - {@code guard-replay} runs the limiter on a request log's clock - <b>only in a JVM that
 * never created an engine, and an engine refuses to start in a JVM whose clock was replaced.</b> Both halves matter: a
 * node whose clock runs at a log's pace refuses its visitors by it, and a replay inside a serving node would count in
 * the live counters and publish events a plugin bans real addresses on. The limiter reads one volatile field per call
 * for it; nothing else on the request path changed.
 */
public final class GuardClock {

	private static final long NANO_BASE = System.nanoTime();

	private static volatile LongSupplier replacedMicros;

	private static boolean engineCreated;

	private GuardClock() {
	}

	/** @return microseconds of the guard's clock */
	public static long nowMicros() {
		LongSupplier replaced = replacedMicros;
		return (null == replaced) ? (System.nanoTime() - NANO_BASE) / 1000L : replaced.getAsLong();
	}

	/** @return milliseconds of the same clock */
	public static long nowMillis() {
		return nowMicros() / 1000L;
	}

	/**
	 * Runs the guard on another clock, for the life of this JVM.
	 *
	 * @param micros a clock that never goes back, starting near 0 (a pace's schedule holds 48 bits of microseconds)
	 * @throws IllegalStateException in a JVM that has, or had, an engine
	 */
	public static synchronized void replace(LongSupplier micros) {
		if (engineCreated)
			throw new IllegalStateException("this JVM has run a Frontcache engine - its guard's clock cannot be replaced");
		replacedMicros = micros;
	}

	/**
	 * An engine is being created: from now on the clock cannot be replaced.
	 *
	 * @throws IllegalStateException when it was
	 */
	public static synchronized void engineStarts() {
		if (null != replacedMicros)
			throw new IllegalStateException("this JVM's guard clock was replaced (a replay of a request log) -"
					+ " a Frontcache engine cannot run on it");
		engineCreated = true;
	}

	/** for tests, which share one JVM with the engine's */
	static synchronized void reset() {
		replacedMicros = null;
		engineCreated = false;
	}
}
