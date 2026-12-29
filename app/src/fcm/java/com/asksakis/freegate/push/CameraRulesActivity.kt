package com.asksakis.freegate.push

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.asksakis.freegate.ui.FreegateDialogs
import com.asksakis.freegate.utils.FrigateNameFormatter
import com.asksakis.freegate.utils.NetworkUtils
import kotlinx.coroutines.launch

/**
 * Fork-only settings for what the relay pushes (plan D11/D12): per-camera rules and overlap
 * groups. Its own activity so the shared navigation graph stays untouched upstream.
 * Every save lands in SharedPreferences, where PushBridge's listener re-syncs the relay.
 */
class CameraRulesActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // targetSdk 35 forces edge-to-edge: lay out our own toolbar + content and pad the
        // root by the system bars, otherwise the bar covers the first list row.
        val toolbar = com.google.android.material.appbar.MaterialToolbar(this)
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(toolbar, android.widget.LinearLayout.LayoutParams(MATCH, WRAP))
            addView(FrameLayout(this@CameraRulesActivity).apply { id = CONTAINER }, android.widget.LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout(),
            )
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        setContentView(root)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        if (savedInstanceState == null) {
            val fragment = if (intent.getStringExtra(EXTRA_SCREEN) == SCREEN_GROUPS) OverlapGroupsFragment() else CameraListFragment()
            supportFragmentManager.beginTransaction().replace(CONTAINER, fragment).commit()
        }
        title = if (intent.getStringExtra(EXTRA_SCREEN) == SCREEN_GROUPS) "Overlap groups" else "Per-camera rules"
    }

    override fun onSupportNavigateUp(): Boolean {
        if (!supportFragmentManager.popBackStackImmediate()) finish()
        return true
    }

    fun open(fragment: androidx.fragment.app.Fragment, screenTitle: String) {
        title = screenTitle
        supportFragmentManager.beginTransaction().replace(CONTAINER, fragment).addToBackStack(null).commit()
    }

    companion object {
        private val CONTAINER = com.asksakis.freegate.R.id.camera_rules_container
        private const val MATCH = android.view.ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        private const val EXTRA_SCREEN = "screen"
        const val SCREEN_RULES = "rules"
        const val SCREEN_GROUPS = "groups"

        fun intent(context: Context, screen: String) =
            Intent(context, CameraRulesActivity::class.java).putExtra(EXTRA_SCREEN, screen)
    }
}

/** Loads the camera options once per screen; migrates the old global picks on first use. */
private suspend fun loadOptions(fragment: PreferenceFragmentCompat): Map<String, CameraOptions>? {
    val ctx = fragment.requireContext()
    val baseUrl = NetworkUtils.getInstance(ctx).bestKnownBaseUrl()
    if (baseUrl == null) {
        Toast.makeText(ctx, "Set the Frigate URL first", Toast.LENGTH_LONG).show()
        return null
    }
    val options = CameraOptions.fetch(ctx, baseUrl)
    if (options.isEmpty()) {
        Toast.makeText(ctx, "Couldn't read cameras from Frigate (check URL and login)", Toast.LENGTH_LONG).show()
        return null
    }
    if (CameraRules.loadRules(ctx) == null) {
        CameraRules.saveRules(ctx, CameraRules.migrate(options.keys.toList(), DevicePrefs.read(ctx)))
    }
    return options
}

private fun summary(rule: CameraRule?): String = when {
    rule == null -> "Default rule"
    !rule.enabled -> "Off"
    else -> buildList {
        add(listOfNotNull("alerts".takeIf { rule.alerts }, "detections".takeIf { rule.detections }).joinToString(" + ").ifEmpty { "nothing" })
        add(rule.labels?.joinToString(", ")?.ifEmpty { "no objects" } ?: "all objects")
        rule.zones?.let { add(if (it.isEmpty()) "no zones" else "zones: ${it.joinToString(", ")}") }
    }.joinToString(" · ")
}

class CameraListFragment : PreferenceFragmentCompat() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addPreference(Preference(requireContext()).apply { title = "Loading cameras..."; isSelectable = false })
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch { loadOptions(this@CameraListFragment)?.let(::render) }
    }

    private fun render(options: Map<String, CameraOptions>) {
        val ctx = context ?: return
        val rules = CameraRules.loadRules(ctx).orEmpty()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            addPreference(
                Preference(ctx).apply {
                    title = "Overlap groups"
                    summary = "Cameras that see the same area: one notification, not several"
                    setOnPreferenceClickListener { startActivity(CameraRulesActivity.intent(ctx, CameraRulesActivity.SCREEN_GROUPS)); true }
                },
            )
            for (camera in options.keys) {
                addPreference(
                    Preference(ctx).apply {
                        title = FrigateNameFormatter.pretty(camera)
                        summary = summary(rules[camera])
                        setOnPreferenceClickListener {
                            (activity as CameraRulesActivity).open(
                                CameraRuleFragment.newInstance(camera),
                                FrigateNameFormatter.pretty(camera),
                            )
                            true
                        }
                    },
                )
            }
        }
    }
}

class CameraRuleFragment : PreferenceFragmentCompat() {
    private val camera get() = requireArguments().getString(ARG_CAMERA)!!

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        lifecycleScope.launch { loadOptions(this@CameraRuleFragment)?.get(camera)?.let(::render) }
    }

    private fun current(): CameraRule {
        val ctx = requireContext()
        return CameraRules.loadRules(ctx)?.get(camera) ?: DevicePrefs.read(ctx).let {
            CameraRule(enabled = true, alerts = it.alerts, detections = it.detections, labels = null, zones = null)
        }
    }

    private fun save(update: (CameraRule) -> CameraRule) {
        val ctx = requireContext()
        val rules = CameraRules.loadRules(ctx).orEmpty().toMutableMap()
        rules[camera] = update(current())
        CameraRules.saveRules(ctx, rules)
    }

    private fun render(opts: CameraOptions) {
        val ctx = context ?: return
        val rule = current()
        val screen = preferenceManager.createPreferenceScreen(ctx)
        fun switch(t: String, s: String, value: Boolean, apply: (CameraRule, Boolean) -> CameraRule) =
            SwitchPreferenceCompat(ctx).apply {
                title = t; summary = s; isPersistent = false; isChecked = value; isIconSpaceReserved = false
                setOnPreferenceChangeListener { _, v -> save { apply(it, v as Boolean) }; true }
            }
        screen.addPreference(switch("Notify for this camera", "Off: this camera never pushes", rule.enabled) { r, v -> r.copy(enabled = v) })
        screen.addPreference(switch("Alerts", "Frigate alert-severity reviews", rule.alerts) { r, v -> r.copy(alerts = v) })
        screen.addPreference(switch("Detections", "All tracked-object reviews (noisier)", rule.detections) { r, v -> r.copy(detections = v) })
        screen.addPreference(multi(ctx, "Objects", opts.labels, rule.labels) { v -> save { it.copy(labels = v) } })
        if (opts.zones.isNotEmpty()) {
            screen.addPreference(multi(ctx, "Zones", opts.zones, rule.zones) { v -> save { it.copy(zones = v) } })
        }
        screen.addPreference(
            Preference(ctx).apply {
                title = "Use the default rule"
                summary = "Forget this camera's own settings"
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    val rules = CameraRules.loadRules(ctx).orEmpty() - camera
                    CameraRules.saveRules(ctx, rules)
                    parentFragmentManager.popBackStack()
                    true
                }
            },
        )
        preferenceScreen = screen
    }

    /** Multi-select where "everything ticked" is stored as null (= all, including labels added later). */
    private fun multi(ctx: Context, name: String, all: List<String>, selected: List<String>?, onChange: (List<String>?) -> Unit) =
        MultiSelectListPreference(ctx).apply {
            // The dialog fragment finds its preference by key; null key = IllegalArgumentException.
            key = "camera_rule_$name"
            title = name
            isPersistent = false
            isIconSpaceReserved = false
            entries = all.map { FrigateNameFormatter.pretty(it) }.toTypedArray()
            entryValues = all.toTypedArray()
            values = (selected ?: all).toSet()
            summary = describe(selected)
            setOnPreferenceChangeListener { pref, v ->
                @Suppress("UNCHECKED_CAST")
                val picked = (v as Set<String>).sorted()
                val stored = if (picked.size == all.size) null else picked
                onChange(stored)
                pref.summary = describe(stored)
                true
            }
        }

    private fun describe(v: List<String>?) = when {
        v == null -> "All"
        v.isEmpty() -> "None: nothing from this camera notifies"
        else -> v.joinToString(", ") { FrigateNameFormatter.pretty(it) }
    }

    companion object {
        private const val ARG_CAMERA = "camera"
        fun newInstance(camera: String) = CameraRuleFragment().apply { arguments = Bundle().apply { putString(ARG_CAMERA, camera) } }
    }
}

class OverlapGroupsFragment : PreferenceFragmentCompat() {
    private var cameras: List<String> = emptyList()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        lifecycleScope.launch {
            loadOptions(this@OverlapGroupsFragment)?.let { cameras = it.keys.toList(); render() }
        }
    }

    private fun render() {
        val ctx = context ?: return
        val screen = preferenceManager.createPreferenceScreen(ctx)
        screen.addPreference(
            Preference(ctx).apply {
                title = "About"
                summary = "When one camera in a group alerts, the same kind of object on the other " +
                    "cameras within the window is added to that notification (\"also seen on\") instead of a new one."
                isSelectable = false
                isIconSpaceReserved = false
            },
        )
        CameraRules.loadGroups(ctx).forEachIndexed { i, g ->
            screen.addPreference(
                Preference(ctx).apply {
                    title = g.name
                    summary = "${g.cameras.joinToString(", ") { FrigateNameFormatter.pretty(it) }} · ${g.windowSec} s window"
                    isIconSpaceReserved = false
                    setOnPreferenceClickListener { editGroup(i); true }
                },
            )
        }
        screen.addPreference(
            Preference(ctx).apply {
                title = "Add overlap group"
                isIconSpaceReserved = false
                setOnPreferenceClickListener { askName(null) { name -> pickCameras(OverlapGroup(name, emptyList(), 30), null) }; true }
            },
        )
        preferenceScreen = screen
    }

    private fun store(index: Int?, group: OverlapGroup?) {
        val groups = CameraRules.loadGroups(requireContext()).toMutableList()
        when {
            index == null && group != null -> groups += group
            index != null && group == null -> groups.removeAt(index)
            index != null && group != null -> groups[index] = group
        }
        CameraRules.saveGroups(requireContext(), groups)
        render()
    }

    private fun editGroup(index: Int) {
        val g = CameraRules.loadGroups(requireContext())[index]
        FreegateDialogs.builder(requireContext())
            .setTitle(g.name)
            .setItems(arrayOf("Cameras…", "Window…", "Rename…", "Delete")) { _, which ->
                when (which) {
                    0 -> pickCameras(g, index)
                    1 -> pickWindow(g, index)
                    2 -> askName(g.name) { store(index, g.copy(name = it)) }
                    3 -> store(index, null)
                }
            }
            .show()
    }

    private fun askName(initial: String?, then: (String) -> Unit) {
        val input = EditText(requireContext()).apply { inputType = InputType.TYPE_CLASS_TEXT; setText(initial ?: "") }
        FreegateDialogs.builder(requireContext())
            .setTitle("Group name")
            .setView(input)
            .setPositiveButton("OK") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(then) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickCameras(g: OverlapGroup, index: Int?) {
        val checked = BooleanArray(cameras.size) { cameras[it] in g.cameras }
        FreegateDialogs.builder(requireContext())
            .setTitle("Cameras that overlap")
            .setMultiChoiceItems(cameras.map { FrigateNameFormatter.pretty(it) }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("OK") { _, _ ->
                val picked = cameras.filterIndexed { i, _ -> checked[i] }
                if (picked.size < 2) {
                    Toast.makeText(requireContext(), "Pick at least two cameras", Toast.LENGTH_LONG).show()
                } else if (index == null) {
                    pickWindow(g.copy(cameras = picked), null)
                } else {
                    store(index, g.copy(cameras = picked))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickWindow(g: OverlapGroup, index: Int?) {
        val options = intArrayOf(10, 20, 30, 60, 120)
        val current = options.indexOf(g.windowSec).coerceAtLeast(0)
        FreegateDialogs.builder(requireContext())
            .setTitle("Merge window")
            .setSingleChoiceItems(options.map { "$it seconds" }.toTypedArray(), current) { d, i ->
                store(index, g.copy(windowSec = options[i]))
                d.dismiss()
            }
            .show()
    }
}
