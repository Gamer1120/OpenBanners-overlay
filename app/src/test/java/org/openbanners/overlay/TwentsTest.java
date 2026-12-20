package org.openbanners.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Twents (Tweants, twd; Michael 2026-12-20): offered in Settings → Language, fully translated, formatted like Dutch. */
public class TwentsTest {
    private static String read(String path) throws Exception {
        File file = new File("src/main/res/" + path);
        if (!file.exists()) file = new File("app/src/main/res/" + path);
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    /** Names of the translatable strings, plurals and string arrays of a resource file. */
    private static Set<String> names(String xml) {
        Set<String> names = new LinkedHashSet<>();
        Matcher m = Pattern.compile("<(string|plurals|string-array) name=\"([^\"]+)\"([^>]*)>").matcher(xml);
        while (m.find()) {
            if (!m.group(3).contains("translatable=\"false\"")) names.add(m.group(1) + ":" + m.group(2));
        }
        return names;
    }

    private static List<String> placeholders(String xml, String name) {
        Matcher m = Pattern.compile("<string name=\"" + Pattern.quote(name) + "\"[^>]*>([\\s\\S]*?)</string>").matcher(xml);
        List<String> out = new ArrayList<>();
        if (!m.find()) return out;
        Matcher p = Pattern.compile("%(\\d+\\$)?[-0-9.]*[sdf]").matcher(m.group(1));
        while (p.find()) out.add(p.group());
        out.sort(null);
        return out;
    }

    @Test
    public void twentsIsOfferedAndFormatsLikeDutch() throws Exception {
        assertTrue(Arrays.asList(AppLanguage.TAGS).contains("twd"));
        assertEquals("twd", AppLanguage.tagFor(Locale.forLanguageTag("twd")));
        assertEquals(Locale.forLanguageTag("nl"), AppLanguage.formatLocale(Locale.forLanguageTag("twd")));
        assertEquals(Locale.GERMAN, AppLanguage.formatLocale(Locale.GERMAN));
        assertEquals("1,5 km", String.format(AppLanguage.formatLocale(Locale.forLanguageTag("twd")), "%1$.1f km", 1.5));
        assertTrue(read("values/arrays.xml").contains("<item>Tweants</item>"));
        assertTrue(read("xml/locales_config.xml").contains("android:name=\"twd\""));
    }

    @Test
    public void everyTextIsTranslatedWithTheSamePlaceholders() throws Exception {
        for (String file : new String[]{"strings.xml", "arrays.xml"}) {
            String english = read("values/" + file);
            String twents = read("values-b+twd/" + file);
            Set<String> missing = new LinkedHashSet<>(names(english));
            missing.removeAll(names(twents));
            assertEquals(file, new LinkedHashSet<String>(), missing);
            for (String name : names(english)) {
                if (name.startsWith("string:")) {
                    String n = name.substring("string:".length());
                    assertEquals(n, placeholders(english, n), placeholders(twents, n));
                }
            }
        }
    }
}
