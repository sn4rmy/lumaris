# FidelityFX Super Resolution 3.1

Shaders of the FSR 3.1 upscaler from AMD's [FidelityFX SDK](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK) 1.1.4, under the MIT license
(`META-INF/licenses/fidelityfx/LICENSE.txt`). Lumaris compiles and runs them itself, see `Fsr.java`.

Taken from `sdk/include/FidelityFX/gpu` and `sdk/src/backends/vk/shaders/fsr3upscaler`, only the files the eight passes need. What is different, all in
`ffx_fsr3upscaler_callbacks_glsl.h` and marked with "Lumaris" there:

- the samplers are at bindings 30 and 31 instead of 1000 and 1001;
- the image of the luma history is declared `rgba16f`, which is its format, instead of `rgba8`;
- the output image is declared with the format of the pack's resource, so that the GPU does not have to write images without a format.

`ffx_core_cpu.h`, `ffx_core_hlsl.h` and `ffx_core_gpu_common_half.h` are left out: nothing here uses them.
