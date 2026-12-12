package org.openbanners.overlay;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Settings → Links → Skip Field Trip pages (off by default): while a banner runs in the overlay, a Field Trip waypoint
 * tapped in Ingress (a fieldtripper.com/c/... page) doesn't open the browser; Ingress stays in front. Without a
 * running banner the page opens in a browser as usual; links tapped in a browser stay in that browser. No UI, no
 * network. Like {@link BannergressLinkActivity} the component is disabled in the manifest and only enabled while the
 * setting is on, and Android 12+ needs the user's OK under "Open by default".
 */
public class FieldTripLinkActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            String link = getIntent() == null ? null : getIntent().getDataString();
            String browser = BannergressLinkActivity.sourceBrowser(this);
            FieldTripLink.Action action = FieldTripLink.decide(link, browser != null, OverlayService.isOverlayShown());
            if (link != null) {
                switch (action) {
                    case SKIP:
                        Toast.makeText(AppLanguage.wrap(getApplicationContext()), R.string.fieldtrip_skipped,
                                Toast.LENGTH_SHORT).show();
                        break;
                    case OPEN_IN_SOURCE_BROWSER:
                        BannergressLinkActivity.openInBrowser(this, Uri.parse(link), browser);
                        break;
                    default:
                        BannergressLinkActivity.openInBrowser(this, Uri.parse(link));
                }
            }
        } catch (RuntimeException e) {
            // Never crash on a link someone tapped.
            Toast.makeText(AppLanguage.wrap(getApplicationContext()), R.string.links_no_browser, Toast.LENGTH_LONG).show();
        }
        finish();
    }

    static ComponentName component(Context context) {
        return new ComponentName(context, FieldTripLinkActivity.class);
    }

    /** Whether the link handler is switched on (it's disabled in the manifest). */
    static boolean isEnabled(Context context) {
        return context.getPackageManager().getComponentEnabledSetting(component(context))
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    static void setEnabled(Context context, boolean enabled) {
        if (isEnabled(context) == enabled) return;
        context.getPackageManager().setComponentEnabledSetting(component(context),
                enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP);
    }

    /** Android 12+: whether the user allowed this app to open fieldtripper.com links (either host). */
    static boolean isLinkHandlingApproved(Context context) {
        return BannergressLinkActivity.isLinkHandlingApproved(context, FieldTripLink.HOST)
                || BannergressLinkActivity.isLinkHandlingApproved(context, "fieldtripper.com");
    }
}
