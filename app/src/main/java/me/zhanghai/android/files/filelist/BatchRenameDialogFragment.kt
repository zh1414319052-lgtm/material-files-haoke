/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Dialog
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.BatchRenameDialogBinding
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.asFileNameOrNull
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show

class BatchRenameDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()
    private val listener: Listener
        get() = requireParentFragment() as Listener

    private lateinit var binding: BatchRenameDialogBinding
    private var computedRenames: List<Pair<Path, String>> = emptyList()
    private var hasValidationError = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        binding = BatchRenameDialogBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(getString(R.string.batch_rename_title_format, args.files.size))
            .setView(binding.root)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .apply {
                window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
                setOnShowListener {
                    getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        if (!hasValidationError && computedRenames.isNotEmpty()) {
                            listener.batchRenameFiles(computedRenames)
                            dismiss()
                        }
                    }
                    updatePreview(this)
                }
            }

        val onChanged: () -> Unit = { updatePreview(dialog) }
        binding.findEdit.doAfterTextChanged { onChanged() }
        binding.replaceEdit.doAfterTextChanged { onChanged() }
        binding.prefixEdit.doAfterTextChanged { onChanged() }
        binding.suffixEdit.doAfterTextChanged { onChanged() }
        binding.startNumberEdit.doAfterTextChanged { onChanged() }
        binding.digitsEdit.doAfterTextChanged { onChanged() }
        binding.extensionEdit.doAfterTextChanged { onChanged() }
        binding.regexCheck.setOnCheckedChangeListener { _, _ -> onChanged() }
        binding.numberingCheck.setOnCheckedChangeListener { _, _ -> onChanged() }

        return dialog
    }

    private fun updatePreview(dialog: AlertDialog) {
        val orderedFiles = args.files.toList()
        val find = binding.findEdit.text.toString()
        val replace = binding.replaceEdit.text.toString()
        val useRegex = binding.regexCheck.isChecked
        val prefix = binding.prefixEdit.text.toString()
        val suffix = binding.suffixEdit.text.toString()
        val useNumbering = binding.numberingCheck.isChecked
        val startNum = binding.startNumberEdit.text.toString().toIntOrNull() ?: 1
        val digits = (binding.digitsEdit.text.toString().toIntOrNull() ?: 3).coerceIn(1, 8)
        val newExtRaw = binding.extensionEdit.text.toString().trim().trimStart('.')

        val regex = if (useRegex && find.isNotEmpty()) {
            try {
                Regex(find)
            } catch (e: Exception) {
                hasValidationError = true
                computedRenames = emptyList()
                binding.errorText.isVisible = true
                binding.errorText.text = getString(R.string.batch_rename_invalid_regex_format, e.message)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
                return
            }
        } else {
            null
        }

        val results = ArrayList<Pair<Path, String>>(orderedFiles.size)
        val previewLines = ArrayList<String>()
        val targetNamesByParent = HashMap<Path?, HashSet<String>>()
        var invalidCount = 0
        var duplicateCount = 0

        orderedFiles.forEachIndexed { index, file ->
            val oldName = file.name
            val isDir = file.attributesNoFollowLinks.isDirectory
            val dotIdx = if (!isDir) oldName.lastIndexOf('.') else -1
            val hasExt = dotIdx > 0 && dotIdx < oldName.length - 1
            var base = if (hasExt) oldName.substring(0, dotIdx) else oldName
            var ext = if (hasExt) oldName.substring(dotIdx + 1) else ""

            if (find.isNotEmpty()) {
                base = if (regex != null) {
                    base.replace(regex, replace)
                } else {
                    base.replace(find, replace)
                }
            }
            val numStr = if (useNumbering) {
                val seq = startNum + index
                seq.toString().padStart(digits, '0')
            } else {
                ""
            }
            val builtBase = if (useNumbering && find.isEmpty() && prefix.isNotEmpty()) {
                "$prefix$numStr$suffix"
            } else {
                "$prefix$base$suffix$numStr"
            }
            if (!isDir && newExtRaw.isNotEmpty()) {
                ext = newExtRaw
            }
            val newName = if (ext.isNotEmpty()) "$builtBase.$ext" else builtBase

            if (newName.isEmpty() || newName.asFileNameOrNull() == null) {
                invalidCount++
            }
            val parentSet = targetNamesByParent.getOrPut(file.path.parent) { HashSet() }
            if (!parentSet.add(newName)) {
                duplicateCount++
            }
            if (newName != oldName) {
                results.add(file.path to newName)
            }
            if (index < 6) {
                previewLines.add("$oldName  →  $newName")
            }
        }
        if (orderedFiles.size > 6) {
            previewLines.add("... (+${orderedFiles.size - 6})")
        }

        binding.previewText.text = previewLines.joinToString("\n")
        val errorMsg = when {
            invalidCount > 0 -> getString(R.string.batch_rename_invalid_names_format, invalidCount)
            duplicateCount > 0 -> getString(R.string.batch_rename_duplicate_names_format, duplicateCount)
            else -> null
        }
        hasValidationError = errorMsg != null
        binding.errorText.isVisible = hasValidationError
        binding.errorText.text = errorMsg
        computedRenames = results
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = !hasValidationError && results.isNotEmpty()
    }

    companion object {
        fun show(files: FileItemSet, fragment: Fragment) {
            BatchRenameDialogFragment().putArgs(Args(files)).show(fragment)
        }
    }

    @Parcelize
    class Args(val files: FileItemSet) : ParcelableArgs

    interface Listener {
        fun batchRenameFiles(renames: List<Pair<Path, String>>)
    }
}
