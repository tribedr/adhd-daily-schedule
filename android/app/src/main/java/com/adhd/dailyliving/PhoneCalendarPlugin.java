package com.adhd.dailyliving;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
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
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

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
    private static final String KEY_CALENDAR_ID = "selectedCalendarId";

    private static class CalInfo {
        long id;
        String name;
        String account;
        boolean primary;
    }

    private boolean hasCalendarPermission() {
        return getPermissionState("calendar") == PermissionState.GRANTED;
    }

    @PluginMethod
    public void checkAccess(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("granted", hasCalendarPermission());
        call.resolve(ret);
    }

    @PluginMethod
    public void listCalendars(PluginCall call) {
        if (!hasCalendarPermission()) {
            requestPermissionForAlias("calendar", call, "listCalendarsCallback");
            return;
        }
        resolveCalendarList(call);
    }

    @PermissionCallback
    private void listCalendarsCallback(PluginCall call) {
        if (!hasCalendarPermission()) {
            call.reject("Calendar permission denied");
            return;
        }
        resolveCalendarList(call);
    }

    private void resolveCalendarList(PluginCall call) {
        List<CalInfo> cals = queryWritableCalendars();
        JSArray arr = new JSArray();
        for (CalInfo c : cals) {
            JSObject obj = new JSObject();
            obj.put("id", c.id);
            obj.put("name", c.name);
            obj.put("account", c.account);
            obj.put("primary", c.primary);
            arr.put(obj);
        }
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE);
        JSObject ret = new JSObject();
        ret.put("calendars", arr);
        ret.put("selectedId", prefs.getLong(KEY_CALENDAR_ID, cals.isEmpty() ? -1L : cals.get(0).id));
        call.resolve(ret);
    }

    @PluginMethod
    public void syncSchedule(PluginCall call) {
        if (!hasCalendarPermission()) {
            requestPermissionForAlias("calendar", call, "syncScheduleCallback");
            return;
        }
        performSync(call);
    }

    @PermissionCallback
    private void syncScheduleCallback(PluginCall call) {
        if (!hasCalendarPermission()) {
            call.reject("Calendar permission denied. Allow Calendar access in phone Settings to sync.");
            return;
        }
        performSync(call);
    }

    @PluginMethod
    public void clearSyncedEvents(PluginCall call) {
        if (!hasCalendarPermission()) {
            requestPermissionForAlias("calendar", call, "clearSyncedCallback");
            return;
        }
        int deleted = deletePreviouslySyncedEvents();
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
        int deleted = deletePreviouslySyncedEvents();
        JSObject ret = new JSObject();
        ret.put("deleted", deleted);
        call.resolve(ret);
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

    private void performSync(PluginCall call) {
        try {
            List<CalInfo> cals = queryWritableCalendars();
            if (cals.isEmpty()) {
                call.reject("No writable calendar account found on this phone. Open Google Calendar or Samsung Calendar once to set up a calendar.");
                return;
            }

            long requestedCalId = -1L;
            if (call.hasOption("calendarId")) {
                Long opt = call.getLong("calendarId");
                if (opt != null) requestedCalId = opt;
            }

            SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE);
            if (requestedCalId <= 0) {
                requestedCalId = prefs.getLong(KEY_CALENDAR_ID, -1L);
            }

            CalInfo chosen = cals.get(0);
            for (CalInfo c : cals) {
                if (c.id == requestedCalId) {
                    chosen = c;
                    break;
                }
            }
            prefs.edit().putLong(KEY_CALENDAR_ID, chosen.id).apply();

            // Remove previously synced Daily Living events so there are never duplicates
            deletePreviouslySyncedEvents();

            JSArray blocks = call.getArray("blocks");
            String repeatMode = call.getString("repeat", "daily");
            boolean alertStart = Boolean.TRUE.equals(call.getBoolean("alertStart", true));
            boolean alertHeads5 = Boolean.TRUE.equals(call.getBoolean("alertHeads5", true));

            if (blocks == null || blocks.length() == 0) {
                JSObject ret = new JSObject();
                ret.put("synced", 0);
                ret.put("calendarId", chosen.id);
                ret.put("calendarName", chosen.name);
                call.resolve(ret);
                return;
            }

            ContentResolver cr = getContext().getContentResolver();
            String tz = TimeZone.getDefault().getID();
            Calendar dayStart = Calendar.getInstance();
            dayStart.set(Calendar.HOUR_OF_DAY, 0);
            dayStart.set(Calendar.MINUTE, 0);
            dayStart.set(Calendar.SECOND, 0);
            dayStart.set(Calendar.MILLISECOND, 0);
            long midnightMs = dayStart.getTimeInMillis();

            List<String> createdIds = new ArrayList<>();

            for (int i = 0; i < blocks.length(); i++) {
                JSONObject b = blocks.getJSONObject(i);
                String title = b.optString("title", "Daily Task");
                int startMin = b.optInt("startMin", 480);
                int duration = Math.max(15, b.optInt("duration", 30));
                boolean wantsAlerts = b.optBoolean("alerts", true);
                String desc = b.optString("description", "");

                long startMs = midnightMs + (startMin * 60_000L);

                ContentValues ev = new ContentValues();
                ev.put(CalendarContract.Events.CALENDAR_ID, chosen.id);
                ev.put(CalendarContract.Events.TITLE, title);
                ev.put(CalendarContract.Events.DESCRIPTION, desc);
                ev.put(CalendarContract.Events.DTSTART, startMs);
                ev.put(CalendarContract.Events.EVENT_TIMEZONE, tz);

                if ("daily".equals(repeatMode)) {
                    ev.put(CalendarContract.Events.DURATION, "PT" + duration + "M");
                    ev.put(CalendarContract.Events.RRULE, "FREQ=DAILY");
                } else if ("weekdays".equals(repeatMode)) {
                    ev.put(CalendarContract.Events.DURATION, "PT" + duration + "M");
                    ev.put(CalendarContract.Events.RRULE, "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR");
                } else {
                    ev.put(CalendarContract.Events.DTEND, startMs + (duration * 60_000L));
                }

                Uri uri = cr.insert(CalendarContract.Events.CONTENT_URI, ev);
                if (uri != null) {
                    long eventId = ContentUris.parseId(uri);
                    createdIds.add(String.valueOf(eventId));

                    if (wantsAlerts) {
                        if (alertHeads5) {
                            insertReminder(cr, eventId, 5);
                        }
                        if (alertStart) {
                            insertReminder(cr, eventId, 0);
                        }
                    }
                }
            }

            prefs.edit().putString(KEY_EVENT_IDS, android.text.TextUtils.join(",", createdIds)).apply();

            JSObject ret = new JSObject();
            ret.put("synced", createdIds.size());
            ret.put("calendarId", chosen.id);
            ret.put("calendarName", chosen.name);
            call.resolve(ret);
        } catch (Exception e) {
            Log.e(TAG, "Calendar sync failed", e);
            call.reject("Calendar sync failed: " + e.getMessage());
        }
    }

    private void insertReminder(ContentResolver cr, long eventId, int minutes) {
        try {
            ContentValues rem = new ContentValues();
            rem.put(CalendarContract.Reminders.EVENT_ID, eventId);
            rem.put(CalendarContract.Reminders.MINUTES, minutes);
            rem.put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT);
            cr.insert(CalendarContract.Reminders.CONTENT_URI, rem);
        } catch (Exception e) {
            Log.w(TAG, "Could not add reminder for event " + eventId, e);
        }
    }

    private int deletePreviouslySyncedEvents() {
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

    private List<CalInfo> queryWritableCalendars() {
        List<CalInfo> primaryList = new ArrayList<>();
        List<CalInfo> otherList = new ArrayList<>();
        String[] projection = new String[] {
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL
        };
        String selection = CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + " >= ? AND " +
            CalendarContract.Calendars.VISIBLE + " = 1";
        String[] args = new String[] { String.valueOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) };

        try (Cursor cur = getContext().getContentResolver().query(
            CalendarContract.Calendars.CONTENT_URI, projection, selection, args, null
        )) {
            if (cur != null) {
                while (cur.moveToNext()) {
                    CalInfo info = new CalInfo();
                    info.id = cur.getLong(0);
                    info.name = cur.getString(1);
                    info.account = cur.getString(2);
                    info.primary = cur.getInt(3) == 1;
                    if (info.name == null || info.name.trim().isEmpty()) {
                        info.name = info.account != null ? info.account : "Phone Calendar";
                    }
                    String lower = (info.name + " " + (info.account != null ? info.account : "")).toLowerCase();
                    if (lower.contains("holiday") || lower.contains("birthday") || lower.contains("contacts")) {
                        continue;
                    }
                    if (info.primary) primaryList.add(info);
                    else otherList.add(info);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error querying calendars", e);
        }

        List<CalInfo> merged = new ArrayList<>();
        merged.addAll(primaryList);
        merged.addAll(otherList);
        return merged;
    }
}
