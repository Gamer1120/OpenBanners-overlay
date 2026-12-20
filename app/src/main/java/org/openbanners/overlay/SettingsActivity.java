package org.openbanners.overlay;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.SpannableString;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.content.DialogInterface;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.text.Spanned;
import android.text.style.ImageSpan;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceManager;
import androidx.preference.SwitchPreferenceCompat;

import java.io.IOException;
import java.text.DateFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

public class SettingsActivity extends AppCompatActivity {
    private final ActivityResultLauncher<String> locationEnabler = registerSwitchEnabler(R.string.location_enable, Manifest.permission.ACCESS_FINE_LOCATION);
    private final ActivityResultLauncher<String> notificationsEnabler = registerSwitchEnabler(R.string.notifications_enable, Manifest.permission.POST_NOTIFICATIONS);

    private ActivityResultLauncher<String> registerSwitchEnabler(@StringRes int key, String permission) {
        return registerForActivityResult(new ActivityResultContracts.RequestPermission(), isGranted -> {
            SettingsFragment settingsFragment = ((SettingsFragment) getSupportFragmentManager().findFragmentById(R.id.settings));
            boolean granted = isGranted || (key == R.string.location_enable && LocationPermission.granted(this));
            // Asked by a backup restore (SettingsFragment.continueRestore): note a refusal and go on with the restore.
            boolean forRestore = getString(key).equals(getIntent().getStringExtra(EXTRA_RESTORE_WAITING));
            if (forRestore) {
                getIntent().removeExtra(EXTRA_RESTORE_WAITING);
                if (!granted) SettingsFragment.addStayedOff(getIntent(), getString(key));
                getWindow().getDecorView().post(() -> {
                    SettingsFragment fragment = (SettingsFragment) getSupportFragmentManager().findFragmentById(R.id.settings);
                    if (fragment != null && fragment.isAdded()) fragment.continueRestore();
                });
            }
            if (granted) {
                assert settingsFragment != null;
                SwitchPreferenceCompat preference = settingsFragment.findPreference(getString(key));
                assert preference != null;
                preference.setChecked(true);
                preference.setEnabled(false);
                // A running overlay picks the permission up now (location foreground service, location updates).
                StateManager.updateState(state -> state);
            } else if (!forRestore && !shouldShowRequestPermissionRationale(permission)) {
                // Denied for good (or "Don't allow" twice): Android no longer asks, so point to the app's settings.
                Toast.makeText(this, R.string.permission_denied_open_settings, Toast.LENGTH_LONG).show();
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:" + getPackageName())));
                } catch (android.content.ActivityNotFoundException ignored) {
                    // The toast says where to go.
                }
            }
        });
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        EdgeToEdgeInsets.apply(this);
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction().replace(R.id.settings, new SettingsFragment()).commit();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        SettingsFragment fragment = (SettingsFragment) getSupportFragmentManager().findFragmentById(R.id.settings);
        if (fragment != null && fragment.isAdded()) fragment.handleAccountLink();
    }

    /** Sent by {@link AccountLinkActivity}: the one-time code and state from openbanners.org/overlay/connect. */
    static final String EXTRA_LINK_CODE = "org.openbanners.overlay.LINK_CODE";
    static final String EXTRA_LINK_STATE = "org.openbanners.overlay.LINK_STATE";

    /** Layout text shared to the app (see MainActivity): ask before importing it. */
    static final String EXTRA_IMPORT_LAYOUT = "org.openbanners.overlay.IMPORT_LAYOUT";
    /** Set after importing a layout that wanted the route map on: confirm the safety points first. */
    static final String EXTRA_SHOW_ROUTE_DISCLAIMER = "org.openbanners.overlay.SHOW_ROUTE_DISCLAIMER";

    /*
     * What's left of a backup restore, kept in the intent so it survives the recreate after restoring (and a language
     * change or rotation): permissions to ask for, then the route map safety confirmation, then the line saying
     * what stayed off. See SettingsFragment.continueRestore.
     */
    /** Keys of permission switches still to ask Android for, in order. */
    static final String EXTRA_RESTORE_PERMISSIONS = "org.openbanners.overlay.RESTORE_PERMISSIONS";
    /** The key of the permission switch Android is asking about now. */
    static final String EXTRA_RESTORE_WAITING = "org.openbanners.overlay.RESTORE_WAITING";
    /** The backup turns the route map on: confirm its safety points before it does. */
    static final String EXTRA_RESTORE_ROUTE_MAP = "org.openbanners.overlay.RESTORE_ROUTE_MAP";
    /** Keys left off (permission denied, confirmation declined); its presence means a restore is in progress. */
    static final String EXTRA_RESTORE_STAYED_OFF = "org.openbanners.overlay.RESTORE_STAYED_OFF";

    public static class SettingsFragment extends PreferenceFragmentCompat {
        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            ServiceNotification.createNotificationChannels(requireContext());
            // Before the switches are bound: a route map that's on without confirmation shows as off.
            RouteDisclaimer.enforce(requireContext(), PreferenceManager.getDefaultSharedPreferences(requireContext()));
            PassphraseSettings.migrate(PreferenceManager.getDefaultSharedPreferences(requireContext()));
            setPreferencesFromResource(R.xml.root_preferences, rootKey);
            wrapTitles(getPreferenceScreen());

            updatePreferences();
        }

        @Override
        public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
            super.onViewCreated(view, savedInstanceState);
            view.post(this::continueRestore); // after restoring, the screen is recreated: go on from here
        }

        @Override
        public void onResume() {
            super.onResume();
            setUpLanguage(); // may have been changed in Android's app settings meanwhile
            updatePermissionSwitches();
            updateIngressOnlySummary();
            reconcileBannergressLinks();
            reconcileFieldTripLinks();
        }

        /** Like {@link #reconcileBannergressLinks()}, for Settings → Links → Skip Field Trip pages. */
        private void reconcileFieldTripLinks() {
            SwitchPreferenceCompat preference = findPreference(getString(R.string.fieldtrip_links));
            Preference status = findPreference(getString(R.string.fieldtrip_links_status));
            if (preference == null || status == null) return;
            try {
                FieldTripLinkActivity.setEnabled(requireContext(), preference.isChecked());
            } catch (RuntimeException ignored) {
                // Leave it; the switch still shows the user's choice.
            }
            updateFieldTripLinksStatus(preference.isChecked(), status);
        }

        private void updateFieldTripLinksStatus(boolean on, Preference status) {
            boolean show = on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
            status.setVisible(show);
            if (show) {
                status.setSummary(FieldTripLinkActivity.isLinkHandlingApproved(requireContext())
                        ? R.string.links_status_active : R.string.links_status_not_set_up);
            }
        }

        /**
         * The switch is what the user wants; make the link handler's enabled state match it (e.g. after a backup
         * restore) and refresh the Android 12+ status line, which can change in Android settings meanwhile.
         */
        private void reconcileBannergressLinks() {
            SwitchPreferenceCompat preference = findPreference(getString(R.string.bannergress_links));
            Preference status = findPreference(getString(R.string.bannergress_links_status));
            if (preference == null || status == null) return;
            try {
                BannergressLinkActivity.setEnabled(requireContext(), preference.isChecked());
            } catch (RuntimeException ignored) {
                // Leave it; the switch still shows the user's choice.
            }
            updateBannergressLinksStatus(preference.isChecked(), status);
        }

        private void updateBannergressLinksStatus(boolean on, Preference status) {
            boolean show = on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
            status.setVisible(show);
            if (show) {
                status.setSummary(BannergressLinkActivity.isLinkHandlingApproved(requireContext())
                        ? R.string.links_status_active : R.string.links_status_not_set_up);
            }
        }

        /** Android 12+ only lets an app open web links after the user allows it under "Open by default". */
        private void showLinkSetupDialog(int message) {
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.links_setup_title)
                    .setMessage(message)
                    .setPositiveButton(R.string.links_setup_open, (d, w) -> BannergressLinkActivity.openLinkSettings(requireContext()))
                    .setNegativeButton(R.string.links_setup_later, null)
                    .show();
        }

        /**
         * Straight to this app's Usage access switch (Android 10+ settings accept the package, screach 10-24),
         * else the list of all apps.
         */
        private void openUsageAccessSettings() {
            Intent intent = new Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS);
            try {
                startActivity(new Intent(intent).setData(android.net.Uri.parse("package:" + requireContext().getPackageName())));
            } catch (android.content.ActivityNotFoundException e) {
                startActivity(intent);
            }
        }

        /** "Only show over Ingress" needs Usage access; without it the overlay stays visible, so say so. */
        private void updateIngressOnlySummary() {
            SwitchPreferenceCompat preference = findPreference(getString(R.string.ingress_only));
            if (preference == null) return;
            boolean missing = preference.isChecked() && !ForegroundApp.hasAccess(requireContext());
            preference.setSummary(missing ? R.string.preferences_ingress_only_no_access : R.string.preferences_ingress_only_summary);
        }

        /** Settings → Language (see {@link AppLanguage}); AppCompat recreates this screen in the new language. */
        private void setUpLanguage() {
            ListPreference languagePreference = findPreference(AppLanguage.KEY);
            if (languagePreference == null) return;
            languagePreference.setValue(AppLanguage.current(requireContext()));
            languagePreference.setOnPreferenceChangeListener((p, newValue) -> {
                AppLanguage.set(requireContext(), (String) newValue);
                return true;
            });
        }

        private void updatePreferences() {
            setUpLanguage();
            SwitchPreferenceCompat locationEnablePreference = findPreference(getString(R.string.location_enable));
            assert locationEnablePreference != null;
            addPermissionPreference(locationEnablePreference, Manifest.permission.ACCESS_FINE_LOCATION, z -> z.locationEnabler);
            updatePermissionSwitches();

            SwitchPreferenceCompat notificationsEnablePreference = findPreference(getString(R.string.notifications_enable));
            assert notificationsEnablePreference != null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                addPermissionPreference(notificationsEnablePreference, Manifest.permission.POST_NOTIFICATIONS, z -> z.notificationsEnabler);
            } else {
                notificationsEnablePreference.setChecked(true);
                notificationsEnablePreference.setEnabled(false);
            }

            Preference notificationProgressPreference = findPreference(getString(R.string.notification_progress));
            assert notificationProgressPreference != null;
            addChannelPreference(notificationProgressPreference, ServiceNotification.DEFAULT_CHANNEL_ID);

            Preference notificationStepInRangePreference = findPreference(getString(R.string.notification_step_in_range));
            assert notificationStepInRangePreference != null;
            addChannelPreference(notificationStepInRangePreference, ServiceNotification.STEP_IN_RANGE_CHANNEL_ID);

            for (int key : new int[]{R.string.route_color_open, R.string.route_color_other, R.string.route_color_done, R.string.route_color_me}) {
                ListPreference colorPreference = findPreference(getString(key));
                assert colorPreference != null;
                addColorPreference(colorPreference);
            }

            Preference cardItemsPreference = findPreference(getString(R.string.card_items));
            assert cardItemsPreference != null;
            updateCardItemsSummary(cardItemsPreference);
            setUpPassphrases(cardItemsPreference);
            cardItemsPreference.setOnPreferenceClickListener(p -> {
                showCardItemsDialog(p);
                return true;
            });

            SwitchPreferenceCompat ingressOnlyPreference = findPreference(getString(R.string.ingress_only));
            assert ingressOnlyPreference != null;
            ingressOnlyPreference.setOnPreferenceChangeListener((p, newValue) -> {
                if (Boolean.TRUE.equals(newValue) && !ForegroundApp.hasAccess(requireContext())) {
                    Toast.makeText(requireContext(), R.string.preferences_ingress_only_grant, Toast.LENGTH_LONG).show();
                    openUsageAccessSettings();
                }
                p.getPreferenceManager().getSharedPreferences().edit().putBoolean(p.getKey(), Boolean.TRUE.equals(newValue)).apply();
                ((SwitchPreferenceCompat) p).setChecked(Boolean.TRUE.equals(newValue));
                updateIngressOnlySummary();
                return false;
            });

            SwitchPreferenceCompat routeStripPreference = findPreference(getString(R.string.route_strip_enable));
            assert routeStripPreference != null;
            routeStripPreference.setOnPreferenceChangeListener((p, newValue) -> {
                if (!Boolean.TRUE.equals(newValue)
                        || RouteDisclaimer.isAccepted(requireContext(), PreferenceManager.getDefaultSharedPreferences(requireContext()))) {
                    return true;
                }
                showRouteDisclaimerDialog(routeStripPreference);
                return false; // stays off until confirmed
            });
            if (requireActivity().getIntent().getBooleanExtra(EXTRA_SHOW_ROUTE_DISCLAIMER, false)) {
                requireActivity().getIntent().removeExtra(EXTRA_SHOW_ROUTE_DISCLAIMER);
                showRouteDisclaimerDialog(routeStripPreference);
            }

            SwitchPreferenceCompat bannergressLinksPreference = findPreference(getString(R.string.bannergress_links));
            Preference bannergressLinksStatus = findPreference(getString(R.string.bannergress_links_status));
            assert bannergressLinksPreference != null && bannergressLinksStatus != null;
            bannergressLinksPreference.setOnPreferenceChangeListener((p, newValue) -> {
                boolean on = Boolean.TRUE.equals(newValue);
                try {
                    BannergressLinkActivity.setEnabled(requireContext(), on);
                } catch (RuntimeException e) {
                    return false;
                }
                updateBannergressLinksStatus(on, bannergressLinksStatus);
                if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                        && !BannergressLinkActivity.isLinkHandlingApproved(requireContext())) {
                    showLinkSetupDialog(R.string.links_setup_message);
                }
                return true;
            });
            bannergressLinksStatus.setOnPreferenceClickListener(p -> {
                BannergressLinkActivity.openLinkSettings(requireContext());
                return true;
            });

            SwitchPreferenceCompat fieldTripLinksPreference = findPreference(getString(R.string.fieldtrip_links));
            Preference fieldTripLinksStatus = findPreference(getString(R.string.fieldtrip_links_status));
            assert fieldTripLinksPreference != null && fieldTripLinksStatus != null;
            fieldTripLinksPreference.setOnPreferenceChangeListener((p, newValue) -> {
                boolean on = Boolean.TRUE.equals(newValue);
                try {
                    FieldTripLinkActivity.setEnabled(requireContext(), on);
                } catch (RuntimeException e) {
                    return false;
                }
                updateFieldTripLinksStatus(on, fieldTripLinksStatus);
                if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                        && !FieldTripLinkActivity.isLinkHandlingApproved(requireContext())) {
                    showLinkSetupDialog(R.string.links_fieldtrip_setup_message);
                }
                return true;
            });
            fieldTripLinksStatus.setOnPreferenceClickListener(p -> {
                BannergressLinkActivity.openLinkSettings(requireContext());
                return true;
            });

            Preference versionPreference = findPreference("version");
            if (versionPreference != null) versionPreference.setSummary(AppVersion.label(requireContext()));

            Preference exportPreference = findPreference(getString(R.string.layout_export));
            Preference importPreference = findPreference(getString(R.string.layout_import));
            assert exportPreference != null && importPreference != null;
            exportPreference.setOnPreferenceClickListener(p -> {
                exportLayout();
                return true;
            });
            importPreference.setOnPreferenceClickListener(p -> {
                showImportDialog(null);
                return true;
            });
            Preference backupPreference = findPreference("openbanners_backup");
            Preference restorePreference = findPreference("openbanners_restore");
            assert backupPreference != null && restorePreference != null;
            backupPreference.setOnPreferenceClickListener(p -> {
                startAccountLink(OpenBannersAccount.ACTION_BACKUP);
                return true;
            });
            restorePreference.setOnPreferenceClickListener(p -> {
                startAccountLink(OpenBannersAccount.ACTION_RESTORE);
                return true;
            });
            handleAccountLink();

            String shared = requireActivity().getIntent().getStringExtra(SettingsActivity.EXTRA_IMPORT_LAYOUT);
            if (shared != null) {
                requireActivity().getIntent().removeExtra(SettingsActivity.EXTRA_IMPORT_LAYOUT);
                showImportDialog(shared);
            }

            // "Compass points to" only shows when the compass is always visible; the update interval only when
            // the compass is actually read (map follows the compass, or the needle shows your heading).
            ListPreference orientationPreference = findPreference(getString(R.string.route_orientation));
            SwitchPreferenceCompat alwaysPreference = findPreference(getString(R.string.route_compass_always));
            ListPreference needlePreference = findPreference(getString(R.string.route_compass_needle));
            Preference intervalPreference = findPreference(getString(R.string.route_compass_interval));
            Preference stepPreference = findPreference(getString(R.string.route_compass_step));
            assert orientationPreference != null && alwaysPreference != null && needlePreference != null && intervalPreference != null && stepPreference != null;
            boolean hasCompass = RouteOrientation.hasCompassSensor(requireContext());
            if (!hasCompass) {
                // Without a compass sensor the map is always north up; say so instead of the chosen value.
                orientationPreference.setSummaryProvider(null);
                orientationPreference.setSummary(R.string.preferences_route_orientation_no_sensor);
            }
            Runnable updateCompassVisibility = () -> {
                needlePreference.setVisible(alwaysPreference.isChecked());
                boolean compassRead = hasCompass && (RouteOrientation.COMPASS.equals(orientationPreference.getValue())
                        || (alwaysPreference.isChecked() && "heading".equals(needlePreference.getValue())));
                intervalPreference.setVisible(compassRead);
                stepPreference.setVisible(compassRead);
            };
            updateCompassVisibility.run();
            // Change listeners run before the new value is stored, so re-check afterwards.
            Preference.OnPreferenceChangeListener recheck = (p, newValue) -> {
                getListView().post(updateCompassVisibility);
                return true;
            };
            orientationPreference.setOnPreferenceChangeListener(recheck);
            alwaysPreference.setOnPreferenceChangeListener(recheck);
            needlePreference.setOnPreferenceChangeListener(recheck);
        }

        private static final ExecutorService network = Executors.newSingleThreadExecutor();

        /** Explains what happens, then opens openbanners.org/overlay/connect in the browser (see OpenBannersAccount). */
        private void startAccountLink(String action) {
            boolean backup = OpenBannersAccount.ACTION_BACKUP.equals(action);
            new AlertDialog.Builder(requireContext())
                    .setTitle(backup ? R.string.backup_start_title : R.string.restore_start_title)
                    .setMessage(backup ? R.string.backup_start_message : R.string.restore_start_message)
                    .setPositiveButton(R.string.account_continue, (d, w) -> {
                        android.net.Uri page = OpenBannersAccount.start(requireContext(), action);
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, page).addCategory(Intent.CATEGORY_BROWSABLE));
                        } catch (android.content.ActivityNotFoundException e) {
                            Toast.makeText(requireContext(), R.string.account_no_browser, Toast.LENGTH_LONG).show();
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        /** Back from the browser with a one-time code: back up, or fetch the backup and offer to restore it. */
        void handleAccountLink() {
            Intent intent = requireActivity().getIntent();
            String code = intent.getStringExtra(EXTRA_LINK_CODE);
            String state = intent.getStringExtra(EXTRA_LINK_STATE);
            if (code == null || state == null) return;
            intent.removeExtra(EXTRA_LINK_CODE);
            intent.removeExtra(EXTRA_LINK_STATE);
            OpenBannersAccount.Pending pending = OpenBannersAccount.takePending(requireContext());
            if (pending == null || !pending.matches(state, System.currentTimeMillis())) {
                showMessage(R.string.account_link_expired);
                return;
            }
            boolean backup = OpenBannersAccount.ACTION_BACKUP.equals(pending.action);
            Map<String, ?> stored = storedSettings();
            int appVersion = appVersion();
            AlertDialog progress = new AlertDialog.Builder(requireContext())
                    .setMessage(R.string.account_working)
                    .setCancelable(false)
                    .show();
            network.execute(() -> {
                try {
                    String token = OpenBannersAccount.exchange(code, pending.verifier);
                    if (backup) {
                        OpenBannersAccount.putBackup(token, appVersion, SettingsBackup.collect(stored));
                        onUi(progress, () -> showMessage(R.string.backup_done));
                    } else {
                        OpenBannersAccount.Backup found = OpenBannersAccount.getBackup(token);
                        onUi(progress, () -> showRestoreDialog(found));
                    }
                } catch (OpenBannersAccount.ApiException e) {
                    // openbanners.org answered: its message says what went wrong (e.g. an expired sign-in).
                    onUi(progress, () -> {
                        String message = e.message(requireContext());
                        showMessage(message == null ? "" : message);
                    });
                } catch (IOException e) {
                    String message = e.getMessage() == null ? "" : e.getMessage();
                    onUi(progress, () -> showMessage(getString(R.string.account_failed, message)));
                }
            });
        }

        private void onUi(AlertDialog progress, Runnable action) {
            android.app.Activity activity = getActivity();
            if (activity == null) return;
            activity.runOnUiThread(() -> {
                if (progress.isShowing()) progress.dismiss();
                if (isAdded()) action.run();
            });
        }

        private AlertDialog showMessage(int message) {
            return showMessage(getString(message));
        }

        private AlertDialog showMessage(String message) {
            return new AlertDialog.Builder(requireContext()).setMessage(message).setPositiveButton(android.R.string.ok, null).show();
        }

        private int appVersion() {
            try {
                android.content.pm.PackageInfo info = requireContext().getPackageManager().getPackageInfo(requireContext().getPackageName(), 0);
                return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? (int) info.getLongVersionCode() : info.versionCode;
            } catch (PackageManager.NameNotFoundException e) {
                return 1;
            }
        }

        /** Lists what would change and restores only after the user confirms. Returns the dialog shown. */
        AlertDialog showRestoreDialog(OpenBannersAccount.Backup backup) {
            if (backup == null) {
                return showMessage(R.string.restore_none);
            }
            android.content.SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(requireContext());
            SettingsBackup.Plan plan = SettingsBackup.plan(backup.settings, storedSettings());
            if (plan.changes.isEmpty()) {
                return showMessage(R.string.restore_same);
            }
            StringBuilder message = new StringBuilder(getString(R.string.restore_confirm_intro, backupDate(backup.createdAt), backup.appVersion));
            message.append('\n');
            for (SettingsBackup.Change change : plan.changes) {
                message.append("\n• ").append(settingTitle(change.setting)).append(": ")
                        .append(settingValue(change.setting, change.from)).append(" → ").append(settingValue(change.setting, change.to));
            }
            if (!plan.unknown.isEmpty()) message.append("\n\n").append(getResources().getQuantityString(R.plurals.restore_skipped_newer, plan.unknown.size(), plan.unknown.size()));
            if (!plan.invalid.isEmpty()) message.append("\n\n").append(getResources().getQuantityString(R.plurals.restore_invalid, plan.invalid.size(), plan.invalid.size()));
            boolean routeMapOn = Boolean.TRUE.equals(plan.values.get(getString(R.string.route_strip_enable)));
            if (!plan.permissions.isEmpty()) message.append("\n\n").append(getString(R.string.restore_permission_note));
            if (routeMapOn && !RouteDisclaimer.isAccepted(requireContext(), preferences)) {
                message.append("\n\n").append(getString(R.string.restore_route_map_note));
            }
            return new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.restore_confirm_title)
                    .setMessage(message.toString())
                    .setPositiveButton(R.string.restore_action, (d, w) -> applyRestore(plan))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        /**
         * The preferences as the backup sees them, with the language Android actually uses (on Android 13+ it can be
         * changed in Android's app settings, so the stored tag may be stale).
         */
        private Map<String, Object> storedSettings() {
            Map<String, Object> stored = new java.util.HashMap<>(PreferenceManager.getDefaultSharedPreferences(requireContext()).getAll());
            stored.put(AppLanguage.KEY, AppLanguage.current(requireContext()));
            // The permission switches aren't stored: they show what Android allows.
            for (SettingsBackup.Setting permission : SettingsBackup.PERMISSIONS) stored.put(permission.key, permissionAllowed(permission.key));
            return stored;
        }

        private boolean permissionAllowed(String key) {
            if (getString(R.string.location_enable).equals(key)) return LocationPermission.granted(requireContext());
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                    || requireContext().checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        }

        static void addStayedOff(Intent intent, String key) {
            ArrayList<String> off = intent.getStringArrayListExtra(EXTRA_RESTORE_STAYED_OFF);
            if (off == null) off = new ArrayList<>();
            if (!off.contains(key)) off.add(key);
            intent.putStringArrayListExtra(EXTRA_RESTORE_STAYED_OFF, off);
        }

        private boolean restoreDialogShowing;

        /**
         * The rest of a restore, one step at a time: ask Android for each permission the backup had (through the
         * switch's own request, see registerSwitchEnabler, which calls this again), then the route map's safety
         * confirmation, then one line with what stayed off. Does nothing without a restore in progress.
         */
        void continueRestore() {
            if (!isAdded() || restoreDialogShowing) return;
            Intent intent = requireActivity().getIntent();
            if (!intent.hasExtra(EXTRA_RESTORE_STAYED_OFF) || intent.hasExtra(EXTRA_RESTORE_WAITING)) return;
            ArrayList<String> permissions = intent.getStringArrayListExtra(EXTRA_RESTORE_PERMISSIONS);
            while (permissions != null && !permissions.isEmpty()) {
                String key = permissions.remove(0);
                intent.putStringArrayListExtra(EXTRA_RESTORE_PERMISSIONS, permissions);
                if (permissionAllowed(key)) continue;
                SettingsActivity activity = (SettingsActivity) requireActivity();
                intent.putExtra(EXTRA_RESTORE_WAITING, key);
                if (getString(R.string.location_enable).equals(key)) {
                    activity.locationEnabler.launch(Manifest.permission.ACCESS_FINE_LOCATION);
                } else {
                    activity.notificationsEnabler.launch(Manifest.permission.POST_NOTIFICATIONS);
                }
                return;
            }
            if (intent.getBooleanExtra(EXTRA_RESTORE_ROUTE_MAP, false)) {
                SwitchPreferenceCompat routeStrip = findPreference(getString(R.string.route_strip_enable));
                if (routeStrip == null) return;
                restoreDialogShowing = true;
                showRouteDisclaimerDialog(routeStrip, accepted -> {
                    restoreDialogShowing = false;
                    intent.removeExtra(EXTRA_RESTORE_ROUTE_MAP);
                    if (!accepted) addStayedOff(intent, getString(R.string.route_strip_enable));
                    continueRestore();
                });
                return;
            }
            ArrayList<String> off = intent.getStringArrayListExtra(EXTRA_RESTORE_STAYED_OFF);
            intent.removeExtra(EXTRA_RESTORE_STAYED_OFF);
            intent.removeExtra(EXTRA_RESTORE_PERMISSIONS);
            if (off == null || off.isEmpty()) return;
            List<String> titles = new ArrayList<>();
            for (String key : off) {
                SettingsBackup.Setting setting = SettingsBackup.find(key);
                titles.add(setting == null ? key : settingTitle(setting).toString());
            }
            showMessage(getString(R.string.restore_stayed_off, String.join(", ", titles)));
        }

        private void applyRestore(SettingsBackup.Plan plan) {
            android.content.SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(requireContext());
            String language = (String) plan.values.get(AppLanguage.KEY);
            boolean languageChanges = language != null && !language.equals(AppLanguage.current(requireContext()));
            android.content.SharedPreferences.Editor editor = preferences.edit();
            for (Map.Entry<String, Object> entry : plan.values.entrySet()) {
                if (AppLanguage.KEY.equals(entry.getKey())) continue; // applied below, like Settings → Language
                if (entry.getValue() instanceof Boolean) {
                    editor.putBoolean(entry.getKey(), (Boolean) entry.getValue());
                } else {
                    editor.putString(entry.getKey(), String.valueOf(entry.getValue()));
                }
            }
            editor.remove(PassphraseSettings.LEGACY_CLIPBOARD);
            editor.commit();
            PassphraseSettings.addCardItemIfNew(preferences);
            Toast.makeText(getContext(), R.string.restore_done, Toast.LENGTH_SHORT).show();
            // Next (continueRestore, once the screen is recreated): the permissions the backup had, then the safety
            // confirmation the route map needs on this phone (like an imported layout). Until then it stays off.
            ArrayList<String> permissions = new ArrayList<>(plan.permissions);
            boolean routeMap = RouteDisclaimer.enforce(requireContext(), preferences);
            if (!permissions.isEmpty() || routeMap) {
                Intent intent = requireActivity().getIntent();
                intent.putStringArrayListExtra(EXTRA_RESTORE_PERMISSIONS, permissions);
                intent.putExtra(EXTRA_RESTORE_ROUTE_MAP, routeMap);
                intent.putStringArrayListExtra(EXTRA_RESTORE_STAYED_OFF, new ArrayList<>());
            }
            StateManager.updateState(state -> state);
            if (languageChanges) {
                // As Settings → Language does: Android / AppCompat switch the whole app and recreate this screen,
                // which then shows the restored values too.
                AppLanguage.set(requireContext(), language);
            } else {
                requireActivity().recreate(); // show the restored values (onResume also re-applies the Links switch)
            }
        }

        private String backupDate(String iso) {
            try {
                return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, AppLanguage.formatLocale(requireContext())).format(Date.from(Instant.parse(iso)));
            } catch (RuntimeException e) {
                return iso;
            }
        }

        private CharSequence settingTitle(SettingsBackup.Setting setting) {
            if (PassphraseSettings.SOURCE.equals(setting.key)) return getString(R.string.preferences_passphrase_source);
            Preference preference = findPreference(setting.key);
            return preference != null && preference.getTitle() != null ? preference.getTitle() : setting.key;
        }

        private String settingValue(SettingsBackup.Setting setting, Object value) {
            if (value instanceof Boolean) return getString((Boolean) value ? R.string.value_on : R.string.value_off);
            String text = String.valueOf(value);
            if (PassphraseSettings.SOURCE.equals(setting.key)) {
                return getString(Passphrases.SOURCE_MISSION_NUMBER.equals(text) ? R.string.passphrase_source_mission
                        : Passphrases.SOURCE_OPENBANNERS.equals(text) ? R.string.passphrase_source_openbanners : R.string.passphrase_source_none);
            }
            if (setting.kind == SettingsBackup.Kind.CARD_ITEMS) {
                List<String> names = new ArrayList<>();
                for (String item : CardItems.parse(text)) names.add(cardItemName(item));
                return String.join(", ", names);
            }
            Preference preference = findPreference(setting.key);
            if (preference instanceof ListPreference) {
                ListPreference list = (ListPreference) preference;
                int index = list.findIndexOfValue(text);
                if (index >= 0 && list.getEntries() != null) {
                    // Colours are shown as "● Name  #hex" (addColorPreference): drop the dot.
                    return list.getEntries()[index].toString().replace("\u25CF", "").trim();
                }
            }
            return text;
        }

        private void exportLayout() {
            String layout = LayoutCodec.export(requireContext(), PreferenceManager.getDefaultSharedPreferences(requireContext()));
            ClipboardManager clipboard = requireContext().getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.preferences_layout_export), layout));
            Toast.makeText(getContext(), R.string.layout_copied, Toast.LENGTH_SHORT).show();
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, layout);
            startActivity(Intent.createChooser(send, getString(R.string.layout_export_chooser)));
        }

        /** Asks for (or confirms) a layout and imports it. {@code text} pre-fills the field, else the clipboard does. */
        private void showImportDialog(String text) {
            EditText input = new EditText(requireContext());
            input.setHint(R.string.layout_import_hint);
            input.setMinLines(3);
            input.setMaxLines(8);
            if (text == null) {
                ClipboardManager clipboard = requireContext().getSystemService(ClipboardManager.class);
                ClipData clip = clipboard.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0) {
                    CharSequence clipText = clip.getItemAt(0).coerceToText(requireContext());
                    if (clipText != null && LayoutCodec.looksLikeLayout(clipText.toString())) text = clipText.toString();
                }
            }
            if (text != null) input.setText(text);
            FrameLayout container = new FrameLayout(requireContext());
            int padding = Math.round(20 * getResources().getDisplayMetrics().density);
            container.setPadding(padding, padding / 2, padding, 0);
            container.addView(input);
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.preferences_layout_import)
                    .setMessage(R.string.layout_import_confirm)
                    .setView(container)
                    .setPositiveButton(R.string.layout_import_action, (d, w) -> {
                        try {
                            LayoutCodec.importLayout(requireContext(), PreferenceManager.getDefaultSharedPreferences(requireContext()), input.getText().toString());
                            Toast.makeText(getContext(), R.string.layout_imported, Toast.LENGTH_SHORT).show();
                            // A layout can't switch the route map on without the safety confirmation: ask for it.
                            if (RouteDisclaimer.enforce(requireContext(), PreferenceManager.getDefaultSharedPreferences(requireContext()))) {
                                requireActivity().getIntent().putExtra(EXTRA_SHOW_ROUTE_DISCLAIMER, true);
                            }
                            requireActivity().recreate(); // show the imported values
                        } catch (IllegalArgumentException e) {
                            Toast.makeText(getContext(), e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        /**
         * Safety points the user has to tick before the route map turns on. Cancel, Back or tapping outside
         * leaves it off.
         */
        private void showRouteDisclaimerDialog(SwitchPreferenceCompat preference) {
            showRouteDisclaimerDialog(preference, null);
        }

        /** As above; {@code onResult} (if any) hears whether the user accepted, once the dialog closes. */
        private void showRouteDisclaimerDialog(SwitchPreferenceCompat preference, java.util.function.Consumer<Boolean> onResult) {
            boolean[] accepted = {false};
            float density = getResources().getDisplayMetrics().density;
            LinearLayout content = new LinearLayout(requireContext());
            content.setOrientation(LinearLayout.VERTICAL);
            int padding = Math.round(20 * density);
            content.setPadding(padding, padding / 2, padding, 0);
            TextView intro = new TextView(requireContext());
            intro.setText(R.string.route_disclaimer_intro);
            intro.setTextAppearance(android.R.style.TextAppearance_Material_Subhead);
            intro.setPadding(0, 0, 0, padding / 2);
            content.addView(intro);
            int[] points = {R.string.route_disclaimer_attention, R.string.route_disclaimer_when_safe,
                    R.string.route_disclaimer_responsible, R.string.route_disclaimer_own_risk};
            List<CheckBox> checkBoxes = new ArrayList<>();
            for (int point : points) {
                CheckBox checkBox = new CheckBox(requireContext());
                checkBox.setText(point);
                checkBox.setGravity(Gravity.TOP);
                checkBox.setPadding(checkBox.getPaddingLeft(), Math.round(6 * density), 0, Math.round(6 * density));
                checkBoxes.add(checkBox);
                content.addView(checkBox);
            }
            ScrollView scroll = new ScrollView(requireContext());
            scroll.addView(content);
            AlertDialog dialog = new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.route_disclaimer_title)
                    .setView(scroll)
                    .setPositiveButton(R.string.route_disclaimer_accept, (d, w) -> {
                        RouteDisclaimer.accept(requireContext(), PreferenceManager.getDefaultSharedPreferences(requireContext()));
                        preference.setChecked(true);
                        accepted[0] = true;
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .setOnDismissListener(d -> {
                        // Not when a rotation or language change closes it: the recreated screen asks again.
                        if (onResult != null && isAdded() && !requireActivity().isChangingConfigurations()) onResult.accept(accepted[0]);
                    })
                    .show();
            Button accept = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
            accept.setEnabled(false);
            for (CheckBox checkBox : checkBoxes) {
                checkBox.setOnCheckedChangeListener((b, checked) -> {
                    boolean all = true;
                    for (CheckBox c : checkBoxes) all &= c.isChecked();
                    accept.setEnabled(all);
                });
            }
        }

        /** Long titles wrap onto a new line instead of being cut off with "…" on narrow screens. */
        private static void wrapTitles(PreferenceGroup group) {
            for (int i = 0; i < group.getPreferenceCount(); i++) {
                Preference preference = group.getPreference(i);
                preference.setSingleLineTitle(false);
                if (preference instanceof PreferenceGroup) wrapTitles((PreferenceGroup) preference);
            }
        }

        /** The three source options; their keys end in the stored value. */
        private static final String[] PASSPHRASE_SOURCES = {Passphrases.SOURCE_NONE, Passphrases.SOURCE_MISSION_NUMBER, Passphrases.SOURCE_OPENBANNERS};

        /**
         * Settings → Passphrases: the source as radio buttons (stored as passphrase_source), the mission-number fallback
         * (only with OpenBanners) and auto-copy (only with a source). Choosing a source the first time puts 🔑 on the card.
         */
        private void setUpPassphrases(Preference cardItemsPreference) {
            android.content.SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(requireContext());
            Runnable sync = () -> {
                String source = PassphraseSettings.source(preferences.getAll());
                for (String option : PASSPHRASE_SOURCES) {
                    RadioPreference radio = findPreference("passphrase_source_" + option);
                    if (radio != null) radio.setChecked(option.equals(source));
                }
                Preference fallback = findPreference(getString(R.string.passphrase_fallback));
                Preference autoCopy = findPreference(getString(R.string.passphrase_autocopy));
                if (fallback != null) fallback.setEnabled(Passphrases.SOURCE_OPENBANNERS.equals(source));
                if (autoCopy != null) autoCopy.setEnabled(!Passphrases.SOURCE_NONE.equals(source));
            };
            for (String option : PASSPHRASE_SOURCES) {
                RadioPreference radio = findPreference("passphrase_source_" + option);
                if (radio == null) continue;
                radio.setOnPreferenceChangeListener((p, newValue) -> {
                    preferences.edit().putString(getString(R.string.passphrase_source), option).apply();
                    PassphraseSettings.addCardItemIfNew(preferences);
                    updateCardItemsSummary(cardItemsPreference);
                    getListView().post(sync);
                    return true;
                });
            }
            sync.run();
        }

        private String cardItemName(String item) {
            switch (item) {
                case CardItems.PASSPHRASE:
                    return getString(R.string.card_item_passphrase);
                case CardItems.MINUS:
                    return getString(R.string.card_item_minus);
                case CardItems.COUNTER:
                    return getString(R.string.card_item_counter);
                case CardItems.PLUS:
                    return getString(R.string.card_item_plus);
                case CardItems.CLOSE:
                    return getString(R.string.card_item_close);
                case CardItems.DONE:
                    return getString(R.string.card_item_done);
                default:
                    return getString(R.string.card_item_next);
            }
        }

        private String storedCardItems() {
            return PreferenceManager.getDefaultSharedPreferences(requireContext()).getString(getString(R.string.card_items), CardItems.DEFAULT);
        }

        private void updateCardItemsSummary(Preference preference) {
            List<String> names = new ArrayList<>();
            for (String item : CardItems.parse(storedCardItems())) names.add(cardItemName(item));
            preference.setSummary(String.join(", ", names));
        }

        /**
         * Dialog with a checkbox per card item (shown or not) and arrows to move it up or down. The Close items are
         * marked as last-mission-only, with a note on how they replace Start / Next there.
         */
        private void showCardItemsDialog(Preference preference) {
            CardItems.Config config = CardItems.parseConfig(storedCardItems());
            List<String> order = new ArrayList<>(config.order);
            Set<String> shown = new HashSet<>(config.shown);
            LinearLayout list = new LinearLayout(requireContext());
            list.setOrientation(LinearLayout.VERTICAL);
            int padding = Math.round(16 * getResources().getDisplayMetrics().density);
            list.setPadding(padding, padding / 2, padding / 2, 0);
            TextView note = new TextView(requireContext());
            note.setText(R.string.card_items_last_mission_note);
            note.setPadding(padding / 4, 0, padding / 2, padding / 2);
            LinearLayout rows = new LinearLayout(requireContext());
            rows.setOrientation(LinearLayout.VERTICAL);
            list.addView(rows);
            list.addView(note);
            Runnable[] render = new Runnable[1];
            render[0] = () -> {
                rows.removeAllViews();
                for (int i = 0; i < order.size(); i++) {
                    String item = order.get(i);
                    int index = i;
                    LinearLayout row = new LinearLayout(requireContext());
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    CheckBox checkBox = new CheckBox(requireContext());
                    checkBox.setText(cardItemName(item));
                    checkBox.setChecked(shown.contains(item));
                    checkBox.setOnCheckedChangeListener((b, checked) -> {
                        if (checked) {
                            shown.add(item);
                        } else if (!CardItems.leavesCardEmpty(without(shown, item))) {
                            shown.remove(item);
                        } else {
                            b.setChecked(true);
                            Toast.makeText(getContext(), R.string.card_items_keep_one, Toast.LENGTH_SHORT).show();
                        }
                    });
                    row.addView(checkBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                    row.addView(arrowButton("\u25B2", index > 0, () -> {
                        Collections.swap(order, index, index - 1);
                        render[0].run();
                    }));
                    row.addView(arrowButton("\u25BC", index < order.size() - 1, () -> {
                        Collections.swap(order, index, index + 1);
                        render[0].run();
                    }));
                    rows.addView(row);
                }
            };
            render[0].run();
            ScrollView scroll = new ScrollView(requireContext());
            scroll.addView(list);
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.preferences_card_items)
                    .setView(scroll)
                    .setPositiveButton(android.R.string.ok, (d, w) -> {
                        PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
                                .putString(getString(R.string.card_items), new CardItems.Config(order, shown).format()).apply();
                        updateCardItemsSummary(preference);
                    })
                    .setNeutralButton(R.string.card_items_reset, (d, w) -> {
                        PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
                                .putString(getString(R.string.card_items), CardItems.DEFAULT).apply();
                        updateCardItemsSummary(preference);
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private static Set<String> without(Set<String> items, String item) {
            Set<String> result = new HashSet<>(items);
            result.remove(item);
            return result;
        }

        private Button arrowButton(String text, boolean enabled, Runnable action) {
            Button button = new Button(requireContext(), null, android.R.attr.borderlessButtonStyle);
            button.setText(text);
            button.setEnabled(enabled);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            int size = Math.round(44 * getResources().getDisplayMetrics().density);
            button.setLayoutParams(new LinearLayout.LayoutParams(size, size));
            button.setOnClickListener(v -> action.run());
            return button;
        }

        /** Shows each colour as a coloured dot plus its hex value, and the selected colour as the preference icon. */
        private void addColorPreference(ListPreference preference) {
            CharSequence[] names = preference.getEntries();
            CharSequence[] values = preference.getEntryValues();
            CharSequence[] entries = new CharSequence[names.length];
            for (int i = 0; i < names.length; i++) {
                SpannableString entry = new SpannableString("\u25CF  " + names[i] + "  " + values[i]);
                GradientDrawable dot = swatch(values[i].toString(), 16);
                if (dot != null) {
                    dot.setBounds(0, 0, dot.getIntrinsicWidth(), dot.getIntrinsicHeight());
                    entry.setSpan(new ImageSpan(dot, ImageSpan.ALIGN_CENTER), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                entries[i] = entry;
            }
            preference.setEntries(entries);
            setColorIcon(preference, preference.getValue());
            preference.setOnPreferenceChangeListener((p, newValue) -> {
                setColorIcon(preference, (String) newValue);
                return true;
            });
        }

        private void setColorIcon(Preference preference, String value) {
            GradientDrawable icon = swatch(value, 24);
            if (icon != null) preference.setIcon(icon);
        }

        /** A round colour swatch of {@code sizeDp}, or null if {@code value} isn't a colour. */
        private GradientDrawable swatch(String value, int sizeDp) {
            int color;
            try {
                color = Color.parseColor(value);
            } catch (IllegalArgumentException | NullPointerException e) {
                return null;
            }
            float density = getResources().getDisplayMetrics().density;
            GradientDrawable swatch = new GradientDrawable();
            swatch.setShape(GradientDrawable.OVAL);
            swatch.setColor(color);
            // Outline so white and grey stay visible on light and dark themes.
            swatch.setStroke(Math.round(1.5f * density), Color.argb(140, 128, 128, 128));
            int size = Math.round(sizeDp * density);
            swatch.setSize(size, size);
            return swatch;
        }

        private void addChannelPreference(Preference preference, String channelId) {
            preference.setOnPreferenceClickListener(p -> {
                Intent intent = new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS);
                intent.putExtra(Settings.EXTRA_APP_PACKAGE, requireContext().getPackageName());
                intent.putExtra(Settings.EXTRA_CHANNEL_ID, channelId);
                startActivity(intent);
                return true;
            });
        }

        private void addPermissionPreference(SwitchPreferenceCompat preference, String permission, Function<SettingsActivity, ActivityResultLauncher<String>> launcherFunction) {
            boolean hasPermission = requireContext().checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
            preference.setChecked(hasPermission);
            preference.setEnabled(!hasPermission);
            preference.setOnPreferenceChangeListener((x, newValue) -> {
                // Android shows the dialog again after one "Don't allow"; once it stops asking, the result
                // handler points to the app's settings.
                launcherFunction.apply((SettingsActivity) getActivity()).launch(permission);
                return false;
            });
        }

        /**
         * Location may be granted (precise or approximate) or revoked in Android settings meanwhile: show it, and
         * let a running overlay pick a new permission up.
         */
        private void updatePermissionSwitches() {
            SwitchPreferenceCompat location = findPreference(getString(R.string.location_enable));
            if (location == null) return;
            boolean granted = LocationPermission.granted(requireContext());
            boolean changed = location.isChecked() != granted;
            location.setChecked(granted);
            location.setEnabled(!granted);
            if (changed && granted) StateManager.updateState(state -> state);
        }
    }
}
