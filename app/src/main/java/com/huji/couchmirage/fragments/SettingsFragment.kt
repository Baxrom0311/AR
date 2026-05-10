package com.huji.couchmirage.fragments

import android.os.Bundle
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.huji.couchmirage.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class SettingsFragment : Fragment() {

    private val prefsName = "app_settings"
    private val keyNotifications = "notifications_enabled"
    private val keyDarkMode = "dark_mode_enabled"

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_settings, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val notificationsTitle = getString(R.string.settings_notifications)
        setupSettingsItem(view.findViewById(R.id.setting_notifications), notificationsTitle) {
            togglePreference(keyNotifications, notificationsTitle)
        }

        setupSettingsItem(view.findViewById(R.id.setting_dark_mode), getString(R.string.settings_dark_mode)) {
            com.huji.couchmirage.utils.ThemeManager.toggleTheme(requireContext())
            val isDark = com.huji.couchmirage.utils.ThemeManager.isDarkMode(requireContext())
            val statusResId = if (isDark) R.string.dark_mode_enabled else R.string.dark_mode_disabled
            Toast.makeText(
                requireContext(),
                getString(R.string.dark_mode_status_format, getString(statusResId)),
                Toast.LENGTH_SHORT
            ).show()
        }

        setupSettingsItem(view.findViewById(R.id.setting_language), getString(R.string.settings_language_label)) {
            Toast.makeText(requireContext(), R.string.language_not_supported_yet, Toast.LENGTH_SHORT).show()
        }

        setupSettingsItem(view.findViewById(R.id.setting_cache), getString(R.string.settings_clear_cache)) {
            clearCaches()
        }

        setupSettingsItem(view.findViewById(R.id.setting_about), getString(R.string.settings_about)) {
            showAboutDialog()
        }

        val versionName = getAppVersionName()
        view.findViewById<TextView>(R.id.version_text)?.text =
            getString(R.string.version_format, versionName)
    }

    private fun setupSettingsItem(item: View?, title: String, onClick: () -> Unit) {
        item?.apply {
            findViewById<TextView>(R.id.setting_title)?.text = title
            setOnClickListener { onClick() }
        }
    }

    private fun togglePreference(key: String, title: String) {
        val prefs = requireContext().getSharedPreferences(prefsName, 0)
        val newValue = !prefs.getBoolean(key, false)
        prefs.edit {
            putBoolean(key, newValue)
        }

        // Logic moved to ThemeManager for Dark Mode
        // This function now only handles generic boolean prefs like notifications


        val statusResId = if (newValue) R.string.dark_mode_enabled else R.string.dark_mode_disabled
        Toast.makeText(
            requireContext(),
            getString(R.string.setting_title_status_format, title, getString(statusResId)),
            Toast.LENGTH_SHORT
        ).show()
    }

    // applySavedDarkMode removed - handled by MainActivity and ThemeManager

    private fun clearCaches() {
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val deletedCount = withContext(Dispatchers.IO) {
                context.cacheDir?.let { cacheDir ->
                    deleteChildren(cacheDir)
                } ?: 0
            }
            if (isAdded) {
                Toast.makeText(
                    requireContext(),
                    getString(R.string.cache_cleared_format, deletedCount),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun deleteChildren(dir: File): Int {
        if (!dir.exists() || !dir.isDirectory) return 0
        var count = 0
        dir.listFiles()?.forEach { file ->
            if (file.deleteRecursively()) {
                count += 1
            }
        }
        return count
    }

    private fun showAboutDialog() {
        val versionName = getAppVersionName()
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.about_title)
            .setMessage(getString(R.string.about_message_format, versionName))
            .setPositiveButton(R.string.dialog_close, null)
            .show()
    }

    private fun getAppVersionName(): String {
        val context = requireContext()
        val unknown = getString(R.string.version_unknown)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0L)
                ).versionName ?: unknown
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: unknown
            }
        } catch (e: Exception) {
            unknown
        }
    }
}
