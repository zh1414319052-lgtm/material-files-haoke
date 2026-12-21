/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.recyclebin

import android.os.Bundle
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
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.RecycleBinActivityBinding
import me.zhanghai.android.files.databinding.RecycleBinItemBinding
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.file.formatShort
import me.zhanghai.android.files.ui.GlacialListDividerDecoration
import me.zhanghai.android.files.util.showToast

class RecycleBinActivity : AppActivity() {
    private lateinit var binding: RecycleBinActivityBinding
    private lateinit var adapter: RecycleBinAdapter
    private var currentItems: List<RecycleBinItem> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = RecycleBinActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        adapter = RecycleBinAdapter(
            onRestore = { item -> restoreItems(listOf(item)) },
            onDelete = { item -> confirmPermanentDelete(listOf(item)) }
        )
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.setHasFixedSize(true)
        binding.recyclerView.addItemDecoration(GlacialListDividerDecoration(this, insetStartDp = 58f))
        binding.recyclerView.adapter = adapter

        loadItems()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.recycle_bin, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val hasItems = currentItems.isNotEmpty()
        menu.findItem(R.id.action_restore_all)?.isEnabled = hasItems
        menu.findItem(R.id.action_empty)?.isEnabled = hasItems
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_restore_all -> {
                if (currentItems.isNotEmpty()) {
                    restoreItems(currentItems)
                }
                true
            }
            R.id.action_empty -> {
                if (currentItems.isNotEmpty()) {
                    confirmEmpty()
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun loadItems() {
        binding.progress.isVisible = true
        lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { RecycleBinManager.listItems() }
            currentItems = items
            binding.progress.isVisible = false
            binding.emptyText.isVisible = items.isEmpty()
            adapter.submitList(items)
            val totalSize = items.sumOf { it.size }.asFileSize().formatHumanReadable(this@RecycleBinActivity)
            binding.toolbar.subtitle = if (items.isEmpty()) {
                null
            } else {
                getString(R.string.recycle_bin_subtitle_format, items.size, totalSize)
            }
            invalidateOptionsMenu()
        }
    }

    private fun restoreItems(items: List<RecycleBinItem>) {
        binding.progress.isVisible = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { RecycleBinManager.restoreItems(items) }
            if (result.succeededCount > 0) {
                showToast(getString(R.string.recycle_bin_restored_format, result.succeededCount))
            }
            if (result.failedNames.isNotEmpty()) {
                showToast(getString(R.string.recycle_bin_operation_failed_format, result.failedNames.size))
            }
            loadItems()
        }
    }

    private fun confirmPermanentDelete(items: List<RecycleBinItem>) {
        val msg = if (items.size == 1) {
            getString(R.string.recycle_bin_confirm_delete_one_format, items.single().originalName)
        } else {
            getString(R.string.recycle_bin_confirm_empty_message, items.size)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recycle_bin_delete_permanently)
            .setMessage(msg)
            .setPositiveButton(R.string.delete) { _, _ ->
                binding.progress.isVisible = true
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        RecycleBinManager.permanentlyDelete(items)
                    }
                    if (result.succeededCount > 0) {
                        showToast(
                            getString(R.string.recycle_bin_deleted_format, result.succeededCount)
                        )
                    }
                    loadItems()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmEmpty() {
        confirmPermanentDelete(currentItems)
    }

    private class RecycleBinAdapter(
        private val onRestore: (RecycleBinItem) -> Unit,
        private val onDelete: (RecycleBinItem) -> Unit
    ) : ListAdapter<RecycleBinItem, RecycleBinAdapter.ViewHolder>(DIFF_CALLBACK) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = RecycleBinItemBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = getItem(position)
            val context = holder.binding.root.context
            holder.binding.iconImage.setImageResource(
                if (item.isDirectory) R.drawable.directory_icon_white_24dp else R.drawable.file_icon_white_24dp
            )
            holder.binding.nameText.text = item.originalName
            val sizeText = item.size.asFileSize().formatHumanReadable(context)
            val timeText = Instant.ofEpochMilli(item.deletedAtMillis).formatShort(context)
            holder.binding.metaText.text = "$sizeText · $timeText · ${item.originalPath}"
            holder.binding.restoreButton.setOnClickListener { onRestore(item) }
            holder.binding.deleteButton.setOnClickListener { onDelete(item) }
        }

        class ViewHolder(val binding: RecycleBinItemBinding) : RecyclerView.ViewHolder(binding.root)

        companion object {
            private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<RecycleBinItem>() {
                override fun areItemsTheSame(oldItem: RecycleBinItem, newItem: RecycleBinItem) =
                    oldItem.id == newItem.id

                override fun areContentsTheSame(oldItem: RecycleBinItem, newItem: RecycleBinItem) =
                    oldItem == newItem
            }
        }
    }
}
