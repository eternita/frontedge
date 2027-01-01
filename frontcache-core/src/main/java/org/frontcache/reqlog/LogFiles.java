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
package org.frontcache.reqlog;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipInputStream;

/** Opens a log file as the text it holds - plain, {@code .gz}, or the {@code .zip} the shipped logging config rolls to. */
public final class LogFiles {

	private static final int BUFFER = 64 * 1024;

	private LogFiles() {
	}

	/** Whether the file is an archive {@link #open} unpacks. */
	public static boolean isCompressed(String name) {
		return name.endsWith(".zip") || name.endsWith(".gz");
	}

	public static InputStream open(File source) throws IOException {
		String name = source.getName();
		InputStream file = new BufferedInputStream(new FileInputStream(source), BUFFER);
		try {
			if (name.endsWith(".gz"))
				return new GZIPInputStream(file, BUFFER);
			if (name.endsWith(".zip")) {
				ZipInputStream zip = new ZipInputStream(file);
				if (null == zip.getNextEntry())
					throw new IOException("an empty archive");
				return new ZipEntries(zip);
			}
			return file;
		} catch (IOException | RuntimeException e) {
			file.close();
			throw e;
		}
	}

	/** Every entry of a zip, read as one stream - logback writes one, but a hand-made archive may hold more. */
	private static final class ZipEntries extends InputStream {

		private final ZipInputStream zip;

		ZipEntries(ZipInputStream zip) {
			this.zip = zip;
		}

		@Override
		public int read() throws IOException {
			byte[] one = new byte[1];
			return (-1 == read(one, 0, 1)) ? -1 : (one[0] & 0xff);
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			while (true) {
				int read = zip.read(buffer, offset, length);
				if (-1 != read)
					return read;
				if (null == zip.getNextEntry())
					return -1;
			}
		}

		@Override
		public void close() throws IOException {
			zip.close();
		}
	}
}
