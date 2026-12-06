package org.froonn.all_in_one.core.data.permissions

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.froonn.all_in_one.core.model.PermissionRequirement
import org.froonn.all_in_one.core.model.PermissionStatus
import org.froonn.all_in_one.core.model.SystemPermissionId

interface SystemPermissionInspector {
    fun check(requirement: PermissionRequirement): PermissionStatus
    fun checkAll(requirements: List<PermissionRequirement>): List<PermissionStatus> =
        requirements.map(::check)

    fun createSettingsIntent(id: SystemPermissionId): Intent
}

class AndroidPermissionInspector(
    private val context: Context,
) : SystemPermissionInspector {

    override fun check(requirement: PermissionRequirement): PermissionStatus {
        val granted = when (requirement.id) {
            SystemPermissionId.POST_NOTIFICATIONS ->
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED

            SystemPermissionId.MANAGE_EXTERNAL_STORAGE ->
                Environment.isExternalStorageManager()

            SystemPermissionId.IGNORE_BATTERY_OPTIMIZATIONS -> {
                val powerManager = context.getSystemService(PowerManager::class.java)
                powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
            }

            SystemPermissionId.ACCESS_NOTIFICATION_POLICY -> {
                val notificationManager = context.getSystemService(NotificationManager::class.java)
                notificationManager?.isNotificationPolicyAccessGranted == true
            }

            SystemPermissionId.NOTIFICATION_LISTENER -> {
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners",
                ).orEmpty()
                enabled.split(":").any { flat ->
                    ComponentName.unflattenFromString(flat)?.packageName == context.packageName
                }
            }
        }
        return PermissionStatus(requirement = requirement, isGranted = granted)
    }

    override fun createSettingsIntent(id: SystemPermissionId): Intent {
        val packageUri = Uri.fromParts("package", context.packageName, null)
        val intent = when (id) {
            SystemPermissionId.POST_NOTIFICATIONS ->
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }

            SystemPermissionId.MANAGE_EXTERNAL_STORAGE ->
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri)

            SystemPermissionId.IGNORE_BATTERY_OPTIMIZATIONS ->
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

            SystemPermissionId.ACCESS_NOTIFICATION_POLICY ->
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

            SystemPermissionId.NOTIFICATION_LISTENER ->
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

fun defaultCorePermissionRequirements(): List<PermissionRequirement> = listOf(
    PermissionRequirement(
        id = SystemPermissionId.POST_NOTIFICATIONS,
        title = "Уведомления",
        rationale = "Нужны для статуса фонового моста, напоминаний о проездном метро и входящих файлов.",
    ),
    PermissionRequirement(
        id = SystemPermissionId.IGNORE_BATTERY_OPTIMIZATIONS,
        title = "Работа в фоне без ограничений",
        rationale = "Защищает сервер моста и WebDAV от остановки системой оптимизации батареи One UI.",
        isOptional = true,
    ),
    PermissionRequirement(
        id = SystemPermissionId.MANAGE_EXTERNAL_STORAGE,
        title = "Доступ ко всем файлам",
        rationale = "Требуется для Модуля 2 (сетевой диск WebDAV) — доступ к Download, DCIM и памяти S24.",
        isOptional = true,
    ),
)
