package dev.listeningtags.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Matrix4f;

/**
 * Sits between Font and the real vertex buffer. Collects each glyph's four vertices, clips the quad
 * horizontally to [left, right] (adjusting texture coordinates to match), then transforms it into place.
 * Used so scrolling text is cut off cleanly at the edges of the card.
 */
public final class ClippedText implements VertexConsumer {
    private VertexConsumer output;
    private final Matrix4f matrix;
    private final float left, right;
    private final float[][] positions = new float[4][5]; // x, y, z, u, v
    private final int[][] colors = new int[4][6];        // r, g, b, a, light u, light v
    private int count;

    public ClippedText(VertexConsumer output, Matrix4f matrix, float left, float right) {
        this.output = output;
        this.matrix = matrix;
        this.left = left;
        this.right = right;
    }

    public ClippedText target(VertexConsumer output) {
        this.output = output;
        return this;
    }

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        float[] v = positions[count];
        v[0] = x;
        v[1] = y;
        v[2] = z;
        return this;
    }

    @Override
    public VertexConsumer setColor(int r, int g, int b, int a) {
        int[] c = colors[count];
        c[0] = r;
        c[1] = g;
        c[2] = b;
        c[3] = a;
        return this;
    }

    @Override
    public VertexConsumer setUv(float u, float v) {
        positions[count][3] = u;
        positions[count][4] = v;
        return this;
    }

    @Override
    public VertexConsumer setUv1(int u, int v) {
        return this;
    }

    //#if MC >= 1.21.11
    @Override
    public VertexConsumer setColor(int argb) {
        return setColor(argb >> 16 & 0xFF, argb >> 8 & 0xFF, argb & 0xFF, argb >>> 24);
    }

    @Override
    public VertexConsumer setLineWidth(float width) {
        return this;
    }
    //#endif

    //#if MC >= 26.3
    @Override
    public VertexConsumer setUv3(float u, float v) {
        return this;
    }
    //#endif

    @Override
    public VertexConsumer setNormal(float x, float y, float z) {
        return this;
    }

    /** Light is the last attribute Font sets for each vertex, so the vertex is complete here. */
    @Override
    public VertexConsumer setUv2(int u, int v) {
        colors[count][4] = u;
        colors[count][5] = v;
        if (++count == 4) {
            emitClipped();
            count = 0;
        }
        return this;
    }

    private void emitClipped() {
        // Font emits vertices in the order top-left, bottom-left, bottom-right, top-right.
        float minX = Math.min(positions[0][0], positions[1][0]);
        float maxX = Math.max(positions[2][0], positions[3][0]);
        if (maxX <= left || minX >= right) return;

        for (int i = 0; i < 4; i++) {
            boolean topRow = i == 0 || i == 3;
            float[] v = positions[i];
            float[] rowStart = positions[topRow ? 0 : 1];
            float[] rowEnd = positions[topRow ? 3 : 2];

            float x = Math.clamp(v[0], left, right);
            float t = rowEnd[0] == rowStart[0] ? 0 : (x - rowStart[0]) / (rowEnd[0] - rowStart[0]);
            float u = rowStart[3] + (rowEnd[3] - rowStart[3]) * t;
            int[] c = colors[i];
            output.addVertex(matrix, x, v[1], v[2]).setColor(c[0], c[1], c[2], c[3]).setUv(u, v[4]).setUv2(c[4], c[5]);
        }
    }
}
