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

/**
 * A rule's condition did not finish on a probe of the load's ({@link GuardProbe}). A check refuses the line for it, as for
 * any other {@link GuardConfigException}; a load keeps the rule, and says so.
 */
@SuppressWarnings("serial")
public class GuardProbeException extends GuardConfigException {

	GuardProbeException(String message) {
		super(message);
	}
}
