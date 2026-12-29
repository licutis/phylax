package com.asksakis.freegate.ui.settings

import android.content.SharedPreferences
import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.asksakis.freegate.notifications.FrigateConfigFetcher
import com.asksakis.freegate.utils.FrigateNameFormatter
import com.asksakis.freegate.utils.NetworkUtils
import kotlinx.coroutines.launch

/**
 * Object-label filter (person, dog, car, …): one switch per label any camera tracks.
 * Same model as [NotificationCamerasFragment]: the `notify_labels` StringSet is the only
 * stored state, and `notify_labels_total` tells [com.asksakis.freegate.notifications.AlertFilter]
 * that an empty set means "none" rather than "never configured".
 */
class NotificationLabelsFragment : PreferenceFragmentCompat() {

    private lateinit var prefs: SharedPreferences

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        prefs = preferenceManager.sharedPreferences!!
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addPreference(
                Preference(requireContext()).apply {
                    title = "Loading objects..."
                    summary = "Fetching Frigate configuration"
                    isSelectable = false
                },
            )
        }
        val baseUrl = NetworkUtils.getInstance(requireContext()).getUrl().trimEnd('/').takeIf { it.isNotBlank() }
        if (baseUrl == null) {
            showError("Set the Frigate URL first")
            return
        }
        lifecycleScope.launch {
            val labels = FrigateConfigFetcher(requireContext()).fetchTrackedLabels(baseUrl)
            if (labels.isEmpty()) showError("Couldn't fetch tracked objects (check credentials and URL)")
            else renderScreen(labels)
        }
    }

    private fun renderScreen(labels: List<String>) {
        val ctx = requireContext()
        val screen = preferenceManager.createPreferenceScreen(ctx)
        val selected = prefs.getStringSet(KEY, emptySet()).orEmpty()
        prefs.edit().putInt(KEY_TOTAL, labels.size).apply()

        val switches = mutableListOf<SwitchPreferenceCompat>()
        val selectAll = Preference(ctx).apply {
            isIconSpaceReserved = false
            order = -1
            applySelectAllSummary(selected, labels)
        }
        screen.addPreference(selectAll)

        for (label in labels) {
            val switch = SwitchPreferenceCompat(ctx).apply {
                key = "notify_label:$label"
                title = FrigateNameFormatter.pretty(label)
                isPersistent = false // the StringSet is the single source of truth
                isChecked = label in selected
                isIconSpaceReserved = false
                setOnPreferenceChangeListener { _, newValue ->
                    val updated = prefs.getStringSet(KEY, emptySet()).orEmpty().toMutableSet()
                    if (newValue as Boolean) updated += label else updated -= label
                    prefs.edit().putStringSet(KEY, updated).apply()
                    selectAll.applySelectAllSummary(updated, labels)
                    true
                }
            }
            screen.addPreference(switch)
            switches += switch
        }

        selectAll.setOnPreferenceClickListener {
            val current = prefs.getStringSet(KEY, emptySet()).orEmpty()
            val updated: Set<String> = if (current.size >= labels.size) emptySet() else labels.toSet()
            prefs.edit().putStringSet(KEY, updated).apply()
            for (s in switches) s.isChecked = s.key.removePrefix("notify_label:") in updated
            selectAll.applySelectAllSummary(updated, labels)
            true
        }

        preferenceScreen = screen
    }

    private fun Preference.applySelectAllSummary(selected: Set<String>, all: List<String>) {
        val isAll = all.isNotEmpty() && selected.size >= all.size
        title = if (isAll) "Deselect all" else "Select all"
        summary = when {
            selected.isEmpty() -> "No objects — all object notifications muted"
            isAll -> "All objects — every tracked object triggers notifications"
            else -> "${selected.size} of ${all.size} objects selected"
        }
    }

    private fun showError(message: String) {
        val ctx = context ?: return
        Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            addPreference(
                Preference(ctx).apply {
                    title = "Unable to load objects"
                    summary = message
                    isSelectable = false
                },
            )
        }
    }

    private companion object {
        const val KEY = "notify_labels"
        const val KEY_TOTAL = "notify_labels_total"
    }
}
