package com.relay.phonelink;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

final class SharedStoragePaths {
    private static final Set<String> PROTECTED = Set.of(
            "lost+found", "system", "vendor", "data", "obb", "root", "proc", "sys", "dev",
            ".android_secure", ".android", "recovery");

    private SharedStoragePaths() {}

    static boolean allows(Path root, Path path) {
        if (!path.normalize().equals(path) || !path.startsWith(root)) return false;
        if (root.equals(path)) return true;
        Path relative = root.relativize(path);
        if (!allowsRelative(relative)) return false;
        Path current = root;
        for (Path part : relative) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) return false;
        }
        return true;
    }
    static boolean allowsRelative(Path relative) {
        if (relative.isAbsolute() || relative.toString().isEmpty() || !relative.normalize().equals(relative)
                || relative.startsWith("..")) return false;
        String top = relative.getName(0).toString().toLowerCase(Locale.ROOT);
        if (PROTECTED.contains(top)) return false;
        // Android/media is shared storage. Keep Android/data, Android/obb and
        // every other Android subtree outside the files exposed by MyPhoneLink.
        if (top.equals("android") && (relative.getNameCount() < 2
                || !relative.getName(1).toString().equalsIgnoreCase("media"))) return false;
        return true;
    }

}
