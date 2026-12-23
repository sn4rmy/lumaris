// This file is part of the FidelityFX SDK.
//
// Copyright (C) 2024 Advanced Micro Devices, Inc.
// 
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files(the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and /or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions :
//
// The above copyright notice and this permission notice shall be included in
// all copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
// THE SOFTWARE.

#ifndef FFX_FSR3UPSCALER_OPTION_REPROJECT_USE_LANCZOS_TYPE
#define FFX_FSR3UPSCALER_OPTION_REPROJECT_USE_LANCZOS_TYPE 0 // Reference
#endif

FfxFloat32x4 WrapHistory(FfxInt32x2 iPxSample)
{
    return LoadHistory(iPxSample);
}

DeclareCustomFetchBicubicSamples(FetchHistorySamples, WrapHistory)
DeclareCustomTextureSample(HistorySample, FFX_FSR3UPSCALER_GET_LANCZOS_SAMPLER1D(FFX_FSR3UPSCALER_OPTION_REPROJECT_USE_LANCZOS_TYPE), FetchHistorySamples)

#if FFX_HALF
FFX_MIN16_F4 WrapHistory16(FfxInt32x2 iPxSample)
{
    return FFX_MIN16_F4(LoadHistory(iPxSample));
}

DeclareCustomFetchBicubicSamplesMin16(FetchHistorySamples16, WrapHistory16)
DeclareCustomTextureSampleMin16(HistorySample16, FFX_FSR3UPSCALER_GET_LANCZOS_SAMPLER1D(FFX_FSR3UPSCALER_OPTION_REPROJECT_USE_LANCZOS_TYPE), FetchHistorySamples16)
#endif

// Lumaris: AMD's filter in 8 reads instead of 16. The curve is Catmull-Rom, all but the same as Lanczos. Each arm of the cross takes its two
// middle texels with one filtered read, and the four corners, which weigh next to nothing, are left out.
FfxFloat32x4 HistorySampleCross(FfxFloat32x2 fUv, FfxInt32x2 iSize)
{
    const FfxFloat32x2 fTexel = 1.0f / FfxFloat32x2(iSize);
    const FfxFloat32x2 fPx = fUv * FfxFloat32x2(iSize) - 0.5f;
    const FfxFloat32x2 f = ffxFract(fPx);
    const FfxFloat32x2 fBase = (floor(fPx) + 0.5f) * fTexel;
    const FfxFloat32x2 w0 = f * (-0.5f + f * (1.0f - 0.5f * f));
    const FfxFloat32x2 w2 = f * (0.5f + f * (2.0f - 1.5f * f));
    const FfxFloat32x2 w3 = f * f * (-0.5f + 0.5f * f);
    const FfxFloat32x2 fMiddle = 1.0f - w0 - w3;
    const FfxFloat32x2 t = w2 / fMiddle;
    const FfxFloat32x2 fUvMiddle = fBase + t * fTexel;

    const FfxFloat32x4 c00 = textureLod(sampler2D(r_internal_upscaled_color, s_PointClamp), fBase, 0.0);
    const FfxFloat32x4 c10 = textureLodOffset(sampler2D(r_internal_upscaled_color, s_PointClamp), fBase, 0.0, ivec2(1, 0));
    const FfxFloat32x4 c01 = textureLodOffset(sampler2D(r_internal_upscaled_color, s_PointClamp), fBase, 0.0, ivec2(0, 1));
    const FfxFloat32x4 c11 = textureLodOffset(sampler2D(r_internal_upscaled_color, s_PointClamp), fBase, 0.0, ivec2(1, 1));

    FfxFloat32x4 fSum = mix(mix(c00, c10, t.x), mix(c01, c11, t.x), t.y) * (fMiddle.x * fMiddle.y);
    fSum += SampleHistory(FfxFloat32x2(fUvMiddle.x, fBase.y - fTexel.y)) * (fMiddle.x * w0.y);
    fSum += SampleHistory(FfxFloat32x2(fUvMiddle.x, fBase.y + 2.0f * fTexel.y)) * (fMiddle.x * w3.y);
    fSum += SampleHistory(FfxFloat32x2(fBase.x - fTexel.x, fUvMiddle.y)) * (fMiddle.y * w0.x);
    fSum += SampleHistory(FfxFloat32x2(fBase.x + 2.0f * fTexel.x, fUvMiddle.y)) * (fMiddle.y * w3.x);
    fSum /= fMiddle.x * (fMiddle.y + w0.y + w3.y) + fMiddle.y * (w0.x + w3.x);

    return clamp(fSum, min(min(c00, c10), min(c01, c11)), max(max(c00, c10), max(c01, c11)));
}

FfxFloat32x2 GetMotionVector(FfxInt32x2 iPxHrPos, FfxFloat32x2 fHrUv)
{
#if FFX_FSR3UPSCALER_OPTION_LOW_RESOLUTION_MOTION_VECTORS
    const FfxFloat32x2 fDilatedMotionVector = LoadDilatedMotionVector(FFX_MIN16_I2(fHrUv * RenderSize()));
#else
    const FfxFloat32x2 fDilatedMotionVector = LoadInputMotionVector(iPxHrPos);
#endif

    return fDilatedMotionVector;
}

void ComputeReprojectedUVs(FFX_PARAMETER_INOUT AccumulationPassCommonParams params)
{
    params.fReprojectedHrUv = params.fHrUv + params.fMotionVector;

    params.bIsExistingSample = IsUvInside(params.fReprojectedHrUv);
}

void ReprojectHistoryColor(const AccumulationPassCommonParams params, FFX_PARAMETER_INOUT AccumulationPassData data)

{
    const FfxFloat32x4 fReprojectedHistory = HistorySampleCross(params.fReprojectedHrUv, PreviousFrameUpscaleSize()); // Lumaris: was HistorySample

    data.fHistoryColor = fReprojectedHistory.rgb;
    data.fHistoryColor *= DeltaPreExposure();
    data.fHistoryColor *= Exposure();

    data.fHistoryColor = RGBToYCoCg(data.fHistoryColor);

    data.fLock = fReprojectedHistory.w;
}
