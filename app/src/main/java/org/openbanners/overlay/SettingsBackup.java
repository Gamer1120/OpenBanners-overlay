package org.openbanners.overlay;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Which settings "Back up to OpenBanners" saves and how a backup is restored (Settings → OpenBanners backup). Pure
 * Java so it can be unit-tested; {@link SettingsActivity} does the SharedPreferences and the dialogs.
 * <p>
 * Every user preference is backed up with its current value (or its default), so a backup is complete, the app
 * language included ({@link AppLanguage}: the caller passes {@link AppLanguage#current} as its value, and a restore
 * applies it with {@link AppLanguage#set}). The permission switches ({@link #PERMISSIONS}: location, notifications) are
 * backed up as whether the permission was allowed; Android decides, so a restore never writes them: it asks Android for
 * a permission the backup had and this phone lacks ({@link Plan#permissions}), location first, then notifications.
 * Not backed up: the route map safety confirmation (a restore that turns the route map on asks for it on this phone,
 * after the permissions; declined, the route map stays off), one-time hints, overlay progress, and the OpenBanners
 * sign-in state.
 * <p>
 * Restoring copes with other app versions: keys this version doesn't know are skipped, settings missing from the
 * backup (an older app) get their default (the language keeps the current one: backups before version 60 don't have
 * it), and a value this version doesn't accept keeps the default too. Apps before version 69 list the permission
 * switches as settings from a newer app and skip them; the server (server/overlay-backup.mjs) accepts any key.
 * Adding a preference to the app? Add it to {@link #SETTINGS} (SettingsBackupTest checks the keys against
 * constants.xml, arrays.xml and root_preferences.xml, and fails on a preference that is in neither SETTINGS nor its
 * list of what isn't backed up).
 */
final class SettingsBackup {
    /** Version of the backup body sent to openbanners.org (server/overlay-backup.mjs). */
    static final int FORMAT = 1;

    enum Kind { BOOLEAN, CHOICE, COLOR, CARD_ITEMS }

    static final class Setting {
        final String key;
        final Kind kind;
        final Object defaultValue;
        /** Allowed values for {@link Kind#CHOICE}. */
        final List<String> choices;
        /** Missing from a backup: keep the current value instead of the default (a setting older backups lack). */
        final boolean keepCurrentWhenMissing;

        Setting(String key, Kind kind, Object defaultValue, String... choices) {
            this(key, kind, defaultValue, false, choices);
        }

        Setting(String key, Kind kind, Object defaultValue, boolean keepCurrentWhenMissing, String... choices) {
            this.key = key;
            this.kind = kind;
            this.defaultValue = defaultValue;
            this.keepCurrentWhenMissing = keepCurrentWhenMissing;
            this.choices = Collections.unmodifiableList(Arrays.asList(choices));
        }

        boolean accepts(Object value) {
            switch (kind) {
                case BOOLEAN:
                    return value instanceof Boolean;
                case CHOICE:
                    return value instanceof String && choices.contains(value);
                case COLOR:
                    return value instanceof String && COLOR_PATTERN.matcher((String) value).matches();
                default:
                    return value instanceof String && CardItems.isValid((String) value);
            }
        }

        Object normalize(Object value) {
            return kind == Kind.CARD_ITEMS ? CardItems.normalize((String) value) : value;
        }
    }

    private static final Pattern COLOR_PATTERN = Pattern.compile("#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})");

    /** In the order the Settings screen shows them. Defaults match root_preferences.xml. */
    static final List<Setting> SETTINGS = Collections.unmodifiableList(Arrays.asList(
            new Setting(AppLanguage.KEY, Kind.CHOICE, AppLanguage.SYSTEM, true, languageChoices()),
            new Setting("ingress_only", Kind.BOOLEAN, false),
            new Setting("card_items", Kind.CARD_ITEMS, CardItems.DEFAULT),
            new Setting("card_layout", Kind.CHOICE, "two_rows", "two_rows", "wide", "tall"),
            new Setting("card_size", Kind.CHOICE, "1.0", "0.75", "1.0", "1.25", "1.5"),
            new Setting("navigate_next_enable", Kind.BOOLEAN, NextWaypoint.DEFAULT_ENABLED),
            new Setting("navigate_next_min_distance", Kind.CHOICE, NextWaypoint.DEFAULT_MIN_METERS, "500", "1000", "2000", "5000", "10000"),
            new Setting("route_strip_enable", Kind.BOOLEAN, false),
            new Setting("route_show_whole_banner", Kind.BOOLEAN, true),
            new Setting("route_hack_range", Kind.BOOLEAN, false),
            new Setting("route_any_order_line", Kind.CHOICE, AnyOrderLine.DEFAULT, AnyOrderLine.DASHED, AnyOrderLine.DOTTED, AnyOrderLine.NONE),
            new Setting("route_orientation", Kind.CHOICE, "compass", "north", "compass"),
            new Setting("route_compass_always", Kind.BOOLEAN, false),
            new Setting("route_compass_needle", Kind.CHOICE, "north", "north", "heading"),
            new Setting("route_compass_interval", Kind.CHOICE, "1000", "0", "500", "1000", "2000", "5000"),
            new Setting("route_compass_step", Kind.CHOICE, "15", "5", "10", "15", "20", "30", "45", "90"),
            new Setting("route_color_open", Kind.COLOR, "#FFEA00"),
            new Setting("route_color_other", Kind.COLOR, "#FFFFFF"),
            new Setting("route_color_done", Kind.COLOR, "#969696"),
            new Setting("route_color_me", Kind.COLOR, "#00E5FF"),
            new Setting(PassphraseSettings.SOURCE, Kind.CHOICE, Passphrases.SOURCE_NONE,
                    Passphrases.SOURCE_NONE, Passphrases.SOURCE_MISSION_NUMBER, Passphrases.SOURCE_OPENBANNERS),
            new Setting(PassphraseSettings.FALLBACK, Kind.BOOLEAN, false),
            new Setting(PassphraseSettings.AUTO_COPY, Kind.BOOLEAN, false),
            new Setting("bannergress_links", Kind.BOOLEAN, false),
            new Setting("fieldtrip_links", Kind.BOOLEAN, false)));

    /**
     * The permission switches, in the order a restore asks for them. Backed up as on when the permission was allowed
     * (the caller passes Android's answer as the value); restoring only ever asks to turn one on, never off.
     */
    static final List<Setting> PERMISSIONS = Collections.unmodifiableList(Arrays.asList(
            new Setting("location_enable", Kind.BOOLEAN, false),
            new Setting("notifications_enable", Kind.BOOLEAN, false)));

    private SettingsBackup() {
    }

    /** Settings → Language's values: follow the phone, or one of the offered languages. */
    private static String[] languageChoices() {
        String[] choices = new String[AppLanguage.TAGS.length + 1];
        choices[0] = AppLanguage.SYSTEM;
        System.arraycopy(AppLanguage.TAGS, 0, choices, 1, AppLanguage.TAGS.length);
        return choices;
    }

    static Setting find(String key) {
        for (Setting setting : SETTINGS) {
            if (setting.key.equals(key)) return setting;
        }
        return findPermission(key);
    }

    static Setting findPermission(String key) {
        for (Setting setting : PERMISSIONS) {
            if (setting.key.equals(key)) return setting;
        }
        return null;
    }

    /** The value the app uses now: the stored one if it's valid, else the default. */
    static Object effective(Setting setting, Map<String, ?> stored) {
        Object value = stored.get(setting.key);
        return value != null && setting.accepts(value) ? setting.normalize(value) : setting.defaultValue;
    }

    /**
     * Card items with the 🔑 item, which apps before version 52 reject: in a backup, {@code card_items} is without it
     * (so an older app restores the rest of the card) and this key has the full value.
     */
    static final String CARD_ITEMS_WITH_PASSPHRASE = "card_items_with_passphrase";

    /** {@code stored} as this version reads it: the old clipboard switch turned into the passphrase settings. */
    static Map<String, Object> upToDate(Map<String, ?> stored) {
        Map<String, Object> result = new LinkedHashMap<>(stored);
        for (Map.Entry<String, Object> change : PassphraseSettings.migration(stored).entrySet()) {
            if (change.getValue() == null) {
                result.remove(change.getKey());
            } else {
                result.put(change.getKey(), change.getValue());
            }
        }
        return result;
    }

    /**
     * The backup's settings: every setting with its current value. For apps before version 52 it also has the old
     * clipboard switch (on when the mission number is copied automatically, as that switch did) and card_items
     * without the 🔑 item.
     */
    static Map<String, Object> collect(Map<String, ?> rawStored) {
        Map<String, ?> stored = upToDate(rawStored);
        Map<String, Object> settings = new LinkedHashMap<>();
        for (Setting setting : SETTINGS) settings.put(setting.key, effective(setting, stored));
        for (Setting permission : PERMISSIONS) settings.put(permission.key, Boolean.TRUE.equals(stored.get(permission.key)));
        Object cardItems = settings.get("card_items");
        if (cardItems instanceof String && CardItems.mentionsPassphrase((String) cardItems)) {
            settings.put("card_items", CardItems.withoutPassphrase((String) cardItems));
            settings.put(CARD_ITEMS_WITH_PASSPHRASE, cardItems);
        }
        settings.put(PassphraseSettings.LEGACY_CLIPBOARD, Passphrases.SOURCE_MISSION_NUMBER.equals(settings.get(PassphraseSettings.SOURCE))
                && Boolean.TRUE.equals(settings.get(PassphraseSettings.AUTO_COPY)));
        return settings;
    }

    /** A backup as this version reads it: from before version 52 (old clipboard switch), or with the full card items. */
    static Map<String, Object> readBackup(Map<String, ?> backup) {
        Map<String, Object> result = new LinkedHashMap<>(backup);
        Object full = result.remove(CARD_ITEMS_WITH_PASSPHRASE);
        if (full instanceof String && CardItems.isValid((String) full)) result.put("card_items", full);
        if (result.containsKey(PassphraseSettings.SOURCE)) {
            result.remove(PassphraseSettings.LEGACY_CLIPBOARD); // written for older apps only
            return result;
        }
        return upToDate(result);
    }

    /** One setting a restore changes. */
    static final class Change {
        final Setting setting;
        final Object from;
        final Object to;

        Change(Setting setting, Object from, Object to) {
            this.setting = setting;
            this.from = from;
            this.to = to;
        }
    }

    /**
     * What restoring a backup would do. {@link #values} has every setting: the value to store. Permission switches
     * aren't in it: {@link #changes} lists those that would turn on, and {@link #permissions} has their keys.
     */
    static final class Plan {
        final Map<String, Object> values = new LinkedHashMap<>();
        final List<Change> changes = new ArrayList<>();
        /** Keys in the backup this version doesn't know (from a newer app). */
        final List<String> unknown = new ArrayList<>();
        /** Known keys with a value this version doesn't accept: they keep the default. */
        final List<String> invalid = new ArrayList<>();
        /** Permission switches on in the backup and off on this phone: ask Android, in this order. */
        final List<String> permissions = new ArrayList<>();
    }

    static Plan plan(Map<String, ?> rawBackup, Map<String, ?> rawStored) {
        Map<String, ?> backup = readBackup(rawBackup);
        Map<String, ?> stored = upToDate(rawStored);
        Plan plan = new Plan();
        for (String key : backup.keySet()) {
            if (find(key) == null) plan.unknown.add(key);
        }
        Collections.sort(plan.unknown);
        for (Setting permission : PERMISSIONS) {
            // Off or missing in the backup (an older app): leave the permission as it is.
            if (Boolean.TRUE.equals(backup.get(permission.key)) && !Boolean.TRUE.equals(stored.get(permission.key))) {
                plan.permissions.add(permission.key);
                plan.changes.add(new Change(permission, false, true));
            }
        }
        for (Setting setting : SETTINGS) {
            Object value = backup.get(setting.key);
            Object current = effective(setting, stored);
            Object target;
            if (value == null) {
                // missing: an older app, or never set
                target = setting.keepCurrentWhenMissing ? current : setting.defaultValue;
            } else if (setting.accepts(value)) {
                target = setting.normalize(value);
            } else {
                plan.invalid.add(setting.key);
                target = setting.defaultValue;
            }
            plan.values.put(setting.key, target);
            if (!Objects.equals(current, target)) plan.changes.add(new Change(setting, current, target));
        }
        return plan;
    }
}
