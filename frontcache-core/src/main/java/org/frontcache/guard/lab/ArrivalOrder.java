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

import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.function.Consumer;

import org.frontcache.reqlog.RequestLogLine;

/**
 * Puts a log back into the order its requests arrived in: a line is written when its request completes. Lines wait
 * {@value #WINDOW_MILLIS} ms of the log's time for one that arrived before them; one later than that is handed on where
 * it stands, and counted.
 */
final class ArrivalOrder {

	static final long WINDOW_MILLIS = 60_000;

	private record Waiting(long arrival, long number, RequestLogLine line) {
	}

	private final PriorityQueue<Waiting> waiting = new PriorityQueue<>(
			Comparator.comparingLong(Waiting::arrival).thenComparingLong(Waiting::number));
	private final Consumer<RequestLogLine> sink;
	private long number;
	private long newest = Long.MIN_VALUE;
	private long handedOn = Long.MIN_VALUE;
	private long outOfOrder;

	ArrivalOrder(Consumer<RequestLogLine> sink) {
		this.sink = sink;
	}

	void add(RequestLogLine line) {
		if (line.arrival() < handedOn)
			outOfOrder++;
		waiting.add(new Waiting(line.arrival(), number++, line));
		newest = Math.max(newest, line.time());
		while (!waiting.isEmpty() && waiting.peek().arrival() <= newest - WINDOW_MILLIS)
			handOn();
	}

	/** The log ended. */
	void end() {
		while (!waiting.isEmpty())
			handOn();
	}

	private void handOn() {
		Waiting next = waiting.poll();
		handedOn = Math.max(handedOn, next.arrival());
		sink.accept(next.line());
	}

	long outOfOrder() {
		return outOfOrder;
	}
}
