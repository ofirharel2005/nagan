package com.hanagan.sheli;

import android.content.Context;
import android.opengl.GLES20;

import androidx.annotation.OptIn;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.GlProgram;
import androidx.media3.common.util.GlUtil;
import androidx.media3.common.util.Size;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.BaseGlShaderProgram;
import androidx.media3.effect.GlEffect;
import androidx.media3.effect.GlShaderProgram;

/**
 * The better picture: enlarges the frame up to 1080p and sharpens it on the graphics chip, as much as each place can
 * take without halos (the formula of AMD's RCAS). Five reads of the picture a pixel, light enough for a TV box.
 */
@OptIn(markerClass = UnstableApi.class)
final class SharpPicture implements GlEffect {
    private static final String VERTEX = "attribute vec4 aPos;\n"
            + "varying highp vec2 vUv;\n"
            + "void main() { gl_Position = aPos; vUv = aPos.xy * 0.5 + 0.5; }\n";
    private static final String FRAGMENT = "precision mediump float;\n"
            + "uniform sampler2D uTex;\n"
            + "uniform highp vec2 uStep;\n"
            + "varying highp vec2 vUv;\n"
            + "vec3 at(highp vec2 d) { return sqrt(clamp(texture2D(uTex, vUv + d * uStep).rgb, 0.0, 1.0)); }\n"
            + "void main() {\n"
            + "  vec3 e = at(vec2(0.0)), b = at(vec2(0.0, -1.0)), d = at(vec2(-1.0, 0.0)), f = at(vec2(1.0, 0.0)), h = at(vec2(0.0, 1.0));\n"
            + "  vec3 mn = min(min(b, d), min(f, h)), mx = max(max(b, d), max(f, h));\n"
            + "  vec3 lo = min(mn, e) / (4.0 * mx + 0.002), hi = (1.0 - max(mx, e)) / (4.0 * mn - 4.002);\n"
            + "  vec3 l = max(-lo, hi);\n"
            + "  float k = clamp(max(l.r, max(l.g, l.b)), -0.1875, 0.0) * 0.85;\n"
            + "  vec3 c = clamp((k * (b + d + f + h) + e) / (4.0 * k + 1.0), 0.0, 1.0);\n"
            + "  gl_FragColor = vec4(c * c, 1.0);\n"
            + "}\n";

    @Override
    public GlShaderProgram toGlShaderProgram(Context context, boolean useHdr) throws VideoFrameProcessingException {
        return new Program(useHdr);
    }

    private static final class Program extends BaseGlShaderProgram {
        private final GlProgram program;

        Program(boolean useHdr) throws VideoFrameProcessingException {
            super(useHdr, 1);
            try {
                program = new GlProgram(VERTEX, FRAGMENT);
                program.setBufferAttribute("aPos", GlUtil.getNormalizedCoordinateBounds(),
                        GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE);
            } catch (GlUtil.GlException e) {
                throw new VideoFrameProcessingException(e);
            }
        }

        @Override
        public Size configure(int width, int height) throws VideoFrameProcessingException {
            float grow = Math.max(1f, Math.min(2f, Math.min(1920f / width, 1080f / height)));
            try {
                program.setFloatsUniform("uStep", new float[]{0.8f / width, 0.8f / height});
            } catch (RuntimeException e) {
                throw new VideoFrameProcessingException(e);
            }
            return new Size(Math.round(width * grow), Math.round(height * grow));
        }

        @Override
        public void drawFrame(int texture, long timeUs) throws VideoFrameProcessingException {
            try {
                program.use();
                program.setSamplerTexIdUniform("uTex", texture, 0);
                program.bindAttributesAndUniforms();
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                GlUtil.checkGlError();
            } catch (GlUtil.GlException e) {
                throw new VideoFrameProcessingException(e, timeUs);
            }
        }

        @Override
        public void release() throws VideoFrameProcessingException {
            super.release();
            try {
                program.delete();
            } catch (GlUtil.GlException e) {
                throw new VideoFrameProcessingException(e);
            }
        }
    }
}
