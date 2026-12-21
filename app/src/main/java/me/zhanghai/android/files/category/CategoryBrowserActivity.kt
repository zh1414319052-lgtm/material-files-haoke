/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.category

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.time.Instant
import java.util.Locale
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.CategoryBrowserActivityBinding
import me.zhanghai.android.files.databinding.CategoryBrowserItemBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.file.asMimeTypeOrNull
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.formatShort
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.recyclebin.RecycleBinManager
import android.content.res.ColorStateList
import me.zhanghai.android.files.ui.GlacialListDividerDecoration
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser

enum class FileCategory(
    @StringRes val titleRes: Int,
    @DrawableRes val iconRes: Int
) {
    RECENT(R.string.category_recent, R.drawable.alarm_icon_white_24dp),
    IMAGES(R.string.category_images, R.drawable.image_icon_white_24dp),
    VIDEOS(R.string.category_videos, R.drawable.video_icon_white_24dp),
    AUDIO(R.string.category_audio, R.drawable.audio_icon_white_24dp),
    DOCUMENTS(R.string.category_documents, R.drawable.document_icon_white_24dp),
    ARCHIVES(R.string.category_archives, R.drawable.extract_icon_control_normal_24dp),
    APKS(R.string.category_apks, R.drawable.file_icon_white_24dp)
}

data class CategoryFileEntry(
    val path: String,
    val name: String,
    val size: Long,
    val modifiedMillis: Long,
    val mimeType: String
)

object MediaCategoryRepository {
    private val DOC_EXTENSIONS = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "rtf", "odt", "ods", "odp", "epub", "csv"
    )
    private val ARCHIVE_EXTENSIONS = setOf(
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "cab"
    )
    private val APK_EXTENSIONS = setOf("apk", "apks", "xapk", "apkm")

    fun query(context: Context, category: FileCategory, limit: Int = 500): List<CategoryFileEntry> {
        val results = ArrayList<CategoryFileEntry>()
        val uri = when (category) {
            FileCategory.IMAGES -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            FileCategory.VIDEOS -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            FileCategory.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Files.getContentUri("external")
        }
        @Suppress("DEPRECATION")
        val projection = arrayOf(
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE
        )
        val sevenDaysAgoSec = (System.currentTimeMillis() / 1000L) - 7L * 24L * 3600L
        val selection = when (category) {
            FileCategory.RECENT -> "${MediaStore.MediaColumns.DATE_MODIFIED} >= ? AND ${MediaStore.MediaColumns.SIZE} > 0"
            FileCategory.IMAGES, FileCategory.VIDEOS, FileCategory.AUDIO -> "${MediaStore.MediaColumns.SIZE} > 0"
            else -> "${MediaStore.MediaColumns.SIZE} > 0"
        }
        val selectionArgs = if (category == FileCategory.RECENT) {
            arrayOf(sevenDaysAgoSec.toString())
        } else {
            null
        }
        val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        try {
            context.contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)

                while (cursor.moveToNext() && results.size < limit) {
                    val path = if (dataIdx >= 0) cursor.getString(dataIdx) else null
                    if (path.isNullOrBlank() || path.contains("/.MaterialFilesRecycleBin/")) continue
                    val file = File(path)
                    if (!file.exists() || !file.isFile) continue
                    val name = (if (nameIdx >= 0) cursor.getString(nameIdx) else null)
                        ?.takeIf { it.isNotBlank() } ?: file.name
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val matched = when (category) {
                        FileCategory.RECENT, FileCategory.IMAGES, FileCategory.VIDEOS, FileCategory.AUDIO -> true
                        FileCategory.DOCUMENTS -> ext in DOC_EXTENSIONS
                        FileCategory.ARCHIVES -> ext in ARCHIVE_EXTENSIONS
                        FileCategory.APKS -> ext in APK_EXTENSIONS
                    }
                    if (!matched) continue
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else file.length()
                    val modSec = if (modIdx >= 0) cursor.getLong(modIdx) else (file.lastModified() / 1000L)
                    val mime = (if (mimeIdx >= 0) cursor.getString(mimeIdx) else null) ?: MimeType.ANY.value
                    results.add(
                        CategoryFileEntry(
                            path = path,
                            name = name,
                            size = size,
                            modifiedMillis = modSec * 1000L,
                            mimeType = mime
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return results
    }
}

class CategoryBrowserActivity : AppActivity() {
    private lateinit var binding: CategoryBrowserActivityBinding
    private lateinit var adapter: CategoryAdapter
    private var currentCategory = FileCategory.RECENT
    private var loadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = CategoryBrowserActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        adapter = CategoryAdapter(
            onClick = ::openEntry,
            onLongClick = ::showEntryActions
        )
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.setHasFixedSize(true)
        binding.recyclerView.addItemDecoration(GlacialListDividerDecoration(this, insetStartDp = 58f))
        binding.recyclerView.adapter = adapter

        setupChips()
        loadCategory(currentCategory)
    }

    private fun setupChips() {
        val chipBgColors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(
                getColor(R.color.glacial_accent_primary),
                getColor(R.color.glacial_surface_chip_bg)
            )
        )
        val chipTextColors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(
                getColor(R.color.glacial_accent_on_primary),
                getColor(R.color.glacial_text_primary)
            )
        )
        val strokeColor = ColorStateList.valueOf(getColor(R.color.glacial_stroke_subtle))
        for (cat in FileCategory.entries) {
            val chip = Chip(this).apply {
                text = getString(cat.titleRes)
                isCheckable = true
                isChecked = cat == currentCategory
                isCheckedIconVisible = false
                chipBackgroundColor = chipBgColors
                setTextColor(chipTextColors)
                chipStrokeColor = strokeColor
                chipStrokeWidth = resources.displayMetrics.density
                setOnClickListener {
                    if (currentCategory != cat) {
                        currentCategory = cat
                        loadCategory(cat)
                    }
                }
            }
            binding.chipGroup.addView(chip)
        }
    }

    private fun loadCategory(category: FileCategory) {
        loadJob?.cancel()
        binding.progress.isVisible = true
        binding.emptyText.isVisible = false
        loadJob = lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) {
                MediaCategoryRepository.query(this@CategoryBrowserActivity, category)
            }
            binding.progress.isVisible = false
            binding.emptyText.isVisible = entries.isEmpty()
            adapter.submitList(entries)
            binding.toolbar.subtitle = getString(
                R.string.category_browser_subtitle_format,
                getString(category.titleRes),
                entries.size
            )
        }
    }

    private fun openEntry(entry: CategoryFileEntry) {
        val path = Paths.get(entry.path)
        val mimeType = entry.mimeType.asMimeTypeOrNull() ?: MimeType.ANY
        val intent = path.fileProviderUri.createViewIntent(mimeType)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            .apply { extraPath = path }
        startActivitySafe(intent)
    }

    private fun showEntryActions(entry: CategoryFileEntry) {
        val actions = arrayOf(
            getString(R.string.category_action_open_folder),
            getString(R.string.share),
            getString(R.string.recycle_bin_move_action)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(entry.name)
            .setItems(actions) { _, which ->
                val path = Paths.get(entry.path)
                when (which) {
                    0 -> {
                        val parent = File(entry.path).parent ?: return@setItems
                        startActivitySafe(FileListActivity.createViewIntent(Paths.get(parent)))
                    }
                    1 -> {
                        val mime = entry.mimeType.asMimeTypeOrNull() ?: MimeType.ANY
                        val shareIntent = listOf(path.fileProviderUri)
                            .createSendStreamIntent(listOf(mime))
                            .withChooser()
                        startActivitySafe(shareIntent)
                    }
                    2 -> {
                        lifecycleScope.launch {
                            val res = withContext(Dispatchers.IO) {
                                RecycleBinManager.moveToRecycleBin(listOf(path))
                            }
                            if (res.succeededCount > 0) {
                                showToast(R.string.recycle_bin_moved_one_success)
                                loadCategory(currentCategory)
                            }
                        }
                    }
                }
            }
            .show()
    }

    private class CategoryAdapter(
        private val onClick: (CategoryFileEntry) -> Unit,
        private val onLongClick: (CategoryFileEntry) -> Unit
    ) : ListAdapter<CategoryFileEntry, CategoryAdapter.ViewHolder>(DIFF_CALLBACK) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = CategoryBrowserItemBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = getItem(position)
            val context = holder.binding.root.context
            val iconRes = when {
                item.mimeType.startsWith("image/") -> R.drawable.image_icon_white_24dp
                item.mimeType.startsWith("video/") -> R.drawable.video_icon_white_24dp
                item.mimeType.startsWith("audio/") -> R.drawable.audio_icon_white_24dp
                else -> R.drawable.file_icon_white_24dp
            }
            holder.binding.iconImage.setImageResource(iconRes)
            holder.binding.nameText.text = item.name
            val sizeText = item.size.asFileSize().formatHumanReadable(context)
            val timeText = Instant.ofEpochMilli(item.modifiedMillis).formatShort(context)
            holder.binding.metaText.text = "$sizeText · $timeText · ${File(item.path).parent.orEmpty()}"
            holder.binding.root.setOnClickListener { onClick(item) }
            holder.binding.root.setOnLongClickListener {
                onLongClick(item)
                true
            }
        }

        class ViewHolder(val binding: CategoryBrowserItemBinding) :
            RecyclerView.ViewHolder(binding.root)

        companion object {
            private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<CategoryFileEntry>() {
                override fun areItemsTheSame(
                    oldItem: CategoryFileEntry,
                    newItem: CategoryFileEntry
                ) = oldItem.path == newItem.path

                override fun areContentsTheSame(
                    oldItem: CategoryFileEntry,
                    newItem: CategoryFileEntry
                ) = oldItem == newItem
            }
        }
    }
}
