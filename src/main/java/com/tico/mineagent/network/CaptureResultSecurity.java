package com.tico.mineagent.network;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;

/** Only PNGs decoded and stored by the server upload pipeline may reach a provider. */
public final class CaptureResultSecurity {
    private static final byte[] PNG_SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
    private static final int MAX_TRUSTED_IMAGES = 16384;
    private static final Map<Path, UUID> TRUSTED = new LinkedHashMap<>();
    private CaptureResultSecurity() {}

    public static void validatePng(byte[] bytes, int width, int height) throws IOException {
        if (width < 1 || height < 1 || width > 1920 || height > 1080 || bytes.length < 33
                || bytes.length > CaptureImageChunkPayload.MAX_TOTAL_BYTES
                || !Arrays.equals(PNG_SIGNATURE, Arrays.copyOf(bytes, 8))) throw new IOException("Capture must be a bounded PNG image.");
        ByteBuffer header = ByteBuffer.wrap(bytes);
        if (header.getInt(8) != 13 || header.getInt(12) != 0x49484452
                || header.getInt(16) != width || header.getInt(20) != height) throw new IOException("Capture PNG dimensions do not match the request.");
        var image = ImageIO.read(new ByteArrayInputStream(bytes));
        if (image == null || image.getWidth() != width || image.getHeight() != height) throw new IOException("Capture PNG could not be decoded.");
        image.flush();
    }

    static void trust(Path realPath, UUID owner) {
        synchronized (TRUSTED) {
            TRUSTED.put(realPath.toAbsolutePath().normalize(), owner);
            while (TRUSTED.size() > MAX_TRUSTED_IMAGES) TRUSTED.remove(TRUSTED.keySet().iterator().next());
        }
    }

    public static boolean isTrustedImage(Path path) {
        try {
            Path normalized = path.toAbsolutePath().normalize();
            synchronized (TRUSTED) { if (!TRUSTED.containsKey(normalized)) return false; }
            return Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)
                    && normalized.equals(normalized.toRealPath()) && Files.size(normalized) <= CaptureImageChunkPayload.MAX_TOTAL_BYTES;
        } catch (IOException | RuntimeException exception) { return false; }
    }

    public static void clear(UUID owner) { synchronized (TRUSTED) { TRUSTED.values().removeIf(owner::equals); } }
    public static void clear() { synchronized (TRUSTED) { TRUSTED.clear(); } }
}
