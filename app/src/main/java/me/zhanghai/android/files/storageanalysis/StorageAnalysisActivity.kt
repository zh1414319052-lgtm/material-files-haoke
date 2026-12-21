/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storageanalysis

import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import java.io.File
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.StorageAnalysisActivityBinding
import me.zhanghai.android.files.databinding.StorageAnalysisItemBinding
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.recyclebin.RecycleBinManager
import me.zhanghai.android.files.ui.GlacialListDividerDecoration
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe

class StorageAnalysisActivity : AppActivity() {
    private lateinit var binding: StorageAnalysisActivityBinding
    private lateinit var adapter: AnalysisAdapter

    private var scanJob: Job? = null
    private var analysisResult: StorageAnalysisResult? = null
    private var currentTab = TAB_FOLDERS
    private var currentDirPath: String = ""
    private var largeThresholdMb = 20
    private val selectedPaths = linkedSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = StorageAnalysisActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        @Suppress("DEPRECATION")
        currentDirPath = Environment.getExternalStorageDirectory().absolutePath

        binding.tabLayout.addTab(
            binding.tabLayout.newTab().setText(R.string.storage_analysis_tab_folders)
        )
        binding.tabLayout.addTab(
            binding.tabLayout.newTab().setText(R.string.storage_analysis_tab_large_files)
        )
        binding.tabLayout.addTab(
            binding.tabLayout.newTab().setText(R.string.storage_analysis_tab_duplicates)
        )
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTab = tab.position
                selectedPaths.clear()
                renderCurrentTab()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        adapter = AnalysisAdapter(
            onItemClick = ::handleItemClick,
            onItemLongClick = ::handleItemLongClick,
            onToggleSelect = ::toggleSelection
        )
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.setHasFixedSize(true)
        binding.recyclerView.addItemDecoration(GlacialListDividerDecoration(this, insetStartDp = 56f))
        binding.recyclerView.adapter = adapter

        binding.cleanSelectedButton.setOnClickListener { confirmCleanSelected() }

        startScan()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.storage_analysis, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_rescan -> {
                startScan()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    override fun onBackPressed() {
        val result = analysisResult
        if (currentTab == TAB_FOLDERS && result != null && currentDirPath != result.rootPath) {
            val parent = File(currentDirPath).parent
            if (parent != null && parent.startsWith(result.rootPath)) {
                currentDirPath = parent
                renderCurrentTab()
                return
            }
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun startScan() {
        scanJob?.cancel()
        selectedPaths.clear()
        updateSelectionBar()
        binding.progressBar.isVisible = true
        binding.emptyText.isVisible = false
        binding.summaryText.setText(R.string.storage_analysis_scanning)
        @Suppress("DEPRECATION")
        val rootDir = Environment.getExternalStorageDirectory()
        currentDirPath = rootDir.absolutePath

        scanJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                StorageAnalyzer.analyze(rootDir) { progress ->
                    runOnUiThread {
                        val sizeText = progress.scannedBytes.asFileSize()
                            .formatHumanReadable(this@StorageAnalysisActivity)
                        binding.summaryText.text = when (progress.stage) {
                            ScanStage.WALKING -> getString(
                                R.string.storage_analysis_progress_walking_format,
                                progress.scannedFiles,
                                sizeText
                            )
                            ScanStage.HASHING_DUPLICATES -> getString(
                                R.string.storage_analysis_progress_hashing_format,
                                progress.scannedFiles,
                                sizeText
                            )
                            ScanStage.DONE -> getString(
                                R.string.storage_analysis_summary_format,
                                progress.scannedFiles,
                                sizeText
                            )
                        }
                    }
                }
            }
            analysisResult = result
            binding.progressBar.isVisible = false
            renderCurrentTab()
        }
    }

    private fun renderCurrentTab() {
        val result = analysisResult ?: return
        when (currentTab) {
            TAB_FOLDERS -> renderFolders(result)
            TAB_LARGE_FILES -> renderLargeFiles(result)
            TAB_DUPLICATES -> renderDuplicates(result)
        }
        updateSelectionBar()
    }

    private fun renderFolders(result: StorageAnalysisResult) {
        val entries = result.childrenByParent[currentDirPath].orEmpty()
        val parentTotal = entries.sumOf { it.size }.coerceAtLeast(1L)
        val totalText = entries.sumOf { it.size }.asFileSize().formatHumanReadable(this)
        binding.summaryText.text = "$currentDirPath ($totalText)"
        val canGoUp = currentDirPath != result.rootPath
        binding.actionSecondaryButton.isVisible = canGoUp
        if (canGoUp) {
            binding.actionSecondaryButton.setText(R.string.storage_analysis_parent_folder)
            binding.actionSecondaryButton.setOnClickListener {
                val parent = File(currentDirPath).parent
                if (parent != null && parent.startsWith(result.rootPath)) {
                    currentDirPath = parent
                    renderCurrentTab()
                }
            }
        }
        val rows = entries.map { entry ->
            val ratio = ((entry.size.toDouble() / parentTotal.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
            val pct = String.format("%.1f%%", entry.size * 100.0 / parentTotal.toDouble())
            val subtitle = if (entry.isDirectory) {
                getString(R.string.storage_analysis_folder_subtitle_format, entry.fileCount, pct)
            } else {
                pct
            }
            AnalysisRow(
                id = "dir:${entry.path}",
                path = entry.path,
                title = entry.name,
                subtitle = subtitle,
                size = entry.size,
                isDirectory = entry.isDirectory,
                selectable = !entry.isDirectory,
                selected = entry.path in selectedPaths,
                ratioPermille = ratio
            )
        }
        binding.emptyText.isVisible = rows.isEmpty()
        binding.emptyText.setText(R.string.storage_analysis_empty_folder)
        adapter.submitList(rows)
    }

    private fun renderLargeFiles(result: StorageAnalysisResult) {
        val thresholdBytes = largeThresholdMb * 1024L * 1024L
        val filtered = result.allLargeCandidateFiles.filter { it.size >= thresholdBytes }
        val totalSize = filtered.sumOf { it.size }.asFileSize().formatHumanReadable(this)
        binding.summaryText.text = getString(
            R.string.storage_analysis_large_summary_format,
            largeThresholdMb,
            filtered.size,
            totalSize
        )
        binding.actionSecondaryButton.isVisible = true
        binding.actionSecondaryButton.text = getString(
            R.string.storage_analysis_threshold_button_format, largeThresholdMb
        )
        binding.actionSecondaryButton.setOnClickListener {
            largeThresholdMb = when (largeThresholdMb) {
                10 -> 20
                20 -> 50
                50 -> 100
                else -> 10
            }
            selectedPaths.clear()
            renderCurrentTab()
        }
        val rows = filtered.map { file ->
            AnalysisRow(
                id = "large:${file.path}",
                path = file.path,
                title = file.name,
                subtitle = file.path,
                size = file.size,
                isDirectory = false,
                selectable = true,
                selected = file.path in selectedPaths,
                ratioPermille = null
            )
        }
        binding.emptyText.isVisible = rows.isEmpty()
        binding.emptyText.setText(R.string.storage_analysis_no_large_files)
        adapter.submitList(rows)
    }

    private fun renderDuplicates(result: StorageAnalysisResult) {
        val groups = result.duplicateGroups
        val reclaimable = groups.sumOf { it.reclaimableBytes }.asFileSize().formatHumanReadable(this)
        binding.summaryText.text = getString(
            R.string.storage_analysis_dup_summary_format,
            groups.size,
            reclaimable
        )
        binding.actionSecondaryButton.isVisible = groups.isNotEmpty()
        binding.actionSecondaryButton.setText(R.string.storage_analysis_smart_select_duplicates)
        binding.actionSecondaryButton.setOnClickListener {
            selectedPaths.clear()
            for (group in groups) {
                // Keep the earliest copy (index 0) and select redundant copies.
                group.files.drop(1).forEach { selectedPaths.add(it.path) }
            }
            renderCurrentTab()
        }

        val rows = buildList {
            groups.forEachIndexed { idx, group ->
                val groupLabel = getString(
                    R.string.storage_analysis_dup_group_badge_format, idx + 1, group.files.size
                )
                for (file in group.files) {
                    add(
                        AnalysisRow(
                            id = "dup:${group.sha256}:${file.path}",
                            path = file.path,
                            title = file.name,
                            subtitle = "$groupLabel · ${file.path}",
                            size = file.size,
                            isDirectory = false,
                            selectable = true,
                            selected = file.path in selectedPaths,
                            ratioPermille = null
                        )
                    )
                }
            }
        }
        binding.emptyText.isVisible = rows.isEmpty()
        binding.emptyText.setText(R.string.storage_analysis_no_duplicates)
        adapter.submitList(rows)
    }

    private fun handleItemClick(row: AnalysisRow) {
        if (row.isDirectory) {
            currentDirPath = row.path
            renderCurrentTab()
        } else if (row.selectable) {
            toggleSelection(row)
        }
    }

    private fun handleItemLongClick(row: AnalysisRow) {
        val targetDir = if (row.isDirectory) row.path else File(row.path).parent ?: return
        startActivitySafe(FileListActivity.createViewIntent(Paths.get(targetDir)))
    }

    private fun toggleSelection(row: AnalysisRow) {
        if (!row.selectable) return
        if (!selectedPaths.remove(row.path)) {
            selectedPaths.add(row.path)
        }
        renderCurrentTab()
    }

    private fun updateSelectionBar() {
        val hasSelection = selectedPaths.isNotEmpty()
        binding.selectionBar.isVisible = hasSelection
        if (hasSelection) {
            val totalBytes = selectedPaths.sumOf { File(it).length() }
            val sizeText = totalBytes.asFileSize().formatHumanReadable(this)
            binding.selectionSummaryText.text = getString(
                R.string.storage_analysis_selected_summary_format, selectedPaths.size, sizeText
            )
        }
    }

    private fun confirmCleanSelected() {
        val targets = selectedPaths.map { Paths.get(it) }
        if (targets.isEmpty()) return
        val canRecycle = RecycleBinManager.canMoveToRecycleBin(targets)
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.storage_analysis_clean_selected)
            .setMessage(getString(R.string.storage_analysis_confirm_clean_format, targets.size))
            .setNegativeButton(android.R.string.cancel, null)
        if (canRecycle) {
            builder
                .setPositiveButton(R.string.recycle_bin_move_action) { _, _ ->
                    executeClean(targets, toRecycleBin = true)
                }
                .setNeutralButton(R.string.recycle_bin_delete_permanently) { _, _ ->
                    executeClean(targets, toRecycleBin = false)
                }
        } else {
            builder.setPositiveButton(R.string.delete) { _, _ ->
                executeClean(targets, toRecycleBin = false)
            }
        }
        builder.show()
    }

    private fun executeClean(targets: List<java8.nio.file.Path>, toRecycleBin: Boolean) {
        binding.progressBar.isVisible = true
        lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) {
                if (toRecycleBin) {
                    RecycleBinManager.moveToRecycleBin(targets).succeededCount
                } else {
                    var ok = 0
                    for (p in targets) {
                        if (p.toFile().deleteRecursively()) ok++
                    }
                    ok
                }
            }
            showToast(getString(R.string.storage_analysis_cleaned_format, count))
            selectedPaths.clear()
            startScan()
        }
    }

    private data class AnalysisRow(
        val id: String,
        val path: String,
        val title: String,
        val subtitle: String,
        val size: Long,
        val isDirectory: Boolean,
        val selectable: Boolean,
        val selected: Boolean,
        val ratioPermille: Int?
    )

    private class AnalysisAdapter(
        private val onItemClick: (AnalysisRow) -> Unit,
        private val onItemLongClick: (AnalysisRow) -> Unit,
        private val onToggleSelect: (AnalysisRow) -> Unit
    ) : ListAdapter<AnalysisRow, AnalysisAdapter.ViewHolder>(DIFF_CALLBACK) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = StorageAnalysisItemBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val row = getItem(position)
            val context = holder.binding.root.context
            holder.binding.iconImage.setImageResource(
                if (row.isDirectory) R.drawable.directory_icon_white_24dp else R.drawable.file_icon_white_24dp
            )
            holder.binding.titleText.text = row.title
            holder.binding.subtitleText.text = row.subtitle
            holder.binding.sizeText.text = row.size.asFileSize().formatHumanReadable(context)
            holder.binding.checkBox.isVisible = row.selectable
            holder.binding.checkBox.setOnCheckedChangeListener(null)
            holder.binding.checkBox.isChecked = row.selected
            holder.binding.checkBox.setOnClickListener { onToggleSelect(row) }
            val ratio = row.ratioPermille
            holder.binding.ratioBar.isVisible = ratio != null
            if (ratio != null) {
                holder.binding.ratioBar.progress = ratio
            }
            holder.binding.root.setOnClickListener { onItemClick(row) }
            holder.binding.root.setOnLongClickListener {
                onItemLongClick(row)
                true
            }
        }

        class ViewHolder(val binding: StorageAnalysisItemBinding) :
            RecyclerView.ViewHolder(binding.root)

        companion object {
            private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<AnalysisRow>() {
                override fun areItemsTheSame(oldItem: AnalysisRow, newItem: AnalysisRow) =
                    oldItem.id == newItem.id

                override fun areContentsTheSame(oldItem: AnalysisRow, newItem: AnalysisRow) =
                    oldItem == newItem
            }
        }
    }

    companion object {
        private const val TAB_FOLDERS = 0
        private const val TAB_LARGE_FILES = 1
        private const val TAB_DUPLICATES = 2
    }
}
