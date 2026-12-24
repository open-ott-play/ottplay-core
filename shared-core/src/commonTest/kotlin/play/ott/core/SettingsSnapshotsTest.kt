package play.ott.core

import kotlin.test.*

class SettingsSnapshotsTest {
    private fun t(value: String) = ProviderValue.text(value)
    private fun n(value: Int) = ProviderValue(ProviderValueKind.NUMBER, value.toString())
    private fun b(value: Boolean) = ProviderValue(ProviderValueKind.BOOLEAN, value.toString())
    private fun obj(vararg fields: Pair<String, ProviderValue>) = ProviderValue.obj(linkedMapOf(*fields))

    private val cs = SettingsPatchGroup.COMMAND_SERVER
    private val lh = SettingsPatchGroup.LOCAL_HTTP

    private fun capture(id: String, raw: String?, valid: Boolean = true,
                        value: ProviderValue = ProviderValue.nil,
                        stored: ProviderValue = ProviderValue.nil) =
        SettingsSnapshots.Capture(id, raw, valid, value, stored)

    private fun commandCaptures(enabledRaw: String? = "1", enabledValid: Boolean = true,
                                enabledValue: Int = 1, enabledStored: Int = 1,
                                addressRaw: String? = "https://a", tokenRaw: String? = "tok") = listOf(
        capture("commandServerAddress", addressRaw),
        capture("commandServerToken", tokenRaw),
        capture("commandServerEnabled", enabledRaw, enabledValid, n(enabledValue), n(enabledStored)),
    )

    private fun localCaptures() = listOf(
        capture("localCmdUrl", null, false),
        capture("localHttpDeviceCode", null, false),
        capture("localHttpEnabled", "0", true, n(0), n(0)),
    )

    private fun field(group: SettingsPatchGroup, id: String) = group.byId.getValue(id)

    @Test fun snapshotEntryShapes() {
        // Sensitive fields: exactly {id, storage, redacted, configured}.
        val sensitive = SettingsSnapshots.entry(field(cs, "commandServerToken"), capture("commandServerToken", "tok"))
        assertEquals(setOf("id", "storage", "redacted", "configured"), sensitive.properties.keys)
        assertEquals("stored", sensitive["storage"].scalar)
        assertEquals("true", sensitive["redacted"].scalar)
        assertEquals("true", sensitive["configured"].scalar)
        // configured is false for absent or empty raw bytes only.
        assertEquals("false", SettingsSnapshots.entry(field(cs, "commandServerToken"),
            capture("commandServerToken", null))["configured"].scalar)
        assertEquals("false", SettingsSnapshots.entry(field(cs, "commandServerToken"),
            capture("commandServerToken", "", valid = false))["configured"].scalar)
        // storage vocabulary: null raw -> default, valid -> stored, else invalid.
        assertEquals("default", SettingsSnapshots.entry(field(cs, "commandServerToken"),
            capture("commandServerToken", null))["storage"].scalar)
        assertEquals("invalid", SettingsSnapshots.entry(field(cs, "commandServerToken"),
            capture("commandServerToken", "tok", valid = false))["storage"].scalar)
        // Ordinary fields: {id, storage, value} plus persisted_value only when stored.
        val ordinary = SettingsSnapshots.entry(field(cs, "commandServerEnabled"),
            capture("commandServerEnabled", "1", true, n(1), n(1)))
        assertEquals(setOf("id", "storage", "value", "persisted_value"), ordinary.properties.keys)
        val unstored = SettingsSnapshots.entry(field(cs, "commandServerEnabled"),
            capture("commandServerEnabled", null, false, n(0), ProviderValue.nil))
        assertEquals(setOf("id", "storage", "value"), unstored.properties.keys)
        assertFalse(unstored.properties.containsKey("persisted_value"))
        val invalid = SettingsSnapshots.entry(field(cs, "commandServerEnabled"),
            capture("commandServerEnabled", "junk", false, n(0), ProviderValue.nil))
        assertEquals("invalid", invalid["storage"].scalar)
        assertFalse(invalid.properties.containsKey("persisted_value"))
    }

    @Test fun snapshotArrayRequiresFullTuple() {
        val array = SettingsSnapshots.array(cs, commandCaptures())
        assertNotNull(array)
        assertEquals(3, array.elements.size)
        // Group field order is preserved.
        assertEquals(listOf("commandServerAddress", "commandServerToken", "commandServerEnabled"),
            array.elements.map { it["id"].scalar })
        // Missing, duplicate, foreign or extra captures fail the whole tuple.
        assertNull(SettingsSnapshots.array(cs, commandCaptures().dropLast(1)))
        assertNull(SettingsSnapshots.array(cs, commandCaptures() + commandCaptures().first()))
        assertNull(SettingsSnapshots.array(cs, commandCaptures().map {
            if (it.id == "commandServerToken") capture("localHttpDeviceCode", "x") else it
        }))
        assertNull(SettingsSnapshots.array(cs, emptyList()))
        // local_http tuple snapshot.
        val local = SettingsSnapshots.array(lh, localCaptures())
        assertNotNull(local)
        assertEquals(listOf("localCmdUrl", "localHttpDeviceCode", "localHttpEnabled"),
            local.elements.map { it["id"].scalar })
        assertEquals("default", local.elements[0]["storage"].scalar)
        // Sensitive entries never expose value/persisted_value.
        assertFalse(local.elements[0].properties.containsKey("value"))
        assertFalse(local.elements[0].properties.containsKey("persisted_value"))
    }

    private fun sensitiveEntry(id: String, configured: Boolean = true) = obj(
        "id" to t(id), "storage" to t("stored"), "redacted" to b(true), "configured" to b(configured))

    private fun ordinaryEntry(id: String, storage: String = "stored", value: Int = 1,
                              persisted: ProviderValue? = n(1)): ProviderValue {
        val fields = mutableListOf("id" to t(id), "storage" to t(storage), "value" to n(value))
        if (persisted != null) fields.add("persisted_value" to persisted)
        return obj(*fields.toTypedArray())
    }

    private fun settings(entries: List<ProviderValue>) = ProviderValue.array(entries)

    private fun commandSettings(enabled: ProviderValue = ordinaryEntry("commandServerEnabled"),
                                forSet: Boolean = false, requested: ProviderValue? = null) = settings(listOf(
        sensitiveEntry("commandServerAddress"), sensitiveEntry("commandServerToken"), enabled))
            .let { SettingsSnapshots.settingsValid(it, cs, forSet, requested) }

    @Test fun settingsValidHappyPaths() {
        // get accepts default/stored/invalid storage on ordinary fields.
        assertTrue(commandSettings(ordinaryEntry("commandServerEnabled", storage = "default", persisted = null)))
        assertTrue(commandSettings(ordinaryEntry("commandServerEnabled", storage = "invalid", persisted = null)))
        // set requires every entry stored.
        assertFalse(commandSettings(ordinaryEntry("commandServerEnabled", storage = "default", persisted = null), forSet = true))
    }

    @Test fun settingsValidSetStorage() {
        // A set response with a non-stored sensitive entry is rejected.
        val badSensitive = obj("id" to t("commandServerAddress"), "storage" to t("default"),
            "redacted" to b(true), "configured" to b(false))
        val entries = settings(listOf(badSensitive, sensitiveEntry("commandServerToken"),
            ordinaryEntry("commandServerEnabled")))
        assertFalse(SettingsSnapshots.settingsValid(entries, cs, forSet = true))
        assertTrue(SettingsSnapshots.settingsValid(entries, cs, forSet = false))
        // persisted_value must be present and integral when stored, absent otherwise.
        assertFalse(SettingsSnapshots.settingsValid(settings(listOf(
            sensitiveEntry("commandServerAddress"), sensitiveEntry("commandServerToken"),
            ordinaryEntry("commandServerEnabled", persisted = null))), cs, forSet = false))
        assertFalse(SettingsSnapshots.settingsValid(settings(listOf(
            sensitiveEntry("commandServerAddress"), sensitiveEntry("commandServerToken"),
            ordinaryEntry("commandServerEnabled", storage = "default", persisted = n(1)))), cs, forSet = false))
        assertFalse(SettingsSnapshots.settingsValid(settings(listOf(
            sensitiveEntry("commandServerAddress"), sensitiveEntry("commandServerToken"),
            ordinaryEntry("commandServerEnabled", value = 2, persisted = n(2)))), cs, forSet = false))
        // JSON null persisted_value counts as present and is rejected off-stored.
        assertFalse(SettingsSnapshots.settingsValid(settings(listOf(
            sensitiveEntry("commandServerAddress"), sensitiveEntry("commandServerToken"),
            ordinaryEntry("commandServerEnabled", storage = "default", persisted = ProviderValue.nil))), cs, forSet = false))
    }

    @Test fun settingsValidSetEqualityAndRequested() {
        // set: value must equal persisted_value.
        assertFalse(commandSettings(ordinaryEntry("commandServerEnabled", value = 1, persisted = n(0)), forSet = true))
        assertTrue(commandSettings(ordinaryEntry("commandServerEnabled", value = 1, persisted = n(1)), forSet = true))
        // A requested patch value must equal the persisted value.
        assertTrue(commandSettings(ordinaryEntry("commandServerEnabled", value = 1, persisted = n(1)),
            forSet = true, requested = obj("commandServerEnabled" to n(1))))
        assertFalse(commandSettings(ordinaryEntry("commandServerEnabled", value = 1, persisted = n(1)),
            forSet = true, requested = obj("commandServerEnabled" to n(0))))
        // Unrequested fields are not bound; non-object requested values are ignored.
        assertTrue(commandSettings(ordinaryEntry("commandServerEnabled", value = 1, persisted = n(1)),
            forSet = true, requested = ProviderValue.nil))
        // Sensitive entries never carry value/persisted_value keys.
        val leaked = obj("id" to t("commandServerToken"), "storage" to t("stored"),
            "redacted" to b(true), "configured" to b(true), "value" to t("secret"))
        assertFalse(commandSettings().let {
            SettingsSnapshots.settingsValid(settings(listOf(
                sensitiveEntry("commandServerAddress"), leaked,
                ordinaryEntry("commandServerEnabled"))), cs, forSet = false)
        })
        // redacted must be boolean true; configured must be a boolean.
        for (bad in listOf(obj("id" to t("commandServerAddress"), "storage" to t("stored"),
                "redacted" to t("true"), "configured" to b(true)),
            obj("id" to t("commandServerAddress"), "storage" to t("stored"),
                "redacted" to b(true), "configured" to t("true")),
            obj("id" to t("commandServerAddress"), "storage" to t("stored"),
                "redacted" to b(false), "configured" to b(true))))
            assertFalse(SettingsSnapshots.settingsValid(settings(listOf(
                bad, sensitiveEntry("commandServerToken"), ordinaryEntry("commandServerEnabled"))), cs, forSet = false))
    }

    @Test fun settingsValidTupleRules() {
        val good = settings(listOf(sensitiveEntry("commandServerAddress"),
            sensitiveEntry("commandServerToken"), ordinaryEntry("commandServerEnabled")))
        // Wrong size, unknown id, duplicate id, missing field.
        assertFalse(SettingsSnapshots.settingsValid(ProviderValue.array(good.elements.take(2)), cs, forSet = false))
        assertFalse(SettingsSnapshots.settingsValid(settings(listOf(
            sensitiveEntry("commandServerAddress"), sensitiveEntry("commandServerToken"),
            sensitiveEntry("commandServerToken"))), cs, forSet = false))
        assertFalse(SettingsSnapshots.settingsValid(settings(listOf(
            sensitiveEntry("commandServerAddress"), sensitiveEntry("bogus"),
            ordinaryEntry("commandServerEnabled"))), cs, forSet = false))
        assertFalse(SettingsSnapshots.settingsValid(settings(listOf(
            sensitiveEntry("commandServerAddress"), sensitiveEntry("commandServerToken"),
            ordinaryEntry("localHttpEnabled"))), cs, forSet = false))
        // Non-array settings rejected.
        assertFalse(SettingsSnapshots.settingsValid(ProviderValue.nil, cs, forSet = false))
        // Ordinary entry with extra keys or missing value rejected.
        assertFalse(SettingsSnapshots.settingsValid(settings(listOf(
            sensitiveEntry("commandServerAddress"), sensitiveEntry("commandServerToken"),
            obj("id" to t("commandServerEnabled"), "storage" to t("stored"), "value" to n(1),
                "persisted_value" to n(1), "extra" to n(1)))), cs, forSet = false))
        assertFalse(SettingsSnapshots.settingsValid(settings(listOf(
            sensitiveEntry("commandServerAddress"), sensitiveEntry("commandServerToken"),
            obj("id" to t("commandServerEnabled"), "storage" to t("stored"),
                "persisted_value" to n(1)))), cs, forSet = false))
        // Unknown storage vocabulary rejected.
        assertFalse(SettingsSnapshots.settingsValid(settings(listOf(
            sensitiveEntry("commandServerAddress"), sensitiveEntry("commandServerToken"),
            ordinaryEntry("commandServerEnabled", storage = "weird", persisted = null))), cs, forSet = false))
    }
}
