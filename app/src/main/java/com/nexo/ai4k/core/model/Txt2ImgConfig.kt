package com.nexo.ai4k.core.model

enum class SdSampler(val nativeId: Int) {
    EULER_A(0),
    DPM_PP_2M(1),
    LCM(2),
}

enum class SdAspectRatio(
    val width: Int,
    val height: Int,
    val label: String,
) {
    SQUARE_1_1(512, 512, "1:1"),
    PORTRAIT_4_5(512, 640, "4:5"),
    STORY_9_16(448, 768, "9:16"),
    LANDSCAPE_16_9(768, 448, "16:9"),
}

enum class CreateStylePreset(
    val promptSuffix: String,
    val negativeBoost: String,
    val recommendedClipSkip: Int,
    val recommendedContentType: ContentType,
) {
    PHOTOREALISTIC(
        promptSuffix = "photorealistic, ultra detailed, natural lighting, 85mm f/1.8, crisp texture, balanced colors",
        negativeBoost = "cartoon, anime, illustration, painting, plastic skin, deformed",
        recommendedClipSkip = 1,
        recommendedContentType = ContentType.AUTO,
    ),
    ANIME(
        promptSuffix = "masterpiece, best quality, clean lineart, vibrant cel shading, detailed eyes, anime illustration",
        negativeBoost = "3d render, photo, blurry, lowres, bad anatomy, extra fingers",
        recommendedClipSkip = 2,
        recommendedContentType = ContentType.ANIME,
    ),
    CONCEPT_ART(
        promptSuffix = "epic concept art, intricate environment detail, volumetric lighting, digital painting, artstation style",
        negativeBoost = "blurry, flat lighting, lowres, amateur, distorted",
        recommendedClipSkip = 1,
        recommendedContentType = ContentType.LANDSCAPE,
    ),
    STUDIO_PORTRAIT(
        promptSuffix = "studio portrait photography, softbox key light, natural skin texture, sharp eyes, shallow depth of field",
        negativeBoost = "deformed face, crossed eyes, plastic skin, extra fingers, bad hands, blurry",
        recommendedClipSkip = 1,
        recommendedContentType = ContentType.PORTRAIT,
    ),
    CINEMATIC(
        promptSuffix = "cinematic film still, anamorphic lens, dramatic lighting, rich shadows, atmospheric depth, color graded",
        negativeBoost = "overexposed, flat, cheap cgi, blurry, watermark, text",
        recommendedClipSkip = 1,
        recommendedContentType = ContentType.LANDSCAPE,
    ),
}

data class Txt2ImgConfig(
    val id: String = "default_create",
    val prompt: String = "",
    val negativePrompt: String = DEFAULT_NEGATIVE_PROMPT,
    val autoEnhancePrompt: Boolean = true,
    val stylePreset: CreateStylePreset = CreateStylePreset.PHOTOREALISTIC,
    val aspectRatio: SdAspectRatio = SdAspectRatio.SQUARE_1_1,
    val sampler: SdSampler = SdSampler.DPM_PP_2M,
    val steps: Int = 18,
    val cfgScale: Float = 7.0f,
    val clipSkip: Int = 1,
    val seed: Long = -1L,
    val lastSeedUsed: Long = -1L,
    val useLcmLora: Boolean = false,
    val lcmLoraWeight: Float = 1.0f,
    val useCustomVae: Boolean = true,
    val enableHiResFix: Boolean = false,
    val hiResDenoise: Float = 0.35f,
    val enableAutoUpscale4k: Boolean = true,
    val upscaleResolution: ExportResolution = ExportResolution.QHD_2K,
    val enableFaceRestore: Boolean = true,
    val resultUri: String? = null,
    val backendUsed: String = "",
    val updatedAt: Long = 0L,
) {
    companion object {
        const val DEFAULT_NEGATIVE_PROMPT =
            "lowres, blurry, bad anatomy, bad hands, extra fingers, missing fingers, watermark, text, logo, jpeg artifacts"
    }
}
