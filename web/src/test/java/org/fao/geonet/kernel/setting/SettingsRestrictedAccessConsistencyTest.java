/*
 * Copyright (C) 2001-2026 Food and Agriculture Organization of the
 * United Nations (FAO-UN), United Nations World Food Programme (WFP)
 * and United Nations Environment Programme (UNEP)
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or (at
 * your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301, USA
 *
 * Contact: Jeroen Ticheler - FAO - Viale delle Terme di Caracalla 2,
 * Rome - Italy. email: geonetwork@osgeo.org
 */

package org.fao.geonet.kernel.setting;

import org.fao.geonet.AbstractCoreIntegrationTest;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Guards the "Superadministrator-only" setting prefixes against drift.
 * <p/>
 * Only Superadministrator is allowed to edit settings whose name starts with
 * {@code system/server}, {@code system/intranet} or {@code system/proxy} (Administrator, and
 * every other profile, may still view them - see {@code SettingManager}). This is tracked per
 * setting by the {@code restrictedaccess} column/flag (see {@code Setting#isRestrictedAccess()}).
 * <p/>
 * This test parses the base seed data ({@code data-db-default.sql}) used to populate a fresh
 * install and checks that every single seeded setting's {@code restrictedaccess} flag agrees with
 * the prefix rule above - in both directions: a setting under one of the three restricted
 * prefixes must be flagged {@code 'y'}, and a setting outside them must be flagged {@code 'n'} (or
 * omit the column, which defaults to {@code 'n'}). Without this test, a new setting added under
 * one of those prefixes in the future could silently be left editable by a plain Administrator.
 */
public class SettingsRestrictedAccessConsistencyTest {

    /**
     * Name prefixes that only a Superadministrator may edit. Keep this list in sync with
     * {@code SettingManager}'s enforcement logic.
     */
    private static final String[] RESTRICTED_PREFIXES = {
        "system/server", "system/intranet", "system/proxy"
    };

    /**
     * Matches {@code INSERT INTO Settings (<columns>) VALUES (<values>);} statements where the
     * first column is {@code name} and the first value is therefore the setting name. Case
     * insensitive and DOTALL is not needed as each statement is on its own line in the seed file.
     */
    private static final Pattern INSERT_PATTERN = Pattern.compile(
        "INSERT\\s+INTO\\s+Settings\\s*\\(\\s*name\\s*,\\s*([a-zA-Z_,\\s]*)\\)\\s*VALUES\\s*\\(\\s*'([^']*)'\\s*,\\s*(.*)\\)\\s*;",
        Pattern.CASE_INSENSITIVE);

    private static boolean isRestrictedName(String name) {
        for (String prefix : RESTRICTED_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static List<SeededSetting> parseSeedSettings() throws IOException {
        Path webappDir = AbstractCoreIntegrationTest.getWebappDir(SettingsRestrictedAccessConsistencyTest.class);
        Path dataFile = webappDir.resolve("WEB-INF/classes/setup/sql/data/data-db-default.sql");
        assertTrue("Could not find seed data file at " + dataFile, Files.exists(dataFile));

        List<SeededSetting> settings = new ArrayList<SeededSetting>();
        for (String line : Files.readAllLines(dataFile, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("--")) {
                // Skip commented-out INSERT statements - they are not actually seeded.
                continue;
            }
            Matcher m = INSERT_PATTERN.matcher(trimmed);
            if (!m.find()) {
                continue;
            }
            String name = m.group(2);
            List<String> columns = new ArrayList<String>();
            for (String c : m.group(1).split(",")) {
                columns.add(c.trim().toLowerCase());
            }
            List<String> values = splitTopLevelValues(m.group(3));

            boolean restrictedAccess = false;
            int idx = columns.indexOf("restrictedaccess");
            if (idx >= 0 && idx < values.size()) {
                restrictedAccess = "'y'".equalsIgnoreCase(values.get(idx).trim());
            }
            settings.add(new SeededSetting(name, restrictedAccess));
        }
        return settings;
    }

    /**
     * Splits a VALUES(...) tail on top-level commas, ignoring commas embedded inside quoted
     * string literals (setting values may contain commas, e.g. JSON defaults).
     */
    private static List<String> splitTopLevelValues(String valuesTail) {
        List<String> result = new ArrayList<String>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < valuesTail.length(); i++) {
            char c = valuesTail.charAt(i);
            if (c == '\'') {
                inQuotes = !inQuotes;
                current.append(c);
            } else if (c == ',' && !inQuotes) {
                result.add(current.toString());
                current = new StringBuilder();
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) {
            result.add(current.toString());
        }
        return result;
    }

    @Test
    public void testSeedFileParses() throws IOException {
        List<SeededSetting> settings = parseSeedSettings();
        // Sanity check that the parser actually found the expected number of rows - if this
        // starts failing because settings were added/removed, update the expectation together
        // with a look at whether any of the new settings need restrictedaccess='y'.
        assertEquals(152, settings.size());
    }

    @Test
    public void testRestrictedAccessFlagMatchesPrefixRule() throws IOException {
        List<SeededSetting> settings = parseSeedSettings();
        List<String> mismatches = new ArrayList<String>();
        for (SeededSetting setting : settings) {
            boolean expected = isRestrictedName(setting.name);
            if (setting.restrictedAccess != expected) {
                mismatches.add(String.format(
                    "'%s': expected restrictedaccess='%s' but seed data has '%s'",
                    setting.name, expected ? "y" : "n", setting.restrictedAccess ? "y" : "n"));
            }
        }
        assertTrue("Settings with a restrictedaccess flag inconsistent with the "
                + "system/server|system/intranet|system/proxy prefix rule: " + mismatches,
            mismatches.isEmpty());
    }

    @Test
    public void testKnownRestrictedSettingsAreFlagged() throws IOException {
        List<SeededSetting> settings = parseSeedSettings();
        List<String> restrictedNames = new ArrayList<String>();
        for (SeededSetting setting : settings) {
            if (setting.restrictedAccess) {
                restrictedNames.add(setting.name);
            }
        }

        String[] expectedRestricted = {
            "system/server/host", "system/server/protocol", "system/server/port",
            "system/server/log", "system/server/timeZone",
            "system/intranet/network", "system/intranet/netmask",
            "system/proxy/use", "system/proxy/host", "system/proxy/port",
            "system/proxy/username", "system/proxy/password", "system/proxy/ignorehostlist"
        };
        assertEquals(expectedRestricted.length, restrictedNames.size());
        for (String name : expectedRestricted) {
            assertTrue("Expected '" + name + "' to be seeded with restrictedaccess='y'",
                restrictedNames.contains(name));
        }
    }

    @Test
    public void testUnrestrictedSettingIsNotFlagged() throws IOException {
        List<SeededSetting> settings = parseSeedSettings();
        for (SeededSetting setting : settings) {
            if ("system/site/name".equals(setting.name)) {
                assertFalse(setting.restrictedAccess);
                return;
            }
        }
        throw new AssertionError("system/site/name not found in seed data");
    }

    private static final class SeededSetting {
        private final String name;
        private final boolean restrictedAccess;

        private SeededSetting(String name, boolean restrictedAccess) {
            this.name = name;
            this.restrictedAccess = restrictedAccess;
        }
    }
}
