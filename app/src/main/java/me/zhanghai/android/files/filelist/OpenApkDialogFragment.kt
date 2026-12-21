/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.fileaction.ShizukuApkInstaller
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show
import me.zhanghai.android.files.util.valueCompat

class OpenApkDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private val listener: Listener
        get() = requireParentFragment() as Listener

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val file = args.file
        val isSplitApk = file.isSplitApkArchive
        val shizukuAvailable = ShizukuApkInstaller.isAvailable()
        val preferShizuku = Settings.USE_SHIZUKU_APK_INSTALLER.valueCompat && shizukuAvailable
        val builder = MaterialAlertDialogBuilder(requireContext(), theme)
        if (isSplitApk) {
            return builder
                .setTitle(file.name)
                .setMessage(R.string.file_open_split_apk_message)
                .setPositiveButton(R.string.file_open_apk_install_shizuku) { _, _ ->
                    listener.installApkWithShizuku(file)
                }
                .setNegativeButton(R.string.view) { _, _ -> listener.viewApk(file) }
                .setNeutralButton(android.R.string.cancel, null)
                .create()
        }
        builder.setMessage(R.string.file_open_apk_message)
        if (preferShizuku) {
            builder
                .setPositiveButton(R.string.file_open_apk_install_shizuku) { _, _ ->
                    listener.installApkWithShizuku(file)
                }
                // While semantically incorrect, this places the two most expected actions side by side.
                .setNegativeButton(R.string.view) { _, _ -> listener.viewApk(file) }
                .setNeutralButton(R.string.file_open_apk_install_system) { _, _ ->
                    listener.installApkWithSystem(file)
                }
        } else if (shizukuAvailable) {
            builder
                .setPositiveButton(R.string.install) { _, _ -> listener.installApk(file) }
                .setNegativeButton(R.string.view) { _, _ -> listener.viewApk(file) }
                .setNeutralButton(R.string.file_open_apk_install_shizuku) { _, _ ->
                    listener.installApkWithShizuku(file)
                }
        } else {
            builder
                .setPositiveButton(R.string.install) { _, _ -> listener.installApk(file) }
                // While semantically incorrect, this places the two most expected actions side by side.
                .setNegativeButton(R.string.view) { _, _ -> listener.viewApk(file) }
                .setNeutralButton(android.R.string.cancel, null)
        }
        return builder.create()
    }

    companion object {
        fun show(file: FileItem, fragment: Fragment) {
            OpenApkDialogFragment().putArgs(Args(file)).show(fragment)
        }
    }

    @Parcelize
    class Args(val file: FileItem) : ParcelableArgs

    interface Listener {
        fun installApk(file: FileItem)
        fun installApkWithSystem(file: FileItem)
        fun installApkWithShizuku(file: FileItem)
        fun viewApk(file: FileItem)
    }
}
