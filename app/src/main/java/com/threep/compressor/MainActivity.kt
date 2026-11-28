package com.threep.compressor

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var store: LibraryStore
    private val executor = Executors.newSingleThreadExecutor()

    // Header Space Saved Counter
    private lateinit var tvTotalSaved: TextView
    private lateinit var tvSavedCount: TextView

    // 4 Tab Views
    private lateinit var viewCompress: View
    private lateinit var viewPlayer: View
    private lateinit var viewCamera: View
    private lateinit var viewLibrary: View

    // Bottom Navigation Buttons
    private lateinit var navCompress: LinearLayout
    private lateinit var navPlayer: LinearLayout
    private lateinit var navCamera: LinearLayout
    private lateinit var navLibrary: LinearLayout
    private lateinit var ivNavCompress: ImageView
    private lateinit var ivNavPlayer: ImageView
    private lateinit var ivNavCamera: ImageView
    private lateinit var ivNavLibrary: ImageView
    private lateinit var tvNavCompress: TextView
    private lateinit var tvNavPlayer: TextView
    private lateinit var tvNavCamera: TextView
    private lateinit var tvNavLibrary: TextView

    // Tab 1: Compress File Browser
    private lateinit var tvBreadcrumb: TextView
    private lateinit var btnUpFolder: Button
    private lateinit var btnGrantStorage: Button
    private lateinit var rvFiles: RecyclerView
    private lateinit var tvSelectionCount: TextView
    private lateinit var btnPrimaryAction: Button
    private lateinit var progressCompress: ProgressBar
    private lateinit var fileAdapter: FileBrowserAdapter
    private var currentDir: File = Environment.getExternalStorageDirectory()

    // Tab 2: Zero-Extraction Media Player
    private lateinit var surfaceVideo: SurfaceView
    private lateinit var ivPhotoPreview: ImageView
    private lateinit var tvPlayerTitle: TextView
    private lateinit var tvPlayerTelemetry: TextView
    private lateinit var btnPlayPause: Button
    private lateinit var btnStopPlayer: Button
    private var mediaPlayer: MediaPlayer? = null
    private var activeDataSource: ThreePMediaDataSource? = null
    private var pendingMediaPath: String? = null
    private var surfaceReady = false

    // Tab 3: 3P Camera
    private lateinit var btnTake3PPhoto: Button
    private lateinit var ivCameraResult: ImageView
    private lateinit var tvCameraStatus: TextView
    private var pendingCameraRawFile: File? = null

    // Tab 4: Library
    private lateinit var rvLibrary: RecyclerView
    private lateinit var btnScanLibrary: Button
    private lateinit var tvLibrarySummary: TextView
    private lateinit var libraryAdapter: LibraryAdapter

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launch3PCameraCapture()
        else Toast.makeText(this, "Camera permission is required for 3P Camera.", Toast.LENGTH_SHORT).show()
    }

    private val takePhotoLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val rawFile = pendingCameraRawFile
        if (success && rawFile != null && rawFile.exists()) {
            compressCapturedPhoto(rawFile)
        } else {
            rawFile?.delete()
            tvCameraStatus.text = "Capture cancelled."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = LibraryStore(this)
        bindViews()
        setupBrowser()
        setupPlayer()
        setupCamera()
        setupLibrary()
        setupBottomNav()

        refreshHeaderSavings()
        switchTab(0)
        loadDirectory(resolveInitialDir())
    }

    override fun onResume() {
        super.onResume()
        updateStoragePermissionBanner()
        loadDirectory(currentDir)
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }

    private fun bindViews() {
        tvTotalSaved = findViewById(R.id.tvTotalSaved)
        tvSavedCount = findViewById(R.id.tvSavedCount)

        viewCompress = findViewById(R.id.viewCompress)
        viewPlayer = findViewById(R.id.viewPlayer)
        viewCamera = findViewById(R.id.viewCamera)
        viewLibrary = findViewById(R.id.viewLibrary)

        navCompress = findViewById(R.id.navCompress)
        navPlayer = findViewById(R.id.navPlayer)
        navCamera = findViewById(R.id.navCamera)
        navLibrary = findViewById(R.id.navLibrary)
        ivNavCompress = findViewById(R.id.ivNavCompress)
        ivNavPlayer = findViewById(R.id.ivNavPlayer)
        ivNavCamera = findViewById(R.id.ivNavCamera)
        ivNavLibrary = findViewById(R.id.ivNavLibrary)
        tvNavCompress = findViewById(R.id.tvNavCompress)
        tvNavPlayer = findViewById(R.id.tvNavPlayer)
        tvNavCamera = findViewById(R.id.tvNavCamera)
        tvNavLibrary = findViewById(R.id.tvNavLibrary)

        tvBreadcrumb = findViewById(R.id.tvBreadcrumb)
        btnUpFolder = findViewById(R.id.btnUpFolder)
        btnGrantStorage = findViewById(R.id.btnGrantStorage)
        rvFiles = findViewById(R.id.rvFiles)
        tvSelectionCount = findViewById(R.id.tvSelectionCount)
        btnPrimaryAction = findViewById(R.id.btnPrimaryAction)
        progressCompress = findViewById(R.id.progressCompress)

        surfaceVideo = findViewById(R.id.surfaceVideo)
        ivPhotoPreview = findViewById(R.id.ivPhotoPreview)
        tvPlayerTitle = findViewById(R.id.tvPlayerTitle)
        tvPlayerTelemetry = findViewById(R.id.tvPlayerTelemetry)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnStopPlayer = findViewById(R.id.btnStopPlayer)

        btnTake3PPhoto = findViewById(R.id.btnTake3PPhoto)
        ivCameraResult = findViewById(R.id.ivCameraResult)
        tvCameraStatus = findViewById(R.id.tvCameraStatus)

        rvLibrary = findViewById(R.id.rvLibrary)
        btnScanLibrary = findViewById(R.id.btnScanLibrary)
        tvLibrarySummary = findViewById(R.id.tvLibrarySummary)
    }

    private fun refreshHeaderSavings() {
        val saved = store.getTotalBytesSaved()
        val count = store.getTotalCompressedCount()
        tvTotalSaved.text = "Saved: ${Native3P.formatBytes(saved)}"
        tvSavedCount.text = "$count files"
    }

    private fun setupBottomNav() {
        navCompress.setOnClickListener { switchTab(0) }
        navPlayer.setOnClickListener { switchTab(1) }
        navCamera.setOnClickListener { switchTab(2) }
        navLibrary.setOnClickListener {
            refreshLibrary()
            switchTab(3)
        }
    }

    private fun switchTab(idx: Int) {
        viewCompress.visibility = if (idx == 0) View.VISIBLE else View.GONE
        viewPlayer.visibility = if (idx == 1) View.VISIBLE else View.GONE
        viewCamera.visibility = if (idx == 2) View.VISIBLE else View.GONE
        viewLibrary.visibility = if (idx == 3) View.VISIBLE else View.GONE

        val active = ContextCompat.getColor(this, R.color.accent_red)
        val inactive = ContextCompat.getColor(this, R.color.text_secondary)

        val pairs = listOf(
            ivNavCompress to tvNavCompress,
            ivNavPlayer to tvNavPlayer,
            ivNavCamera to tvNavCamera,
            ivNavLibrary to tvNavLibrary
        )
        pairs.forEachIndexed { i, (iv, tv) ->
            val col = if (i == idx) active else inactive
            iv.setColorFilter(col)
            tv.setTextColor(col)
        }
    }

    // =========================================================================
    // TAB 1: FILE BROWSER + IN-PLACE COMPRESS / EXTRACT
    // =========================================================================
    private fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun updateStoragePermissionBanner() {
        btnGrantStorage.visibility = if (hasAllFilesAccess()) View.GONE else View.VISIBLE
    }

    private fun resolveInitialDir(): File {
        if (hasAllFilesAccess()) {
            val dcim = File(Environment.getExternalStorageDirectory(), "DCIM")
            return if (dcim.exists()) dcim else Environment.getExternalStorageDirectory()
        }
        val appDir = File(getExternalFilesDir(null) ?: filesDir, "3P_Files")
        if (!appDir.exists()) appDir.mkdirs()
        return appDir
    }

    private fun setupBrowser() {
        fileAdapter = FileBrowserAdapter(
            onFolderClick = { dir -> loadDirectory(dir) },
            onSelectionChanged = { updateActionBar() },
            onCompressedMediaTap = { archive -> openInPlayer(archive.absolutePath) }
        )
        rvFiles.layoutManager = LinearLayoutManager(this)
        rvFiles.adapter = fileAdapter

        btnUpFolder.setOnClickListener {
            val parent = currentDir.parentFile
            if (parent != null && parent.canRead()) {
                loadDirectory(parent)
            }
        }

        btnGrantStorage.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    intent.data = Uri.parse("package:$packageName")
                    startActivity(intent)
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        }

        btnPrimaryAction.setOnClickListener { executeSelectionAction() }
    }

    private fun loadDirectory(dir: File) {
        if (!dir.exists() || !dir.isDirectory) return
        currentDir = dir
        tvBreadcrumb.text = dir.absolutePath

        executor.execute {
            val raw = dir.listFiles()?.toList().orEmpty()
            val mapped = raw.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })).map { f ->
                if (f.isDirectory) {
                    BrowserItem(f, true, false, "", 0L, 0L)
                } else if (f.name.lowercase().endsWith(".3p")) {
                    val meta = Native3P.getMetadata(f.absolutePath)
                    BrowserItem(
                        file = f,
                        isDirectory = false,
                        isCompressed3P = true,
                        origExt = meta?.origExt ?: "",
                        origSize = meta?.origSize ?: f.length(),
                        compSize = f.length()
                    )
                } else {
                    val dot = f.name.lastIndexOf('.')
                    val ext = if (dot >= 0) f.name.substring(dot).lowercase() else ""
                    BrowserItem(f, false, false, ext, f.length(), f.length())
                }
            }
            runOnUiThread {
                fileAdapter.submitList(mapped)
            }
        }
    }

    private fun updateActionBar() {
        val selected = fileAdapter.getSelectedItems()
        val count = selected.size
        if (count == 0) {
            tvSelectionCount.text = "Select files to compress or extract"
            btnPrimaryAction.text = "Compress / Decompress"
            btnPrimaryAction.isEnabled = false
            return
        }

        btnPrimaryAction.isEnabled = true
        val allCompressed = selected.all { it.isCompressed3P }
        val totalBytes = selected.sumOf { it.file.length() }

        if (allCompressed) {
            tvSelectionCount.text = "$count .3p file${if (count > 1) "s" else ""} selected • ${Native3P.formatBytes(totalBytes)}"
            btnPrimaryAction.text = "Extract"
        } else {
            tvSelectionCount.text = "$count file${if (count > 1) "s" else ""} selected • ${Native3P.formatBytes(totalBytes)}"
            btnPrimaryAction.text = "Compress / Decompress"
        }
    }

    private fun executeSelectionAction() {
        val selected = fileAdapter.getSelectedItems()
        if (selected.isEmpty()) return

        progressCompress.visibility = View.VISIBLE
        btnPrimaryAction.isEnabled = false

        executor.execute {
            var processed = 0
            var bytesSavedBatch = 0L

            for (item in selected) {
                val src = item.file
                if (item.isCompressed3P) {
                    // Extract .3p -> restore original file in place
                    val targetName = src.name.removeSuffix(".3p").ifEmpty { "restored.bin" }
                    val outFile = File(src.parentFile, targetName)
                    val rc = Native3P.decompressFile(src.absolutePath, outFile.absolutePath)
                    if (rc == 0) {
                        store.removePath(src.absolutePath)
                        src.delete()
                        processed++
                    }
                } else {
                    // Compress original -> replace in place with .3p after bit-exact verification
                    val tmpOut = File(src.parentFile, "${src.name}.3p.tmp")
                    val finalOut = File(src.parentFile, "${src.name}.3p")
                    val res = Native3P.compressFile(src.absolutePath, tmpOut.absolutePath, 0)
                    val rc = res[0].toInt()
                    val origSize = res[1]
                    val compSize = res[2]
                    if (rc == 0 && Native3P.verifyRoundtrip(tmpOut.absolutePath, src.absolutePath)) {
                        if (finalOut.exists()) finalOut.delete()
                        if (tmpOut.renameTo(finalOut)) {
                            src.delete()
                            val saved = origSize - compSize
                            if (saved > 0L) {
                                store.addBytesSaved(saved)
                                bytesSavedBatch += saved
                            }
                            store.incrementCompressedCount()
                            store.registerFile(finalOut)
                            processed++
                        }
                    } else {
                        tmpOut.delete()
                    }
                }
            }

            runOnUiThread {
                progressCompress.visibility = View.GONE
                refreshHeaderSavings()
                loadDirectory(currentDir)
                val msg = if (bytesSavedBatch > 0L) {
                    "Done ($processed files) • Saved ${Native3P.formatBytes(bytesSavedBatch)}"
                } else {
                    "Done ($processed files processed)"
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // =========================================================================
    // TAB 2: ZERO-EXTRACTION MEDIA PLAYER
    // =========================================================================
    private fun setupPlayer() {
        surfaceVideo.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                mediaPlayer?.setDisplay(holder)
                pendingMediaPath?.let { p ->
                    pendingMediaPath = null
                    playArchiveNow(p)
                }
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
            }
        })

        btnPlayPause.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            if (mp.isPlaying) {
                mp.pause()
                btnPlayPause.text = "Resume"
            } else {
                mp.start()
                btnPlayPause.text = "Pause"
            }
        }

        btnStopPlayer.setOnClickListener {
            releasePlayer()
            tvPlayerTelemetry.text = "Stopped • Temp Disk Written: 0 B"
        }
    }

    private fun openInPlayer(archivePath: String) {
        switchTab(1)
        if (!surfaceReady && !archivePath.endsWith(".jpg.3p", true) && !archivePath.endsWith(".png.3p", true)) {
            pendingMediaPath = archivePath
        } else {
            playArchiveNow(archivePath)
        }
    }

    private fun playArchiveNow(archivePath: String) {
        releasePlayer()
        val meta = Native3P.getMetadata(archivePath)
        if (meta == null) {
            tvPlayerTitle.text = "Unreadable .3p file"
            return
        }

        val cleanName = File(archivePath).name.removeSuffix(".3p")
        val mType = LibraryStore.classifyMediaType(meta.origExt)
        tvPlayerTitle.text = cleanName

        if (mType == "PHOTO") {
            surfaceVideo.visibility = View.GONE
            ivPhotoPreview.visibility = View.VISIBLE
            btnPlayPause.isEnabled = false
            executor.execute {
                val t0 = System.nanoTime()
                val h = Native3P.openStream(archivePath)
                if (h != 0L) {
                    try {
                        val baos = ByteArrayOutputStream(meta.origSize.toInt())
                        val buf = ByteArray(65536)
                        var pos = 0L
                        while (pos < meta.origSize) {
                            val got = Native3P.readStream(h, pos, buf, 0, minOf(buf.size.toLong(), meta.origSize - pos).toInt())
                            if (got <= 0) break
                            baos.write(buf, 0, got)
                            pos += got
                        }
                        val bytes = baos.toByteArray()
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        val ms = (System.nanoTime() - t0) / 1_000_000.0
                        runOnUiThread {
                            ivPhotoPreview.setImageBitmap(bmp)
                            tvPlayerTelemetry.text = "Zero-Extraction Render: ${"%.1f".format(ms)} ms • Disk Written: 0 B"
                        }
                    } finally {
                        Native3P.closeStream(h)
                    }
                }
            }
            return
        }

        // Video / Audio Zero-Extraction Streaming via ThreePMediaDataSource
        ivPhotoPreview.visibility = View.GONE
        surfaceVideo.visibility = View.VISIBLE
        try {
            val t0 = System.nanoTime()
            val ds = ThreePMediaDataSource(archivePath, meta.origSize)
            val mp = MediaPlayer()
            if (mType == "VIDEO" && surfaceReady) {
                mp.setDisplay(surfaceVideo.holder)
            }
            mp.setDataSource(ds)
            mp.setOnPreparedListener { player ->
                val ms = (System.nanoTime() - t0) / 1_000_000.0
                player.start()
                btnPlayPause.isEnabled = true
                btnPlayPause.text = "Pause"
                tvPlayerTelemetry.text = "Live RAM Stream: ${"%.1f".format(ms)} ms latency • Disk Written: 0 B"
            }
            mp.setOnCompletionListener {
                btnPlayPause.text = "Play"
            }
            mp.prepareAsync()
            activeDataSource = ds
            mediaPlayer = mp
        } catch (e: Exception) {
            tvPlayerTelemetry.text = "Playback error: ${e.message}"
        }
    }

    private fun releasePlayer() {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        try {
            activeDataSource?.close()
        } catch (_: Exception) {
        }
        activeDataSource = null
    }

    // =========================================================================
    // TAB 3: 3P CAMERA (DIRECT CAPTURE -> .3p COMPRESSED IMAGE)
    // =========================================================================
    private fun setupCamera() {
        btnTake3PPhoto.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                launch3PCameraCapture()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    private fun launch3PCameraCapture() {
        val rawTmp = File(cacheDir, "3p_cam_tmp_${System.currentTimeMillis()}.jpg")
        pendingCameraRawFile = rawTmp
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", rawTmp)
        takePhotoLauncher.launch(uri)
    }

    private fun compressCapturedPhoto(rawFile: File) {
        tvCameraStatus.text = "Compressing captured photo directly into .3p..."
        executor.execute {
            try {
                val outDir = if (hasAllFilesAccess()) {
                    File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "3P_Camera")
                } else {
                    File(getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: filesDir, "3P_Camera")
                }
                if (!outDir.exists()) outDir.mkdirs()

                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val out3p = File(outDir, "IMG_${ts}.jpg.3p")

                val res = Native3P.compressFile(rawFile.absolutePath, out3p.absolutePath, 0)
                val rc = res[0].toInt()
                val origSize = res[1]
                val compSize = res[2]
                val bmpPreview = BitmapFactory.decodeFile(rawFile.absolutePath)

                // Immediately delete uncompressed temporary photo
                rawFile.delete()

                if (rc == 0) {
                    val saved = maxOf(0L, origSize - compSize)
                    store.addBytesSaved(saved)
                    store.incrementCompressedCount()
                    store.registerFile(out3p)

                    runOnUiThread {
                        refreshHeaderSavings()
                        ivCameraResult.setImageBitmap(bmpPreview)
                        tvCameraStatus.text = "Saved directly as ${out3p.name}
${Native3P.formatBytes(origSize)} -> ${Native3P.formatBytes(compSize)} (${Native3P.formatBytes(saved)} saved) • Zero uncompressed copy left!"
                    }
                } else {
                    runOnUiThread { tvCameraStatus.text = "Compression failed (code $rc)." }
                }
            } catch (e: Exception) {
                rawFile.delete()
                runOnUiThread { tvCameraStatus.text = "Camera error: ${e.message}" }
            }
        }
    }

    // =========================================================================
    // TAB 4: LIBRARY (INDEXED .3p MEDIA FINGERPRINTS FOR PLAYER)
    // =========================================================================
    private fun setupLibrary() {
        libraryAdapter = LibraryAdapter { fp ->
            openInPlayer(fp.path)
        }
        rvLibrary.layoutManager = LinearLayoutManager(this)
        rvLibrary.adapter = libraryAdapter

        btnScanLibrary.setOnClickListener {
            tvLibrarySummary.text = "Scanning storage for .3p audio, video & photo fingerprints..."
            executor.execute {
                val root = if (hasAllFilesAccess()) Environment.getExternalStorageDirectory() else (getExternalFilesDir(null) ?: filesDir)
                store.scanFolderFor3P(root)
                runOnUiThread { refreshLibrary() }
            }
        }
    }

    private fun refreshLibrary() {
        val list = store.loadFingerprints()
        libraryAdapter.submitList(list)
        tvLibrarySummary.text = "${list.size} indexed .3p media file${if (list.size == 1) "" else "s"} • Tap any item to stream directly in Player"
    }
}
