package tech.stpnk.freedomcat.ui

import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.switchmaterial.SwitchMaterial
import tech.stpnk.freedomcat.R
import tech.stpnk.freedomcat.database.AppDatabase
import tech.stpnk.freedomcat.database.DataStore
import tech.stpnk.freedomcat.ktx.onMainDispatcher
import tech.stpnk.freedomcat.ktx.runOnDefaultDispatcher

class AutoSwitchFragment : ToolbarFragment(R.layout.layout_auto_switch) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        toolbar.setTitle(R.string.auto_switch)
        view.findViewById<SwitchMaterial>(R.id.auto_switch_enabled).apply {
            isChecked = DataStore.autoSwitchEnabled
            setOnCheckedChangeListener { _, checked -> DataStore.autoSwitchEnabled = checked }
        }
        view.findViewById<EditText>(R.id.auto_switch_interval).apply {
            setText(DataStore.autoSwitchInterval.coerceIn(1, 720).toString())
            doAfterTextChanged {
                val value = it.toString().toIntOrNull()
                if (value != null && value in 1..720) {
                    error = null
                    DataStore.autoSwitchInterval = value
                } else error = context.getString(R.string.auto_switch_interval)
            }
        }
        val list = view.findViewById<LinearLayout>(R.id.auto_switch_list)
        runOnDefaultDispatcher {
            val groups = AppDatabase.groupDao.allGroups().map { group ->
                group to AppDatabase.proxyDao.getByGroup(group.id)
            }
            onMainDispatcher {
                if (this@AutoSwitchFragment.view !== view) return@onMainDispatcher
                for ((group, profiles) in groups) {
                    if (profiles.isEmpty()) continue
                    list.addView(TextView(requireContext()).apply {
                        text = group.displayName()
                        setPadding(0, 16, 0, 4)
                    })
                    for (profile in profiles) {
                        list.addView(CheckBox(requireContext()).apply {
                            text = profile.displayName()
                            isChecked = DataStore.autoSwitchProfiles.split(',').contains(profile.id.toString())
                            setOnCheckedChangeListener { _, checked ->
                                val ids = DataStore.autoSwitchProfiles.split(',').mapNotNull { it.toLongOrNull() }.toMutableSet()
                                if (checked) ids.add(profile.id) else ids.remove(profile.id)
                                DataStore.autoSwitchProfiles = ids.sorted().joinToString(",")
                            }
                        })
                    }
                }
            }
        }
    }
}
