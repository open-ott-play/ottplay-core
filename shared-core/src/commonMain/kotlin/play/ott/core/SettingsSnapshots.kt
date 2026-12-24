package play.ott.core

/**
 * player_settings_patch v1 snapshot rules: every response carries the complete
 * group tuple (`all_group_fields_required`, `group_revision_only` — one
 * revision binds all fields). Sensitive string fields report only
 * {id, storage, redacted, configured}; ordinary flag fields report
 * {id, storage, value, persisted_value?}. `persisted_value` exists only for
 * `storage == "stored"` and, on set responses, must equal `value` and any
 * requested patch value (`redacted_must_equal`, `set_storage`).
 *
 * The host supplies captures (raw stored bytes + decoded live/stored values);
 * this module never reads storage itself.
 */
object SettingsSnapshots {
    /** One host capture for a group field. `raw == null` means nothing stored. */
    data class Capture(
        val id: String,
        val raw: String?,
        val valid: Boolean,
        val value: ProviderValue,
        val stored: ProviderValue,
    )

    private val storages = setOf("default", "stored", "invalid")

    /** Snapshot entry for one capture; key sets follow the sensitive/ordinary rules. */
    fun entry(field: SettingsPatchField, capture: Capture): ProviderValue {
        val storage = when {
            capture.raw == null -> "default"
            capture.valid -> "stored"
            else -> "invalid"
        }
        val fields = LinkedHashMap<String, ProviderValue>()
        fields["id"] = text(field.id)
        fields["storage"] = text(storage)
        if (field.sensitive) {
            fields["redacted"] = bool(true)
            fields["configured"] = bool(capture.raw != null && capture.raw.isNotEmpty())
        } else {
            fields["value"] = capture.value
            if (storage == "stored") fields["persisted_value"] = capture.stored
        }
        return ProviderValue.obj(fields)
    }

    /**
     * Full tuple snapshot in group field order, or null unless the captures
     * name every group field exactly once.
     */
    fun entries(group: SettingsPatchGroup, captures: List<Capture>): List<ProviderValue>? {
        if (captures.size != group.fields.size) return null
        val byId = LinkedHashMap<String, Capture>()
        for (capture in captures) {
            if (byId.put(capture.id, capture) != null) return null
        }
        return group.fields.map { field -> entry(field, byId[field.id] ?: return null) }
    }

    fun array(group: SettingsPatchGroup, captures: List<Capture>): ProviderValue? =
        entries(group, captures)?.let { ProviderValue.array(it) }

    private fun integer(value: ProviderValue): Long? {
        if (value.kind != ProviderValueKind.NUMBER) return null
        val s = value.scalar
        if (s.isEmpty() || !s.all { it in '0'..'9' } || (s.length > 1 && s[0] == '0')) return null
        return s.toLongOrNull()
    }

    private fun storageOf(entry: ProviderValue): String? =
        WireChecks.string(entry["storage"]).takeIf { it in storages }

    /**
     * One snapshot entry against its field contract. `forSet` applies the
     * set_storage / persisted_value equality rules and the optional requested
     * value binding for ordinary fields.
     */
    fun entryValid(entry: ProviderValue, field: SettingsPatchField, forSet: Boolean, requested: ProviderValue? = null): Boolean {
        if (!entry.isObject || WireChecks.string(entry["id"]) != field.id) return false
        val storage = storageOf(entry) ?: return false
        if (forSet && storage != "stored") return false
        if (field.sensitive) {
            if (!WireChecks.settingKeys(entry, setOf("id", "storage", "redacted", "configured"))) return false
            val redacted = entry["redacted"]
            val configured = entry["configured"]
            return redacted.kind == ProviderValueKind.BOOLEAN && redacted.scalar == "true" &&
                configured.kind == ProviderValueKind.BOOLEAN &&
                (configured.scalar == "true" || configured.scalar == "false")
        }
        if (!WireChecks.settingKeys(entry, setOf("id", "storage", "value"), setOf("persisted_value"))) return false
        val value = entry["value"]
        val persisted = entry["persisted_value"]
        val valueInt = integer(value)?.takeIf { it in field.values.map { v -> v.toLong() } } ?: return false
        if (storage == "stored") {
            val persistedInt = integer(persisted)?.takeIf { it in field.values.map { v -> v.toLong() } } ?: return false
            if (forSet && valueInt != persistedInt) return false
            if (requested != null && requested.kind != ProviderValueKind.MISSING) {
                val requestedInt = integer(requested) ?: return false
                if (requestedInt != persistedInt) return false
            }
        } else if (persisted.kind != ProviderValueKind.MISSING) {
            return false
        }
        return true
    }

    /**
     * Whole `settings` array: exactly one entry per group field (`seen` +
     * group membership + tuple size gives all_group_fields_required), each
     * entry valid for its field. `forSet`/`requestedValues` apply the set
     * response rules; pass null requestedValues for get.
     */
    fun settingsValid(settings: ProviderValue, group: SettingsPatchGroup, forSet: Boolean, requestedValues: ProviderValue? = null): Boolean {
        if (!settings.isArray || settings.elements.size != group.fields.size) return false
        val seen = HashSet<String>()
        for (entry in settings.elements) {
            val id = WireChecks.string(entry["id"])
            val field = group.byId[id] ?: return false
            if (!seen.add(id)) return false
            val requested = requestedValues?.takeIf { it.isObject }?.get(id)
            if (!entryValid(entry, field, forSet, requested)) return false
        }
        return true
    }
}
