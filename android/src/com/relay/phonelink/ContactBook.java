package com.relay.phonelink;

import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds;
import android.provider.ContactsContract.Contacts;
import android.provider.ContactsContract.Data;
import android.provider.ContactsContract.RawContacts;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ContactBook {
    private static final int PAGE = 60;
    private static final String NAME = CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE;
    private static final String PHONE = CommonDataKinds.Phone.CONTENT_ITEM_TYPE;
    private static final String EMAIL = CommonDataKinds.Email.CONTENT_ITEM_TYPE;
    private static final String ADDRESS = CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE;
    private static final String ORGANIZATION = CommonDataKinds.Organization.CONTENT_ITEM_TYPE;
    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry(NAME, "Name"), Map.entry(PHONE, "Phone"), Map.entry(EMAIL, "Email"),
            Map.entry(ADDRESS, "Address"), Map.entry(ORGANIZATION, "Organization"),
            Map.entry(CommonDataKinds.Note.CONTENT_ITEM_TYPE, "Note"),
            Map.entry(CommonDataKinds.Nickname.CONTENT_ITEM_TYPE, "Nickname"),
            Map.entry(CommonDataKinds.Website.CONTENT_ITEM_TYPE, "Website"),
            Map.entry(CommonDataKinds.Relation.CONTENT_ITEM_TYPE, "Relationship"),
            Map.entry(CommonDataKinds.Event.CONTENT_ITEM_TYPE, "Date"),
            Map.entry(CommonDataKinds.SipAddress.CONTENT_ITEM_TYPE, "SIP address"),
            Map.entry(CommonDataKinds.Im.CONTENT_ITEM_TYPE, "Instant message"));
    private final ContentResolver resolver;

    ContactBook(ContentResolver resolver) { this.resolver = resolver; }

    JSONObject list(String filter, int offset) throws Exception {
        var items = new ArrayList<JSONObject>();
        var ids = new ArrayList<String>();
        Uri uri = filter.isEmpty() ? Contacts.CONTENT_URI
                : Uri.withAppendedPath(Contacts.CONTENT_FILTER_URI, Uri.encode(filter));
        boolean more = false;
        try (Cursor cursor = resolver.query(uri, new String[]{Contacts._ID, Contacts.LOOKUP_KEY, Contacts.DISPLAY_NAME_PRIMARY},
                null, null, Contacts.DISPLAY_NAME_PRIMARY + " COLLATE NOCASE, " + Contacts._ID)) {
            if (cursor != null && (offset == 0 || cursor.moveToPosition(offset - 1))) {
                while (cursor.moveToNext()) {
                    if (items.size() == PAGE) { more = true; break; }
                    String id = cursor.getString(0);
                    ids.add(id);
                    items.add(new JSONObject().put("id", id).put("lookup", cursor.getString(1))
                            .put("name", cursor.getString(2)));
                }
            }
        }
        if (!ids.isEmpty()) {
            Map<String, JSONArray> details = fields(ids);
            for (int i = 0; i < ids.size(); i++) {
                items.get(i).put("fields", details.getOrDefault(ids.get(i), new JSONArray()));
            }
        }
        return new JSONObject().put("items", new JSONArray(items)).put("next", more ? offset + PAGE : JSONObject.NULL);
    }

    private Map<String, JSONArray> fields(List<String> ids) throws Exception {
        Map<String, JSONArray> result = new LinkedHashMap<>();
        String slots = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        try (Cursor cursor = resolver.query(Data.CONTENT_URI,
                new String[]{Data._ID, Data.CONTACT_ID, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3, Data.DATA4},
                Data.CONTACT_ID + " IN (" + slots + ")", ids.toArray(new String[0]),
                Data.MIMETYPE + ", " + Data.IS_PRIMARY + " DESC, " + Data._ID)) {
            while (cursor != null && cursor.moveToNext()) {
                String type = cursor.getString(2);
                String label = LABELS.get(type);
                if (label == null) continue;
                String extra = ORGANIZATION.equals(type) ? cursor.getString(6) : "";
                String tag = NAME.equals(type) || ORGANIZATION.equals(type) ? "" : cursor.getInt(4) == 0
                        ? cursor.getString(5) : labelForType(type, cursor.getInt(4));
                JSONObject field = new JSONObject().put("id", cursor.getString(0)).put("type", type)
                        .put("label", label).put("value", cursor.isNull(3) ? "" : cursor.getString(3));
                if (tag != null && !tag.isEmpty()) field.put("tag", tag);
                if (ORGANIZATION.equals(type)) field.put("extra", extra == null ? "" : extra);
                result.computeIfAbsent(cursor.getString(1), unused -> new JSONArray()).put(field);
            }
        }
        return result;
    }

    private String labelForType(String type, int value) {
        if (PHONE.equals(type)) return switch (value) {
            case 1 -> "Home"; case 2 -> "Mobile"; case 3 -> "Work"; case 4 -> "Work fax";
            case 5 -> "Home fax"; case 6 -> "Pager"; case 12 -> "Main"; default -> "";
        };
        if (EMAIL.equals(type) || ADDRESS.equals(type)) return switch (value) {
            case 1 -> "Home"; case 2 -> "Work"; case 4 -> EMAIL.equals(type) ? "Mobile" : ""; default -> "";
        };
        if (CommonDataKinds.Event.CONTENT_ITEM_TYPE.equals(type)) return switch (value) {
            case 1 -> "Anniversary"; case 3 -> "Birthday"; default -> "";
        };
        return "";
    }

    synchronized void save(String id, String lookup, JSONArray changes) throws Exception {
        if (!id.matches("[0-9]{1,18}") || lookup.isEmpty() || changes.length() > 120)
            throw new IOException("Invalid contact edit");
        Uri contact = Contacts.lookupContact(resolver, Contacts.getLookupUri(Long.parseLong(id), lookup));
        if (contact == null || ContentUris.parseId(contact) != Long.parseLong(id))
            throw new IOException("This contact changed. Refresh Contacts and try again.");
        var current = fields(List.of(id)).getOrDefault(id, new JSONArray());
        var editable = new LinkedHashMap<String, JSONObject>();
        for (int i = 0; i < current.length(); i++) {
            JSONObject field = current.getJSONObject(i);
            editable.put(field.getString("id"), field);
        }
        var operations = new ArrayList<ContentProviderOperation>();
        var seen = new HashSet<String>();
        Long raw = null;
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            String row = change.optString("id");
            String type = change.getString("type");
            String value = change.getString("value").trim();
            String extra = change.optString("extra").trim();
            if (!LABELS.containsKey(type) || value.length() > 5000 || extra.length() > 1000)
                throw new IOException("Invalid contact field");
            if (row.isEmpty()) {
                if (!(PHONE.equals(type) || EMAIL.equals(type) || ADDRESS.equals(type)) || value.isEmpty()) throw new IOException("Invalid new contact field");
                if (raw == null) raw = writableRawContact(id);
                operations.add(ContentProviderOperation.newInsert(Data.CONTENT_URI)
                        .withValue(Data.RAW_CONTACT_ID, raw).withValue(Data.MIMETYPE, type)
                        .withValue(Data.DATA1, value).build());
                continue;
            }
            JSONObject old = editable.get(row);
            if (!seen.add(row) || old == null || !type.equals(old.getString("type")))
                throw new IOException("This contact field changed or is read-only. Refresh Contacts.");
            var update = ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                    .withSelection(Data._ID + "=? AND " + Data.CONTACT_ID + "=? AND " + Data.MIMETYPE + "=?",
                            new String[]{row, id, type}).withExpectedCount(1).withValue(Data.DATA1, value);
            if (ORGANIZATION.equals(type)) update.withValue(Data.DATA4, extra);
            operations.add(update.build());
        }
        if (!operations.isEmpty()) resolver.applyBatch(ContactsContract.AUTHORITY, operations);
    }

    private Long writableRawContact(String id) throws IOException {
        String selection = RawContacts.CONTACT_ID + "=? AND " + RawContacts.DELETED + "=0";
        try {
            Long raw = findRawContact(id, selection + " AND " + RawContacts.RAW_CONTACT_IS_READ_ONLY + "=0");
            if (raw != null) return raw;
        } catch (IllegalArgumentException e) {
            // Some device providers do not expose this optional selection column.
            // The provider still checks whether the account permits the insertion.
            if (e.getMessage() == null || !e.getMessage().contains(RawContacts.RAW_CONTACT_IS_READ_ONLY)) throw e;
            Long raw = findRawContact(id, selection);
            if (raw != null) return raw;
        }
        throw new IOException("This contact does not have a writable account on Android");
    }

    private Long findRawContact(String id, String selection) {
        try (Cursor cursor = resolver.query(RawContacts.CONTENT_URI, new String[]{RawContacts._ID},
                selection, new String[]{id}, RawContacts._ID)) {
            if (cursor != null && cursor.moveToFirst()) return cursor.getLong(0);
        }
        return null;
    }
}
