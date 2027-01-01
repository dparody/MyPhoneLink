package com.relay.phonelink;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;

final class PhoneGallery {
    private static final int PAGE = 60;
    private static final Set<String> RAW = Set.of("dng", "cr2", "cr3", "crw", "nef", "nrw", "arw",
            "srf", "sr2", "raf", "rw2", "orf", "pef", "x3f", "raw", "rwl", "3fr", "iiq", "kdc", "dcr", "srw");
    private static final String[] COLUMNS = {
            "_id", "_display_name", "datetaken", "date_added", "_size", "mime_type", "volume_name"
    };
    private final ContentResolver resolver;

    PhoneGallery(ContentResolver resolver) { this.resolver = resolver; }

    JSONObject list(JSONObject args, JSONObject permission, int offset) throws Exception {
        String kind = args.optString("kind");
        boolean partial = permission.getBoolean("partial");
        boolean photos = !kind.equals("video") && (permission.getBoolean("photos") || partial);
        boolean videos = !kind.equals("image") && (permission.getBoolean("videos") || partial);
        if (!photos && !videos) throw new IOException("Allow Photos and videos in MyPhoneLink on Android to browse this gallery");
        String filter = args.optString("format");

        ArrayList<Source> sources = new ArrayList<>();
        JSONArray items = new JSONArray();
        try {
            if (photos) open(sources, MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true);
            if (videos) open(sources, MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), false);
            int matched = 0;
            while (items.length() <= PAGE) {
                Source next = null;
                for (Source source : sources) {
                    if (source.available && (next == null || source.date() > next.date())) next = source;
                }
                if (next == null) break;
                Cursor c = next.cursor;
                String filename = c.getString(1);
                String mime = c.getString(5);
                String format = next.photo ? format(filename, mime) : "video";
                if ((!next.photo || filter.isEmpty() || format.equals(filter) || filter.equals("jpg-raw") && !format.isEmpty()) && matched++ >= offset) {
                    String type = next.photo ? "image" : "video";
                    items.put(new JSONObject().put("id", type + ":" + c.getString(6) + ":" + c.getLong(0))
                            .put("name", filename).put("type", type).put("format", format)
                            .put("date", next.date()).put("size", c.getLong(4)).put("mime", mime));
                }
                next.available = c.moveToNext();
            }
        } finally {
            for (Source source : sources) source.cursor.close();
        }
        boolean more = items.length() > PAGE;
        if (more) items.remove(PAGE);
        return new JSONObject().put("items", items).put("next", more ? offset + PAGE : JSONObject.NULL);
    }

    private void open(ArrayList<Source> sources, Uri uri, boolean photo) {
        // Separate capture timestamps from the fallback so each cursor stays sorted on its own.
        add(sources, resolver.query(uri, COLUMNS, "datetaken > 0", null, "datetaken DESC, _id DESC"), photo);
        add(sources, resolver.query(uri, COLUMNS, "datetaken IS NULL OR datetaken <= 0", null,
                "date_added DESC, _id DESC"), photo);
    }

    private static void add(ArrayList<Source> sources, Cursor cursor, boolean photo) {
        if (cursor != null) sources.add(new Source(cursor, photo));
    }

    static String format(String filename, String mime) {
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        String extension = name.substring(name.lastIndexOf('.') + 1);
        if (RAW.contains(extension) || mime != null && (mime.startsWith("image/x-raw") ||
                mime.equals("image/dng") || mime.equals("image/x-adobe-dng"))) return "raw";
        if (extension.equals("jpg") || extension.equals("jpeg") || mime != null && mime.equalsIgnoreCase("image/jpeg")) return "jpg";
        return "";
    }

    private static final class Source {
        final Cursor cursor;
        final boolean photo;
        boolean available;

        Source(Cursor cursor, boolean photo) {
            this.cursor = cursor;
            this.photo = photo;
            available = cursor.moveToFirst();
        }

        long date() {
            long taken = cursor.getLong(2);
            return taken > 0 ? taken : cursor.getLong(3) * 1000;
        }
    }
}
