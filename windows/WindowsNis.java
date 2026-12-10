package mindustry.desktop;

import arc.Core;
import arc.graphics.Blending;
import arc.graphics.Gl;
import arc.graphics.Texture.TextureFilter;
import arc.graphics.g2d.Draw;
import arc.graphics.gl.FrameBuffer;
import arc.util.Buffers;
import arc.util.Log;
import com.sun.jna.Function;
import mindustry.core.Renderer;
import mindustry.graphics.LauncherMods;
import mindustry.graphics.Shaders;

import java.util.Arrays;

/** Runs the NVIDIA Image Scaling SDK's SDR compute kernels before the game UI is drawn. */
final class WindowsNis{
    private static final int computeShader = 0x91B9, rgba8 = 0x8058, rgba32f = 0x8814;
    private static final int writeOnly = 0x88B9, textureFetchBarrier = 0x0008, imageAccessBarrier = 0x0020;

    private final Function bindImage, dispatch, barrier;
    private final int maxSize = Gl.getInt(Gl.maxTextureSize);
    private Kernel sharpen, scale;
    private int scaleCoefficients, usmCoefficients;
    private FrameBuffer input, output;
    private boolean checkDispatch;

    private WindowsNis(Function bindImage, Function dispatch, Function barrier){
        this.bindImage = bindImage;
        this.dispatch = dispatch;
        this.barrier = barrier;
    }

    static WindowsNis create(){
        if(!Core.graphics.getGLVersion().atLeast(4, 3)) return null;
        WindowsNis nis = null;
        try{
            Function bind = WindowsFrameQueue.resolve("glBindImageTexture");
            Function dispatch = WindowsFrameQueue.resolve("glDispatchCompute");
            Function barrier = WindowsFrameQueue.resolve("glMemoryBarrier");
            if(bind == null || dispatch == null || barrier == null) return null;

            nis = new WindowsNis(bind, dispatch, barrier);
            String source = Core.files.internal("shaders/nis.comp").readString();
            nis.sharpen = compile(source, false);
            nis.scale = compile(source, true);
            if(nis.scale != null){
                String data = Core.files.internal("shaders/nis-coefficients.txt").readString();
                String[] values = data.lines().filter(line -> !line.startsWith("//") && !line.isBlank())
                    .flatMap(line -> Arrays.stream(line.trim().split("\\s+"))).toArray(String[]::new);
                if(values.length != 1024) throw new IllegalStateException("Invalid NVIDIA Image Scaling coefficients.");
                nis.scaleCoefficients = upload(values, 0);
                nis.usmCoefficients = upload(values, 512);
            }
            if(nis.sharpen != null || nis.scale != null) return nis;
        }catch(RuntimeException | LinkageError error){
            Log.warn("NVIDIA Image Scaling is unavailable: @", error.getMessage());
        }
        if(nis != null) nis.dispose();
        return null;
    }

    void install(){
        Renderer.flareWorldPass = this::draw;
        LauncherMods.setNisAvailable(sharpen != null, scale != null);
    }

    void draw(Runnable drawWorld){
        var mode = LauncherMods.nisMode();
        int width = Core.graphics.getBackBufferWidth(), height = Core.graphics.getBackBufferHeight();
        if(mode == LauncherMods.NisMode.off || width < 32 || height < 32 || width > maxSize || height > maxSize){
            drawWorld.run();
            return;
        }

        Kernel kernel = mode == LauncherMods.NisMode.sharpen ? sharpen : scale;
        try{
            int w = Math.round(width * mode.renderScale), h = Math.round(height * mode.renderScale);
            if(input == null){
                input = new FrameBuffer(w, h, true);
                output = new FrameBuffer(width, height);
                input.getTexture().setFilter(TextureFilter.linear);
                checkDispatch = true;
            }else{
                boolean resized = input.resizeCheck(w, h);
                resized |= output.resizeCheck(width, height);
                checkDispatch |= resized;
            }
        }catch(RuntimeException | LinkageError error){
            disable(error);
            drawWorld.run();
            return;
        }

        Renderer.flareWorldWidth = input.getWidth();
        Renderer.flareWorldHeight = input.getHeight();
        input.begin();
        try{
            drawWorld.run();
        }finally{
            input.end();
            Renderer.flareWorldWidth = 0;
            Renderer.flareWorldHeight = 0;
        }

        var previousBlend = Draw.getBlend();
        Blending.disabled.apply();
        try{
            try{
                evaluate(kernel, width, height, LauncherMods.nisSharpness());
            }catch(RuntimeException | LinkageError error){
                input.blit(Shaders.screenspace);
                disable(error);
                return;
            }
            output.blit(Shaders.screenspace);
        }finally{
            previousBlend.apply();
        }
    }

    void endFrame(boolean gameplay){
        if(!gameplay || LauncherMods.nisMode() == LauncherMods.NisMode.off) releaseBuffers();
    }

    private void evaluate(Kernel kernel, int width, int height, float sharpness){
        int w = input.getWidth(), h = input.getHeight();
        float amount = sharpness - 0.5f;
        float adjust = amount >= 0f ? 1.25f : 1f;
        float strengthMin = Math.max(0f, 0.4f + amount * adjust * 1.2f);
        float strengthMax = 1.6f + amount * (amount >= 0f ? 1.25f : 1.75f) * 1.8f;
        float limitMin = Math.max(0.1f, 0.14f + amount * adjust * 0.32f);
        float limitMax = 0.5f + amount * adjust * 0.6f;

        Gl.useProgram(kernel.program);
        try{
            Gl.uniform2i(kernel.outputSize, width, height);
            Gl.uniform2f(kernel.inputNorm, 1f / w, 1f / h);
            if(kernel.inputScale >= 0) Gl.uniform2f(kernel.inputScale, w / (float)width, h / (float)height);
            Gl.uniform4f(kernel.sharpness, strengthMin, strengthMax - strengthMin, limitMin, limitMax - limitMin);
            if(kernel == scale){
                Gl.activeTexture(Gl.texture1);
                Gl.bindTexture(Gl.texture2d, scaleCoefficients);
                Gl.activeTexture(Gl.texture2);
                Gl.bindTexture(Gl.texture2d, usmCoefficients);
            }
            input.getTexture().bind(0);
            bindImage.invokeVoid(new Object[]{0, output.getTexture().getTextureObjectHandle(), 0, 0, 0, writeOnly, rgba8});
            // This texture may still be sampled by the previous frame's presentation pass.
            barrier.invokeVoid(new Object[]{imageAccessBarrier});
            dispatch.invokeVoid(new Object[]{(width + 31) / 32, (height + kernel.rows - 1) / kernel.rows, 1});
            barrier.invokeVoid(new Object[]{textureFetchBarrier});
            if(checkDispatch){
                checkDispatch = false;
                int error = Gl.getError();
                if(error != Gl.noError) throw new IllegalStateException("OpenGL compute error " + error);
            }
        }finally{
            Gl.useProgram(0);
            Gl.activeTexture(Gl.texture0);
        }
    }

    private static Kernel compile(String source, boolean scale){
        int shader = Gl.createShader(computeShader), program = 0;
        var state = Buffers.newIntBuffer(1);
        try{
            Gl.shaderSource(shader, "#version 430 core\n#define NIS_SCALER " + (scale ? "1\n" : "0\n") + source);
            Gl.compileShader(shader);
            Gl.getShaderiv(shader, Gl.compileStatus, state);
            if(state.get(0) == 0) throw new IllegalStateException(Gl.getShaderInfoLog(shader));
            program = Gl.createProgram();
            Gl.attachShader(program, shader);
            Gl.linkProgram(program);
            Gl.getProgramiv(program, Gl.linkStatus, state);
            if(state.get(0) == 0) throw new IllegalStateException(Gl.getProgramInfoLog(program));
            Gl.detachShader(program, shader);
            return new Kernel(program, scale ? 24 : 32, Gl.getUniformLocation(program, "outputSize"),
                Gl.getUniformLocation(program, "inputScale"), Gl.getUniformLocation(program, "inputNorm"),
                Gl.getUniformLocation(program, "sharpness"));
        }catch(RuntimeException error){
            if(program != 0) Gl.deleteProgram(program);
            Log.warn("NVIDIA Image Scaling @ shader is unavailable: @", scale ? "upscaling" : "sharpening", error.getMessage());
            return null;
        }finally{
            Gl.deleteShader(shader);
        }
    }

    private static int upload(String[] values, int offset){
        var data = Buffers.newFloatBuffer(512);
        for(int i = 0; i < 512; i++) data.put(Float.parseFloat(values[offset + i]));
        data.flip();
        int texture = Gl.genTexture();
        Gl.activeTexture(Gl.texture0);
        Gl.bindTexture(Gl.texture2d, texture);
        Gl.texParameteri(Gl.texture2d, Gl.textureMinFilter, Gl.nearest);
        Gl.texParameteri(Gl.texture2d, Gl.textureMagFilter, Gl.nearest);
        Gl.texImage2D(Gl.texture2d, 0, rgba32f, 2, 64, 0, Gl.rgba, Gl.floatV, data);
        return texture;
    }

    private void disable(Throwable error){
        Log.warn("Stopped NVIDIA Image Scaling: @", error.getMessage());
        Renderer.flareWorldPass = Runnable::run;
        LauncherMods.setNisAvailable(false, false);
        dispose();
    }

    private void releaseBuffers(){
        if(input != null) input.dispose();
        if(output != null) output.dispose();
        input = output = null;
    }

    void dispose(){
        releaseBuffers();
        if(sharpen != null) Gl.deleteProgram(sharpen.program);
        if(scale != null) Gl.deleteProgram(scale.program);
        if(scaleCoefficients != 0) Gl.deleteTexture(scaleCoefficients);
        if(usmCoefficients != 0) Gl.deleteTexture(usmCoefficients);
        sharpen = scale = null;
        scaleCoefficients = usmCoefficients = 0;
    }

    private record Kernel(int program, int rows, int outputSize, int inputScale, int inputNorm, int sharpness){}
}
