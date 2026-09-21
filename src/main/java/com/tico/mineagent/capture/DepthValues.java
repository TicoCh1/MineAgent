package com.tico.mineagent.capture;

import org.joml.Matrix4f;

/** GPU depth is window-space Z, not Euclidean range. Works with the actual perspective or ortho matrix. */
public final class DepthValues {
    private DepthValues() {}
    public static float viewDepth(Matrix4f inverseProjection, float windowDepth, float ndcX, float ndcY) {
        if (!Float.isFinite(windowDepth) || windowDepth < 0 || windowDepth >= 1) return Float.NaN;
        float z=windowDepth*2-1;
        float viewZ=inverseProjection.m02()*ndcX+inverseProjection.m12()*ndcY+inverseProjection.m22()*z+inverseProjection.m32();
        float w=inverseProjection.m03()*ndcX+inverseProjection.m13()*ndcY+inverseProjection.m23()*z+inverseProjection.m33();
        float depth = -viewZ / w;
        return Float.isFinite(depth) ? depth : Float.NaN;
    }
    public static int preview(float depth, double near, double far) {
        if (!Float.isFinite(depth)) return 0;
        int gray = (int)Math.round(255 * (1 - Math.clamp((depth-near)/(far-near),0,1)));
        return 0xFF000000 | gray << 16 | gray << 8 | gray;
    }
}
