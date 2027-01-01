package com.relay.phonelink;

import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.DocumentsContract;
import android.media.MediaScannerConnection;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.webkit.MimeTypeMap;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class SharedFiles {
    private static final int PAGE = 60;
    private final Context context;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    private static final class Entry {
        final Path root, path;
        final String name;
        final boolean folder;

        Entry(Path root, Path path, String name, boolean folder) {
            this.root = root;
            this.path = path;
            this.name = name;
            this.folder = folder;
        }
    }

    SharedFiles(Context context) { this.context = context; }

    private void requireAccess() throws IOException {
        if (!Environment.isExternalStorageManager())
            throw new IOException("On Android, open MyPhoneLink and enable Shared storage access under Files & folders.");
    }

    private ArrayList<Entry> roots() throws IOException {
        ArrayList<Entry> result = new ArrayList<>();
        for (StorageVolume volume : context.getSystemService(StorageManager.class).getStorageVolumes()) {
            if (volume.getDirectory() == null || !Environment.MEDIA_MOUNTED.equals(volume.getState())
                    && !Environment.MEDIA_MOUNTED_READ_ONLY.equals(volume.getState())) continue;
            Path path;
            try { path = volume.getDirectory().toPath().toRealPath(); }
            catch (IOException e) { continue; }
            result.add(new Entry(path, path, volume.getDescription(context), true));
        }
        return result;
    }

    private String register(Entry entry) {
        String id = UUID.nameUUIDFromBytes(entry.path.toString().getBytes(StandardCharsets.UTF_8)).toString();
        entries.put(id, entry);
        return id;
    }

    private Entry resolve(String id, boolean folder) throws IOException {
        requireAccess();
        Entry entry = entries.get(id);
        if (entry == null || entry.folder != folder || roots().stream().noneMatch(root -> root.path.equals(entry.root))
                || !SharedStoragePaths.allows(entry.root, entry.path) || !entry.path.toRealPath().equals(entry.path)
                || !(folder ? Files.isDirectory(entry.path, LinkOption.NOFOLLOW_LINKS)
                            : Files.isRegularFile(entry.path, LinkOption.NOFOLLOW_LINKS)))
            throw new IOException("This item is no longer available. Refresh the folder.");
        return entry;
    }

    JSONObject browse(String parent, int offset) throws Exception {
        requireAccess();
        ArrayList<Entry> items;
        if (parent.isEmpty()) {
            items = roots();
        } else {
            Entry folder = resolve(parent, true);
            items = new ArrayList<>();
            try (var children = Files.newDirectoryStream(folder.path)) {
                for (Path child : children) {
                    if (!SharedStoragePaths.allows(folder.root, child)) continue;
                    boolean directory = Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS);
                    if (directory || Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) {
                        items.add(new Entry(folder.root, child, child.getFileName().toString(), directory));
                    }
                }
            }
            if (folder.path.equals(folder.root)) {
                Path sharedMedia = folder.root.resolve("Android").resolve("media");
                if (SharedStoragePaths.allows(folder.root, sharedMedia)
                        && Files.isDirectory(sharedMedia, LinkOption.NOFOLLOW_LINKS))
                    items.add(new Entry(folder.root, sharedMedia, "Android media", true));
            }
        }
        items.sort(Comparator.comparing((Entry entry) -> !entry.folder)
                .thenComparing(entry -> entry.name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(entry -> entry.name));
        JSONArray results = new JSONArray();
        for (int i = offset; i < items.size() && i < offset + PAGE; i++) {
            Entry entry = items.get(i);
            JSONObject row = new JSONObject().put("id", register(entry)).put("name", entry.name)
                    .put("folder", entry.folder);
            if (!entry.folder) {
                try { row.put("size", Files.size(entry.path)); }
                catch (IOException e) { continue; }
                row.put("mime", MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                        MimeTypeMap.getFileExtensionFromUrl(android.net.Uri.encode(entry.name)).toLowerCase(Locale.ROOT)));
            }
            results.put(row);
        }
        return new JSONObject().put("items", results).put("next", offset + PAGE < items.size() ? offset + PAGE : JSONObject.NULL);
    }

    InputStream open(String id) throws IOException {
        return Files.newInputStream(resolve(id, false).path, LinkOption.NOFOLLOW_LINKS);
    }

    synchronized void rename(String id, String name) throws IOException {
        Entry entry = resolve(id, false);
        if (name.trim().isEmpty() || name.equals(".") || name.equals("..") || name.indexOf('/') >= 0
                || name.indexOf('\\') >= 0 || name.codePoints().anyMatch(Character::isISOControl)
                || name.getBytes(StandardCharsets.UTF_8).length > 255)
            throw new IOException("Enter a valid filename");
        if (entry.name.equals(name)) return;
        Path target = entry.path.resolveSibling(name);
        if (!SharedStoragePaths.allows(entry.root, target)) throw new IOException("This filename is reserved");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new IOException("A file already has that name");
        Files.move(entry.path, target);
        entries.remove(id);
        MediaScannerConnection.scanFile(context, new String[]{entry.path.toString(), target.toString()}, null, null);
    }

    // Windows confirms deletion. Verify both the local file and its gallery entry.
    synchronized JSONObject deleteGallery(Map<String, Uri> items) throws Exception {
        boolean allFiles = Environment.isExternalStorageManager();
        var volumes = allFiles ? roots() : new ArrayList<Entry>();
        var grants = context.getContentResolver().getPersistedUriPermissions();
        JSONArray deleted = new JSONArray();
        JSONArray missing = new JSONArray();
        JSONArray failures = new JSONArray();
        for (var item : items.entrySet()) {
            try {
                Boolean removed = grants.isEmpty() && allFiles ? null
                        : deleteGrantedMedia(item.getValue(), grants, !allFiles);
                if (removed == null) removed = deleteGalleryItem(item.getValue(), volumes);
                if (removed) deleted.put(item.getKey());
                else missing.put(item.getKey());
            } catch (IOException | SecurityException | IllegalArgumentException e) {
                String message = e instanceof SecurityException
                        ? "Android denied deletion for this item. Check Shared storage access and the item’s folder."
                        : e.getMessage();
                failures.put(new JSONObject().put("id", item.getKey())
                        .put("message", message == null ? "Android could not delete this item." : message));
            }
        }

        JSONObject result = new JSONObject().put("deleted", deleted.length()).put("deletedIds", deleted)
                .put("missingIds", missing).put("failures", failures);
        if (failures.length() > 0) result.put("error", failures.getJSONObject(0).getString("message"));
        return result;
    }

    private Boolean deleteGrantedMedia(Uri uri, java.util.List<UriPermission> grants, boolean required) throws IOException {
        var resolver = context.getContentResolver();
        String folder, filename, volume;
        try (Cursor cursor = resolver.query(uri, new String[]{MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.VOLUME_NAME}, null, null, null)) {
            if (cursor == null) throw new IOException("Android’s gallery index is unavailable. Try again.");
            if (!cursor.moveToFirst()) return false;
            folder = cursor.getString(0);
            filename = cursor.getString(1);
            volume = cursor.getString(2);
        }
        if (folder == null || filename == null || filename.isEmpty() || filename.indexOf('/') >= 0 || filename.indexOf('\\') >= 0) {
            if (!required) return null;
            throw new IOException("Android did not provide a local shared folder for this item.");
        }
        Path file = Paths.get(folder).resolve(filename);
        if (!SharedStoragePaths.allowsRelative(file))
            throw new IOException("This item is outside Android’s shared media folders.");

        String volumeId = documentVolumeId(volume);
        for (UriPermission grant : grants) {
            Uri tree = grant.getUri();
            if (!grant.isWritePermission() || !grant.isReadPermission() || !DocumentsContract.isTreeUri(tree)
                    || !"com.android.externalstorage.documents".equals(tree.getAuthority())) continue;
            String folderId = DocumentsContract.getTreeDocumentId(tree);
            String[] parts = folderId.split(":", 2);
            if (parts.length != 2 || !parts[0].equalsIgnoreCase(volumeId) || parts[1].isEmpty()) continue;
            Path granted = Paths.get(parts[1]);
            if (!SharedStoragePaths.allowsRelative(granted) || !file.startsWith(granted) || file.equals(granted))
                continue;

            Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, folderId);
            Uri child = DocumentsContract.buildDocumentUriUsingTree(tree, parts[0] + ":" + file);
            if (!DocumentsContract.isChildDocument(resolver, parent, child))
                throw new IOException("Android could not verify that this item belongs to the allowed folder.");
            try (Cursor doc = resolver.query(child, new String[]{DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_FLAGS}, null, null, null)) {
                if (doc == null || !doc.moveToFirst())
                    throw new IOException("The item could not be read from the allowed folder. Refresh the gallery.");
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(doc.getString(0))
                        || (doc.getInt(1) & DocumentsContract.Document.FLAG_SUPPORTS_DELETE) == 0)
                    throw new IOException("Android does not allow this item to be deleted through the folder grant.");
            }
            if (!DocumentsContract.deleteDocument(resolver, child))
                throw new IOException("Android could not delete the item from the allowed folder.");
            try (Cursor row = resolver.query(uri, new String[]{MediaStore.MediaColumns._ID}, null, null, null)) {
                if (row == null || row.moveToFirst())
                    throw new IOException("The document was removed. Android has not yet confirmed the gallery update.");
            }
            return true;
        }
        if (!required) return null;
        throw new IOException("On Android, use Allow a phone folder to grant Internal shared storage → Pictures "
                + "or the folder containing this item. Shared storage access also works for local shared media.");
    }

    private String documentVolumeId(String mediaVolume) {
        for (StorageVolume volume : context.getSystemService(StorageManager.class).getStorageVolumes()) {
            if (mediaVolume != null && mediaVolume.equals(volume.getMediaStoreVolumeName())) {
                if (volume.isPrimary()) return "primary";
                if (volume.getUuid() != null) return volume.getUuid();
            }
        }
        return "";
    }

    private String galleryPath(Uri uri) throws IOException {
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{MediaStore.MediaColumns.DATA}, null, null, null)) {
            if (cursor == null) throw new IOException("Android’s gallery index is unavailable. Try again.");
            if (!cursor.moveToFirst()) return null;
            if (cursor.isNull(0) || cursor.getString(0).isEmpty())
                throw new IOException("This gallery item does not have a local shared-storage file.");
            return cursor.getString(0);
        }
    }

    private boolean deleteGalleryItem(Uri uri, ArrayList<Entry> volumes) throws IOException {
        String indexed = galleryPath(uri);
        if (indexed == null) return false;
        Path source = Paths.get(indexed);
        if (!source.isAbsolute() || source.getParent() == null)
            throw new IOException("This gallery item does not have a valid shared-storage path.");
        Path path = canonicalMediaPath(source);
        Path root = volumes.stream().map(volume -> volume.root)
                .filter(volume -> SharedStoragePaths.allows(volume, path)).findFirst()
                .orElseThrow(() -> new IOException("This item is outside Android’s shared media folders."));
        BasicFileAttributes before = Files.notExists(path, LinkOption.NOFOLLOW_LINKS)
                ? null : Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (before != null && !before.isRegularFile())
            throw new IOException("The selected gallery path is not a regular file.");

        var resolver = context.getContentResolver();
        String[] snapshot = { indexed };
        String selection = MediaStore.MediaColumns.DATA + "=?";
        try {
            resolver.delete(uri, selection, snapshot);
        } catch (SecurityException e) {
            // A storage provider can restrict row deletion independently of the
            // user's existing shared-file access. Handle the file through that grant.
        }

        String current = galleryPath(uri);
        if (current != null && !current.equals(indexed))
            throw new IOException("This gallery item moved. Refresh the gallery and select it again.");
        if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
            var now = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (before == null || !now.isRegularFile() || !SharedStoragePaths.allows(root, path)
                    || before.fileKey() != null && !before.fileKey().equals(now.fileKey())
                    || before.size() != now.size() || !before.lastModifiedTime().equals(now.lastModifiedTime()))
                throw new IOException("This file changed. Refresh the gallery and select it again.");
            Files.delete(path);
        }
        if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Android still shows the file on storage.");

        current = galleryPath(uri);
        if (indexed.equals(current)) {
            try {
                resolver.delete(uri, selection, snapshot);
            } catch (SecurityException ignored) {
                // The scan below can reconcile a stale index entry.
            }
            if (galleryPath(uri) != null) {
                MediaScannerConnection.scanFile(context, new String[]{path.toString()}, null, null);
                throw new IOException("The file was removed. Android still shows a gallery entry and is refreshing its index.");
            }
        } else if (current != null) {
            throw new IOException("The original file was removed, but the gallery entry now points to a different file.");
        }
        return true;
    }

    private static Path canonicalMediaPath(Path path) throws IOException {
        try {
            // Preserve the file name to ensure a symbolic link itself is never deleted.
            return path.getParent().toRealPath().resolve(path.getFileName());
        } catch (NoSuchFileException e) {
            // A provider entry may outlive its parent directory after an external deletion.
            return path.normalize();
        }
    }

    synchronized void delete(String id) throws IOException {
        Entry entry = resolve(id, false);
        Files.delete(entry.path);
        entries.remove(id);
        MediaScannerConnection.scanFile(context, new String[]{entry.path.toString()}, null, null);
    }
}
