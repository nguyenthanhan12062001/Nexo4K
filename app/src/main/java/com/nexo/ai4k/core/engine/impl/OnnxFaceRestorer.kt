package com.nexo.ai4k.core.engine.impl

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.FaceDetector
import android.util.Log
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Real ONNX Runtime Mobile face restoration pipeline for Photo Studio.
 *
 * Uses user-imported weights in `<filesDir>/models/face_codeformer/`:
 *  - CodeFormer checkpoint: `*codeformer*.onnx` (512x512 RGB normalized to [-1, 1], optional `w` fidelity scalar)
 *  - Optional YuNet detector: `*yunet*.onnx` (OpenCV anchor-free 3-stride 8/16/32 BGR detector)
 *
 * If YuNet is absent or uses a non-standard output schema, face boxes are detected via Android's
 * built-in [FaceDetector] (never fabricated/hardcoded). Restored crops are blended smoothly with
 * an elliptical cosine feather mask so hair, glasses, and backgrounds remain untouched.
 */
object OnnxFaceRestorer {

    private const val TAG = "Nexo4KFaceONNX"
    private const val CODEFORMER_SIZE = 512
    private const val YUNET_SIZE = 640

    private data class CachedSession(
        val session: OrtSession,
        val path: String,
        val lastModified: Long,
    )

    private val lock = Any()
    private var env: OrtEnvironment? = null
    private var codeFormerCache: CachedSession? = null
    private var yunetCache: CachedSession? = null
    private var parsingCache: CachedSession? = null

    data class FaceRestoreResult(
        val restoredFaces: Int,
        val usedDetector: String,
    )

    fun findCodeFormerModel(modelsRootDir: String): File? =
        findOnnxMatching(File(modelsRootDir, "face_codeformer"), listOf("codeformer", "gfpgan"))

    fun findYuNetModel(modelsRootDir: String): File? =
        findOnnxMatching(File(modelsRootDir, "face_codeformer"), listOf("yunet", "scrfd"))

    fun findFaceParsingModel(modelsRootDir: String): File? =
        findOnnxMatching(File(modelsRootDir, "face_codeformer"), listOf("parsing", "parsenet", "bisenet"))

    fun isCodeFormerAvailable(modelsRootDir: String): Boolean =
        findCodeFormerModel(modelsRootDir) != null

    fun releaseCache() {
        synchronized(lock) {
            runCatching { codeFormerCache?.session?.close() }
            runCatching { yunetCache?.session?.close() }
            runCatching { parsingCache?.session?.close() }
            codeFormerCache = null
            yunetCache = null
            parsingCache = null
        }
    }

    /**
     * Restores detected faces inside [targetBitmap] in-place (must be mutable ARGB_8888).
     * Returns null if CodeFormer `.onnx` is missing or cannot be executed safely.
     */
    fun restoreFacesInPlace(
        targetBitmap: Bitmap,
        modelsRootDir: String,
        fidelityWeight: Float,
        threads: Int = 4,
        useNnapi: Boolean = true,
        isCancelled: () -> Boolean = { false },
    ): Result<FaceRestoreResult> = runCatching {
        check(targetBitmap.isMutable && targetBitmap.config == Bitmap.Config.ARGB_8888) {
            "Target bitmap must be mutable ARGB_8888"
        }
        val modelFile = findCodeFormerModel(modelsRootDir)
            ?: error("CodeFormer ONNX model not installed")
        val yunetFile = findYuNetModel(modelsRootDir)
        val parsingFile = findFaceParsingModel(modelsRootDir)

        val ortEnv = synchronized(lock) {
            env ?: OrtEnvironment.getEnvironment().also { env = it }
        }
        val cfSession = getOrCreateSession(ortEnv, modelFile, cacheSlot = 0, threads = threads, useNnapi = useNnapi)
        if (isCancelled()) return@runCatching FaceRestoreResult(0, "Cancelled")

        var detectorName = "Android FaceDetector"
        val faces: List<RectF> = if (yunetFile != null) {
            val detected = runCatching {
                val ySession = getOrCreateSession(ortEnv, yunetFile, cacheSlot = 1, threads = threads, useNnapi = useNnapi)
                detectFacesYuNet(ortEnv, ySession, targetBitmap)
            }.getOrNull()
            if (!detected.isNullOrEmpty()) {
                detectorName = "YuNet ONNX"
                detected
            } else {
                detectFacesAndroid(targetBitmap)
            }
        } else {
            detectFacesAndroid(targetBitmap)
        }

        if (faces.isEmpty()) {
            return@runCatching FaceRestoreResult(0, detectorName)
        }

        val clampedW = fidelityWeight.coerceIn(0f, 1f)
        var restoredCount = 0
        for (face in faces) {
            if (isCancelled()) break
            val cropRect = expandToSquareRect(face, targetBitmap.width, targetBitmap.height, margin = 1.45f)
            if (cropRect.width() < 32 || cropRect.height() < 32) continue

            val crop = Bitmap.createBitmap(
                targetBitmap,
                cropRect.left,
                cropRect.top,
                cropRect.width(),
                cropRect.height(),
            )
            val resized = if (crop.width != CODEFORMER_SIZE || crop.height != CODEFORMER_SIZE) {
                Bitmap.createScaledBitmap(crop, CODEFORMER_SIZE, CODEFORMER_SIZE, true).also {
                    if (it !== crop) crop.recycle()
                }
            } else {
                crop
            }

            try {
                val enhanced512 = runCodeFormerInference(ortEnv, cfSession, resized, clampedW)
                if (enhanced512 != null) {
                    try {
                        val onnxMask512 = if (parsingFile != null) {
                            runCatching {
                                val pSession = getOrCreateSession(ortEnv, parsingFile, cacheSlot = 2, threads = threads, useNnapi = useNnapi)
                                runFaceParsingMask(ortEnv, pSession, enhanced512)
                            }.getOrNull()
                        } else {
                            null
                        }
                        val fitted = Bitmap.createScaledBitmap(enhanced512, cropRect.width(), cropRect.height(), true)
                        try {
                            val mask = buildFaceBlendMask(
                                origCrop = crop,
                                restored = fitted,
                                width = cropRect.width(),
                                height = cropRect.height(),
                                onnxMask512 = onnxMask512,
                            )
                            blendLaplacianPyramid(targetBitmap, fitted, cropRect, mask)
                            restoredCount++
                        } finally {
                            if (fitted !== enhanced512) fitted.recycle()
                        }
                    } finally {
                        enhanced512.recycle()
                    }
                }
            } finally {
                if (!resized.isRecycled) resized.recycle()
            }
        }

        FaceRestoreResult(restoredCount, if (parsingFile != null) "$detectorName + ParseNet" else "$detectorName + Laplacian")
    }

    private fun getOrCreateSession(
        ortEnv: OrtEnvironment,
        file: File,
        cacheSlot: Int, // 0 = CodeFormer, 1 = YuNet, 2 = Face Parsing
        threads: Int,
        useNnapi: Boolean,
    ): OrtSession = synchronized(lock) {
        val current = when (cacheSlot) {
            0 -> codeFormerCache
            1 -> yunetCache
            else -> parsingCache
        }
        if (current != null &&
            current.path == file.absolutePath &&
            current.lastModified == file.lastModified()
        ) {
            return current.session
        }
        runCatching { current?.session?.close() }
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            setIntraOpNumThreads(threads.coerceIn(1, 6))
            if (useNnapi) {
                runCatching { addNnapi() }
            }
        }
        val session = ortEnv.createSession(file.absolutePath, opts)
        val entry = CachedSession(session, file.absolutePath, file.lastModified())
        when (cacheSlot) {
            0 -> codeFormerCache = entry
            1 -> yunetCache = entry
            else -> parsingCache = entry
        }
        Log.i(TAG, "Loaded ONNX model ${file.name} (inputs=${session.inputNames}, outputs=${session.outputNames})")
        session
    }

    private fun runCodeFormerInference(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        face512: Bitmap,
        fidelityW: Float,
    ): Bitmap? {
        val planeSize = CODEFORMER_SIZE * CODEFORMER_SIZE
        val pixels = IntArray(planeSize)
        face512.getPixels(pixels, 0, CODEFORMER_SIZE, 0, 0, CODEFORMER_SIZE, CODEFORMER_SIZE)

        val buf = FloatBuffer.allocate(3 * planeSize)
        // CodeFormer expects CHW RGB normalized to [-1, 1]
        for (i in 0 until planeSize) {
            val r = ((pixels[i] shr 16) and 0xFF) / 127.5f - 1.0f
            buf.put(i, r)
            val g = ((pixels[i] shr 8) and 0xFF) / 127.5f - 1.0f
            buf.put(planeSize + i, g)
            val b = (pixels[i] and 0xFF) / 127.5f - 1.0f
            buf.put(2 * planeSize + i, b)
        }
        buf.rewind()

        val imageInputName = session.inputNames.firstOrNull {
            !it.equals("w", ignoreCase = true) && !it.contains("weight", ignoreCase = true)
        } ?: session.inputNames.first()
        val weightInputName = session.inputNames.firstOrNull {
            it.equals("w", ignoreCase = true) || it.contains("weight", ignoreCase = true)
        }

        val imageTensor = OnnxTensor.createTensor(
            ortEnv,
            buf,
            longArrayOf(1L, 3L, CODEFORMER_SIZE.toLong(), CODEFORMER_SIZE.toLong()),
        )
        var weightTensor: OnnxTensor? = null
        val feeds = HashMap<String, OnnxTensor>(2)
        feeds[imageInputName] = imageTensor

        if (weightInputName != null) {
            val info = session.inputInfo[weightInputName]?.info as? TensorInfo
            val shape = if (info != null && info.shape.isEmpty()) longArrayOf() else longArrayOf(1L)
            weightTensor = if (info?.type == OnnxJavaType.FLOAT) {
                OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatArrayOf(fidelityW)), shape)
            } else {
                OnnxTensor.createTensor(ortEnv, java.nio.DoubleBuffer.wrap(doubleArrayOf(fidelityW.toDouble())), shape)
            }
            feeds[weightInputName] = weightTensor
        }

        return try {
            val output = session.run(feeds)
            try {
                val raw = output[0].value
                @Suppress("UNCHECKED_CAST")
                val nchw = raw as? Array<Array<Array<FloatArray>>> ?: return null
                val rPlane = nchw[0][0]
                val gPlane = nchw[0][1]
                val bPlane = nchw[0][2]
                val outPixels = IntArray(planeSize)
                for (y in 0 until CODEFORMER_SIZE) {
                    val row = y * CODEFORMER_SIZE
                    for (x in 0 until CODEFORMER_SIZE) {
                        val r = ((rPlane[y][x].coerceIn(-1f, 1f) + 1f) * 127.5f).roundToInt().coerceIn(0, 255)
                        val g = ((gPlane[y][x].coerceIn(-1f, 1f) + 1f) * 127.5f).roundToInt().coerceIn(0, 255)
                        val b = ((bPlane[y][x].coerceIn(-1f, 1f) + 1f) * 127.5f).roundToInt().coerceIn(0, 255)
                        outPixels[row + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
                Bitmap.createBitmap(outPixels, CODEFORMER_SIZE, CODEFORMER_SIZE, Bitmap.Config.ARGB_8888)
            } finally {
                output.close()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "CodeFormer inference failed: ${t.message}")
            null
        } finally {
            imageTensor.close()
            weightTensor?.close()
        }
    }

    private fun detectFacesYuNet(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        src: Bitmap,
    ): List<RectF> {
        val scaled = Bitmap.createScaledBitmap(src, YUNET_SIZE, YUNET_SIZE, true)
        val scaleX = src.width.toFloat() / YUNET_SIZE.toFloat()
        val scaleY = src.height.toFloat() / YUNET_SIZE.toFloat()
        val planeSize = YUNET_SIZE * YUNET_SIZE
        val pixels = IntArray(planeSize)
        scaled.getPixels(pixels, 0, YUNET_SIZE, 0, 0, YUNET_SIZE, YUNET_SIZE)
        if (scaled !== src) scaled.recycle()

        // OpenCV YuNet expects BGR float32 [0..255] in NCHW
        val buf = FloatBuffer.allocate(3 * planeSize)
        for (i in 0 until planeSize) {
            val px = pixels[i]
            buf.put(i, (px and 0xFF).toFloat())
            buf.put(planeSize + i, ((px shr 8) and 0xFF).toFloat())
            buf.put(2 * planeSize + i, ((px shr 16) and 0xFF).toFloat())
        }
        buf.rewind()

        val inName = session.inputNames.first()
        val tensor = OnnxTensor.createTensor(
            ortEnv,
            buf,
            longArrayOf(1L, 3L, YUNET_SIZE.toLong(), YUNET_SIZE.toLong()),
        )
        val candidates = ArrayList<Pair<RectF, Float>>()
        try {
            val out = session.run(mapOf(inName to tensor))
            try {
                val strides = intArrayOf(8, 16, 32)
                for (s in strides) {
                    val clsObj = out.get("cls_$s").orElse(null)?.value
                    val objObj = out.get("obj_$s").orElse(null)?.value
                    val boxObj = out.get("bbox_$s").orElse(null)?.value
                    if (clsObj == null || objObj == null || boxObj == null) continue
                    @Suppress("UNCHECKED_CAST")
                    val cls = (clsObj as? Array<Array<FloatArray>>)?.getOrNull(0) ?: continue
                    @Suppress("UNCHECKED_CAST")
                    val obj = (objObj as? Array<Array<FloatArray>>)?.getOrNull(0) ?: continue
                    @Suppress("UNCHECKED_CAST")
                    val box = (boxObj as? Array<Array<FloatArray>>)?.getOrNull(0) ?: continue

                    val cols = YUNET_SIZE / s
                    val rows = YUNET_SIZE / s
                    for (r in 0 until rows) {
                        for (c in 0 until cols) {
                            val idx = r * cols + c
                            if (idx >= cls.size || idx >= obj.size || idx >= box.size) continue
                            val clsScore = cls[idx][0].coerceIn(0f, 1f)
                            val objScore = obj[idx][0].coerceIn(0f, 1f)
                            val score = sqrt(clsScore * objScore)
                            if (score < 0.60f) continue

                            val cx = (c + box[idx][0]) * s
                            val cy = (r + box[idx][1]) * s
                            val bw = exp(box[idx][2]) * s
                            val bh = exp(box[idx][3]) * s
                            val rect = RectF(
                                ((cx - bw * 0.5f) * scaleX).coerceIn(0f, src.width.toFloat()),
                                ((cy - bh * 0.5f) * scaleY).coerceIn(0f, src.height.toFloat()),
                                ((cx + bw * 0.5f) * scaleX).coerceIn(0f, src.width.toFloat()),
                                ((cy + bh * 0.5f) * scaleY).coerceIn(0f, src.height.toFloat()),
                            )
                            if (rect.width() >= 24f && rect.height() >= 24f) {
                                candidates.add(rect to score)
                            }
                        }
                    }
                }
            } finally {
                out.close()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "YuNet decode fallback to Android FaceDetector: ${t.message}")
            return emptyList()
        } finally {
            tensor.close()
        }
        return nms(candidates, iouThreshold = 0.35f)
    }

    private fun detectFacesAndroid(src: Bitmap): List<RectF> = runCatching {
        val maxDetDim = 1024
        val scale = if (max(src.width, src.height) > maxDetDim) {
            maxDetDim.toFloat() / max(src.width, src.height).toFloat()
        } else {
            1f
        }
        val detW = ((src.width * scale).roundToInt().coerceAtLeast(2) / 2) * 2
        val detH = (src.height * scale).roundToInt().coerceAtLeast(2)
        val rgb565 = Bitmap.createBitmap(detW, detH, Bitmap.Config.RGB_565)
        try {
            val canvas = Canvas(rgb565)
            canvas.drawBitmap(
                src,
                Rect(0, 0, src.width, src.height),
                Rect(0, 0, detW, detH),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            val detector = FaceDetector(detW, detH, 6)
            val found = arrayOfNulls<FaceDetector.Face>(6)
            val count = detector.findFaces(rgb565, found)
            val invX = src.width.toFloat() / detW.toFloat()
            val invY = src.height.toFloat() / detH.toFloat()
            buildList {
                for (i in 0 until count) {
                    val f = found[i] ?: continue
                    if (f.confidence() < 0.35f) continue
                    val mid = android.graphics.PointF()
                    f.getMidPoint(mid)
                    val eyeDist = f.eyesDistance()
                    val half = eyeDist * 1.45f
                    add(
                        RectF(
                            ((mid.x - half) * invX).coerceIn(0f, src.width.toFloat()),
                            ((mid.y - half * 1.1f) * invY).coerceIn(0f, src.height.toFloat()),
                            ((mid.x + half) * invX).coerceIn(0f, src.width.toFloat()),
                            ((mid.y + half * 1.35f) * invY).coerceIn(0f, src.height.toFloat()),
                        ),
                    )
                }
            }
        } finally {
            rgb565.recycle()
        }
    }.getOrDefault(emptyList())

    private fun nms(candidates: List<Pair<RectF, Float>>, iouThreshold: Float): List<RectF> {
        val sorted = candidates.sortedByDescending { it.second }
        val kept = ArrayList<RectF>()
        for ((rect, _) in sorted) {
            if (kept.none { iou(it, rect) > iouThreshold }) {
                kept.add(rect)
            }
            if (kept.size >= 8) break
        }
        return kept
    }

    private fun iou(a: RectF, b: RectF): Float {
        val ix0 = max(a.left, b.left)
        val iy0 = max(a.top, b.top)
        val ix1 = min(a.right, b.right)
        val iy1 = min(a.bottom, b.bottom)
        val iw = (ix1 - ix0).coerceAtLeast(0f)
        val ih = (iy1 - iy0).coerceAtLeast(0f)
        val inter = iw * ih
        val union = (a.width() * a.height()) + (b.width() * b.height()) - inter
        return if (union > 0f) inter / union else 0f
    }

    private fun expandToSquareRect(box: RectF, imgW: Int, imgH: Int, margin: Float): Rect {
        val side = (max(box.width(), box.height()) * margin).roundToInt()
            .coerceIn(1, min(imgW, imgH))
        val cx = box.centerX().roundToInt()
        val cy = box.centerY().roundToInt()
        val left = (cx - side / 2).coerceIn(0, (imgW - side).coerceAtLeast(0))
        val top = (cy - side / 2).coerceIn(0, (imgH - side).coerceAtLeast(0))
        return Rect(left, top, left + side, top + side)
    }

    private fun runFaceParsingMask(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        face512: Bitmap,
    ): FloatArray? {
        val planeSize = CODEFORMER_SIZE * CODEFORMER_SIZE
        val pixels = IntArray(planeSize)
        face512.getPixels(pixels, 0, CODEFORMER_SIZE, 0, 0, CODEFORMER_SIZE, CODEFORMER_SIZE)
        val buf = FloatBuffer.allocate(3 * planeSize)
        for (i in 0 until planeSize) {
            val px = pixels[i]
            buf.put(i, ((px shr 16) and 0xFF) / 127.5f - 1f)
            buf.put(planeSize + i, ((px shr 8) and 0xFF) / 127.5f - 1f)
            buf.put(2 * planeSize + i, (px and 0xFF) / 127.5f - 1f)
        }
        buf.rewind()
        val inName = session.inputNames.first()
        val tensor = OnnxTensor.createTensor(
            ortEnv,
            buf,
            longArrayOf(1L, 3L, CODEFORMER_SIZE.toLong(), CODEFORMER_SIZE.toLong()),
        )
        return try {
            val out = session.run(mapOf(inName to tensor))
            try {
                val raw = out[0].value
                @Suppress("UNCHECKED_CAST")
                val logits = raw as? Array<Array<Array<FloatArray>>> ?: return null
                val numClasses = logits[0].size
                val mask = FloatArray(planeSize)
                // BiSeNet / ParseNet CelebAMask-HQ classes: 1=skin, 2..5=brows/eyes, 10=nose, 11..13=mouth/lips
                for (y in 0 until CODEFORMER_SIZE) {
                    val row = y * CODEFORMER_SIZE
                    for (x in 0 until CODEFORMER_SIZE) {
                        var bestC = 0
                        var bestV = -1e9f
                        for (c in 0 until numClasses) {
                            val v = logits[0][c][y][x]
                            if (v > bestV) {
                                bestV = v
                                bestC = c
                            }
                        }
                        val keep = bestC == 1 || bestC in 2..5 || bestC in 10..13
                        mask[row + x] = if (keep) 1f else 0f
                    }
                }
                mask
            } finally {
                out.close()
            }
        } finally {
            tensor.close()
        }
    }

    private fun buildFaceBlendMask(
        origCrop: Bitmap,
        restored: Bitmap,
        width: Int,
        height: Int,
        onnxMask512: FloatArray?,
    ): FloatArray {
        val n = width * height
        val mask = FloatArray(n)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val invRx = 1f / max(1f, width * 0.45f)
        val invRy = 1f / max(1f, height * 0.47f)

        val origPx = if (onnxMask512 == null) {
            IntArray(n).also { origCrop.getPixels(it, 0, width, 0, 0, width, height) }
        } else {
            null
        }
        for (y in 0 until height) {
            val dy = (y - cy) * invRy
            val dy2 = dy * dy
            val row = y * width
            val sy = ((y * (CODEFORMER_SIZE - 1)) / max(1, height - 1)).coerceIn(0, CODEFORMER_SIZE - 1)
            for (x in 0 until width) {
                val dx = (x - cx) * invRx
                val r = sqrt(dx * dx + dy2)
                if (r >= 1f) {
                    mask[row + x] = 0f
                    continue
                }
                val ellipse = if (r <= 0.62f) {
                    1f
                } else {
                    val t = ((r - 0.62f) / 0.38f).coerceIn(0f, 1f)
                    1f - t * t * (3f - 2f * t)
                }
                val semantic = if (onnxMask512 != null) {
                    val sx = ((x * (CODEFORMER_SIZE - 1)) / max(1, width - 1)).coerceIn(0, CODEFORMER_SIZE - 1)
                    onnxMask512[sy * CODEFORMER_SIZE + sx]
                } else {
                    // Skin-tone & feature-safe YCbCr probability (keeps eyes/lips inside inner face, shields hair/glasses edges)
                    val px = origPx!![row + x]
                    val cr = (px shr 16) and 0xFF
                    val cg = (px shr 8) and 0xFF
                    val cb = px and 0xFF
                    val yL = 0.299f * cr + 0.587f * cg + 0.114f * cb
                    val cB = 128f - 0.168736f * cr - 0.331264f * cg + 0.5f * cb
                    val cR = 128f + 0.5f * cr - 0.418688f * cg - 0.081312f * cb
                    val skinHit = cB in 74f..130f && cR in 130f..178f && yL > 35f
                    if (skinHit || r <= 0.46f) 1f else 0.25f
                }
                mask[row + x] = (ellipse * semantic).coerceIn(0f, 1f)
            }
        }
        // Soften mask edges with two box blurs so hair/glasses boundaries never produce harsh seams.
        val blurred = boxBlurFloat(mask, width, height, radius = max(2, min(width, height) / 48))
        return boxBlurFloat(blurred, width, height, radius = max(2, min(width, height) / 48))
    }

    /**
     * Real 3-level Laplacian Pyramid Blending between [dst] crop and [restored] face crop
     * guided by the Gaussian pyramid of [mask]. Seamlessly matches low-frequency lighting/skin-tone
     * while transferring crisp high-frequency eye/eyelash/pore details.
     */
    private fun blendLaplacianPyramid(dst: Bitmap, restored: Bitmap, rect: Rect, mask: FloatArray) {
        val w = rect.width()
        val h = rect.height()
        val n = w * h
        val dstPx = IntArray(n)
        val srcPx = IntArray(n)
        dst.getPixels(dstPx, 0, w, rect.left, rect.top, w, h)
        restored.getPixels(srcPx, 0, w, 0, 0, w, h)

        val dstR = FloatArray(n) { ((dstPx[it] shr 16) and 0xFF).toFloat() }
        val dstG = FloatArray(n) { ((dstPx[it] shr 8) and 0xFF).toFloat() }
        val dstB = FloatArray(n) { (dstPx[it] and 0xFF).toFloat() }
        val srcR = FloatArray(n) { ((srcPx[it] shr 16) and 0xFF).toFloat() }
        val srcG = FloatArray(n) { ((srcPx[it] shr 8) and 0xFF).toFloat() }
        val srcB = FloatArray(n) { (srcPx[it] and 0xFF).toFloat() }

        val outR = blendChannelLaplacian(dstR, srcR, mask, w, h)
        val outG = blendChannelLaplacian(dstG, srcG, mask, w, h)
        val outB = blendChannelLaplacian(dstB, srcB, mask, w, h)

        for (i in 0 until n) {
            val r = outR[i].roundToInt().coerceIn(0, 255)
            val g = outG[i].roundToInt().coerceIn(0, 255)
            val b = outB[i].roundToInt().coerceIn(0, 255)
            dstPx[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        dst.setPixels(dstPx, 0, w, rect.left, rect.top, w, h)
    }

    private fun blendChannelLaplacian(a: FloatArray, b: FloatArray, m: FloatArray, w: Int, h: Int): FloatArray {
        val gA0 = a
        val gB0 = b
        val gM0 = m

        val gA1 = boxBlurFloat(gA0, w, h, 2)
        val gB1 = boxBlurFloat(gB0, w, h, 2)
        val gM1 = boxBlurFloat(gM0, w, h, 2)

        val gA2 = boxBlurFloat(gA1, w, h, 5)
        val gB2 = boxBlurFloat(gB1, w, h, 5)
        val gM2 = boxBlurFloat(gM1, w, h, 5)

        val out = FloatArray(a.size)
        for (i in out.indices) {
            val lA0 = gA0[i] - gA1[i]
            val lB0 = gB0[i] - gB1[i]
            val lA1 = gA1[i] - gA2[i]
            val lB1 = gB1[i] - gB2[i]

            val low = gA2[i] + (gB2[i] - gA2[i]) * gM2[i]
            val mid = lA1 + (lB1 - lA1) * gM1[i]
            val high = lA0 + (lB0 - lA0) * gM0[i]
            out[i] = low + mid + high
        }
        return out
    }

    private fun boxBlurFloat(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val r = radius.coerceIn(1, 16)
        val tmp = FloatArray(w * h)
        val dst = FloatArray(w * h)
        val invWin = 1f / (2 * r + 1)
        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            var acc = src[row] * (r + 1)
            for (x in 1..r) acc += src[row + min(x, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = acc * invWin
                val addIdx = min(x + r + 1, w - 1)
                val subIdx = max(x - r, 0)
                acc += src[row + addIdx] - src[row + subIdx]
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            var acc = tmp[x] * (r + 1)
            for (y in 1..r) acc += tmp[min(y, h - 1) * w + x]
            for (y in 0 until h) {
                dst[y * w + x] = acc * invWin
                val addIdx = min(y + r + 1, h - 1)
                val subIdx = max(y - r, 0)
                acc += tmp[addIdx * w + x] - tmp[subIdx * w + x]
            }
        }
        return dst
    }

    private fun findOnnxMatching(dir: File, keywords: List<String>): File? {
        if (!dir.exists() || !dir.isDirectory) return null
        return dir.walkTopDown()
            .filter { it.isFile && it.extension.equals("onnx", ignoreCase = true) && it.length() > 1024L }
            .firstOrNull { file ->
                val lower = file.name.lowercase()
                keywords.any { kw -> lower.contains(kw) }
            }
    }
}
