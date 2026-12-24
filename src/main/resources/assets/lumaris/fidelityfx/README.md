# FidelityFX Super Resolution 3.1

Shaders of the FSR 3.1 upscaler from AMD's [FidelityFX SDK](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK) 1.1.4, under the MIT license
(`META-INF/licenses/fidelityfx/LICENSE.txt`). Lumaris compiles and runs them itself, see `Fsr.java`.

Taken from `sdk/include/FidelityFX/gpu` and `sdk/src/backends/vk/shaders/fsr3upscaler`, only the files the eight passes need. What is different is marked
with "Lumaris" in the files. In `ffx_fsr3upscaler_callbacks_glsl.h`:

- the samplers are at bindings 30 and 31 instead of 1000 and 1001;
- the image of the luma history is declared `rgba16f`, which is its format, instead of `rgba8`;
- the depth is read from two images, the world's and the hand's (also one more binding in `ffx_fsr3upscaler_prepare_inputs_pass.glsl`);
- the output image is declared with the format of the pack's resource, so that the GPU does not have to write images without a format.

To make the accumulate pass, the dearest one, take a little more than half of its time:

- `ffx_fsr3upscaler_reproject.h`: the history is filtered with 8 reads instead of 16;
- `ffx_fsr3upscaler_upsample.h`: `ComputeUpsampledColorAndWeight` looks at the 6 input pixels that count instead of 9, without loops.

`ffx_core_cpu.h`, `ffx_core_hlsl.h` and `ffx_core_gpu_common_half.h` are left out: nothing here uses them.
