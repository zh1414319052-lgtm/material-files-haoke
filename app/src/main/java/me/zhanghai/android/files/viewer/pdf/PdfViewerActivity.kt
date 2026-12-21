/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.util.LruCache
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.EditText
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.FileOutputStream
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.PdfPageItemBinding
import me.zhanghai.android.files.databinding.PdfViewerActivityBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser

class PdfViewerActivity : AppActivity() {
    private lateinit var binding: PdfViewerActivityBinding
    private lateinit var layoutManager: LinearLayoutManager

    private var fileDescriptor: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var tempCacheFile: File? = null
    private var sourcePath: Path? = null
    private var pageCount = 0
    private val renderLock = Any()

    private val bitmapCache: LruCache<Int, Bitmap> by lazy {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 8L).toInt().coerceAtLeast(8 * 1024)
        object : LruCache<Int, Bitmap>(maxKb) {
            override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount / 1024
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = PdfViewerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        layoutManager = LinearLayoutManager(this)
        binding.recyclerView.layoutManager = layoutManager
        binding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                updatePageSubtitle()
            }
        })

        sourcePath = intent.extraPath
        title = sourcePath?.fileName?.toString()
            ?: intent.data?.lastPathSegment?.substringAfterLast('/')
            ?: getString(R.string.pdf_viewer_title)

        openPdf()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.pdf_viewer, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_jump_page)?.isVisible = pageCount > 1
        menu.findItem(R.id.action_share)?.isVisible = sourcePath != null || intent.data != null
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_jump_page -> {
                showJumpPageDialog()
                true
            }
            R.id.action_share -> {
                sharePdf()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun openPdf() {
        binding.progress.isVisible = true
        binding.errorText.isVisible = false
        lifecycleScope.launch {
            try {
                val pfd = withContext(Dispatchers.IO) { resolveFileDescriptor() }
                    ?: throw IllegalStateException(getString(R.string.pdf_viewer_open_error))
                val renderer = withContext(Dispatchers.IO) { PdfRenderer(pfd) }
                fileDescriptor = pfd
                pdfRenderer = renderer
                pageCount = renderer.pageCount
                binding.progress.isVisible = false
                if (pageCount <= 0) {
                    binding.errorText.isVisible = true
                    binding.errorText.setText(R.string.pdf_viewer_empty)
                } else {
                    binding.recyclerView.adapter = PdfPageAdapter()
                    updatePageSubtitle()
                    invalidateOptionsMenu()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                binding.progress.isVisible = false
                binding.errorText.isVisible = true
                binding.errorText.text = getString(R.string.pdf_viewer_error_format, e.localizedMessage ?: e.toString())
            }
        }
    }

    private fun resolveFileDescriptor(): ParcelFileDescriptor? {
        val path = sourcePath
        if (path != null) {
            if (path.isLinuxPath) {
                return ParcelFileDescriptor.open(path.toFile(), ParcelFileDescriptor.MODE_READ_ONLY)
            }
            val cacheDir = File(cacheDir, "pdf_viewer_cache").apply { mkdirs() }
            val temp = File(cacheDir, "doc_${System.currentTimeMillis()}.pdf")
            path.newInputStream().use { input ->
                FileOutputStream(temp).use { output ->
                    input.copyTo(output, 64 * 1024)
                }
            }
            tempCacheFile = temp
            return ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val uri = intent.data ?: return null
        return contentResolver.openFileDescriptor(uri, "r")
    }

    private fun renderPageBitmap(pageIndex: Int, targetWidthPx: Int): Bitmap? {
        bitmapCache.get(pageIndex)?.let { return it }
        val renderer = pdfRenderer ?: return null
        return synchronized(renderLock) {
            bitmapCache.get(pageIndex)?.let { return@synchronized it }
            try {
                renderer.openPage(pageIndex).use { page ->
                    val width = targetWidthPx.coerceIn(480, 2160)
                    val scale = width.toFloat() / page.width.coerceAtLeast(1).toFloat()
                    val height = (page.height * scale).toInt().coerceIn(200, 4096)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmapCache.put(pageIndex, bitmap)
                    bitmap
                }
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        }
    }

    private fun updatePageSubtitle() {
        if (pageCount <= 0) return
        val firstVisible = layoutManager.findFirstVisibleItemPosition().coerceAtLeast(0)
        binding.toolbar.subtitle = getString(
            R.string.image_viewer_subtitle_format,
            firstVisible + 1,
            pageCount
        )
    }

    private fun showJumpPageDialog() {
        if (pageCount <= 1) return
        val current = (layoutManager.findFirstVisibleItemPosition().coerceAtLeast(0) + 1)
        val edit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(current.toString())
            setSelection(text.length)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.pdf_viewer_jump_page_title_format, pageCount))
            .setView(edit)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val target = edit.text.toString().toIntOrNull()
                if (target != null && target in 1..pageCount) {
                    layoutManager.scrollToPositionWithOffset(target - 1, 0)
                    updatePageSubtitle()
                } else {
                    showToast(getString(R.string.pdf_viewer_jump_page_invalid_format, pageCount))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun sharePdf() {
        val uri = sourcePath?.fileProviderUri ?: intent.data ?: return
        val shareIntent = listOf(uri)
            .createSendStreamIntent(listOf(MimeType.PDF))
            .withChooser()
        startActivitySafe(shareIntent)
    }

    override fun onDestroy() {
        super.onDestroy()
        synchronized(renderLock) {
            try {
                pdfRenderer?.close()
            } catch (_: Exception) {
            }
            pdfRenderer = null
            try {
                fileDescriptor?.close()
            } catch (_: Exception) {
            }
            fileDescriptor = null
        }
        bitmapCache.evictAll()
        tempCacheFile?.delete()
    }

    private inner class PdfPageAdapter : RecyclerView.Adapter<PdfPageAdapter.ViewHolder>() {
        override fun getItemCount(): Int = pageCount

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val itemBinding = PdfPageItemBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(itemBinding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.renderJob?.cancel()
            holder.boundPage = position
            val cached = bitmapCache.get(position)
            if (cached != null) {
                holder.binding.pageImage.setImageBitmap(cached)
                return
            }
            holder.binding.pageImage.setImageDrawable(null)
            val targetWidth = resources.displayMetrics.widthPixels
            holder.renderJob = lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) { renderPageBitmap(position, targetWidth) }
                if (holder.boundPage == position && bmp != null) {
                    holder.binding.pageImage.setImageBitmap(bmp)
                }
            }
        }

        override fun onViewRecycled(holder: ViewHolder) {
            holder.renderJob?.cancel()
            holder.renderJob = null
            holder.binding.pageImage.setImageDrawable(null)
            super.onViewRecycled(holder)
        }

        inner class ViewHolder(val binding: PdfPageItemBinding) :
            RecyclerView.ViewHolder(binding.root) {
            var boundPage: Int = -1
            var renderJob: Job? = null
        }
    }
}
