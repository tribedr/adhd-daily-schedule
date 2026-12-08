package com.adhd.dailyliving;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.util.Log;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.util.HashSet;
import java.util.Set;

@CapacitorPlugin(
    name = "PhoneCalendar",
    permissions = {
        @Permission(
            alias = "calendar",
            strings = {
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.WRITE_CALENDAR
            }
        )
    }
)
public class PhoneCalendarPlugin extends Plugin {

    private static final String TAG = "PhoneCalendar";
    private static final String PREFS_NAME = "PhoneCalendarSyncPrefs";
    private static final String KEY_EVENT_IDS = "syncedEventIds";

    private boolean hasCalendarPermission() {
        return getPermissionState("calendar") == PermissionState.GRANTED;
    }

    @PluginMethod
    public void checkAccess(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("granted", hasCalendarPermission());
        call.resolve(ret);
    }

    /**
     * Reads appointments & events FROM the phone's calendars INTO the app (read-only).
     * Never writes routine tasks onto the phone's main calendar.
     */
    @PluginMethod
    public void readEvents(PluginCall call) {
        if (!hasCalendarPermission()) {
            requestPermissionForAlias("calendar", call, "readEventsCallback");
            return;
        }
        performReadEvents(call);
    }

    @PermissionCallback
    private void readEventsCallback(PluginCall call) {
        if (!hasCalendarPermission()) {
            call.reject("Calendar permission denied. Allow Calendar access in phone Settings to import appointments.");
            return;
        }
        performReadEvents(call);
    }

    private void performReadEvents(PluginCall call) {
        try {
            long now = System.currentTimeMillis();
            long defaultStart = now - (30L * 24L * 60L * 60L * 1000L);   // 30 days back
            long defaultEnd = now + (366L * 24L * 60L * 60L * 1000L);    // 1 full year ahead

            Long startOpt = call.getLong("startMs");
            Long endOpt = call.getLong("endMs");
            long startMs = (startOpt != null && startOpt > 0) ? startOpt : defaultStart;
            long endMs = (endOpt != null && endOpt > startMs) ? endOpt : defaultEnd;

            // Collect any legacy synced event IDs so we never re-import old routine blocks
            Set<Long> ignoredIds = new HashSet<>();
            SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE);
            String legacyRaw = prefs.getString(KEY_EVENT_IDS, "");
            if (legacyRaw != null && !legacyRaw.isEmpty()) {
                for (String p : legacyRaw.split(",")) {
                    try { ignoredIds.add(Long.parseLong(p.trim())); } catch (Exception ignored) {}
                }
            }

            Uri.Builder builder = CalendarContract.Instances.CONTENT_URI.buildUpon();
            ContentUris.appendId(builder, startMs);
            ContentUris.appendId(builder, endMs);

            String[] projection = new String[] {
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                CalendarContract.Instances.DESCRIPTION
            };

            String selection = CalendarContract.Instances.VISIBLE + " = 1";
            String sortOrder = CalendarContract.Instances.BEGIN + " ASC";

            JSArray events = new JSArray();
            int limit = 600;

            try (Cursor cur = getContext().getContentResolver().query(
                builder.build(), projection, selection, null, sortOrder
            )) {
                if (cur != null) {
                    while (cur.moveToNext() && events.length() < limit) {
                        long eventId = cur.getLong(0);
                        if (ignoredIds.contains(eventId)) continue;

                        String title = cur.getString(1);
                        if (title == null || title.trim().isEmpty()) continue;

                        long begin = cur.getLong(2);
                        long end = cur.getLong(3);
                        boolean allDay = cur.getInt(4) == 1;
                        String location = cur.getString(5);
                        String calName = cur.getString(6);
                        String desc = cur.getString(7);

                        JSObject ev = new JSObject();
                        ev.put("id", "cal_" + eventId + "_" + begin);
                        ev.put("eventId", eventId);
                        ev.put("title", title.trim());
                        ev.put("startMs", begin);
                        ev.put("endMs", end > begin ? end : begin + (30L * 60L * 1000L));
                        ev.put("allDay", allDay);
                        ev.put("location", location != null ? location.trim() : "");
                        ev.put("calendarName", calName != null ? calName.trim() : "Phone Calendar");
                        ev.put("description", desc != null ? desc.trim() : "");
                        events.put(ev);
                    }
                }
            }

            JSObject ret = new JSObject();
            ret.put("events", events);
            ret.put("count", events.length());
            call.resolve(ret);
        } catch (Exception e) {
            Log.e(TAG, "Reading phone calendar events failed", e);
            call.reject("Could not read phone calendar: " + e.getMessage());
        }
    }

    /**
     * Cleans up any legacy Daily Living routine events if the user had previously exported them to their main calendar.
     */
    @PluginMethod
    public void clearSyncedEvents(PluginCall call) {
        if (!hasCalendarPermission()) {
            requestPermissionForAlias("calendar", call, "clearSyncedCallback");
            return;
        }
        int deleted = deleteLegacySyncedEvents();
        JSObject ret = new JSObject();
        ret.put("deleted", deleted);
        call.resolve(ret);
    }

    @PermissionCallback
    private void clearSyncedCallback(PluginCall call) {
        if (!hasCalendarPermission()) {
            call.reject("Calendar permission denied");
            return;
        }
        int deleted = deleteLegacySyncedEvents();
        JSObject ret = new JSObject();
        ret.put("deleted", deleted);
        call.resolve(ret);
    }

    private int deleteLegacySyncedEvents() {
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE);
        String raw = prefs.getString(KEY_EVENT_IDS, "");
        if (raw == null || raw.isEmpty()) return 0;

        ContentResolver cr = getContext().getContentResolver();
        int deleted = 0;
        for (String part : raw.split(",")) {
            try {
                long id = Long.parseLong(part.trim());
                Uri deleteUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id);
                deleted += cr.delete(deleteUri, null, null);
            } catch (Exception ignored) {}
        }
        prefs.edit().remove(KEY_EVENT_IDS).apply();
        return deleted;
    }

    @PluginMethod
    public void openCalendarApp(PluginCall call) {
        try {
            long now = System.currentTimeMillis();
            Uri.Builder builder = CalendarContract.CONTENT_URI.buildUpon();
            builder.appendPath("time");
            ContentUris.appendId(builder, now);
            Intent intent = new Intent(Intent.ACTION_VIEW).setData(builder.build());
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            call.resolve();
        } catch (Exception e) {
            call.reject("Could not open phone Calendar app: " + e.getMessage());
        }
    }
}
