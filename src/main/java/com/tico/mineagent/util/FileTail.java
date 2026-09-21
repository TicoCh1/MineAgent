package com.tico.mineagent.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Reads only the requested tail of an append-only UTF-8 log. */
public final class FileTail {
	private FileTail() {
	}

	public static List<String> readLastLines(Path path, int limit) throws IOException {
		if (limit <= 0) {
			return List.of();
		}
		try (SeekableByteChannel channel = Files.newByteChannel(path)) {
			long end = channel.size();
			long position = end;
			long start = 0;
			int lines = 0;
			ByteBuffer block = ByteBuffer.allocate(8192);
			search:
			while (position > 0) {
				int length = (int) Math.min(position, block.capacity());
				position -= length;
				channel.position(position);
				block.clear().limit(length);
				readFully(channel, block);
				for (int i = length - 1; i >= 0; i--) {
					if (block.get(i) == '\n' && position + i != end - 1 && ++lines == limit) {
						start = position + i + 1;
						break search;
					}
				}
			}
			if (end - start > Integer.MAX_VALUE) {
				throw new IOException("Capture index tail is too large to read.");
			}
			ByteBuffer tail = ByteBuffer.allocate((int) (end - start));
			channel.position(start);
			readFully(channel, tail);
			return new String(tail.array(), StandardCharsets.UTF_8).lines().toList();
		}
	}

	private static void readFully(SeekableByteChannel channel, ByteBuffer buffer) throws IOException {
		while (buffer.hasRemaining()) {
			if (channel.read(buffer) < 0) {
				throw new IOException("Capture index changed while its tail was being read.");
			}
		}
	}
}
