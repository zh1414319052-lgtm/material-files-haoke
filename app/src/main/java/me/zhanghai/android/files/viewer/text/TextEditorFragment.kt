/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.SubMenu
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import java8.nio.file.Path
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TextEditorFragmentBinding
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.ui.ThemedFastScroller
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.DataState
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.addOnBackPressedCallback
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.fadeInUnsafe
import me.zhanghai.android.files.util.fadeOutUnsafe
import me.zhanghai.android.files.util.isReady
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.util.viewModels
import java.nio.charset.Charset

class TextEditorFragment : Fragment(), ConfirmReloadDialogFragment.Listener,
    ConfirmCloseDialogFragment.Listener {
    private val args by args<Args>()
    private lateinit var argsFile: Path

    private lateinit var binding: TextEditorFragmentBinding

    private lateinit var menuBinding: MenuBinding

    private val viewModel by viewModels { { TextEditorViewModel(argsFile) } }

    private lateinit var onBackPressedCallback: OnBackPressedCallback

    private var isSettingText = false
    private var matchRanges: List<IntRange> = emptyList()
    private var currentMatchIndex = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setHasOptionsMenu(true)

        lifecycleScope.launchWhenStarted {
            onBackPressedCallback = object : OnBackPressedCallback(false) {
                override fun handleOnBackPressed() {
                    ConfirmCloseDialogFragment.show(this@TextEditorFragment)
                }
            }
            launch {
                viewModel.isTextChanged.collect {
                    onBackPressedCallback.isEnabled = viewModel.isTextChanged.value
                }
            }
            addOnBackPressedCallback(onBackPressedCallback)

            launch { viewModel.encoding.collect { onEncodingChanged(it) } }
            launch { viewModel.textState.collect { onTextStateChanged(it) } }
            launch { viewModel.isTextChanged.collect { onIsTextChangedChanged(it) } }
            launch { viewModel.writeFileState.collect { onWriteFileStateChanged(it) } }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        TextEditorFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val argsFile = args.intent.extraPath
        if (argsFile == null) {
            // TODO: Show a toast.
            finish()
            return
        }
        this.argsFile = argsFile

        val activity = requireActivity() as AppCompatActivity
        activity.lifecycleScope.launchWhenCreated {
            activity.setSupportActionBar(binding.toolbar)
            activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        }

        // TODO: Move reload-prevent here so that we can also handle save-as, etc. Or maybe just get
        //  rid of the mPathLiveData in TextEditorViewModel.
        ThemedFastScroller.create(binding.scrollView)
        // Manually save and restore state in view model to avoid TransactionTooLargeException.
        binding.textEdit.isSaveEnabled = false
        val textEditSavedState = viewModel.removeEditTextSavedState()
        if (textEditSavedState != null) {
            binding.textEdit.onRestoreInstanceState(textEditSavedState)
        }
        binding.textEdit.doAfterTextChanged {
            updateLineNumbers()
            if (binding.findReplacePanel.isVisible) {
                refreshMatches(selectCurrent = false)
            }
            if (isSettingText) {
                return@doAfterTextChanged
            }
            // Might happen if the animation is running and user is quick enough.
            if (viewModel.textState.value !is DataState.Success) {
                return@doAfterTextChanged
            }
            viewModel.isTextChanged.value = true
        }

        setupFindReplacePanel()
        applyEditorPreferences()

        // TODO: Request storage permission if not granted.
    }

    private fun setupFindReplacePanel() {
        binding.findInput.doAfterTextChanged { refreshMatches(selectCurrent = true) }
        binding.matchCaseCheck.setOnCheckedChangeListener { _, _ ->
            refreshMatches(selectCurrent = true)
        }
        binding.prevMatchButton.setOnClickListener { navigateMatch(-1) }
        binding.nextMatchButton.setOnClickListener { navigateMatch(1) }
        binding.replaceOneButton.setOnClickListener { replaceCurrentMatch() }
        binding.replaceAllButton.setOnClickListener { replaceAllMatches() }
        binding.closeFindButton.setOnClickListener {
            binding.findReplacePanel.isVisible = false
        }
    }

    private fun applyEditorPreferences() {
        val showLineNumbers = Settings.TEXT_EDITOR_SHOW_LINE_NUMBERS.valueCompat
        val wordWrap = Settings.TEXT_EDITOR_WORD_WRAP.valueCompat
        binding.lineNumbersText.isVisible = showLineNumbers
        binding.textEdit.setHorizontallyScrolling(!wordWrap)
        val lp = binding.textEdit.layoutParams
        lp.width = if (wordWrap) {
            ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        binding.textEdit.layoutParams = lp
        updateLineNumbers()
    }

    private fun updateLineNumbers() {
        if (!binding.lineNumbersText.isVisible) return
        val text = binding.textEdit.text ?: return
        var lineCount = 1
        for (i in 0 until text.length) {
            if (text[i] == '\n') lineCount++
        }
        val sb = StringBuilder(lineCount * 5)
        for (line in 1..lineCount) {
            if (line > 1) sb.append('\n')
            sb.append(line)
        }
        binding.lineNumbersText.text = sb.toString()
    }

    private fun refreshMatches(selectCurrent: Boolean) {
        val query = binding.findInput.text.toString()
        val content = binding.textEdit.text.toString()
        if (query.isEmpty()) {
            matchRanges = emptyList()
            currentMatchIndex = -1
            binding.matchCountText.text = "0/0"
            return
        }
        val ignoreCase = !binding.matchCaseCheck.isChecked
        val ranges = ArrayList<IntRange>()
        var searchFrom = 0
        while (searchFrom <= content.length - query.length) {
            val found = content.indexOf(query, startIndex = searchFrom, ignoreCase = ignoreCase)
            if (found < 0) break
            ranges.add(found until (found + query.length))
            searchFrom = found + query.length.coerceAtLeast(1)
        }
        matchRanges = ranges
        if (ranges.isEmpty()) {
            currentMatchIndex = -1
            binding.matchCountText.text = "0/0"
        } else {
            if (currentMatchIndex !in ranges.indices) {
                currentMatchIndex = 0
            }
            binding.matchCountText.text = "${currentMatchIndex + 1}/${ranges.size}"
            if (selectCurrent) {
                focusMatch(currentMatchIndex)
            }
        }
    }

    private fun navigateMatch(delta: Int) {
        if (matchRanges.isEmpty()) {
            refreshMatches(selectCurrent = true)
            return
        }
        currentMatchIndex = (currentMatchIndex + delta + matchRanges.size) % matchRanges.size
        binding.matchCountText.text = "${currentMatchIndex + 1}/${matchRanges.size}"
        focusMatch(currentMatchIndex)
    }

    private fun focusMatch(index: Int) {
        val range = matchRanges.getOrNull(index) ?: return
        val editable = binding.textEdit.text ?: return
        val start = range.first.coerceIn(0, editable.length)
        val end = (range.last + 1).coerceIn(start, editable.length)
        binding.textEdit.requestFocus()
        binding.textEdit.setSelection(start, end)
        val layout = binding.textEdit.layout
        if (layout != null) {
            val line = layout.getLineForOffset(start)
            val y = layout.getLineTop(line)
            binding.scrollView.smoothScrollTo(0, y)
        }
    }

    private fun replaceCurrentMatch() {
        if (matchRanges.isEmpty()) return
        val idx = currentMatchIndex.coerceIn(0, matchRanges.lastIndex)
        val range = matchRanges[idx]
        val replacement = binding.replaceInput.text?.toString().orEmpty()
        val editable = binding.textEdit.text ?: return
        if (range.first >= 0 && range.last + 1 <= editable.length) {
            editable.replace(range.first, range.last + 1, replacement)
            refreshMatches(selectCurrent = true)
        }
    }

    private fun replaceAllMatches() {
        val query = binding.findInput.text.toString()
        if (query.isEmpty()) return
        val replacement = binding.replaceInput.text.toString()
        val ignoreCase = !binding.matchCaseCheck.isChecked
        val original = binding.textEdit.text.toString()
        var count = 0
        val sb = StringBuilder(original.length)
        var cursor = 0
        while (cursor <= original.length - query.length) {
            val found = original.indexOf(query, cursor, ignoreCase)
            if (found < 0) break
            sb.append(original, cursor, found)
            sb.append(replacement)
            cursor = found + query.length
            count++
        }
        sb.append(original, cursor, original.length)
        if (count > 0) {
            binding.textEdit.setText(sb.toString())
            viewModel.isTextChanged.value = true
            showToast(getString(R.string.text_editor_replaced_all_format, count))
            refreshMatches(selectCurrent = false)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        viewModel.setEditTextSavedState(binding.textEdit.onSaveInstanceState())
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        menuBinding = MenuBinding.inflate(menu, inflater)
    }

    override fun onPrepareOptionsMenu(menu: Menu) {
        super.onPrepareOptionsMenu(menu)

        updateSaveMenuItem()
        updateEncodingMenuItems()
        menuBinding.lineNumbersItem.isChecked = Settings.TEXT_EDITOR_SHOW_LINE_NUMBERS.valueCompat
        menuBinding.wordWrapItem.isChecked = Settings.TEXT_EDITOR_WORD_WRAP.valueCompat
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_find_replace -> {
                binding.findReplacePanel.isVisible = !binding.findReplacePanel.isVisible
                if (binding.findReplacePanel.isVisible) {
                    binding.findInput.requestFocus()
                    refreshMatches(selectCurrent = false)
                }
                true
            }
            R.id.action_line_numbers -> {
                val next = !Settings.TEXT_EDITOR_SHOW_LINE_NUMBERS.valueCompat
                Settings.TEXT_EDITOR_SHOW_LINE_NUMBERS.putValue(next)
                item.isChecked = next
                applyEditorPreferences()
                true
            }
            R.id.action_word_wrap -> {
                val next = !Settings.TEXT_EDITOR_WORD_WRAP.valueCompat
                Settings.TEXT_EDITOR_WORD_WRAP.putValue(next)
                item.isChecked = next
                applyEditorPreferences()
                true
            }
            R.id.action_save -> {
                save()
                true
            }
            R.id.action_reload -> {
                onReload()
                true
            }
            Menu.FIRST -> {
                viewModel.encoding.value = Charset.forName(item.titleCondensed!!.toString())
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    fun onSupportNavigateUp(): Boolean {
        if (onBackPressedCallback.isEnabled) {
            onBackPressedCallback.handleOnBackPressed()
            return true
        }
        return false
    }

    override fun saveAndFinish() {
        viewModel.shouldFinishAfterSave = true
        if (viewModel.writeFileState.value.isReady) {
            save()
        }
    }

    override fun finish() {
        viewModel.shouldFinishAfterSave = false
        requireActivity().finish()
    }

    private fun onEncodingChanged(encoding: Charset) {
        updateEncodingMenuItems()
    }

    private fun updateEncodingMenuItems() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        val charsetName = viewModel.encoding.value.name()
        val charsetItem = menuBinding.encodingSubMenu.children
            .find { it.titleCondensed == charsetName }!!
        charsetItem.isChecked = true
    }

    private fun onTextStateChanged(state: DataState<String>) {
        updateTitle()
        when (state) {
            is DataState.Loading -> {
                binding.progress.fadeInUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeOutUnsafe()
            }
            is DataState.Success -> {
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeInUnsafe()
                if (!viewModel.isTextChanged.value) {
                    setText(state.data)
                }
            }
            is DataState.Error -> {
                state.throwable.printStackTrace()
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeInUnsafe()
                binding.errorText.text = state.throwable.toString()
                binding.textEdit.fadeOutUnsafe()
            }
        }
    }

    private fun setText(text: String?) {
        // This is also called after saving because we'll be updating our state of the unchanged
        // text, but we don't want to call TextView.setText() again which resets things like cursor
        // position.
        if (binding.textEdit.text.toString() != text) {
            isSettingText = true
            binding.textEdit.setText(text)
            isSettingText = false
        }
        viewModel.isTextChanged.value = false
    }

    private fun onIsTextChangedChanged(changed: Boolean) {
        updateTitle()
    }

    private fun updateTitle() {
        val fileName = viewModel.file.value.fileName.toString()
        val changed = viewModel.isTextChanged.value
        requireActivity().title = getString(
            if (changed) {
                R.string.text_editor_title_changed_format
            } else {
                R.string.text_editor_title_format
            }, fileName
        )
    }

    private fun onReload() {
        if (viewModel.isTextChanged.value) {
            ConfirmReloadDialogFragment.show(this)
        } else {
            reload()
        }
    }

    override fun reload() {
        viewModel.isTextChanged.value = false
        viewModel.reload()
    }

    private fun save() {
        val text = binding.textEdit.text.toString()
        viewModel.writeFile(argsFile, text, requireContext())
    }

    private fun onWriteFileStateChanged(state: ActionState<Pair<Path, String>, Unit>) {
        when (state) {
            is ActionState.Ready, is ActionState.Running -> updateSaveMenuItem()
            is ActionState.Success -> {
                val shouldFinish = viewModel.shouldFinishAfterSave
                viewModel.shouldFinishAfterSave = false
                showToast(R.string.text_editor_save_success)
                viewModel.finishWritingFile()
                viewModel.isTextChanged.value = false
                if (shouldFinish) {
                    finish()
                }
            }
            // The error will be toasted by service so we should never show it in UI.
            is ActionState.Error -> {
                viewModel.shouldFinishAfterSave = false
                viewModel.finishWritingFile()
            }
        }
    }

    private fun updateSaveMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        menuBinding.saveItem.isEnabled = viewModel.writeFileState.value.isReady
    }

    @Parcelize
    class Args(val intent: Intent) : ParcelableArgs

    private class MenuBinding private constructor(
        val menu: Menu,
        val saveItem: MenuItem,
        val lineNumbersItem: MenuItem,
        val wordWrapItem: MenuItem,
        val encodingSubMenu: SubMenu
    ) {
        companion object {
            fun inflate(menu: Menu, inflater: MenuInflater): MenuBinding {
                inflater.inflate(R.menu.text_editor, menu)
                val encodingSubMenu = menu.findItem(R.id.action_encoding).subMenu!!
                for ((charsetName, charset) in Charset.availableCharsets()) {
                    // HACK: Use titleCondensed to store charset name.
                    encodingSubMenu.add(Menu.NONE, Menu.FIRST, Menu.NONE, charset.displayName())
                        .titleCondensed = charsetName
                }
                encodingSubMenu.setGroupCheckable(Menu.NONE, true, true)
                return MenuBinding(
                    menu,
                    menu.findItem(R.id.action_save),
                    menu.findItem(R.id.action_line_numbers),
                    menu.findItem(R.id.action_word_wrap),
                    encodingSubMenu
                )
            }
        }
    }
}
