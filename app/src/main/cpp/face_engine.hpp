#pragma once

#include <cstdint>
#include <string>

#include "photo_types.hpp"

namespace nexo {

/**
 * Portrait skin-safe detail refinement using OkLab skin-tone detection & edge-preserving
 * blending scaled by codeFormerWeight.
 *
 * When CodeFormer + YuNet ONNX weights are installed in filesDir/models/face_codeformer/,
 * this module reports weights presence honestly without faking neural inference; full ONNX
 * neural execution attaches here once onnxruntime-android is enabled.
 */
ErrorCode applyPortraitSkinSafeEnhancement(
    ImageBuffer& img,
    float codeFormerWeight,
    const CancelCheck& isCancelled);

bool isFaceOnnxRuntimeCompiled() noexcept;

}  // namespace nexo
