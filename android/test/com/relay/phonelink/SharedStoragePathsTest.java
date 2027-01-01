package com.relay.phonelink;

import java.nio.file.Files;
import java.nio.file.Path;

public final class SharedStoragePathsTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("myphonelink-storage-test");
        Path link = root.resolve("PicturesLink");
        try {
            assertAllowed(root, "DCIM/Camera/test.jpg", true);
            assertAllowed(root, "Pictures/test.jpg", true);
            assertAllowed(root, "Pictures/WhatsApp/test.jpg", true);
            assertAllowed(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/test.jpg", true);
            assertAllowed(root, "Android/media", true);
            assertAllowed(root, "Android", false);
            assertAllowed(root, "Android/data/com.whatsapp/private.db", false);
            assertAllowed(root, "Android/obb/com.whatsapp/private.obb", false);
            assertAllowed(root, "Android/mediadata/private.db", false);
            assertAllowed(root, "Android/media/../data/private.db", false);
            assertAllowed(root, "../escape.jpg", false);
            Files.createSymbolicLink(link, root.resolve("Android/data"));
            assertAllowed(root, "PicturesLink/private.db", false);
        } finally {
            Files.deleteIfExists(link);
            Files.delete(root);
        }
    }

    private static void assertAllowed(Path root, String path, boolean expected) {
        if (SharedStoragePaths.allows(root, root.resolve(path)) != expected) {
            throw new AssertionError("Unexpected permission for " + path);
        }
    }
}
