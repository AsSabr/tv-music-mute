package com.tvmusicmute.app.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.tvmusicmute.app.data.SettingsStore
import com.tvmusicmute.app.databinding.ActivityAppsBinding
import com.tvmusicmute.app.monitor.MediaAppDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAppsBinding
    private lateinit var settingsStore: SettingsStore
    private lateinit var adapter: AppsAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settingsStore = SettingsStore.getInstance(this)
        adapter = AppsAdapter { app ->
            toggleApp(app.packageName, app.isEnabledForMonitoring)
        }

        binding.rvApps.layoutManager = LinearLayoutManager(this)
        binding.rvApps.adapter = adapter

        binding.btnBack.setOnClickListener { finish() }

        val current = settingsStore.current
        if (current.monitorAllApps) {
            binding.rbMonitorAll.isChecked = true
        } else {
            binding.rbMonitorSelected.isChecked = true
        }

        binding.rgAppFilterMode.setOnCheckedChangeListener { _, checkedId ->
            val monitorAll = checkedId == binding.rbMonitorAll.id
            settingsStore.update { it.copy(monitorAllApps = monitorAll) }
            reloadApps()
        }

        reloadApps()
    }

    private fun toggleApp(pkg: String, wasEnabled: Boolean) {
        settingsStore.update { s ->
            if (s.monitorAllApps) {
                val updated = s.excludedPackages.toMutableSet()
                if (wasEnabled) updated.add(pkg) else updated.remove(pkg)
                s.copy(excludedPackages = updated)
            } else {
                val updated = s.selectedPackages.toMutableSet()
                if (wasEnabled) updated.remove(pkg) else updated.add(pkg)
                s.copy(selectedPackages = updated)
            }
        }
        reloadApps()
    }

    private fun reloadApps() {
        val snapshot = settingsStore.current
        lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) {
                MediaAppDetector.loadInstalledMediaApps(this@AppsActivity, snapshot)
            }
            adapter.submitList(apps)
        }
    }
}
