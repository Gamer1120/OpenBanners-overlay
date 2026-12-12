package org.openbanners.overlay;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Settings → Links → Skip Field Trip pages (off by default). Ingress opens a Field Trip waypoint as a web page like
 * {@code https://www.fieldtripper.com/c/hwxnqSXFsxY=/}; while a banner runs in the overlay that page is skipped so
 * the player stays in Ingress. See {@link FieldTripLinkActivity}.
 */
final class FieldTripLink {
    /** The host Ingress uses; Android's "Open by default" approval for it decides the Settings status line. */
    static final String HOST = "www.fieldtripper.com";

    enum Action {
        /** A banner runs and the link came from an app (Ingress): open nothing, back to Ingress. */
        SKIP,
        /** Tapped in a browser: open it in that browser, as if this app weren't there. */
        OPEN_IN_SOURCE_BROWSER,
        /** No banner runs (or not a Field Trip page): open it in a browser, never in this app. */
        OPEN_IN_BROWSER
    }

    private FieldTripLink() {
    }

    /** Whether {@code link} is a Field Trip waypoint page: http(s)://(www.)fieldtripper.com/c/... */
    static boolean isFieldTripPage(String link) {
        if (link == null) return false;
        URI uri;
        try {
            uri = new URI(link.trim());
        } catch (URISyntaxException e) {
            return false;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) return false;
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!host.equals("fieldtripper.com") && !host.equals("www.fieldtripper.com")) return false;
        if (uri.getRawUserInfo() != null) return false;
        int port = uri.getPort();
        if (port != -1 && port != 80 && port != 443) return false;
        String path = uri.getRawPath();
        return path != null && path.startsWith("/c/") && path.length() > 3;
    }

    /**
     * What to do with a tapped link.
     *
     * @param fromBrowser   the link was tapped in a browser (see {@link LinkSource})
     * @param bannerRunning the overlay is showing a banner
     */
    static Action decide(String link, boolean fromBrowser, boolean bannerRunning) {
        if (fromBrowser) return Action.OPEN_IN_SOURCE_BROWSER;
        if (bannerRunning && isFieldTripPage(link)) return Action.SKIP;
        return Action.OPEN_IN_BROWSER;
    }
}
