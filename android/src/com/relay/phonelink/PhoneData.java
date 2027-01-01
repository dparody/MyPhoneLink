package com.relay.phonelink;

import android.Manifest;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.CallLog;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Telephony;
import android.util.Size;
import android.webkit.MimeTypeMap;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

final class PhoneData {
    interface Writer { void write(OutputStream out) throws Exception; }
    private static final int PAGE = 60;
    private static final long LIMIT = 32L << 30;
    private static final String VOLUME = MediaStore.VOLUME_EXTERNAL_PRIMARY;
    private final MainActivity activity;
    private final ContentResolver resolver;
    private final SharedPreferences prefs;
    private final SharedFiles storage;
    private final ContactBook contactBook;
    private final PhoneGallery phoneGallery;
    private final Map<String, Uri> offered = new ConcurrentHashMap<>();
    private final Map<String, Folder> folders = new ConcurrentHashMap<>();
    private static final class Folder {
        final Uri tree;
        final String document, name;
        Folder(Uri tree, String document, String name) {
            this.tree = tree;
            this.document = document;
            this.name = name;
        }
    }

    PhoneData(MainActivity activity, SharedPreferences prefs) {
        this.activity = activity;
        this.resolver = activity.getContentResolver();
        this.prefs = prefs;
        storage = new SharedFiles(activity);
        contactBook = new ContactBook(resolver);
        phoneGallery = new PhoneGallery(resolver);
        try {
            JSONObject persisted = new JSONObject(prefs.getString("offered", "{}"));
            persisted.keys().forEachRemaining(id -> offered.put(id, Uri.parse(persisted.optString(id))));
        } catch (Exception ignored) {}
    }

    synchronized void offer(Uri uri) {
        if (!offered.containsValue(uri) && offered.size() < 64) {
            offered.put(UUID.randomUUID().toString(), uri);
            prefs.edit().putString("offered", new JSONObject(offered).toString()).apply();
        }
    }

    synchronized int offeredCount() { return offered.size(); }
    synchronized void clearOffers() {
        for (Uri uri : offered.values()) {
            try { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (SecurityException ignored) {}
        }
        offered.clear();
        prefs.edit().remove("offered").apply();
    }

    private boolean has(String permission) {
        return activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void require(String permission, String label) throws IOException {
        if (!has(permission)) throw new IOException("Allow " + label + " in MyPhoneLink on Android to use this feature");
    }

    JSONObject status() throws Exception {
        boolean partial = Build.VERSION.SDK_INT >= 34 && has(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        return new JSONObject().put("photos", Build.VERSION.SDK_INT >= 33 ? has(Manifest.permission.READ_MEDIA_IMAGES) : has(Manifest.permission.READ_EXTERNAL_STORAGE))
                .put("videos", Build.VERSION.SDK_INT >= 33 ? has(Manifest.permission.READ_MEDIA_VIDEO) : has(Manifest.permission.READ_EXTERNAL_STORAGE))
                .put("partial", partial).put("contacts", has(Manifest.permission.READ_CONTACTS))
                .put("sendSms", has(Manifest.permission.SEND_SMS)).put("writeContacts", has(Manifest.permission.WRITE_CONTACTS))
                .put("browseStorage", Environment.isExternalStorageManager()).put("sms", has(Manifest.permission.READ_SMS)).put("calls", has(Manifest.permission.READ_CALL_LOG))
                .put("dial", has(Manifest.permission.CALL_PHONE)).put("install", activity.getPackageManager().canRequestPackageInstalls());
    }

    Writer action(String action, JSONObject args) throws Exception {
        return switch (action) {
            case "status" -> json(status());
            case "gallery" -> json(phoneGallery.list(args, status(), offset(args)));
            case "contacts" -> {
                require(Manifest.permission.READ_CONTACTS, "Contacts");
                yield json(contactBook.list(args.optString("query").trim(), offset(args)));
            }
            case "contact-save" -> {
                require(Manifest.permission.READ_CONTACTS, "Contacts");
                require(Manifest.permission.WRITE_CONTACTS, "Contacts editing");
                contactBook.save(args.getString("id"), args.getString("lookup"), new JSONArray(args.getString("changes")));
                yield json(new JSONObject().put("message", "Contact saved on the phone"));
            }
            case "sms" -> { require(Manifest.permission.READ_SMS, "SMS"); yield json(sms(args)); }
            case "sms-send" -> {
                require(Manifest.permission.SEND_SMS, "SMS sending");
                TextMessages.send(activity.getApplicationContext(), args.getString("number"), args.getString("body"));
                yield json(new JSONObject().put("message", "SMS sent from the phone"));
            }
            case "calls" -> { require(Manifest.permission.READ_CALL_LOG, "Call history"); yield json(calls(args)); }
            case "apps" -> json(apps(args));
            case "files" -> json(files());
            case "file-browse" -> json(storage.browse(args.optString("parent"), offset(args)));
            case "file-rename" -> {
                storage.rename(args.getString("id"), args.getString("name"));
                yield json(new JSONObject().put("message", "File renamed on the phone"));
            }
            case "file-delete" -> {
                storage.delete(args.getString("id"));
                yield json(new JSONObject().put("message", "File deleted from the phone"));
            }
            case "folders" -> json(folders(args.optString("parent")));
            case "thumb" -> thumbnail(media(args.getString("id")));
            case "download" -> download(args);
            case "delete" -> {
                String id = args.getString("id");
                JSONObject result = storage.deleteGallery(Map.of(id, media(id)));
                if (result.has("error")) throw new IOException(result.getString("error"));
                yield json(result.put("message", result.getInt("deleted") == 0
                        ? "This item was already absent from the phone gallery" : "Deleted from the phone gallery"));
            }
            case "gallery-delete" -> {
                JSONArray ids = new JSONArray(args.getString("ids"));
                if (ids.length() == 0 || ids.length() > 150) throw new IOException("Send up to 150 items per batch");
                Map<String, Uri> uris = new java.util.LinkedHashMap<>();
                for (int i = 0; i < ids.length(); i++) {
                    String id = ids.getString(i);
                    uris.put(id, media(id));
                }
                yield json(storage.deleteGallery(uris));
            }
            case "call" -> {
                require(Manifest.permission.CALL_PHONE, "Phone calls");
                String number = args.getString("number");
                if (!number.matches("\\+?[0-9(). -]{1,45}") || !number.matches(".*[0-9].*"))
                    throw new IOException("Choose a valid phone number");
                activity.placeCall(number);
                yield json(new JSONObject().put("message", "Call started on the phone"));
            }
            default -> throw new IOException("Unsupported command");
        };
    }

    static Writer json(JSONObject data) {
        return out -> out.write(data.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private int offset(JSONObject args) { return Math.min(Integer.MAX_VALUE - PAGE, Math.max(0, args.optInt("offset"))); }

    private static JSONObject page(JSONArray items, int offset) throws Exception {
        boolean more = items.length() > PAGE;
        if (more) items.remove(PAGE);
        return new JSONObject().put("items", items).put("next", more ? offset + PAGE : JSONObject.NULL);
    }

    private static boolean position(Cursor cursor, int offset) {
        return cursor != null && (offset == 0 || cursor.moveToPosition(offset - 1));
    }

    private Uri media(String id) throws IOException {
        if (!id.matches("(image|video):[a-zA-Z0-9_-]{1,48}:[0-9]{1,18}")) throw new IOException("Invalid gallery item");
        String[] parts = id.split(":");
        if (!MediaStore.getExternalVolumeNames(activity).contains(parts[1])) throw new IOException("This storage volume is unavailable");
        Uri collection = parts[0].equals("image") ? MediaStore.Images.Media.getContentUri(parts[1])
                : MediaStore.Video.Media.getContentUri(parts[1]);
        return ContentUris.withAppendedId(collection, Long.parseLong(parts[2]));
    }

    private Writer thumbnail(Uri uri) throws IOException {
        Bitmap bitmap = resolver.loadThumbnail(uri, new Size(360, 260), null);
        return out -> {
            try {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 83, out)) throw new IOException("Preview unavailable");
            } finally { bitmap.recycle(); }
        };
    }

    private JSONObject sms(JSONObject args) throws Exception {
        JSONArray items = new JSONArray();
        int offset = offset(args);
        try (Cursor c = resolver.query(Telephony.Sms.CONTENT_URI, new String[]{"address","body","date","type"}, null, null,"date DESC, _id DESC")) {
            if (position(c, offset)) while (items.length() <= PAGE && c.moveToNext()) {
                int type = c.getInt(3);
                String direction = switch (type) { case 1 -> "Received"; case 2 -> "Sent"; case 3 -> "Draft"; case 4, 6 -> "Outbox"; case 5 -> "Failed"; default -> "Message"; };
                items.put(new JSONObject().put("name",c.getString(0)).put("body",c.getString(1))
                        .put("date",c.getLong(2)).put("type",direction));
            }
        }
        return page(items, offset);
    }

    private JSONObject calls(JSONObject args) throws Exception {
        JSONArray items = new JSONArray();
        int offset = offset(args);
        try (Cursor c = resolver.query(CallLog.Calls.CONTENT_URI, new String[]{"name","number","date","type","duration"}, null,null,"date DESC, _id DESC")) {
            if (position(c, offset)) while (items.length() <= PAGE && c.moveToNext()) {
                String direction = switch (c.getInt(3)) {
                    case 1 -> "Incoming"; case 2 -> "Outgoing"; case 3 -> "Missed"; case 4 -> "Voicemail";
                    case 5 -> "Rejected"; case 6 -> "Blocked"; case 7 -> "Answered elsewhere"; default -> "Call";
                };
                items.put(new JSONObject().put("name",c.getString(0)).put("number",c.getString(1))
                        .put("date",c.getLong(2)).put("type",direction).put("duration",c.getLong(4)));
            }
        }
        return page(items, offset);
    }

    private List<ApplicationInfo> launcherApps() {
        PackageManager pm = activity.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ApplicationInfo> apps = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        for (ResolveInfo result : pm.queryIntentActivities(launcher, 0)) {
            ApplicationInfo info = result.activityInfo.applicationInfo;
            if ((info.flags & ApplicationInfo.FLAG_SYSTEM) == 0 &&
                    !info.packageName.equals(activity.getPackageName()) && seen.add(info.packageName)) apps.add(info);
        }
        return apps;
    }

    private JSONObject apps(JSONObject args) throws Exception {
        JSONArray items = new JSONArray();
        int offset = offset(args);
        PackageManager pm = activity.getPackageManager();
        List<ApplicationInfo> apps = launcherApps();
        apps.sort(Comparator.comparing((ApplicationInfo app) -> app.loadLabel(pm).toString().toLowerCase(Locale.ROOT))
                .thenComparing(app -> app.packageName));
        for (int i = offset; i < apps.size() && items.length() <= PAGE; i++) {
            ApplicationInfo app = apps.get(i);
            boolean split = app.splitSourceDirs != null && app.splitSourceDirs.length > 0;
            items.put(new JSONObject().put("id",app.packageName).put("name",app.loadLabel(pm).toString())
                    .put("filename",app.packageName + (split ? ".apks" : ".apk")).put("type",split ? "APKS" : "APK"));
        }
        return page(items, offset);
    }

    private JSONObject files() throws Exception {
        JSONArray items = new JSONArray();
        for (var entry : offered.entrySet()) {
            try (Cursor c = resolver.query(entry.getValue(),new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},null,null,null)) {
                if (c != null && c.moveToFirst()) items.put(new JSONObject().put("id",entry.getKey())
                        .put("name",c.getString(0)).put("size",c.getLong(1)).put("mime",resolver.getType(entry.getValue())));
            } catch (SecurityException ignored) {}
        }
        return new JSONObject().put("items",items);
    }

    private JSONObject folders(String parent) throws Exception {
        JSONArray items = new JSONArray();
        if (parent.isEmpty()) {
            for (UriPermission grant : resolver.getPersistedUriPermissions()) {
                Uri tree = grant.getUri();
                if (!grant.isWritePermission() || !DocumentsContract.isTreeUri(tree)) continue;
                String doc = DocumentsContract.getTreeDocumentId(tree);
                Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, doc);
                try (Cursor c = resolver.query(uri,new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)) {
                    if (c != null && c.moveToFirst()) addFolder(items,new Folder(tree,doc,c.getString(0)));
                } catch (SecurityException ignored) {}
            }
        } else {
            Folder folder = getFolder(parent);
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(folder.tree,folder.document);
            try (Cursor c = resolver.query(children,new String[]{"document_id","_display_name","mime_type"},null,null,null)) {
                while (c != null && c.moveToNext()) if (DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2)))
                    addFolder(items,new Folder(folder.tree,c.getString(0),c.getString(1)));
            }
        }
        return new JSONObject().put("items",items);
    }

    private void addFolder(JSONArray items, Folder folder) throws Exception {
        String id = UUID.nameUUIDFromBytes((folder.tree.toString() + "\n" + folder.document).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        folders.put(id,folder);
        items.put(new JSONObject().put("id",id).put("name",folder.name));
    }

    private Folder getFolder(String id) throws IOException {
        Folder folder = folders.get(id);
        if (folder != null) for (UriPermission grant : resolver.getPersistedUriPermissions())
            if (grant.isWritePermission() && folder.tree.equals(grant.getUri())) return folder;
        throw new IOException("Choose a phone folder again");
    }

    private Writer download(JSONObject args) throws Exception {
        String id = args.getString("id");
        return switch (args.getString("kind")) {
            case "media" -> stream(media(id));
            case "storage" -> out -> {
                try (InputStream in = storage.open(id)) { copy(in, out, LIMIT); }
            };
            case "file" -> {
                Uri uri = offered.get(id);
                if (uri == null) throw new IOException("This file is no longer shared on the phone");
                yield stream(uri);
            }
            case "app" -> {
                ApplicationInfo app = launcherApps().stream().filter(info -> info.packageName.equals(id)).findFirst()
                        .orElseThrow(() -> new IOException("This app is no longer available"));
                yield out -> {
                    if (app.splitSourceDirs == null || app.splitSourceDirs.length == 0) {
                        try (InputStream in = new FileInputStream(app.sourceDir)) { copy(in,out,LIMIT); }
                    } else {
                        ZipOutputStream zip = new ZipOutputStream(out);
                        zip.setLevel(0);
                        zipEntry(zip,"base.apk",app.sourceDir);
                        for (String path : app.splitSourceDirs) zipEntry(zip,new File(path).getName(),path);
                        zip.finish();
                    }
                };
            }
            default -> throw new IOException("Unknown file type");
        };
    }

    private Writer stream(Uri uri) { return out -> {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IOException("The phone could not open this file");
            copy(in,out,LIMIT);
        }
    }; }

    private static void zipEntry(ZipOutputStream zip, String name, String path) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        try (InputStream in = new FileInputStream(path)) { copy(in,zip,LIMIT); }
        zip.closeEntry();
    }

    JSONObject receive(JSONObject args, InputStream source) throws Exception {
        String name = args.getString("name");
        if (name.trim().isEmpty() || name.contains("/") || name.contains("\\") || name.equals(".") || name.equals(".."))
            throw new IOException("Invalid filename");
        String extension = MimeTypeMap.getFileExtensionFromUrl("https://local/" + Uri.encode(name));
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.toLowerCase(Locale.ROOT));
        if (mime == null) mime = URLConnection.guessContentTypeFromName(name);
        if (mime == null) {
            String supplied = args.optString("mime");
            mime = supplied.matches("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+") ? supplied : "application/octet-stream";
        }
        if (args.optString("install").equals("true")) {
            install(name, source);
            return new JSONObject().put("message","Installation requested on the phone");
        }

        String chosen = args.optString("folder");
        boolean gallery = mime.startsWith("image/") || mime.startsWith("video/");
        Uri uri;
        String destination;
        if (!chosen.isEmpty()) {
            Folder folder = getFolder(chosen);
            uri = DocumentsContract.createDocument(resolver,
                    DocumentsContract.buildDocumentUriUsingTree(folder.tree,folder.document),mime,name);
            destination = folder.name;
        } else {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
            values.put(MediaStore.MediaColumns.MIME_TYPE,mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,gallery ? Environment.DIRECTORY_DCIM : Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING,1);
            Uri collection = mime.startsWith("image/") ? MediaStore.Images.Media.getContentUri(VOLUME) :
                    mime.startsWith("video/") ? MediaStore.Video.Media.getContentUri(VOLUME) : MediaStore.Downloads.getContentUri(VOLUME);
            uri = resolver.insert(collection, values);
            destination = gallery ? Environment.DIRECTORY_DCIM : Environment.DIRECTORY_DOWNLOADS;
        }
        if (uri == null) throw new IOException("The destination could not create this file");
        boolean complete = false;
        try {
            try (OutputStream out = resolver.openOutputStream(uri,"w")) {
                if (out == null) throw new IOException("The destination could not open this file");
                copy(source, out, LIMIT);
            }
            if (chosen.isEmpty()) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.IS_PENDING,0);
                if (resolver.update(uri,values,null,null) != 1) throw new IOException("Android could not publish the file");
            }
            complete = true;
        } finally {
            if (!complete) {
                try {
                    if (chosen.isEmpty()) resolver.delete(uri,null,null);
                    else DocumentsContract.deleteDocument(resolver,uri);
                } catch (Exception ignored) {}
            }
        }
        return new JSONObject().put("message","Saved to " + destination);
    }

    private void install(String name, InputStream source) throws Exception {
        PackageManager pm = activity.getPackageManager();
        if (!pm.canRequestPackageInstalls()) throw new IOException("Allow app installs from MyPhoneLink in Android settings first");
        String lower = name.toLowerCase(Locale.ROOT);
        if (!(lower.endsWith(".apk") || lower.endsWith(".apks"))) throw new IOException("Choose an APK or a MyPhoneLink APKS archive");
        if (!activity.beginInstall()) throw new IOException("Finish the current installation on the phone first");
        int id = -1;
        boolean committed = false;
        PackageInstaller installer = pm.getPackageInstaller();
        try {
            var params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
            id = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(id)) {
                if (lower.endsWith(".apk")) {
                    try (OutputStream out = session.openWrite("base.apk",0,-1)) {
                        copy(source,out,LIMIT);
                        session.fsync(out);
                    }
                } else {
                    ZipInputStream zip = new ZipInputStream(source);
                    var names = new HashSet<String>();
                    long total = 0;
                    for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                        String apk = entry.getName();
                        if (!apk.matches("[A-Za-z0-9._-]{1,180}\\.apk") || !names.add(apk) || names.size() > 100)
                            throw new IOException("Use an APKS archive exported by MyPhoneLink");
                        try (OutputStream out = session.openWrite(apk,0,-1)) {
                            total += copy(zip,out,LIMIT - total);
                            session.fsync(out);
                        }
                        zip.closeEntry();
                    }
                    if (!names.contains("base.apk")) throw new IOException("The archive is missing base.apk");
                }
                Intent result = new Intent(activity,InstallReceiver.class).setAction(InstallReceiver.ACTION);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
                session.commit(PendingIntent.getBroadcast(activity,id,result,flags).getIntentSender());
                committed = true;
            }
        } finally {
            if (!committed) {
                if (id >= 0) try { installer.abandonSession(id); } catch (Exception ignored) {}
                activity.endInstall();
            }
        }
    }

    private static long copy(InputStream in, OutputStream out, long limit) throws IOException {
        byte[] buffer = new byte[128 * 1024];
        long total = 0;
        for (int count; (count = in.read(buffer)) != -1; ) {
            total += count;
            if (total > limit) throw new IOException("Files must be 32 GiB or smaller");
            out.write(buffer,0,count);
        }
        return total;
    }
}
